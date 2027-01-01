import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { RecallsPanelComponent } from './recalls-panel.component';
import { SUBLINE_AWA, SUBLINE_FATIMATA } from '../../testing/patient-subline.fixtures';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { ReceptionService, RecallResponse } from '../reception.service';
import { PatientService } from '../../services/patient.service';
import { ReferralService } from '../../services/referral.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { of, Subject, throwError } from 'rxjs';
import { provideRouter } from '@angular/router';
import { localDateString } from '../../shared/date-utils';
import { crossMidnight } from '../../testing/local-day-clock';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** A due date the form accepts: a past one is refused since QA D1215. */
const FUTURE_DUE = localDateString(new Date(Date.now() + 30 * 86_400_000));

function recall(overrides: Partial<RecallResponse> = {}): RecallResponse {
  return {
    id: 'r1',
    hospitalId: 'h1',
    patientId: 'p1',
    patientName: 'Awa Traore',
    mrn: 'MRN-1',
    departmentId: null,
    departmentName: null,
    preferredProviderId: null,
    preferredProviderName: null,
    encounterId: null,
    recallType: 'FOLLOW_UP',
    status: 'PENDING',
    source: 'MANUAL',
    dueDate: '2026-09-15',
    reason: 'Diabetes review',
    notes: null,
    notifiedAt: null,
    linkedAppointmentId: null,
    closedAt: null,
    createdAt: '2026-08-20T09:00:00',
    createdBy: 'reception1',
    ...overrides,
  };
}

describe('RecallsPanelComponent', () => {
  let component: RecallsPanelComponent;
  let fixture: ComponentFixture<RecallsPanelComponent>;
  let mockReceptionService: {
    getRecalls: jasmine.Spy;
    createRecall: jasmine.Spy;
    closeRecall: jasmine.Spy;
    cancelRecall: jasmine.Spy;
  };
  let mockToastService: { success: jasmine.Spy; error: jasmine.Spy };

  const mockPatientService = { list: () => of([]) };
  const mockReferralService = { getDepartmentsByHospital: () => of([]) };
  const mockRoleCtx = { activeHospitalId: 'h1', effectiveHospitalIdForRequest: () => 'h1' };

  beforeEach(async () => {
    mockReceptionService = {
      getRecalls: jasmine.createSpy('getRecalls').and.returnValue(of([])),
      createRecall: jasmine.createSpy('createRecall').and.returnValue(of(recall())),
      closeRecall: jasmine
        .createSpy('closeRecall')
        .and.returnValue(of(recall({ status: 'CLOSED' }))),
      cancelRecall: jasmine
        .createSpy('cancelRecall')
        .and.returnValue(of(recall({ status: 'CANCELLED' }))),
    };
    mockToastService = {
      success: jasmine.createSpy('success'),
      error: jasmine.createSpy('error'),
    };

    await TestBed.configureTestingModule({
      imports: [RecallsPanelComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: ReceptionService, useValue: mockReceptionService },
        { provide: PatientService, useValue: mockPatientService },
        { provide: ReferralService, useValue: mockReferralService },
        { provide: RoleContextService, useValue: mockRoleCtx },
        { provide: ToastService, useValue: mockToastService },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(RecallsPanelComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('review of #1822: a failed read of another filter drops the rows; the same filter keeps them, marked', () => {
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    mockReceptionService.getRecalls.and.returnValue(of([recall({ id: 'r1', status: 'PENDING' })]));
    component.loadRecalls();
    fixture.detectChanges();
    expect(component.recalls().length).toBeGreaterThan(0);

    mockReceptionService.getRecalls.and.returnValue(throwError(() => ({ status: 504 })));
    component.loadRecalls();
    fixture.detectChanges();
    expect(component.recalls().length).toBeGreaterThan(0);
    expect(shown('recalls-load-failed')!.textContent).toContain('COMMON.LIST_STALE');

    component.statusFilter.set('ALL');
    component.loadRecalls();
    fixture.detectChanges();
    expect(component.recalls()).toEqual([]);
    expect(shown('recalls-load-failed')!.textContent).toContain('COMMON.LIST_LOAD_FAILED');
    expect(shown('recalls-empty')).toBeNull();
  });

  it('review of #1822: an older answer landing late changes nothing', () => {
    const older = new Subject<never>();
    const newer = new Subject<never>();
    mockReceptionService.getRecalls.and.returnValues(older, newer);
    component.loadRecalls();
    component.loadRecalls();
    newer.error({ status: 504 });
    older.next([recall({ id: 'r1', status: 'PENDING' })] as never);
    fixture.detectChanges();
    expect(component.loadFailed()).toBeTrue();
    expect(component.recalls()).toEqual([]);
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="recalls-load-failed"]'),
    ).not.toBeNull();
  });

  it('QA r117: recalls that could not be read are not « none »; « Réessayer » reads them again', () => {
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('recalls-empty')).not.toBeNull();

    mockReceptionService.getRecalls.and.returnValue(throwError(() => ({ status: 504 })));
    component.loadRecalls();
    fixture.detectChanges();
    expect(shown('recalls-load-failed')).not.toBeNull();
    expect(shown('recalls-empty')).toBeNull();

    mockReceptionService.getRecalls.and.returnValue(of([]));
    shown('recalls-load-failed')!.querySelector('button')!.click();
    fixture.detectChanges();
    expect(shown('recalls-load-failed')).toBeNull();
    expect(shown('recalls-empty')).not.toBeNull();
  });

  it('r96: without the appointment capability the recalls are read; nothing is added, closed or cancelled', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    const closed = TestBed.createComponent(RecallsPanelComponent);
    closed.detectChanges();
    const el = closed.nativeElement as HTMLElement;
    const labels = Array.from(el.querySelectorAll('button')).map((b) => b.textContent ?? '');
    expect(labels.some((t) => t.includes('RECEPTION.ADD_RECALL'))).toBeFalse();
    expect(el.querySelectorAll('.row-actions button, .row-actions a').length).toBe(0);

    const cmp = closed.componentInstance;
    cmp.openAddForm();
    expect(cmp.showAddForm()).toBeFalse();
    cmp.closeRecall(recall());
    cmp.askCancelRecall(recall());
    cmp.cancelRecall(recall(), 'doublon');
    cmp.submitAdd();
    expect(cmp.cancelling()).toBeNull();
    expect(mockReceptionService.closeRecall).not.toHaveBeenCalled();
    expect(mockReceptionService.cancelRecall).not.toHaveBeenCalled();
  });

  it('r96: with the appointment capability the recalls keep their add action', () => {
    const labels = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button'),
    ).map((b) => b.textContent ?? '');
    expect(labels.some((t) => t.includes('RECEPTION.ADD_RECALL'))).toBeTrue();
    component.openAddForm();
    expect(component.showAddForm()).toBeTrue();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('describes the recall patient search with the word-prefix hint', () => {
    component.showAddForm.set(true);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('#recall-patient-search-help')?.textContent).toContain(
      'COMMON.NAME_WORD_PREFIX_HINT',
    );
    expect(root.querySelector('#rc-patient')?.getAttribute('aria-describedby')).toBe(
      'recall-patient-search-help',
    );
  });

  it('uses the available width for its status filters', () => {
    const container = document.createElement('div');
    container.style.width = '1000px';
    container.appendChild(fixture.nativeElement);
    document.body.appendChild(container);
    try {
      const host = fixture.nativeElement as HTMLElement;
      const filters = Array.from(host.querySelectorAll<HTMLElement>('.filter-btn'));
      expect(getComputedStyle(host.querySelector('.filter-group')!).display).toBe('flex');
      expect(host.querySelector('.filter-group')!.getBoundingClientRect().width).toBeGreaterThan(
        600,
      );
      expect(filters[0].getBoundingClientRect().width).toBeLessThan(400);
      expect(host.getBoundingClientRect().width).toBe(1000);
      expect(filters[1].getBoundingClientRect().top).toBe(filters[0].getBoundingClientRect().top);
    } finally {
      container.remove();
    }
  });

  it('defaults to the PENDING filter and loads on init', () => {
    expect(component.statusFilter()).toBe('PENDING');
    expect(mockReceptionService.getRecalls).toHaveBeenCalledWith({ status: 'PENDING' });
  });

  it('passes no status for the ALL filter', () => {
    component.statusFilter.set('ALL');
    component.loadRecalls();
    expect(mockReceptionService.getRecalls).toHaveBeenCalledWith({ status: undefined });
  });

  // QA D912: two patients with the same name were told apart by nothing but a
  // birth date; each search result now carries this hospital's MRN.
  it('names each search result by MRN (QA D912)', () => {
    component.openAddForm();
    component.patientResults.set([SUBLINE_AWA, SUBLINE_FATIMATA]);
    fixture.detectChanges();
    const hints = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.autocomplete-list .mrn-hint'),
    ).map((h) => h.textContent?.trim());
    expect(hints).toEqual(['· CHW2572', '· CHW1444']);
  });

  it('refuses to create a recall without the required fields', () => {
    component.openAddForm();
    component.submitAdd();

    expect(mockReceptionService.createRecall).not.toHaveBeenCalled();
    expect(mockToastService.error).toHaveBeenCalled();
  });

  it('creates a manual recall', () => {
    component.openAddForm();
    component.selectPatient({ id: 'p1', firstName: 'Awa', lastName: 'Traore' } as any);
    component.dueDate.set(FUTURE_DUE);
    component.reason.set('Repeat HbA1c');

    component.submitAdd();

    expect(mockReceptionService.createRecall).toHaveBeenCalledWith({
      patientId: 'p1',
      departmentId: null,
      recallType: 'FOLLOW_UP',
      dueDate: FUTURE_DUE,
      reason: 'Repeat HbA1c',
      notes: null,
    });
    expect(component.showAddForm()).toBe(false);
    expect(mockToastService.success).toHaveBeenCalled();
  });

  it('r101 review: a recall due today, submitted just after midnight, is refused as past (the clock is read now)', () => {
    jasmine.clock().install();
    try {
      component.openAddForm();
      component.selectPatient({ id: 'p1', firstName: 'Awa', lastName: 'Traore' } as any);
      component.dueDate.set(localDateString());
      component.reason.set('Repeat HbA1c');
      crossMidnight();
      component.submitAdd();
      expect(mockReceptionService.createRecall).not.toHaveBeenCalled();
      expect(mockToastService.error).toHaveBeenCalled();
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('surfaces the backend refusal verbatim when creation fails', () => {
    mockReceptionService.createRecall.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: 'The patient is not registered at this hospital.' },
      })),
    );
    component.openAddForm();
    component.selectPatient({ id: 'p1', firstName: 'Awa', lastName: 'Traore' } as any);
    component.dueDate.set(FUTURE_DUE);
    component.reason.set('Repeat HbA1c');

    component.submitAdd();

    expect(mockToastService.error).toHaveBeenCalledWith(
      'The patient is not registered at this hospital.',
    );
    expect(component.saving()).toBe(false);
  });

  it('closes and cancels open recalls', () => {
    component.closeRecall(recall());
    expect(mockReceptionService.closeRecall).toHaveBeenCalledWith('r1');

    // QA D1157: a cancel carries the reason the dialog asked for.
    component.cancelRecall(recall({ id: 'r2' }), 'Patient décédé');
    expect(mockReceptionService.cancelRecall).toHaveBeenCalledWith('r2', 'Patient décédé');
  });

  it('QA D1157: "Annuler" asks for a reason in a dialog; Escape keeps the recall and gives the keyboard back', fakeAsync(() => {
    mockReceptionService.getRecalls.and.returnValue(of([recall({ id: 'r2', status: 'PENDING' })]));
    component.loadRecalls();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    try {
      const opener = Array.from(
        host.querySelectorAll<HTMLButtonElement>('.actions-cell .btn-ghost, td button.btn-ghost'),
      ).find((b) => b.textContent?.includes('COMMON.CANCEL'))!;
      opener.focus();
      opener.click();
      fixture.detectChanges();
      tick();
      expect(mockReceptionService.cancelRecall).not.toHaveBeenCalled();
      const dialog = host.querySelector<HTMLElement>('[data-testid="reason-dialog"]')!;
      expect(dialog.getAttribute('role')).toBe('dialog');
      expect(dialog.contains(document.activeElement)).toBeTrue();

      // No reason, no cancel.
      host.querySelector<HTMLButtonElement>('[data-testid="reason-dialog-confirm"]')!.click();
      fixture.detectChanges();
      expect(mockReceptionService.cancelRecall).not.toHaveBeenCalled();

      document.activeElement!.dispatchEvent(
        new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }),
      );
      fixture.detectChanges();
      tick();
      expect(host.querySelector('[data-testid="reason-dialog"]')).toBeNull();
      expect(document.activeElement).toBe(opener);

      opener.click();
      fixture.detectChanges();
      tick();
      const reason = host.querySelector<HTMLTextAreaElement>(
        '[data-testid="reason-dialog-reason"]',
      )!;
      reason.value = 'Rendez-vous pris ailleurs';
      reason.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      host.querySelector<HTMLButtonElement>('[data-testid="reason-dialog-confirm"]')!.click();
      fixture.detectChanges();
      tick();
      expect(mockReceptionService.cancelRecall).toHaveBeenCalledWith(
        'r2',
        'Rendez-vous pris ailleurs',
      );
      expect(host.querySelector('[data-testid="reason-dialog"]')).toBeNull();
    } finally {
      host.remove();
    }
  }));

  it('QA D1199: "Fermer" leaves the keyboard on the list filter, never the page body', fakeAsync(() => {
    mockReceptionService.getRecalls.and.returnValue(of([recall({ id: 'r1', status: 'PENDING' })]));
    component.loadRecalls();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    try {
      const close = Array.from(host.querySelectorAll<HTMLButtonElement>('td button')).find((b) =>
        b.textContent?.includes('COMMON.CLOSE'),
      )!;
      close.focus();
      mockReceptionService.getRecalls.and.returnValue(of([]));
      close.click();
      fixture.detectChanges();
      tick();
      expect(mockReceptionService.closeRecall).toHaveBeenCalledWith('r1');
      expect(document.activeElement).not.toBe(document.body);
      expect(document.activeElement).toBe(host.querySelector('.filter-btn.active'));
    } finally {
      host.remove();
    }
  }));

  it('guards against double submission while a call is in flight', () => {
    component.actingOnId.set('other');
    component.closeRecall(recall());
    expect(mockReceptionService.closeRecall).not.toHaveBeenCalled();
  });

  it('flags overdue open recalls only', () => {
    expect(component.isOverdue(recall({ dueDate: '2000-01-01' }))).toBe(true);
    expect(component.isOverdue(recall({ dueDate: '2999-01-01' }))).toBe(false);
    expect(component.isOverdue(recall({ dueDate: '2000-01-01', status: 'CLOSED' }))).toBe(false);
  });

  /**
   * QA D1215 (round 23): a recall due 01/01/2020 was created (201, "Rappel
   * créé") and sat at the top of the list as overdue. The picker starts at
   * today, and a typed past date is refused on the field with the reason.
   */
  it('QA D1215: the due-date picker starts today and a past due date is refused on the field', () => {
    component.openAddForm();
    fixture.detectChanges();
    const host: HTMLElement = fixture.nativeElement;
    const due = host.querySelector<HTMLInputElement>('#rc-due')!;
    expect(due.getAttribute('min')).toBe(localDateString());

    component.selectPatient({ id: 'p1', firstName: 'Awa', lastName: 'Traore' } as any);
    component.dueDate.set('2020-01-01');
    component.reason.set('Repeat HbA1c');
    component.submitAdd();
    fixture.detectChanges();

    expect(mockReceptionService.createRecall).not.toHaveBeenCalled();
    expect(mockToastService.error).toHaveBeenCalledWith('DATE_RULES.NOT_IN_PAST');
    expect(due.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('#rc-due-invalid-msg')?.textContent).toBe('DATE_RULES.NOT_IN_PAST');
    expect(document.activeElement).toBe(due);

    // Today is a valid due date.
    component.dueDate.set(localDateString());
    component.submitAdd();
    expect(mockReceptionService.createRecall).toHaveBeenCalledTimes(1);
  });
});
