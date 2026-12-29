import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { RoleContextService } from '../core/role-context.service';
import { PatientService } from '../services/patient.service';
import { NationalHealthCodeEditorComponent } from './national-health-code-editor.component';
import { NationalHealthCodeViewComponent } from './national-health-code-view.component';
import { NationalHealthCodeChange, normalizedNationalHealthCode } from './national-health-code';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('Optional national health code', () => {
  const CHECK = '/patients/national-health-code/check';
  let http: HttpTestingController;
  let roles: RoleContextService;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [
        NationalHealthCodeEditorComponent,
        NationalHealthCodeViewComponent,
        TranslateTestingModule.forRoot(),
      ],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
    roles = TestBed.inject(RoleContextService);
    roles.setRoles(['ROLE_RECEPTIONIST']);
    roles.activeHospitalId = 'hospital-a';
    const translate = TestBed.inject(TranslateService);
    for (const [locale, values] of Object.entries({ en, fr, es }))
      translate.setTranslation(locale, values);
    translate.use('fr');
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  function editor(inputs: Partial<NationalHealthCodeEditorComponent> = {}) {
    const fixture = TestBed.createComponent(NationalHealthCodeEditorComponent);
    Object.assign(fixture.componentInstance, inputs);
    const changes: NationalHealthCodeChange[] = [];
    const ready: boolean[] = [];
    fixture.componentInstance.updated.subscribe((c) => changes.push(c));
    fixture.componentInstance.ready.subscribe((r) => ready.push(r));
    fixture.detectChanges();
    return { fixture, component: fixture.componentInstance, changes, ready };
  }

  it('takes free text: blanks removed, upper case, no format, bounded length', () => {
    expect(normalizedNationalHealthCode(' ab-12 345/x ')).toBe('AB-12345/X');
    expect(normalizedNationalHealthCode('0001')).toBe('0001');
    expect(normalizedNationalHealthCode('santé.2026')).toBe('SANTÉ.2026');
    expect(normalizedNationalHealthCode('')).toBe('');
    expect(normalizedNationalHealthCode('   ')).toBe('');
    expect(normalizedNationalHealthCode('abc')).toBeNull();
    expect(normalizedNationalHealthCode('a'.repeat(64))).toBe('A'.repeat(64));
    expect(normalizedNationalHealthCode('a'.repeat(65))).toBeNull();
  });

  it('sends the code in a JSON POST body and never in a URL', () => {
    const service = TestBed.inject(PatientService);
    service.checkNationalHealthCode('AB-12345/X', 'p1').subscribe();
    const check = http.expectOne(CHECK);
    expect(check.request.method).toBe('POST');
    expect(check.request.body).toEqual({
      nationalHealthCode: 'AB-12345/X',
      excludePatientId: 'p1',
    });
    expect(check.request.urlWithParams).not.toContain('AB-12345');
    check.flush({ matches: [] });
    service.searchNationalHealthCode('AB-12345/X').subscribe();
    const search = http.expectOne('/patients/national-health-code/search');
    expect(search.request.body).toEqual({ nationalHealthCode: 'AB-12345/X' });
    search.flush([]);
    service.revealNationalHealthCode('p1').subscribe();
    const reveal = http.expectOne('/patients/national-health-code/p1/reveal');
    expect(reveal.request.method).toBe('POST');
    expect(reveal.request.body).toEqual({});
    reveal.flush({ nationalHealthCode: 'AB-12345/X' });
  });

  it('is optional: untouched, it sends nothing and never its displayed mask', () => {
    const { component, changes, ready } = editor({ patientId: 'p1', masked: '•••• 45/X' });
    expect(changes.at(-1)).toEqual({});
    expect(ready.at(-1)).toBeTrue();
    expect(component.value).toBe('');
  });

  it('is labelled in French without naming a country or a product', () => {
    const { fixture } = editor();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Code santé');
    expect(text).not.toMatch(/Burkina|Faso|Laafi|Keneya/i);
  });

  it('a code nobody else holds is ready once checked, and is sent normalised', fakeAsync(() => {
    const { component, changes, ready } = editor();
    component.change(' ab-12 345/x ');
    expect(ready.at(-1)).toBeFalse();
    tick(300);
    http.expectOne(CHECK).flush({ matches: [] });
    expect(ready.at(-1)).toBeTrue();
    expect(changes.at(-1)).toEqual({
      nationalHealthCode: 'AB-12345/X',
      allowNationalHealthCodeDuplicate: false,
      nationalHealthCodeDuplicateReason: undefined,
    });
  }));

  it('a text that cannot be a code blocks the save without asking the server', fakeAsync(() => {
    const { component, changes, ready } = editor();
    component.change('ab');
    tick(300);
    http.expectNone(CHECK);
    expect(ready.at(-1)).toBeFalse();
    expect(changes.at(-1)).toEqual({});
    expect(component.blockingKey()).toBe('NATIONAL_HEALTH_CODE.INVALID');
  }));

  it('shows the other record for the desk to compare, and saves only on a decision with a reason', fakeAsync(() => {
    const { fixture, component, changes, ready } = editor();
    component.change('AB-12345/X');
    tick(300);
    http.expectOne(CHECK).flush({
      matches: [
        {
          id: 'other',
          firstName: 'Awa',
          lastName: 'Exemple',
          dateOfBirth: '1990-01-01',
          mrn: 'MRN-7',
        },
      ],
    });
    fixture.detectChanges();
    const shown = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="national-health-code-matches"]',
    ) as HTMLElement;
    expect(shown.textContent).toContain('Exemple');
    expect(shown.textContent).toContain('Awa');
    expect(shown.textContent).toContain('MRN-7');
    expect(shown.textContent).toContain('1990');
    expect(shown.querySelector('a')?.getAttribute('href')).toBe('/patients/other');
    // Nothing is linked or sent for the desk: the save stays blocked until it decides.
    expect(ready.at(-1)).toBeFalse();
    expect(changes.at(-1)).toEqual({});
    expect(component.refuseSubmit().key).toBe('NATIONAL_HEALTH_CODE.CONFIRM_DUPLICATE');

    component.override = true;
    component.emit();
    expect(ready.at(-1)).toBeFalse();
    expect(component.refuseSubmit().key).toBe('NATIONAL_HEALTH_CODE.REASON_REQUIRED');

    component.reason = ' Jumeaux, même carte ';
    component.emit();
    expect(ready.at(-1)).toBeTrue();
    expect(changes.at(-1)).toEqual({
      nationalHealthCode: 'AB-12345/X',
      allowNationalHealthCodeDuplicate: true,
      nationalHealthCodeDuplicateReason: 'Jumeaux, même carte',
    });
    expect(component.refusalKey).toBe('');
  }));

  it('clearing is an explicit empty value', () => {
    const { component, changes, ready } = editor({ patientId: 'p1', masked: '•••• 45/X' });
    component.change('');
    expect(ready.at(-1)).toBeTrue();
    expect(changes.at(-1)).toEqual({
      nationalHealthCode: '',
      allowNationalHealthCodeDuplicate: false,
      nationalHealthCodeDuplicateReason: undefined,
    });
  });

  it('a check that fails blocks the save rather than skipping the duplicate question', fakeAsync(() => {
    const { component, ready } = editor();
    component.change('AB-12345/X');
    tick(300);
    http.expectOne(CHECK).flush('down', { status: 500, statusText: 'Server Error' });
    expect(ready.at(-1)).toBeFalse();
    expect(component.blockingKey()).toBe('NATIONAL_HEALTH_CODE.UNAVAILABLE');
  }));

  it('drops what was typed when the hospital scope changes', fakeAsync(() => {
    const { fixture, component, changes } = editor();
    component.change('AB-12345/X');
    tick(300);
    http.expectOne(CHECK).flush({ matches: [] });
    fixture.componentRef.setInput('scope', 'hospital-b');
    fixture.detectChanges();
    expect(component.value).toBe('');
    expect(changes.at(-1)).toEqual({});
  }));

  it('a role that does not edit identity can neither type nor reveal the code', async () => {
    roles.setRoles(['ROLE_PHARMACIST']);
    const { fixture, component } = editor({ patientId: 'p1', masked: '•••• 45/X' });
    // ngModel applies its disabled state a microtask after the first render.
    await fixture.whenStable();
    fixture.detectChanges();
    const element = fixture.nativeElement as HTMLElement;
    expect(element.querySelector('input')?.disabled).toBeTrue();
    expect(element.querySelector('button')).toBeNull();
    component.reveal();
    http.expectNone('/patients/national-health-code/p1/reveal');
  });

  it('the record header shows the end of the code, and the whole code only on request', () => {
    const fixture = TestBed.createComponent(NationalHealthCodeViewComponent);
    fixture.componentRef.setInput('patientId', 'p1');
    fixture.componentRef.setInput('masked', '•••• 45/X');
    fixture.detectChanges();
    const element = fixture.nativeElement as HTMLElement;
    expect(element.textContent).toContain('Code santé');
    expect(element.textContent).toContain('•••• 45/X');
    (element.querySelector('[data-testid="national-health-code-toggle"]') as HTMLElement).click();
    http.expectOne('/patients/national-health-code/p1/reveal').flush({
      nationalHealthCode: 'AB-12345/X',
    });
    fixture.detectChanges();
    expect(element.textContent).toContain('AB-12345/X');
    (element.querySelector('[data-testid="national-health-code-toggle"]') as HTMLElement).click();
    fixture.detectChanges();
    expect(element.textContent).not.toContain('AB-12345/X');
    expect(fixture.componentInstance.fullValue).toBeNull();
  });

  it('shows nothing in the header of a patient without a code', () => {
    const fixture = TestBed.createComponent(NationalHealthCodeViewComponent);
    fixture.componentRef.setInput('patientId', 'p1');
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).textContent?.trim()).toBe('');
  });
});
