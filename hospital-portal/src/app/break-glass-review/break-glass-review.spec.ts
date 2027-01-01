import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';

import { BreakGlassReviewComponent } from './break-glass-review';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { BreakGlassService, BreakGlassSession } from '../services/break-glass.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * E8 #54 — the review page works the queue of the effective hospital and
 * signs sessions off.
 */
describe('BreakGlassReviewComponent', () => {
  let fixture: ComponentFixture<BreakGlassReviewComponent>;
  let component: BreakGlassReviewComponent;
  let service: jasmine.SpyObj<BreakGlassService>;
  let roleContext: RoleContextService;
  let toast: jasmine.SpyObj<ToastService>;

  const h1 = '11111111-1111-1111-1111-111111111111';

  function session(overrides: Partial<BreakGlassSession> = {}): BreakGlassSession {
    return {
      id: 's-1',
      patientId: '22222222-2222-2222-2222-222222222222',
      userId: 'u-1',
      userName: 'dr.alice',
      hospitalId: h1,
      hospitalName: 'CHU Yalgado',
      reason: 'Unconscious in the ED, no proxy reachable',
      startedAt: '2026-09-12T08:00:00',
      expiresAt: '2026-09-12T12:00:00',
      revokedAt: null,
      revokedByUserId: null,
      revokeReason: null,
      auditCount: 3,
      live: false,
      reviewedAt: null,
      reviewedByUserId: null,
      reviewedByUserName: null,
      reviewOutcome: null,
      reviewNote: null,
      reviewed: false,
      ...overrides,
    };
  }

  beforeEach(async () => {
    service = jasmine.createSpyObj<BreakGlassService>('BreakGlassService', [
      'listForHospital',
      'review',
    ]);
    service.listForHospital.and.returnValue(
      of({ content: [session()], totalElements: 1, totalPages: 1 }),
    );
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);

    await TestBed.configureTestingModule({
      imports: [BreakGlassReviewComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        RoleContextService,
        { provide: BreakGlassService, useValue: service },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();

    roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(['ROLE_HOSPITAL_ADMIN']);
    roleContext.activeHospitalId = h1;
    fixture = TestBed.createComponent(BreakGlassReviewComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('loads the review queue of the effective hospital on open', () => {
    expect(service.listForHospital).toHaveBeenCalledWith(h1, 0, 20, false);
    expect(component.sessions().length).toBe(1);
    expect(component.unreviewedCount()).toBe(1);
  });

  it('QA D839: names the patient with the hospital MRN and the declarer, not a UUID and a username', () => {
    service.listForHospital.and.returnValue(
      of({
        content: [
          session({
            patientName: 'Salif Kaboré',
            patientMrn: 'CNK4035',
            userName: 'k.sanogo',
            userDisplayName: 'Kadi Sanogo',
          }),
        ],
        totalElements: 1,
        totalPages: 1,
      }),
    );
    component.reload();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const patient = el.querySelector('[data-testid="patient"]')?.textContent ?? '';
    const declarer = el.querySelector('[data-testid="declarer"]')?.textContent ?? '';
    expect(patient).toContain('Salif Kaboré');
    expect(patient).toContain('CNK4035');
    expect(patient).not.toContain('22222222');
    expect(declarer.trim().startsWith('Kadi Sanogo')).toBeTrue();
  });

  it('QA r111 P3-11: names the reviewer like the declarer, not by their username', () => {
    service.listForHospital.and.returnValue(
      of({
        content: [
          session({
            reviewed: true,
            reviewOutcome: 'JUSTIFIED',
            reviewedAt: '2026-12-19T19:07:00',
            reviewedByUserId: 'u-9',
            reviewedByUserName: 'admin.fictif',
            reviewedByDisplayName: 'Admin FICTIF',
          }),
          session({
            id: 's-2',
            reviewed: true,
            reviewOutcome: 'JUSTIFIED',
            reviewedAt: '2026-12-19T19:08:00',
            reviewedByUserId: 'u-8',
            reviewedByUserName: 'sans.nom',
            reviewedByDisplayName: null,
          }),
        ],
        totalElements: 2,
        totalPages: 1,
      }),
    );
    component.reload();
    fixture.detectChanges();
    const reviewers = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('[data-testid="reviewed-by"]'),
    ).map((e) => e.textContent?.trim());
    expect(reviewers).toEqual(['Admin FICTIF', 'sans.nom']);
  });

  it('QA D992 class: a patient with no name on file is never shown as a slice of the id', () => {
    service.listForHospital.and.returnValue(
      of({
        content: [session({ patientName: null, patientMrn: null })],
        totalElements: 1,
        totalPages: 1,
      }),
    );
    component.reload();
    fixture.detectChanges();
    const patient =
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="patient"]')
        ?.textContent ?? '';
    expect(patient).toContain('BREAK_GLASS_REVIEW.PATIENT_UNNAMED');
    expect(patient).not.toContain('22222222');
  });

  it('switches to the whole register when the queue filter is turned off', () => {
    component.setQueueOnly(false);
    expect(service.listForHospital).toHaveBeenCalledWith(h1, 0, 20, undefined);
  });

  it('signs a session off with the outcome and note, and refreshes the queue', () => {
    const reviewed = session({
      reviewed: true,
      reviewOutcome: 'NOT_JUSTIFIED',
      reviewNote: 'No emergency on the record',
      reviewedByUserName: 'admin.kone',
      reviewedAt: '2026-09-12T15:00:00',
    });
    service.review.and.returnValue(of(reviewed));

    component.openReview(session());
    component.outcome.set('NOT_JUSTIFIED');
    component.note.set('No emergency on the record');
    component.submitReview();

    expect(service.review).toHaveBeenCalledWith('s-1', {
      outcome: 'NOT_JUSTIFIED',
      note: 'No emergency on the record',
    });
    expect(component.reviewing()).toBeNull();
    expect(toast.success).toHaveBeenCalled();
    // the queue is re-read so the signed-off row leaves it
    expect(service.listForHospital).toHaveBeenCalledTimes(2);
  });

  it('reports a failed sign-off and keeps the form open', () => {
    service.review.and.returnValue(throwError(() => ({ error: { message: 'nope' } })));

    component.openReview(session());
    component.submitReview();

    expect(toast.error).toHaveBeenCalledWith('nope');
    expect(component.reviewing()).toBe('s-1');
  });

  it('asks for a hospital scope instead of loading when a super-admin is in global view', () => {
    service.listForHospital.calls.reset();
    roleContext.setRoles(['ROLE_SUPER_ADMIN']);
    roleContext.markSuperAdminGlobalDefaults();
    fixture.detectChanges();

    expect(component.scopeReady()).toBeFalse();
    expect(service.listForHospital).not.toHaveBeenCalled();
    expect(component.sessions()).toEqual([]);
  });
});
