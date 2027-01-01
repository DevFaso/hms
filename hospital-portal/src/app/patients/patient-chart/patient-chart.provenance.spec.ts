import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import { PatientChartComponent } from './patient-chart.component';
import { PatientService, TimelineEntry, PatientTimeline } from '../../services/patient.service';
import { ToastService } from '../../core/toast.service';
import { RoleContextService } from '../../core/role-context.service';
import { roleContextStub } from '../../testing/role-context.stub';
import { AuthService } from '../../auth/auth.service';
import { MaternityService, MaternalHistoryResponse } from '../../services/maternity.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * E8 #50 — what the chart tells a clinician about where a row came from.
 *
 * The backend has stamped `sourceHospitalName`, `clinician` and `foreign` on
 * every timeline row since #582, but the portal's `TimelineEntry` interface
 * declared no `metadata` field, so all of it arrived on the wire and was
 * discarded. These tests pin the contract: hospital, clinician and origin are
 * readable on the row itself.
 */
describe('PatientChartComponent — timeline provenance', () => {
  let fixture: ComponentFixture<PatientChartComponent>;
  let component: PatientChartComponent;

  function entry(overrides: Partial<TimelineEntry> = {}): TimelineEntry {
    return {
      entryId: 'e-1',
      category: 'ENCOUNTER',
      occurredAt: '2026-03-12T09:00:00Z',
      summary: 'Consultation générale',
      sensitive: false,
      ...overrides,
    };
  }

  function setup(entries: TimelineEntry[], hospitalId: string | null = 'h-1') {
    const timeline: PatientTimeline = {
      patientId: 'p-1',
      patientName: 'Awa Traoré',
      accessReason: 'Suivi clinique',
      entries,
      totalEntries: entries.length,
      generatedAt: '2026-03-12T10:00:00Z',
    };

    const patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'getDoctorTimeline',
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
      'createChartUpdate',
    ]);
    patientService.getDoctorTimeline.and.returnValue(of(timeline));
    patientService.listAllergies.and.returnValue(of({ items: [], withheld: false }));
    patientService.listDiagnoses.and.returnValue(of({ items: [], withheld: false }));
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld: false }),
    );

    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId,
            roles: ['ROLE_DOCTOR'],
          }),
        },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => ['ROLE_DOCTOR'],
            getHospitalId: () => 'h-1',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
            'warning',
          ]),
        },
      ],
    });

    fixture = TestBed.createComponent(PatientChartComponent);
    component = fixture.componentInstance;
    component.patientId = 'p-1';
  }

  it('warns when the requested care team notice has no recipient', () => {
    setup([]);
    const patients = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    patients.createChartUpdate.and.returnValue(of({ notifyCareTeam: false }) as never);
    component.updateForm.updateReason = 'Update';
    component.updateForm.notifyCareTeam = true;
    component.submitUpdate();
    const toast = TestBed.inject(ToastService);
    expect(toast.warning).toHaveBeenCalledOnceWith('CHART.UPDATE_NO_RECIPIENT');
    expect(toast.success).not.toHaveBeenCalled();
  });

  it('an unscoped chart is readable but cannot submit local clinical writes', () => {
    setup([], null);
    expect(component.canViewAllergies()).toBeTrue();
    expect(component.canEditAllergies()).toBeFalse();
    expect(component.canEditProblems()).toBeFalse();
    expect(component.canRemoveProblems()).toBeFalse();
    expect(component.canCreateUpdates()).toBeFalse();
    // Provenance is independent of the write gates: no acting hospital
    // does not imply every hospital (or a legacy row) is foreign.
    expect(component.isForeignRow({ hospitalId: 'h-1' })).toBeFalse();
    expect(component.isForeignRow({})).toBeFalse();
    // These spies expose no write method: an attempted call would throw.
    component.submitAllergy();
    component.submitDeactivateAllergy();
    component.submitProblem();
    component.submitDeleteProblem();
    component.submitUpdate();
    expect(component.allergySaving()).toBeFalse();
    expect(component.problemSaving()).toBeFalse();
  });

  it('QA D1380: the timeline shows the server total and pages with the stated reason', () => {
    setup([entry({ category: 'NOTE' })]);
    const service = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    service.getDoctorTimeline.and.callFake((_id: string, reason: string, page = 0) =>
      of({
        patientId: 'p-1',
        patientName: 'Awa Traoré',
        accessReason: reason,
        entries: [entry({ category: 'NOTE' })],
        totalEntries: 120,
        page,
        pageSize: 50,
        generatedAt: '2026-03-12T10:00:00Z',
      }),
    );
    fixture.detectChanges();
    component.section.set('timeline');
    component.timelineReason = 'Suivi clinique';
    component.submitTimelineReason();
    fixture.detectChanges();

    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="timeline-pager"]')).not.toBeNull();
    (el.querySelector('[data-testid="timeline-pager-next"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(service.getDoctorTimeline).toHaveBeenCalledWith('p-1', 'Suivi clinique', 1);
    expect(component.timeline()?.page).toBe(1);
  });

  it('QA D996: a visit row is labelled by its own type, not "Consultation" for every one', () => {
    setup([]);
    expect(component.timelineKind(entry({ metadata: { encounterType: 'INPATIENT' } }))).toEqual({
      domain: 'encounterType',
      value: 'INPATIENT',
    });
    expect(component.timelineKind(entry({ category: 'NOTE' }))).toEqual({
      domain: 'timelineCategory',
      value: 'NOTE',
    });
  });

  it('QA D959: the new visit rows have their own icons', () => {
    setup([]);
    for (const category of [
      'DIAGNOSIS',
      'LAB_ORDER',
      'NOTE',
      'REFERRAL',
      // QA D959 (round 17)
      'TREATMENT_PLAN',
      'CONSULTATION',
      'DISCHARGE_SUMMARY',
      'DOCUMENT',
    ]) {
      expect(component.timelineIcon(category)).withContext(category).not.toBe('event_note');
    }
  });

  it('QA D1005: an ongoing pregnancy shows its gestational age and due date; a man is never asked', () => {
    setup([]);
    const maternity = TestBed.inject(MaternityService);
    const due = new Date();
    due.setDate(due.getDate() + 140);
    const pad = (n: number) => String(n).padStart(2, '0');
    const dueDate = `${due.getFullYear()}-${pad(due.getMonth() + 1)}-${pad(due.getDate())}`;
    const spy = spyOn(maternity, 'currentForPatient').and.returnValue(
      of({ menstrualHistory: { estimatedDueDate: dueDate } } as unknown as MaternalHistoryResponse),
    );
    component.patientGender = 'FEMALE';
    fixture.detectChanges();
    expect(component.pregnancy()).toEqual({ weeks: 20, days: 0, dueDate });

    spy.calls.reset();
    const second = TestBed.createComponent(PatientChartComponent);
    second.componentInstance.patientId = 'p-2';
    second.componentInstance.patientGender = 'MALE';
    second.detectChanges();
    expect(spy).not.toHaveBeenCalled();
    expect(second.componentInstance.pregnancy()).toBeNull();
  });

  it('reads the source hospital off a row', () => {
    setup([]);

    const row = entry({ metadata: { sourceHospitalName: 'Hôpital Saint-Camille' } });

    expect(component.entryHospital(row)).toBe('Hôpital Saint-Camille');
  });

  it('reads the treating clinician off a row', () => {
    setup([]);

    const row = entry({ metadata: { clinician: 'Dr. Awa Traoré' } });

    expect(component.entryClinician(row)).toBe('Dr. Awa Traoré');
  });

  it('marks a row from another hospital as foreign', () => {
    setup([]);

    expect(component.isForeignEntry(entry({ metadata: { foreign: true } }))).toBeTrue();
    expect(component.isForeignEntry(entry({ metadata: { foreign: false } }))).toBeFalse();
  });

  it('treats a row with no metadata as local rather than throwing', () => {
    setup([]);

    // Pre-#582 rows and any category that never stamped provenance still
    // render; they must not blow up the whole timeline.
    const bare = entry();

    expect(component.entryHospital(bare)).toBeNull();
    expect(component.entryClinician(bare)).toBeNull();
    expect(component.isForeignEntry(bare)).toBeFalse();
  });

  it('does not infer foreignness from the hospital name alone', () => {
    setup([]);

    // A local row carries its hospital name too — that is deliberate, so that
    // "no badge" cannot be confused with "provenance missing". Only the
    // explicit flag makes a row foreign.
    const local = entry({
      metadata: { sourceHospitalName: 'CHU de Ouagadougou', foreign: false },
    });

    expect(component.entryHospital(local)).toBe('CHU de Ouagadougou');
    expect(component.isForeignEntry(local)).toBeFalse();
  });

  // E9 #61 — the same provenance on the allergies, problems and updates rows.
  it('marks a row recorded at another hospital as foreign, by id', () => {
    setup([]);
    expect(component.isForeignRow({ hospitalId: 'h-2' })).toBeTrue();
  });

  it('treats a row from the active hospital as local', () => {
    setup([]);
    expect(component.isForeignRow({ hospitalId: 'h-1' })).toBeFalse();
  });

  it('treats a row with no hospital id as local rather than foreign', () => {
    setup([]);
    expect(component.isForeignRow({})).toBeFalse();
  });
});

// QA D434: the timeline printed its raw category enum ("LAB_RESULT · ...").
describe('PatientChartComponent — timeline category label (QA D434)', () => {
  it('shows the category in the reader language, never the raw enum', () => {
    const patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'getDoctorTimeline',
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
    ]);
    const timeline: PatientTimeline = {
      patientId: 'p-1',
      patientName: 'Awa Traoré',
      accessReason: 'Suivi clinique',
      entries: [
        {
          entryId: 'e-1',
          category: 'LAB_RESULT',
          occurredAt: '2026-03-12T09:00:00Z',
          summary: 'NFS',
          sensitive: false,
        },
      ],
      totalEntries: 1,
      generatedAt: '2026-03-12T10:00:00Z',
    };
    patientService.getDoctorTimeline.and.returnValue(of(timeline));
    patientService.listAllergies.and.returnValue(of({ items: [], withheld: false }));
    patientService.listDiagnoses.and.returnValue(of({ items: [], withheld: false }));
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld: false }),
    );
    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_DOCTOR'],
          }),
        },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => ['ROLE_DOCTOR'],
            getHospitalId: () => 'h-1',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'fr',
      { PORTAL: { ENUM: { TIMELINE_CATEGORY: { LAB_RESULT: 'Résultat de laboratoire' } } } },
      true,
    );
    translate.use('fr');
    const fixture = TestBed.createComponent(PatientChartComponent);
    const component = fixture.componentInstance;
    component.patientId = 'p-1';
    fixture.detectChanges();
    component.section.set('timeline');
    component.timelineReason = 'Suivi clinique';
    component.submitTimelineReason();
    fixture.detectChanges();

    const date = (fixture.nativeElement as HTMLElement).querySelector('.timeline-date');
    expect(date?.textContent).toContain('Résultat de laboratoire');
    expect(date?.textContent).not.toContain('LAB_RESULT');
  });
});
