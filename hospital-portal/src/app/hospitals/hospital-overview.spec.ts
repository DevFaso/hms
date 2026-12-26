import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { BehaviorSubject, Subject, of, throwError } from 'rxjs';
import { HospitalOverviewComponent } from './hospital-overview';
import { HospitalResponse, HospitalService } from '../services/hospital.service';
import fr from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';
const hospital = {
  id: 'h-1',
  name: 'Centre A',
  code: 'CA',
  currencyCode: 'XOF',
  effectiveTimeZone: 'Africa/Ouagadougou',
  email: 'contact@example.invalid',
  phoneNumber: '+22670202020',
  address: 'Avenue A',
  city: 'Ouagadougou',
  country: 'BF',
} as HospitalResponse;
describe('HospitalOverviewComponent read-only scope', () => {
  let service: jasmine.SpyObj<HospitalService>;
  let params: BehaviorSubject<ReturnType<typeof convertToParamMap>>;
  beforeEach(() => {
    service = jasmine.createSpyObj<HospitalService>('HospitalService', ['getById']);
    service.getById.and.returnValue(of(hospital));
    params = new BehaviorSubject(convertToParamMap({ id: 'h-1' }));
    TestBed.configureTestingModule({
      imports: [HospitalOverviewComponent, TranslateTestingModule.forRoot()],
      providers: [provideRouter([]), { provide: HospitalService, useValue: service }],
    });
    TestBed.overrideProvider(ActivatedRoute, {
      useFactory: (router: Router) => ({
        paramMap: params,
        snapshot: router.routerState.snapshot.root,
      }),
      deps: [Router],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
  });
  function render() {
    const fixture = TestBed.createComponent(HospitalOverviewComponent);
    fixture.detectChanges();
    return fixture;
  }
  it('reads scoped metadata without mutation controls', () => {
    const el: HTMLElement = render().nativeElement;
    expect(service.getById).toHaveBeenCalledOnceWith('h-1');
    for (const text of [
      'Centre A',
      'Devise',
      'Fuseau horaire',
      'XOF',
      'Africa/Ouagadougou',
      'contact@example.invalid',
      'Avenue A',
    ])
      expect(el.textContent).toContain(text);
    expect(el.querySelector('input, form, select, textarea, button')).toBeNull();
    expect(el.querySelector('a')?.getAttribute('href')).toBe('/hospitals');
  });
  it('clears the old response while another id loads and when refused', () => {
    const fixture = render();
    const pending = new Subject<HospitalResponse>();
    service.getById.and.returnValue(pending);
    params.next(convertToParamMap({ id: 'h-foreign' }));
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('Centre A');
    expect(fixture.nativeElement.querySelector('[role="status"]')).not.toBeNull();
    pending.error({ status: 403 });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).not.toBeNull();
    expect(fixture.nativeElement.textContent).not.toContain('contact@example.invalid');
  });
  it('retries the scoped read after refusal', () => {
    service.getById.and.returnValue(throwError(() => ({ status: 404 })));
    const fixture = render();
    service.getById.and.returnValue(of(hospital));
    fixture.nativeElement.querySelector('button').click();
    fixture.detectChanges();
    expect(service.getById).toHaveBeenCalledTimes(2);
    expect(fixture.nativeElement.textContent).toContain('Centre A');
    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeNull();
  });
  it('keeps unspecified currency and timezone unknown', () => {
    service.getById.and.returnValue(
      of({ ...hospital, currencyCode: null, effectiveTimeZone: null, timeZone: null }),
    );
    const el = render().nativeElement;
    expect(el.textContent).not.toContain('XOF');
    expect(el.textContent).not.toContain('Africa/Ouagadougou');
  });
});
