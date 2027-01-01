import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ReceptionCockpitComponent } from './reception-cockpit.component';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import {
  InsuranceIssue,
  ReceptionDashboardSummary,
  ReceptionQueueItem,
  ReceptionService,
} from '../reception.service';
import { ToastService } from '../../core/toast.service';
import { Subject, of } from 'rxjs';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { clearTypeThenLeaveEmpty } from '../../testing/day-picker-clear';
import { crossMidnight } from '../../testing/local-day-clock';
import { LocalDayService } from '../../shared/local-day.service';
import { AppointmentService, AppointmentToReassign } from '../../services/appointment.service';
import { PageSlice } from '../../shared/all-pages';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('ReceptionCockpitComponent', () => {
  let component: ReceptionCockpitComponent;
  let fixture: ComponentFixture<ReceptionCockpitComponent>;

  const mockReceptionService = {
    getDashboardSummary: () =>
      of({
        totalAppointments: 5,
        arrived: 2,
        inProgress: 1,
        waiting: 1,
        completed: 0,
        noShow: 0,
        walkInsToday: 1,
        avgWaitMinutes: 12,
        insuranceIssueCount: 0,
        pendingPayments: 0,
      }),
    getQueue: () => of([]),
    getInsuranceIssues: () => of([]),
    getPaymentsPending: () => of([]),
    getFlowBoard: () => of({ columns: [] }),
    getPendingNewborns: () => of([]),
    updateEncounterStatus: () => of({}),
  };

  const mockToastService = {
    success: jasmine.createSpy('success'),
    error: jasmine.createSpy('error'),
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ReceptionCockpitComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: ReceptionService, useValue: mockReceptionService },
        { provide: ToastService, useValue: mockToastService },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(ReceptionCockpitComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('QA R101-18: emptying the day then typing another reads the desk once, never without a date', async () => {
    const queue = spyOn(mockReceptionService, 'getQueue').and.callThrough();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '#reception-cockpit-date',
    )!;
    const day = await clearTypeThenLeaveEmpty(fixture, input, () => queue.calls.count());
    const asked = queue.calls
      .allArgs()
      .map((args) => (args as unknown as [{ date: string }])[0].date);
    expect(asked).toEqual([day, component.today]);
    expect(component.selectedDate()).toBe(component.today);
  });

  it('r101 follow-up: « Actualiser » never re-reads the desk while the day field shows a day it refuses', async () => {
    const queue = spyOn(mockReceptionService, 'getQueue').and.callThrough();
    const el = fixture.nativeElement as HTMLElement;
    const input = el.querySelector<HTMLInputElement>('#reception-cockpit-date')!;
    input.value = '31/02/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    const before = queue.calls.count();
    const refresh = Array.from(el.querySelectorAll('button')).find((b) =>
      (b.textContent ?? '').includes('COMMON.REFRESH'),
    )!;
    refresh.click();
    fixture.detectChanges();
    expect(queue.calls.count()).toBe(before);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    input.value = '10/12/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    const after = queue.calls.count();
    refresh.click();
    expect(queue.calls.count()).toBe(after + 1);
  });

  it('review of 56976c7: a refused date in a panel below never vetoes a change of the desk day; the desk field itself still does', async () => {
    const queue = spyOn(mockReceptionService, 'getQueue').and.callThrough();
    const el = fixture.nativeElement as HTMLElement;
    // A panel's date field (a recall's due day) holding a draft it refuses, outside the desk's header.
    const foreign = document.createElement('input');
    foreign.setAttribute('data-date-field', '');
    foreign.setAttribute('data-date-edited', '');
    foreign.id = 'rc-due';
    foreign.value = '31/02/2026';
    el.appendChild(foreign);
    expect(foreign.closest('.cockpit-actions')).toBeNull();
    const input = el.querySelector<HTMLInputElement>('#reception-cockpit-date')!;
    const before = queue.calls.count();
    input.value = '10/12/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(queue.calls.count()).toBe(before + 1);
    expect((queue.calls.mostRecent().args as unknown as [{ date: string }])[0].date).toBe(
      '2026-12-10',
    );
    // The desk's own field, refused: Refresh is held.
    input.value = '31/02/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    component.loadAll();
    expect(queue.calls.count()).toBe(before + 1);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    foreign.remove();
  });

  it('r101 review: a desk opened just after midnight, the clock built before it, opens on the new day', () => {
    jasmine.clock().install();
    try {
      const queue = spyOn(mockReceptionService, 'getQueue').and.callThrough();
      const tomorrow = crossMidnight();
      // No minute tick yet: the shared clock (built by the first desk) still holds yesterday.
      const late = TestBed.createComponent(ReceptionCockpitComponent);
      late.detectChanges();
      expect(late.componentInstance.selectedDate()).toBe(tomorrow);
      expect((queue.calls.mostRecent().args as unknown as [{ date: string }])[0].date).toBe(
        tomorrow,
      );
      // Day change: the desk already open, its day never picked, follows the clock the late desk read.
      expect(component.selectedDate()).toBe(tomorrow);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('r101 review: a check-in made while the day field shows a refused day still re-reads the queue for the day shown', async () => {
    const queue = spyOn(mockReceptionService, 'getQueue').and.callThrough();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '#reception-cockpit-date',
    )!;
    input.value = '31/02/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    const before = queue.calls.count();
    component.onCheckedIn();
    expect(queue.calls.count()).toBe(before + 1);
    expect((queue.calls.mostRecent().args as unknown as [{ date: string }])[0].date).toBe(
      component.selectedDate(),
    );
    component.onWalkInCreated();
    expect(queue.calls.count()).toBe(before + 2);
  });

  it('r101 follow-up: left open past midnight, the emptied day field takes the new today back, not yesterday', async () => {
    jasmine.clock().install();
    try {
      const queue = spyOn(mockReceptionService, 'getQueue').and.callThrough();
      const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
        '#reception-cockpit-date',
      )!;
      const opened = component.today;
      const tomorrow = crossMidnight();
      expect(component.selectedDate()).toBe(opened);
      input.dispatchEvent(new Event('focus'));
      fixture.detectChanges();
      expect(component.today).toBe(tomorrow);
      // Day change: never picked, the desk day follows the calendar and the desk is read for it.
      await fixture.whenStable();
      expect(component.selectedDate()).toBe(tomorrow);
      expect((queue.calls.mostRecent().args as unknown as [{ date: string }])[0].date).toBe(
        tomorrow,
      );
      input.value = '';
      input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
      fixture.detectChanges();
      await fixture.whenStable();
      input.dispatchEvent(new Event('blur'));
      fixture.detectChanges();
      await fixture.whenStable();
      expect(component.selectedDate()).toBe(tomorrow);
      expect((queue.calls.mostRecent().args as unknown as [{ date: string }])[0].date).toBe(
        tomorrow,
      );
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('day change: a day the receptionist picked stays on screen past midnight', async () => {
    jasmine.clock().install();
    try {
      component.selectedDate.set('2020-01-02');
      const queue = spyOn(mockReceptionService, 'getQueue').and.callThrough();
      crossMidnight();
      TestBed.inject(LocalDayService).refresh();
      fixture.detectChanges();
      await fixture.whenStable();
      expect(component.selectedDate()).toBe('2020-01-02');
      expect(queue).not.toHaveBeenCalled();
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('review of #1687: a refused draft left in the untouched day across midnight gives way to the new day, and the desk is read for it', async () => {
    jasmine.clock().install();
    try {
      const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
        '#reception-cockpit-date',
      )!;
      input.value = '31/02/2026';
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      const queue = spyOn(mockReceptionService, 'getQueue').and.callThrough();
      const tomorrow = crossMidnight();
      TestBed.inject(LocalDayService).refresh();
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      expect(component.selectedDate()).toBe(tomorrow);
      expect((queue.calls.mostRecent()?.args as unknown as [{ date: string }])[0].date).toBe(
        tomorrow,
      );
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('r96: without the appointment capability the desk is read; no walk-in, check-in or move', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    const closed = TestBed.createComponent(ReceptionCockpitComponent);
    closed.detectChanges();
    const el = closed.nativeElement as HTMLElement;
    const labels = Array.from(el.querySelectorAll('button')).map((b) => b.textContent ?? '');
    expect(labels.some((t) => t.includes('RECEPTION.WALKIN'))).toBeFalse();
    expect(el.querySelector('[data-testid="read-only-notice"]')).not.toBeNull();

    const cmp = closed.componentInstance;
    const item = { appointmentId: 'a1', status: 'SCHEDULED' } as never;
    expect(cmp.canCheckIn(item)).toBeFalse();
    cmp.openWalkIn();
    cmp.openCheckIn(item);
    expect(cmp.showWalkIn()).toBeFalse();
    expect(cmp.checkinQueueItem()).toBeNull();
    const update = spyOn(mockReceptionService, 'updateEncounterStatus').and.callThrough();
    cmp.onFlowBoardStatusChanged({ encounterId: 'e1', newStatus: 'ARRIVED' } as never);
    cmp.onCloseUnseenRequested({ encounterId: 'e1' } as never);
    expect(update).not.toHaveBeenCalled();
    expect(cmp.closeUnseenTarget()).toBeNull();
  });

  it('r96: with the appointment capability the walk-in is offered and opens, without the notice', () => {
    const el = fixture.nativeElement as HTMLElement;
    const labels = Array.from(el.querySelectorAll('button')).map((b) => b.textContent ?? '');
    expect(labels.some((t) => t.includes('RECEPTION.WALKIN'))).toBeTrue();
    expect(el.querySelector('[data-testid="read-only-notice"]')).toBeNull();
    component.openWalkIn();
    expect(component.showWalkIn()).toBeTrue();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('R116-P1-09: a patient with no insurance is not called a problem; an expired one still is', () => {
    const row = (type: string) =>
      ({
        patientId: type,
        patientName: type,
        status: 'ARRIVED',
        queueFilters: ['ARRIVED'],
        encounterId: type,
        hasInsuranceIssue: true,
        insuranceIssueType: type,
        hasOutstandingBalance: false,
        waitMinutes: 0,
      }) as unknown as ReceptionQueueItem;
    component.queueItems.set([row('MISSING_INSURANCE'), row('EXPIRED_INSURANCE')]);
    fixture.detectChanges();
    const flags = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('[data-testid="insurance-flag"]'),
    ).map((flag) => flag.textContent?.trim());
    expect(flags).toEqual(['RECEPTION.NO_INSURANCE', 'RECEPTION.INSURANCE_ISSUE']);
  });

  describe('QA D1400 + D1401: every card opens rows equal to its number', () => {
    // A mixed day as the server answers it: each row carries the filters that open it.
    const row = (status: string, walkIn: boolean, filters: string[]): ReceptionQueueItem =>
      ({
        appointmentId: walkIn ? null : status + filters.length,
        patientId: status + (walkIn ? '-w' : '-a') + filters.length,
        patientName: status,
        status,
        queueFilters: filters,
        encounterId: 'e-' + status + filters.length,
        hasInsuranceIssue: true,
        hasOutstandingBalance: false,
        waitMinutes: 0,
      }) as unknown as ReceptionQueueItem;
    const rows = [
      row('SCHEDULED', false, ['SCHEDULED']),
      row('CONFIRMED', false, ['CONFIRMED', 'SCHEDULED']),
      row('ARRIVED', false, ['ARRIVED']),
      row('ARRIVED', true, ['ARRIVED', 'WALK_IN']),
      row('IN_PROGRESS', true, ['IN_PROGRESS', 'WALK_IN']),
      row('COMPLETED', true, ['COMPLETED', 'WALK_IN']),
    ];
    const issues = rows.map((r) => ({
      appointmentId: r.appointmentId,
      encounterId: r.encounterId,
      patientId: r.patientId,
      patientName: r.patientName,
      mrn: null,
      appointmentTime: null,
      issueType: 'MISSING_INSURANCE',
      providerName: null,
      departmentName: null,
    })) as InsuranceIssue[];

    beforeEach(() => {
      component.summary.set({
        scheduledToday: 2,
        arrivedCount: 2,
        inProgressCount: 1,
        walkInCount: 3,
      } as ReceptionDashboardSummary);
      component.queueItems.set(rows);
      component.insuranceIssues.set(issues);
      component.paymentsPending.set(rows.slice(0, 1));
      fixture.detectChanges();
    });

    it('walks every card on the strip, so a new card has to keep the rule too', () => {
      const root = fixture.nativeElement as HTMLElement;
      const cards = Array.from(root.querySelectorAll<HTMLButtonElement>('.sum-card'));
      expect(cards.length).toBe(6);
      for (const card of cards) {
        const shown = Number(card.querySelector('.sum-num')?.textContent);
        card.click();
        fixture.detectChanges();
        const opened = root.querySelectorAll('.tab-content tbody tr').length;
        expect(opened)
          .withContext(card.querySelector('.sum-label')?.textContent ?? '')
          .toBe(shown);
      }
    });

    it('Planifie opens its own filter, not Tous', () => {
      const root = fixture.nativeElement as HTMLElement;
      root.querySelector<HTMLButtonElement>('.sum-card')?.click();
      expect(component.statusFilter()).toBe('SCHEDULED');
    });

    it('Sans rendez-vous opens the visits with no appointment, whatever their status', () => {
      component.statusFilter.set('WALK_IN');
      expect(component.filteredQueue().map((i) => i.appointmentId)).toEqual([null, null, null]);
      expect(component.filteredQueue().map((i) => i.status)).toEqual([
        'ARRIVED',
        'IN_PROGRESS',
        'COMPLETED',
      ]);
    });
  });

  it('QA D261: every input rendered on the cockpit has an accessible name', () => {
    const root = fixture.nativeElement as HTMLElement;
    const inputs = Array.from(root.querySelectorAll('input, select, textarea'));
    expect(inputs.length).toBeGreaterThan(0);
    for (const el of inputs) {
      const id = el.getAttribute('id');
      const labelled =
        !!el.getAttribute('aria-label') ||
        !!el.getAttribute('aria-labelledby') ||
        !!el.closest('label') ||
        (!!id && !!root.querySelector(`label[for="${id}"]`));
      expect(labelled).withContext(el.outerHTML.slice(0, 120)).toBeTrue();
    }
  });

  it('should load all data on init', () => {
    expect(component.summary()).toBeTruthy();
    expect(component.queueItems()).toEqual([]);
  });

  it('should set default tab to queue', () => {
    expect(component.activeTab()).toBe('queue');
  });

  it('should return correct status class', () => {
    expect(component.statusClass('SCHEDULED')).toContain('badge-scheduled');
    expect(component.statusClass('ARRIVED')).toContain('badge-arrived');
    expect(component.statusClass('UNKNOWN')).toContain('badge-default');
  });

  it('should filter queue items by status', () => {
    component.queueItems.set([
      { appointmentId: '1', patientId: 'p1', patientName: 'A', status: 'SCHEDULED' } as any,
      { appointmentId: '2', patientId: 'p2', patientName: 'B', status: 'ARRIVED' } as any,
    ]);
    component.statusFilter.set('ARRIVED');
    expect(component.filteredQueue().length).toBe(1);
    expect(component.filteredQueue()[0].status).toBe('ARRIVED');
  });

  it('QA R104-01: finds a queue row by its department typed without its accents or case', () => {
    component.queueItems.set([
      {
        appointmentId: '1',
        patientId: 'p1',
        departmentName: 'Pédiatrie',
        status: 'ARRIVED',
      } as any,
      {
        appointmentId: '2',
        patientId: 'p2',
        departmentName: 'Cardiologie',
        status: 'ARRIVED',
      } as any,
    ]);
    component.statusFilter.set('ALL');
    component.searchTerm.set('PEDIATRIE');
    expect(component.filteredQueue().map((i) => i.appointmentId)).toEqual(['1']);
  });

  it('should show all items when filter is ALL', () => {
    component.queueItems.set([
      { appointmentId: '1', patientId: 'p1', patientName: 'A', status: 'SCHEDULED' } as any,
      { appointmentId: '2', patientId: 'p2', patientName: 'B', status: 'ARRIVED' } as any,
    ]);
    component.statusFilter.set('ALL');
    expect(component.filteredQueue().length).toBe(2);
  });

  // ── Check-In Dialog Tests ─────────────────────────────────────

  it('QA D1489: does not offer a check-in that could only be refused', () => {
    const base = { appointmentId: 'a1', patientId: 'p1', patientName: 'A', status: 'SCHEDULED' };
    expect(component.canCheckIn({ ...base, registrationInactive: true } as any)).toBeFalse();
    expect(component.canCheckIn({ ...base, patientDeceased: true } as any)).toBeFalse();
    expect(
      component.canCheckIn({ ...base, registrationInactive: false, patientDeceased: false } as any),
    ).toBeTrue();
  });

  it('should allow check-in for SCHEDULED items with an appointmentId', () => {
    const item = {
      appointmentId: 'a1',
      patientId: 'p1',
      patientName: 'A',
      status: 'SCHEDULED',
    } as any;
    expect(component.canCheckIn(item)).toBeTrue();
  });

  it('should allow check-in for CONFIRMED items with an appointmentId', () => {
    const item = {
      appointmentId: 'a1',
      patientId: 'p1',
      patientName: 'A',
      status: 'CONFIRMED',
    } as any;
    expect(component.canCheckIn(item)).toBeTrue();
  });

  it('should not allow check-in for ARRIVED items', () => {
    const item = {
      appointmentId: 'a1',
      patientId: 'p1',
      patientName: 'A',
      status: 'ARRIVED',
    } as any;
    expect(component.canCheckIn(item)).toBeFalse();
  });

  it('should not allow check-in when appointmentId is null', () => {
    const item = {
      appointmentId: null,
      patientId: 'p1',
      patientName: 'A',
      status: 'SCHEDULED',
    } as any;
    expect(component.canCheckIn(item)).toBeFalse();
  });

  it('openCheckIn should set checkinQueueItem signal', () => {
    const item = {
      appointmentId: 'a1',
      patientId: 'p1',
      patientName: 'A',
      status: 'SCHEDULED',
    } as any;
    component.openCheckIn(item);
    expect(component.checkinQueueItem()).toEqual(item);
  });

  it('onCheckedIn should clear checkinQueueItem signal', () => {
    const item = {
      appointmentId: 'a1',
      patientId: 'p1',
      patientName: 'A',
      status: 'SCHEDULED',
    } as any;
    component.openCheckIn(item);
    expect(component.checkinQueueItem()).toBeTruthy();
    component.onCheckedIn();
    expect(component.checkinQueueItem()).toBeNull();
  });

  describe('QA r112 R112-04: visits to reassign are announced on the desk', () => {
    function withCount(total: number): void {
      spyOn(TestBed.inject(AppointmentService), 'toReassign').and.returnValue(
        of({ content: [], totalElements: total } as unknown as PageSlice<AppointmentToReassign>),
      );
      component.reloadAfterChange();
      fixture.detectChanges();
    }

    it('shows the count on the tab and a banner that opens the list', () => {
      withCount(3);
      const root = fixture.nativeElement as HTMLElement;
      expect(root.querySelector('[data-testid="reassign-count"]')?.textContent?.trim()).toBe('3');
      expect(root.querySelector('[data-testid="reassign-banner"]')).not.toBeNull();
      (root.querySelector('[data-testid="reassign-banner-open"]') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(component.activeTab()).toBe('reassign');
      expect(root.querySelector('[data-testid="reassign-banner-open"]'))
        .withContext('already on the list')
        .toBeNull();
    });

    it('shows neither badge nor banner when nothing waits', () => {
      withCount(0);
      const root = fixture.nativeElement as HTMLElement;
      expect(root.querySelector('[data-testid="reassign-count"]')).toBeNull();
      expect(root.querySelector('[data-testid="reassign-banner"]')).toBeNull();
    });

    it('follows the panel once the list is read again', () => {
      withCount(3);
      component.onReassignTotal(1);
      fixture.detectChanges();
      const root = fixture.nativeElement as HTMLElement;
      expect(root.querySelector('[data-testid="reassign-count"]')?.textContent?.trim()).toBe('1');
    });

    it('review of #1739: a count still on its way never puts back an older total than the panel gave', () => {
      const late = new Subject<PageSlice<AppointmentToReassign>>();
      spyOn(TestBed.inject(AppointmentService), 'toReassign').and.returnValue(late);
      component.reloadAfterChange();
      component.onReassignTotal(1);
      late.next({ content: [], totalElements: 5 } as unknown as PageSlice<AppointmentToReassign>);
      late.complete();
      fixture.detectChanges();
      expect(component.reassignCount()).toBe(1);

      // Nor does its failure hide the warning the panel's total keeps.
      const failing = new Subject<PageSlice<AppointmentToReassign>>();
      (TestBed.inject(AppointmentService).toReassign as jasmine.Spy).and.returnValue(failing);
      component.reloadAfterChange();
      component.onReassignTotal(2);
      failing.error(new Error('offline'));
      expect(component.reassignCount()).toBe(2);
      expect(component.reassignFailed()).toBeFalse();
    });

    it('fits a 390 px screen: the banner wraps, nothing overflows, the button stays tappable', () => {
      const host = fixture.nativeElement as HTMLElement;
      host.style.display = 'block';
      host.style.width = '390px';
      document.body.appendChild(host);
      withCount(12);
      const banner = host.querySelector('[data-testid="reassign-banner"]') as HTMLElement;
      const button = host.querySelector('[data-testid="reassign-banner-open"]') as HTMLElement;
      expect(banner.getBoundingClientRect().width).toBeLessThanOrEqual(390);
      expect(banner.scrollWidth).toBeLessThanOrEqual(banner.clientWidth);
      expect(button.getBoundingClientRect().right).toBeLessThanOrEqual(
        banner.getBoundingClientRect().right + 0.5,
      );
      expect(button.getBoundingClientRect().height).toBeGreaterThanOrEqual(44);
      host.remove();
    });
  });
});
