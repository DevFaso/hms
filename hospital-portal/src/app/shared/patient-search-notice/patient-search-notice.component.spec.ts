import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';

import en from '../../../assets/i18n/en.json';
import es from '../../../assets/i18n/es.json';
import fr from '../../../assets/i18n/fr.json';
import {
  PatientSearchNoticeService,
  isPatientSearchUrl,
} from '../../core/patient-search-notice.service';
import { patientSearchNoticeInterceptor } from '../../interceptors/patient-search-notice.interceptor';
import { PatientSearchNoticeComponent } from './patient-search-notice.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('Patient search notice', () => {
  let fixture: ComponentFixture<PatientSearchNoticeComponent>;
  let notice: PatientSearchNoticeService;
  let http: HttpClient;
  let server: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [PatientSearchNoticeComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withInterceptors([patientSearchNoticeInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    notice = TestBed.inject(PatientSearchNoticeService);
    http = TestBed.inject(HttpClient);
    server = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(PatientSearchNoticeComponent);
  });

  afterEach(() => server.verify());

  function text(): string {
    fixture.detectChanges();
    return (fixture.nativeElement as HTMLElement).textContent ?? '';
  }

  it('shows nothing while the server compares the values as before', () => {
    notice.note(null);
    expect(text().trim()).toBe('');
  });

  for (const [lang, translations] of Object.entries({ en, fr, es })) {
    it(`says how to type a search, and asks to refine it, in ${lang}`, () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(lang, translations);
      translate.use(lang);

      notice.note('WORD_START');
      expect(text()).toContain(translations.COMMON.PATIENT_SEARCH_HELP);
      expect(text()).not.toContain(translations.COMMON.PATIENT_SEARCH_REFINE);

      notice.note('WORD_START_REFINE');
      expect(text()).toContain(translations.COMMON.PATIENT_SEARCH_HELP);
      const refine = (fixture.nativeElement as HTMLElement).querySelector('[role="status"]');
      expect(refine?.textContent).toContain(translations.COMMON.PATIENT_SEARCH_REFINE);
    });
  }

  it('the French help text is French, and states what a search no longer finds', () => {
    expect(fr.COMMON.PATIENT_SEARCH_HELP).not.toBe(en.COMMON.PATIENT_SEARCH_HELP);
    expect(fr.COMMON.PATIENT_SEARCH_REFINE).not.toBe(en.COMMON.PATIENT_SEARCH_REFINE);
    expect(fr.COMMON.PATIENT_SEARCH_HELP).toContain('début');
    expect(fr.COMMON.PATIENT_SEARCH_HELP).toContain('en entier');
  });

  it('does not ask to refine a search that is no longer in the box', () => {
    notice.note('WORD_START_REFINE');
    fixture.componentRef.setInput('searching', false);
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('[role="status"]')).toBeNull();
  });

  it('reads the header of a patient search, and forgets it when the next search has none', () => {
    http.post('/api/patients/search', {}).subscribe();
    server
      .expectOne('/api/patients/search')
      .flush([], { headers: { 'X-Patient-Search': 'WORD_START_REFINE' } });
    expect(notice.wordStart()).toBeTrue();
    expect(notice.refine()).toBeTrue();

    http.post('/api/patients/term-search?hospitalId=h1', {}).subscribe();
    server
      .expectOne('/api/patients/term-search?hospitalId=h1')
      .flush([], { headers: { 'X-Patient-Search': 'WORD_START' } });
    expect(notice.wordStart()).toBeTrue();
    expect(notice.refine()).toBeFalse();

    http.post('/api/patients/search', {}).subscribe();
    server.expectOne('/api/patients/search').flush([]);
    expect(notice.wordStart()).toBeFalse();
  });

  it('leaves every other request alone', () => {
    notice.note('WORD_START');
    http.get('/api/patients').subscribe();
    server.expectOne('/api/patients').flush([]);
    expect(notice.wordStart()).toBeTrue();
    expect(isPatientSearchUrl('/api/patients/lookup')).toBeFalse();
    expect(isPatientSearchUrl('/api/patients/search?size=8')).toBeTrue();
  });
});
