import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { MyMedicalHistoryComponent } from './my-medical-history.component';
import { PatientPortalService } from '../../services/patient-portal.service';
import { clearUserDrafts } from '../../core/browser-storage';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('MyMedicalHistoryComponent', () => {
  let component: MyMedicalHistoryComponent;
  let fixture: ComponentFixture<MyMedicalHistoryComponent>;

  const mockPortalService = {
    getMyMedicalHistory: () =>
      of([
        {
          id: 'd1',
          description: 'Hypertension',
          icdCode: 'I10',
          status: 'ACTIVE',
          diagnosedAt: '2023-01-15T00:00:00Z',
          diagnosedByName: 'Dr. Smith',
        },
      ]),
    getMySurgicalHistory: () =>
      of([
        {
          id: 's1',
          procedureDisplay: 'Appendectomy',
          procedureDate: '2020-06-10',
          outcome: 'Successful',
        },
      ]),
    getMyFamilyHistory: () =>
      of([
        {
          id: 'f1',
          relationship: 'Father',
          relativeName: 'John',
          conditionDisplay: 'Diabetes',
          conditionCode: 'E11',
          severity: 'MODERATE',
          ageAtOnset: 50,
        },
      ]),
    getMySocialHistory: () =>
      of({
        tobaccoUse: false,
        tobaccoQuitDate: null,
        tobaccoType: null,
        alcoholUse: true,
        alcoholFrequency: 'Social',
        alcoholDrinksPerWeek: 3,
      }),
  };

  beforeEach(async () => {
    localStorage.clear();
    sessionStorage.clear();
    clearUserDrafts();

    await TestBed.configureTestingModule({
      imports: [MyMedicalHistoryComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: PatientPortalService, useValue: mockPortalService }],
    }).compileComponents();

    fixture = TestBed.createComponent(MyMedicalHistoryComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  afterEach(() => {
    localStorage.clear();
    sessionStorage.clear();
    clearUserDrafts();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('should load all history data', () => {
    expect(component.loading()).toBe(false);
    expect(component.medicalHistory().length).toBe(1);
    expect(component.surgicalHistory().length).toBe(1);
    expect(component.familyHistory().length).toBe(1);
    expect(component.socialHistory()).toBeTruthy();
  });

  it('should return correct tobacco status for never smoker', () => {
    expect(component.getTobaccoStatus()).toBe('MED_HISTORY.VALUE_NEVER');
    expect(component.historyValue('FATHER')).toBe('MED_HISTORY.VALUE_FATHER');
  });

  it('should return correct alcohol status', () => {
    expect(component.getAlcoholStatus()).toBe('MED_HISTORY.VALUE_SOCIAL');
  });

  it('shows the recorded histories without offering temporary note editors that lose text on reload', () => {
    const host: HTMLElement = fixture.nativeElement;
    expect(host.textContent).toContain('Hypertension');
    expect(host.textContent).toContain('Appendectomy');
    expect(
      host.querySelectorAll('.personal-notes, .notes-link, .notes-add-btn, textarea').length,
    ).toBe(0);
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });
  // QA D1214 / round-23 item 7: A3's /me/patient/medical-history answers two
  // ACTIVE B50.9 rows (a problem-list entry and a V14 diagnosis, distinct ids).
  // The report said the page was empty; the tour log (r23 tour-A3.log, line 6)
  // shows it rendered. This pins the shape the API returns: both rows shown.
  it('QA D1214: two ACTIVE rows of the same diagnosis from the two stores are both listed', async () => {
    const row = {
      description: 'Paludisme à Plasmodium falciparum, simple',
      icdCode: 'B50.9',
      status: 'ACTIVE',
      diagnosedByName: null,
    };
    TestBed.resetTestingModule();
    await TestBed.configureTestingModule({
      imports: [MyMedicalHistoryComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: PatientPortalService,
          useValue: {
            ...mockPortalService,
            getMyMedicalHistory: () =>
              of([
                { ...row, id: 'problem-1', diagnosedAt: '2026-10-31T23:40:00Z' },
                { ...row, id: 'diagnosis-1', diagnosedAt: '2026-10-31T23:41:00Z' },
              ]),
          },
        },
      ],
    }).compileComponents();
    const f = TestBed.createComponent(MyMedicalHistoryComponent);
    f.detectChanges();
    const rows = (f.nativeElement as HTMLElement).querySelectorAll(
      '.history-section:first-of-type .history-table tbody tr',
    );
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('Paludisme');
    expect(rows[1].textContent).toContain('Paludisme');
  });
});
