import { TestBed } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';
import { DischargeComponent } from './discharge';
import { crossMidnight, pinCalendar } from '../testing/local-day-clock';
import { LocalDayService } from '../shared/local-day.service';
import {
  DischargeApproval,
  DischargeService,
  DischargeSummary,
} from '../services/discharge.service';
import { EncounterService } from '../services/encounter.service';
import { PatientService } from '../services/patient.service';
import { ProfileService } from '../services/profile.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('Discharge dashboard', () => {
  let service: jasmine.SpyObj<DischargeService>;
  const row = (id: string, name: string, status = 'PENDING') =>
    ({
      id,
      patientName: name,
      nurseName: 'Cdx Nurse',
      status,
      nurseSummary: 'Cdx note',
    }) as DischargeApproval;
  beforeEach(() => {
    service = jasmine.createSpyObj('DischargeService', [
      'approvalsByHospital',
      'unfinalizedSummaries',
      'summariesWithPendingResults',
      'summariesByHospital',
      'deleteSummary',
    ]);
    service.approvalsByHospital.and.returnValue(of([row('a1', 'Cdx Patient')]));
    service.unfinalizedSummaries.and.returnValue(of([]));
    service.summariesWithPendingResults.and.returnValue(of([]));
    TestBed.configureTestingModule({
      imports: [DischargeComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: DischargeService, useValue: service },
        { provide: EncounterService, useValue: {} },
        { provide: PatientService, useValue: {} },
        { provide: ProfileService, useValue: { getAssignments: () => of([]) } },
        { provide: AuthService, useValue: { getUserProfile: () => ({ staffId: 'cdx-staff' }) } },
        {
          provide: RoleContextService,
          // isSuperAdmin / globalView: the per-summary edit and finalize rules (QA D930) read them.
          useValue: {
            effectiveHospitalIdForRequest: () => 'h2',
            hasAnyActiveRole: () => true,
            isSuperAdmin: () => false,
            globalView: () => false,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['error', 'success']),
        },
      ],
    });
  });
  it('uses effective hospital scope and filters locally without changing loaded counters', () => {
    service.approvalsByHospital.and.returnValue(
      of([row('a1', 'Cdx First'), row('a2', 'Cdx Second', 'APPROVED')]),
    );
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    expect(service.approvalsByHospital).toHaveBeenCalledWith('h2', 'PENDING');
    c.searchTerm.set('second');
    expect(c.visibleApprovals().map((a) => a.id)).toEqual(['a2']);
    expect(c.approvals().length).toBe(2);
    expect(c.pendingLoaded()).toBe(1);
    expect(service.approvalsByHospital.calls.count()).toBe(1);
  });
  it('QA r129 A L-10: the tabs keep their distance from the top of the card', () => {
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const bar = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
      '.workspace-tabs',
    )!;
    expect(parseFloat(getComputedStyle(bar).paddingTop)).toBeGreaterThanOrEqual(16);
  });
  it('ignores old filter responses and separates unavailability from an empty queue', () => {
    const old = new Subject<DischargeApproval[]>();
    service.approvalsByHospital.and.returnValue(old);
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    service.approvalsByHospital.and.returnValue(of([row('new', 'Cdx Approved', 'APPROVED')]));
    c.setApprovalFilter('APPROVED');
    old.next([row('old', 'Cdx Old')]);
    expect(c.approvals()[0].id).toBe('new');
    service.approvalsByHospital.and.returnValue(throwError(() => new Error('offline')));
    c.loadApprovals();
    fixture.detectChanges();
    expect(c.approvals()).toEqual([]);
    expect(c.approvalsFailed()).toBeTrue();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('.empty-state')).toBeNull();
  });
  it('QA R101-12: « Appliquer » sends nothing for a date the field refuses, and never an empty bound', async () => {
    service.summariesByHospital.and.returnValue(of([]));
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.setTab('summaries');
    c.setSummaryFilter('range');
    fixture.detectChanges();
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    const [start] = Array.from(el.querySelectorAll<HTMLInputElement>('.range-picker input'));
    const apply = el.querySelector<HTMLButtonElement>('.range-picker button')!;
    const before = service.summariesByHospital.calls.count();
    const type = async (text: string) => {
      start.value = text;
      start.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      await fixture.whenStable();
    };
    await type('31/02/2026');
    apply.click();
    expect(service.summariesByHospital.calls.count()).toBe(before);
    expect(start.getAttribute('aria-invalid')).toBe('true');
    // Emptied then left: the start of the period comes back, the request never carries `startDate=`.
    await type('');
    start.dispatchEvent(new Event('blur'));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(c.rangeStart).toBe(c.defaultRangeStart);
    apply.click();
    expect(service.summariesByHospital.calls.count()).toBe(before + 1);
    expect(service.summariesByHospital.calls.mostRecent().args).toEqual([
      'h2',
      c.defaultRangeStart,
      c.defaultRangeEnd,
    ]);
  });
  it('review of #1670: the start of an older period, emptied and left, never lands after the end', async () => {
    service.summariesByHospital.and.returnValue(of([]));
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.rangeStart = '2026-01-01';
    c.rangeEnd = '2026-01-31';
    c.setTab('summaries');
    c.setSummaryFilter('range');
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    const [start] = Array.from(el.querySelectorAll<HTMLInputElement>('.range-picker input'));
    start.value = '';
    start.dispatchEvent(new Event('input'));
    start.dispatchEvent(new Event('blur'));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(c.rangeStart).toBe('2026-01-01');
    el.querySelector<HTMLButtonElement>('.range-picker button')!.click();
    expect(service.summariesByHospital.calls.mostRecent().args).toEqual([
      'h2',
      '2026-01-01',
      '2026-01-31',
    ]);
  });
  it("r101 follow-up: the header « Actualiser » and the banner's « Réessayer » respect the range as « Appliquer » does", async () => {
    service.summariesByHospital.and.returnValue(of([]));
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.setTab('summaries');
    c.setSummaryFilter('range');
    fixture.detectChanges();
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    const [start] = Array.from(el.querySelectorAll<HTMLInputElement>('.range-picker input'));
    start.value = '31/02/2026';
    start.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    const before = service.summariesByHospital.calls.count();
    const refresh = el.querySelector<HTMLButtonElement>('.page-actions button')!;
    expect(refresh.closest('.range-picker')).toBeNull();
    refresh.click();
    fixture.detectChanges();
    expect(service.summariesByHospital.calls.count()).toBe(before);
    expect(start.getAttribute('aria-invalid')).toBe('true');
    expect(c.summariesLoading()).toBeFalse();
    // The banner's Retry, after a failed read, goes through the same path.
    c.summariesFailed.set(true);
    fixture.detectChanges();
    el.querySelector<HTMLButtonElement>('.dashboard-error button')!.click();
    fixture.detectChanges();
    expect(service.summariesByHospital.calls.count()).toBe(before);
    // A start the field accepts: Refresh reads the range shown.
    start.value = '01/02/2026';
    start.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    refresh.click();
    expect(service.summariesByHospital.calls.count()).toBe(before + 1);
    expect(service.summariesByHospital.calls.mostRecent().args).toEqual([
      'h2',
      '2026-02-01',
      c.defaultRangeEnd,
    ]);
  });
  it('r101 review: a summary deleted while a range field shows a refused day leaves the list, which is re-read for the period shown', async () => {
    const kept = { id: 's-2', patientName: 'Cdx Kept' } as DischargeSummary;
    service.summariesByHospital.and.returnValue(
      of([{ id: 's-1', patientName: 'Cdx Gone' } as DischargeSummary, kept]),
    );
    service.deleteSummary.and.returnValue(of(undefined));
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.setTab('summaries');
    c.setSummaryFilter('range');
    fixture.detectChanges();
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    const [start] = Array.from(el.querySelectorAll<HTMLInputElement>('.range-picker input'));
    start.value = '31/02/2026';
    start.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    const before = service.summariesByHospital.calls.count();
    service.summariesByHospital.and.returnValue(of([kept]));
    c.deleteTarget.set({ id: 's-1' } as DischargeSummary);
    c.submitDelete();
    fixture.detectChanges();
    expect(service.deleteSummary).toHaveBeenCalledWith('s-1', 'cdx-staff');
    // The period the list was loaded for is read again: the deleted row is gone.
    expect(service.summariesByHospital.calls.count()).toBe(before + 1);
    expect(service.summariesByHospital.calls.mostRecent().args.slice(1)).toEqual([
      c.defaultRangeStart,
      c.defaultRangeEnd,
    ]);
    expect(c.summaries().map((s) => s.id)).toEqual(['s-2']);
    // The header's Refresh is still refused while the draft stands.
    el.querySelector<HTMLButtonElement>('.page-actions button')!.click();
    expect(service.summariesByHospital.calls.count()).toBe(before + 1);
    expect(start.getAttribute('aria-invalid')).toBe('true');
  });
  it('r101 review: a summary deleted while the start is typed past the end re-reads the period the list was loaded for', async () => {
    service.summariesByHospital.and.returnValue(of([]));
    service.deleteSummary.and.returnValue(of(undefined));
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.rangeStart = '2026-01-01';
    c.rangeEnd = '2026-01-31';
    c.setTab('summaries');
    c.setSummaryFilter('range');
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    await fixture.whenStable();
    expect(service.summariesByHospital.calls.mostRecent().args).toEqual([
      'h2',
      '2026-01-01',
      '2026-01-31',
    ]);
    const el: HTMLElement = fixture.nativeElement;
    const [start] = Array.from(el.querySelectorAll<HTMLInputElement>('.range-picker input'));
    // A real day past the end: it reaches the model, the field refuses it (max), Apply is held.
    start.value = '01/02/2026';
    start.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(c.rangeStart).toBe('2026-02-01');
    const before = service.summariesByHospital.calls.count();
    c.deleteTarget.set({ id: 's-1' } as DischargeSummary);
    c.submitDelete();
    fixture.detectChanges();
    expect(service.summariesByHospital.calls.count()).toBe(before + 1);
    // Never the reversed range the model holds: the period the shown list was read for.
    expect(service.summariesByHospital.calls.mostRecent().args).toEqual([
      'h2',
      '2026-01-01',
      '2026-01-31',
    ]);
    expect(c.rangeStart).toBe('2026-02-01');
  });
  it('review of 56976c7: a start typed past the end, then the filter switched away and back, never reaches the server reversed', async () => {
    service.summariesByHospital.and.returnValue(of([]));
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.rangeStart = '2026-01-01';
    c.rangeEnd = '2026-01-31';
    c.setTab('summaries');
    c.setSummaryFilter('range');
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    const [start] = Array.from(el.querySelectorAll<HTMLInputElement>('.range-picker input'));
    start.value = '01/02/2026';
    start.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(c.rangeStart).toBe('2026-02-01');
    // The picker goes (another filter) and comes back: the loader runs before its fields exist.
    c.setSummaryFilter('pending-results');
    fixture.detectChanges();
    const before = service.summariesByHospital.calls.count();
    c.setSummaryFilter('range');
    fixture.detectChanges();
    await fixture.whenStable();
    expect(service.summariesByHospital.calls.count()).toBe(before + 1);
    expect(service.summariesByHospital.calls.mostRecent().args).toEqual([
      'h2',
      '2026-01-01',
      '2026-01-31',
    ]);
    expect(c.rangeStart).toBe('2026-01-01');
    const [startAgain] = Array.from(el.querySelectorAll<HTMLInputElement>('.range-picker input'));
    expect(startAgain.value).toBe('01/01/2026');
  });
  it('r101 review: a page opened just after midnight, the clock built before it, ends its period on the new day', () => {
    const first = TestBed.createComponent(DischargeComponent);
    first.detectChanges();
    jasmine.clock().install();
    try {
      const tomorrow = crossMidnight();
      const late = TestBed.createComponent(DischargeComponent);
      late.detectChanges();
      expect(late.componentInstance.rangeEnd).toBe(tomorrow);
      // Day change: the page already open, its period never picked, follows the clock the late page read.
      expect(first.componentInstance.rangeEnd).toBe(tomorrow);
    } finally {
      jasmine.clock().uninstall();
    }
  });
  it('day change: an untouched period moves at midnight and the range list is read once for it', async () => {
    pinCalendar('2026-12-15', 23);
    try {
      service.summariesByHospital.and.returnValue(of([]));
      const fixture = TestBed.createComponent(DischargeComponent);
      fixture.detectChanges();
      const c = fixture.componentInstance;
      c.setSummaryFilter('range');
      expect(c.rangeStart).toBe('2026-11-15');
      expect(c.rangeEnd).toBe('2026-12-15');
      const reads = service.summariesByHospital.calls.count();
      crossMidnight();
      TestBed.inject(LocalDayService).refresh();
      TestBed.tick();
      await Promise.resolve();
      expect(c.rangeStart).toBe('2026-11-16');
      expect(c.rangeEnd).toBe('2026-12-16');
      expect(service.summariesByHospital.calls.count()).toBe(reads + 1);
    } finally {
      jasmine.clock().uninstall();
    }
  });
  it('review of #1687: only the end moved (a one-day report), the period stays whole past midnight', () => {
    pinCalendar('2026-12-15', 23);
    try {
      const fixture = TestBed.createComponent(DischargeComponent);
      fixture.detectChanges();
      const c = fixture.componentInstance;
      c.rangeEnd = c.rangeStart;
      const day = c.rangeStart;
      crossMidnight();
      TestBed.inject(LocalDayService).refresh();
      TestBed.tick();
      expect(c.rangeStart).toBe(day);
      expect(c.rangeEnd).toBe(day);
    } finally {
      jasmine.clock().uninstall();
    }
  });
  it('day change: a period the reader picked stays put past midnight', () => {
    pinCalendar('2026-12-15', 23);
    try {
      const fixture = TestBed.createComponent(DischargeComponent);
      fixture.detectChanges();
      const c = fixture.componentInstance;
      c.rangeStart = '2026-01-01';
      c.rangeEnd = '2026-01-31';
      crossMidnight();
      TestBed.inject(LocalDayService).refresh();
      TestBed.tick();
      expect(c.rangeStart).toBe('2026-01-01');
      expect(c.rangeEnd).toBe('2026-01-31');
    } finally {
      jasmine.clock().uninstall();
    }
  });
  it('guards overlapping summary loads and offers search recovery', () => {
    const old = new Subject<DischargeSummary[]>();
    service.unfinalizedSummaries.and.returnValue(old);
    const fixture = TestBed.createComponent(DischargeComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    service.summariesWithPendingResults.and.returnValue(
      of([{ id: 'current', patientName: 'Cdx Patient' } as DischargeSummary]),
    );
    c.setSummaryFilter('pending-results');
    old.next([{ id: 'old' } as DischargeSummary]);
    expect(c.summaries()[0].id).toBe('current');
    c.setTab('summaries');
    c.searchTerm.set('missing');
    fixture.detectChanges();
    const empty: HTMLElement = fixture.nativeElement.querySelector('.empty-state');
    expect(empty.textContent).toContain('DISCHARGE.NO_MATCHES');
    empty.querySelector('button')!.click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelectorAll('tbody tr').length).toBe(1);
  });
});
