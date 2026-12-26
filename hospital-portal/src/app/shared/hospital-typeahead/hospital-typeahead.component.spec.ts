import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { HospitalResponse } from '../../services/hospital.service';
import { HospitalTypeaheadComponent } from './hospital-typeahead.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * Unit tests for the cross-tenant scope chip's typeahead.
 *
 * Spec-points (docs/super-admin-cross-tenant-design.md):
 *   - debounced (300ms) server-side search
 *   - LIMIT 20
 *   - "All hospitals" sentinel emits selectAll
 *   - sub-2-char queries do NOT hit the network
 *
 * NOTE on timing: this codebase's test setup is incompatible with
 * `fakeAsync` (see comment in
 * `admissions/order-set-picker/order-set-picker.component.spec.ts`).
 * We wait the real 320 ms (just past the 300 ms debounce) inside
 * `setTimeout`-based `done` callbacks instead.
 */
describe('HospitalTypeaheadComponent', () => {
  // 300 ms component debounce + small jitter buffer.
  const DEBOUNCE_WAIT_MS = 320;

  let fixture: ComponentFixture<HospitalTypeaheadComponent>;
  let component: HospitalTypeaheadComponent;
  let httpMock: HttpTestingController;

  const sampleHospital: HospitalResponse = {
    id: 'h-1',
    name: 'Memorial Hospital',
    code: 'MEM',
    address: '',
    city: 'Boston',
    state: 'MA',
    zipCode: '',
    country: 'US',
    province: '',
    region: '',
    sector: '',
    poBox: '',
    phoneNumber: '',
    email: '',
    website: '',
    organizationId: '',
    organizationName: '',
    organizationCode: '',
    active: true,
    createdAt: '',
    updatedAt: '',
  };

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [HospitalTypeaheadComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(withXhr()), provideHttpClientTesting()],
    });
    fixture = TestBed.createComponent(HospitalTypeaheadComponent);
    component = fixture.componentInstance;
    httpMock = TestBed.inject(HttpTestingController);
    // Each test calls `fixture.detectChanges()` itself after configuring
    // any input signals it needs (e.g. `autoFocus=false` to avoid the
    // ngOnInit setTimeout-focus side-effect).
  });

  // The opener's request is shared by HospitalService (first-page cache), so a
  // keystroke does not cancel it: every test answers it with initialPage().
  afterEach(() => httpMock.verify({ ignoreCancelled: true }));

  const initialPage = () =>
    httpMock.expectOne(
      (r) => r.url === '/super-admin/hospitals/search' && r.params.get('q') === '',
    );

  it('renders the search input and the All-hospitals option by default', () => {
    fixture.detectChanges();
    initialPage().flush([]);
    const root: HTMLElement = fixture.nativeElement;
    expect(root.querySelector('[data-testid="hospital-typeahead-input"]')).toBeTruthy();
    expect(root.querySelector('[data-testid="hospital-typeahead-all"]')).toBeTruthy();
    expect(root.querySelector('input')?.getAttribute('aria-label')).toBe(
      'HOSPITAL_SCOPE.FILTER_BY_HOSPITAL',
    );
    expect(root.querySelector('[role="listbox"]')?.getAttribute('aria-label')).toBe(
      'HOSPITAL_SCOPE.FILTER_BY_HOSPITAL',
    );
  });

  it('names the input and results for destination selection', () => {
    fixture.componentRef.setInput('ariaLabelKey', 'BEDS_NETWORK.TARGET_LABEL');
    fixture.componentRef.setInput('inputId', 'destination');
    fixture.detectChanges();
    initialPage().flush([]);
    const root: HTMLElement = fixture.nativeElement;
    expect(root.querySelector('#destination')?.getAttribute('aria-label')).toBe(
      'BEDS_NETWORK.TARGET_LABEL',
    );
    expect(root.querySelector('[role="listbox"]')?.getAttribute('aria-label')).toBe(
      'BEDS_NETWORK.TARGET_LABEL',
    );
  });

  it('hides the All-hospitals sentinel when [hideAllOption] is true', () => {
    fixture.componentRef.setInput('hideAllOption', true);
    fixture.detectChanges();
    initialPage().flush([]);
    expect(
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="hospital-typeahead-all"]',
      ),
    ).toBeNull();
  });

  it('lists the first page on open and narrows from the first character', (done) => {
    fixture.componentRef.setInput('autoFocus', false);
    fixture.detectChanges();
    initialPage().flush([sampleHospital]);
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="hospital-typeahead-option-h-1"]',
      ),
    ).toBeTruthy();

    component['onQueryChange']('m');
    setTimeout(() => {
      const req = httpMock.expectOne(
        (r) => r.url === '/super-admin/hospitals/search' && r.params.get('q') === 'm',
      );
      req.flush([]);
      done();
    }, DEBOUNCE_WAIT_MS);
  });

  it('says there are no active hospitals when the first page comes back empty', () => {
    fixture.componentRef.setInput('autoFocus', false);
    fixture.detectChanges();
    initialPage().flush([]);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('HOSPITAL_SCOPE.NONE_ACTIVE');
    expect(text).not.toContain('HOSPITAL_SCOPE.NO_MATCHES');
  });

  it('shows the type-to-narrow row when the first page is full', () => {
    fixture.componentRef.setInput('autoFocus', false);
    fixture.detectChanges();
    const fullPage = Array.from({ length: 20 }, (_, i) => ({
      ...sampleHospital,
      id: `h-${i}`,
      name: `Hospital ${i}`,
    }));
    initialPage().flush(fullPage);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('HOSPITAL_SCOPE.TYPE_TO_NARROW');
  });

  it('debounces keystrokes and issues a single LIMIT-20 search', (done) => {
    fixture.componentRef.setInput('autoFocus', false);
    fixture.detectChanges();
    initialPage().flush([]);
    component['onQueryChange']('m');
    component['onQueryChange']('me');
    component['onQueryChange']('mem');
    component['onQueryChange']('memo');
    setTimeout(() => {
      // The intermediate keystrokes never reached the network — not even as
      // cancelled requests (verify() ignores those, so count them here).
      expect(
        httpMock.match((r) => ['m', 'me', 'mem'].includes(r.params.get('q') ?? '')).length,
      ).toBe(0);
      const req = httpMock.expectOne(
        (r) => r.url === '/super-admin/hospitals/search' && r.params.get('q') === 'memo',
      );
      expect(req.request.params.get('limit')).toBe('20');
      req.flush([sampleHospital]);
      done();
    }, DEBOUNCE_WAIT_MS);
  });

  it('emits selectHospital with the picked match', (done) => {
    fixture.componentRef.setInput('autoFocus', false);
    fixture.detectChanges();
    initialPage().flush([]);
    let emitted: HospitalResponse | undefined;
    component.selectHospital.subscribe((h) => (emitted = h));

    component['onQueryChange']('memo');
    setTimeout(() => {
      httpMock.expectOne('/super-admin/hospitals/search?q=memo&limit=20').flush([sampleHospital]);
      fixture.detectChanges();
      const option: HTMLElement | null = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="hospital-typeahead-option-h-1"]',
      );
      expect(option).toBeTruthy();
      option!.click();
      expect(emitted).toEqual(sampleHospital);
      done();
    }, DEBOUNCE_WAIT_MS);
  });

  it('emits selectAll when the All-hospitals sentinel is clicked', () => {
    fixture.detectChanges();
    initialPage().flush([]);
    const emitted = jasmine.createSpy('selectAll');
    component.selectAll.subscribe(emitted);
    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLElement>('[data-testid="hospital-typeahead-all"]')!
      .click();
    expect(emitted).toHaveBeenCalledTimes(1);
  });

  it('shows a NO_MATCHES message when the search returns zero results', (done) => {
    fixture.componentRef.setInput('autoFocus', false);
    fixture.detectChanges();
    initialPage().flush([]);
    component['onQueryChange']('zzz');
    setTimeout(() => {
      httpMock.expectOne('/super-admin/hospitals/search?q=zzz&limit=20').flush([]);
      fixture.detectChanges();
      const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
      expect(text).toContain('HOSPITAL_SCOPE.NO_MATCHES');
      done();
    }, DEBOUNCE_WAIT_MS);
  });

  it('shows a SEARCH_ERROR message on backend failure', (done) => {
    fixture.componentRef.setInput('autoFocus', false);
    fixture.detectChanges();
    initialPage().flush([]);
    component['onQueryChange']('memo');
    setTimeout(() => {
      httpMock
        .expectOne('/super-admin/hospitals/search?q=memo&limit=20')
        .error(new ProgressEvent('error'), { status: 500, statusText: 'fail' });
      fixture.detectChanges();
      const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
      expect(text).toContain('HOSPITAL_SCOPE.SEARCH_ERROR');
      done();
    }, DEBOUNCE_WAIT_MS);
  });
});
