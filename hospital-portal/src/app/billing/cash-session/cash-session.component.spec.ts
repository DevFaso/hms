import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { EMPTY, Subject, of } from 'rxjs';
import { LOCAL_DAY_CHECK_MS, LocalDayService } from '../../shared/local-day.service';
import { crossMidnight, pinCalendar } from '../../testing/local-day-clock';

import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { CashSessionComponent } from './cash-session.component';
import { CashSupervisorComponent } from './cash-supervisor.component';
import {
  CashSession,
  CashSessionService,
  RemovedInvoiceLine,
} from '../../services/cash-session.service';
import { ToastService } from '../../core/toast.service';
import { provideRouter } from '@angular/router';
import {
  clearEarlierDayThenLeave,
  clearOnTodayThenLeave,
  clearThenTypeADay,
} from '../../testing/day-picker-clear';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * Billing-money plan PR 10 (QA r65 D2325, D2714, D2326): the cashier's counted close and the supervisor's view.
 * Plan acceptance: 1 000 cash and 850 Orange Money in, a 500 F refund out: expected cash 500, Orange 850.
 */
function session(overrides: Partial<CashSession> = {}): CashSession {
  return {
    id: 's1',
    till: 'BILLING',
    cashierId: 'u1',
    cashierName: 'Test Caissier 3',
    businessDate: '2026-11-20',
    status: 'OPEN',
    closeRound: 0,
    mine: true,
    methods: [
      {
        method: 'CASH',
        operator: null,
        inCount: 1,
        inAmount: 1000,
        outCount: 1,
        outAmount: 500,
        expected: 500,
      },
      {
        method: 'MOBILE_MONEY',
        operator: 'ORANGE_MONEY',
        inCount: 1,
        inAmount: 850,
        outCount: 0,
        outAmount: 0,
        expected: 850,
      },
    ],
    totalIn: 1850,
    totalOut: 500,
    totalExpected: 1350,
    cashToCount: 500,
    totalDifference: null,
    counts: [],
    movements: [],
    ...overrides,
  };
}

describe('CashSessionComponent (billing plan PR 10)', () => {
  function render(rows: CashSession[], confirmed = true, leftOpen: CashSession[] = []) {
    const api = jasmine.createSpyObj<CashSessionService>('CashSessionService', [
      'mine',
      'leftOpen',
      'close',
      'sessionPdf',
    ]);
    api.mine.and.returnValue(of(rows));
    api.leftOpen.and.returnValue(of(leftOpen));
    api.close.and.callFake((id, counts) =>
      of(
        session({
          status: 'CLOSED',
          closeRound: 1,
          totalDifference: 0,
          counts: counts.map((c) => ({
            closeRound: 1,
            method: c.method,
            operator: c.operator,
            expected: 0,
            counted: c.counted ?? 0,
            difference: 0,
            explanation: c.explanation ?? null,
          })),
        }),
      ),
    );
    const toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    const confirm = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    confirm.ask.and.resolveTo(confirmed);
    TestBed.configureTestingModule({
      imports: [CashSessionComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: CashSessionService, useValue: api },
        { provide: ToastService, useValue: toast },
        { provide: ConfirmService, useValue: confirm },
      ],
    });
    const fixture = TestBed.createComponent(CashSessionComponent);
    fixture.detectChanges();
    return { fixture, api, toast, confirm, el: fixture.nativeElement as HTMLElement };
  }

  it('QA R101-05: the emptied box stays empty; another day typed there is that day, loaded once', async () => {
    const { fixture, api, el } = render([session({ status: 'OPEN' })]);
    await clearThenTypeADay(fixture as never, el, '#cash-session-date', api.mine);
  });

  it('clearing the box while already on today, then leaving it, writes today back: one load', async () => {
    const { fixture, api, el } = render([session({ status: 'OPEN' })]);
    await clearOnTodayThenLeave(fixture as never, el, '#cash-session-date', api.mine);
  });

  it('clearing a historical date, then leaving the box, goes back to today and reloads once (R100 review)', async () => {
    const { fixture, api, el } = render([session({ status: 'OPEN' })]);
    await clearEarlierDayThenLeave(fixture as never, el, '#cash-session-date', api.mine);
  });

  it('shows the cash to count on its own, never mixed with card or mobile money (QA D2714)', () => {
    const { el } = render([session()]);
    expect(el.querySelector('[data-testid="cash-to-count"]')?.textContent).toContain('500');
  });

  it('closes with every method counted; no explanation when nothing differs', async () => {
    const { fixture, api } = render([session()]);
    const c = fixture.componentInstance;
    const s = c.sessions()[0];
    c.setCounted(s, s.methods[0], 500);
    c.setCounted(s, s.methods[1], 850);
    await c.close(s);
    expect(api.close).toHaveBeenCalledWith('s1', [
      { method: 'CASH', operator: null, counted: 500, explanation: undefined },
      { method: 'MOBILE_MONEY', operator: 'ORANGE_MONEY', counted: 850, explanation: undefined },
    ]);
  });

  it('asks for an explanation only when the count differs (QA D2325)', async () => {
    const { fixture, api } = render([session()]);
    const c = fixture.componentInstance;
    const s = c.sessions()[0];
    c.setCounted(s, s.methods[0], 400);
    c.setCounted(s, s.methods[1], 850);
    expect(c.differenceOf(s, s.methods[0])).toBe(-100);
    await c.close(s);
    expect(api.close).not.toHaveBeenCalled();
    expect(fixture.componentInstance.refusals()['s1']).toBeTruthy();
    c.setExplanation(s, s.methods[0], 'Billet de 100 manquant');
    await c.close(s);
    expect(api.close).toHaveBeenCalled();
  });

  it('refuses a method left uncounted', async () => {
    const { fixture, api } = render([session()]);
    const c = fixture.componentInstance;
    const s = c.sessions()[0];
    c.setCounted(s, s.methods[0], 500);
    await c.close(s);
    expect(api.close).not.toHaveBeenCalled();
  });

  it('QA D3256 (r70): the close is confirmed on the counted figures; cancelling closes nothing', async () => {
    const { fixture, api, confirm } = render([session()], false);
    const c = fixture.componentInstance;
    const s = c.sessions()[0];
    c.setCounted(s, s.methods[0], 500);
    c.setCounted(s, s.methods[1], 850);
    await c.close(s);
    expect(confirm.ask).toHaveBeenCalledWith(
      jasmine.objectContaining({ titleKey: 'R70_MONEY.CASH.CLOSE_CONFIRM_TITLE' }),
    );
    expect(api.close).not.toHaveBeenCalled();
  });

  it('QA D3256 (r70): a negative amount carries the minus sign, never a hyphen', () => {
    const { fixture } = render([session()]);
    const text = fixture.componentInstance.signedCfa(-100);
    expect(text.startsWith('\u2212')).toBeTrue();
    expect(text).not.toContain('-');
  });

  it('a closed till shows its counts and no close button', () => {
    const closed = session({
      status: 'CLOSED',
      closeRound: 1,
      totalDifference: -100,
      counts: [
        {
          closeRound: 1,
          method: 'CASH',
          operator: null,
          expected: 500,
          counted: 400,
          difference: -100,
          explanation: 'Billet manquant',
        },
      ],
    });
    const { el } = render([closed]);
    expect(el.querySelector('[data-testid="cash-session-close-BILLING"]')).toBeNull();
    expect(el.textContent).toContain('Billet manquant');
  });

  const reopened = (mine: boolean) =>
    session({
      id: 'r',
      mine,
      status: 'OPEN',
      closeRound: 1,
      countedRound: 0,
      cashDifference: null,
      differenceLines: 0,
      reopenedAt: '2026-11-20T18:30:00',
      counts: [
        {
          closeRound: 1,
          method: 'CASH',
          operator: null,
          expected: 7600,
          counted: 7500,
          difference: -100,
          explanation: 'Billet de 100 manquant',
        },
      ],
      history: [
        {
          closeRound: 1,
          closedAt: '2026-11-20T18:00:00',
          cashExpected: 7600,
          cashCounted: 7500,
          cashDifference: -100,
          totalDifference: -100,
          differenceLines: 1,
        },
      ],
    });

  it('QA D3982 (r77): a reopened till shows no last count; the earlier close is listed apart', () => {
    const { fixture } = render([reopened(false)]);
    const c = fixture.componentInstance;
    const s = reopened(false);
    expect(c.lastCount(s, s.methods[0])).toBeNull();
    expect(c.earlierCounts(s).map((x) => x.closeRound)).toEqual([1]);
    // Closed again: round 2 is current, round 1 stays history.
    const again = session({
      ...s,
      status: 'CLOSED',
      closeRound: 2,
      countedRound: 2,
      counts: [...s.counts, { ...s.counts[0], closeRound: 2, counted: 7600, difference: 0 }],
    });
    expect(c.lastCount(again, again.methods[0])?.counted).toBe(7600);
    expect(c.earlierCounts(again).map((x) => x.closeRound)).toEqual([1]);
  });

  it('QA r129 B-01: a till of an earlier day leaves the « left open » list as soon as it is closed', async () => {
    const stale = session({ businessDate: '2026-11-12' });
    const other = session({ id: 'old2', till: 'RECEPTION', businessDate: '2026-11-10' });
    const { fixture, el } = render([stale], true, [stale, other]);
    expect(el.querySelector('[data-testid="cash-left-open-s1"]')).not.toBeNull();
    const c = fixture.componentInstance;
    const s = c.sessions()[0];
    c.setCounted(s, s.methods[0], 500);
    c.setCounted(s, s.methods[1], 850);
    await c.close(s);
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="cash-left-open-s1"]')).toBeNull();
    // The other till is still open: its line stays.
    expect(el.querySelector('[data-testid="cash-left-open-old2"]')).not.toBeNull();
  });

  it('QA r129 B-06: the print button keeps its distance from the table, till open or closed', () => {
    for (const status of ['OPEN', 'CLOSED'] as const) {
      const { el } = render([session({ status, closeRound: status === 'CLOSED' ? 1 : 0 })]);
      const row = el.querySelector<HTMLElement>('[data-testid="cash-session-actions"]')!;
      expect(parseFloat(getComputedStyle(row).marginTop)).toBeGreaterThanOrEqual(8);
      TestBed.resetTestingModule();
    }
  });

  it("QA D6207 (r94): the cashier's own till left open on an earlier day is flagged, and opens that day", () => {
    const stale = session({ id: 'old', till: 'RECEPTION', businessDate: '2026-11-12' });
    const { fixture, api, el } = render([], true, [stale]);
    const banner = el.querySelector('[data-testid="cash-left-open"]');
    expect(banner).not.toBeNull();
    expect(banner?.getAttribute('role')).toBe('alert');
    expect(el.querySelector('[data-testid="cash-left-open-old"]')).not.toBeNull();
    (el.querySelector('[data-testid="cash-left-open-show-old"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(fixture.componentInstance.date()).toBe('2026-11-12');
    expect(api.mine).toHaveBeenCalledWith('2026-11-12');
  });

  it("review of #1564: « Ma caisse » asks for the caller's own tills and never lists another cashier's", () => {
    const others = session({ id: 'other', mine: false, businessDate: '2026-11-12' });
    const { api, el } = render([], true, [others]);
    expect(api.leftOpen).toHaveBeenCalledWith(true);
    expect(el.querySelector('[data-testid="cash-left-open"]')).toBeNull();
  });

  it('QA D6207 (r94): no till left open, no flag', () => {
    const { el } = render([session()]);
    expect(el.querySelector('[data-testid="cash-left-open"]')).toBeNull();
  });

  it('shows only the PHARMACY till on the pharmacy page', () => {
    const { fixture } = render([session(), session({ id: 's2', till: 'PHARMACY' })]);
    fixture.componentRef.setInput('till', 'PHARMACY');
    fixture.detectChanges();
    expect(fixture.componentInstance.sessions().map((s) => s.till)).toEqual(['PHARMACY']);
  });
});

describe('CashSessionComponent: the day shown just after midnight (review of 56976c7)', () => {
  afterEach(() => jasmine.clock().uninstall());

  it('opened after midnight with the clock built before it, the till shows the new day, within its max', async () => {
    pinCalendar('2026-12-15', 23);
    const api = jasmine.createSpyObj<CashSessionService>('CashSessionService', [
      'mine',
      'close',
      'leftOpen',
    ]);
    api.mine.and.returnValue(of([]));
    api.leftOpen.and.returnValue(of([]));
    TestBed.configureTestingModule({
      imports: [CashSessionComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: CashSessionService, useValue: api },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['error']),
        },
        { provide: ConfirmService, useValue: {} },
      ],
    });
    TestBed.inject(LocalDayService);
    crossMidnight();
    const fixture = TestBed.createComponent(CashSessionComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.componentInstance.date()).toBe('2026-12-16');
    expect(fixture.componentInstance.maxDate).toBe('2026-12-16');
  });
});

describe('CashSupervisorComponent (billing plan PR 10, QA D2326)', () => {
  function render(
    rows: CashSession[],
    removedLines: RemovedInvoiceLine[] = [],
    leftOpen: CashSession[] = [],
  ) {
    const api = jasmine.createSpyObj<CashSessionService>('CashSessionService', [
      'list',
      'leftOpen',
      'removedLines',
      'reopen',
      'review',
      'dayReportPdf',
      'journalCsv',
    ]);
    api.list.and.returnValue(of(rows));
    api.removedLines.and.returnValue(of(removedLines));
    api.leftOpen.and.returnValue(of(leftOpen));
    api.reopen.and.callFake((id) => of(session({ id, mine: false, status: 'OPEN' })));
    const toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    TestBed.configureTestingModule({
      imports: [CashSupervisorComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: CashSessionService, useValue: api },
        { provide: ToastService, useValue: toast },
      ],
    });
    const fixture = TestBed.createComponent(CashSupervisorComponent);
    fixture.detectChanges();
    return { fixture, api, toast, el: fixture.nativeElement as HTMLElement };
  }

  it('QA R101-05: the emptied box stays empty; another day typed there is that day, loaded once', async () => {
    const { fixture, api, el } = render([]);
    await clearThenTypeADay(fixture as never, el, '#cash-supervisor-date', api.list);
  });

  it('clearing the box while already on today, then leaving it, writes today back: one load', async () => {
    const { fixture, api, el } = render([]);
    await clearOnTodayThenLeave(fixture as never, el, '#cash-supervisor-date', api.list);
  });

  it('clearing a historical date, then leaving the box, goes back to today and reloads once (R100 review)', async () => {
    const { fixture, api, el } = render([]);
    await clearEarlierDayThenLeave(fixture as never, el, '#cash-supervisor-date', api.list);
  });

  it('QA R101-12: the day report and the journal wait for a day the field accepts', async () => {
    const { fixture, api, el } = render([]);
    api.dayReportPdf.and.returnValue(EMPTY);
    api.journalCsv.and.returnValue(EMPTY);
    fixture.detectChanges();
    await fixture.whenStable();
    const input = el.querySelector<HTMLInputElement>('#cash-supervisor-date')!;
    input.value = '31/02/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    el.querySelector<HTMLButtonElement>('[data-testid="cash-day-report"]')!.click();
    el.querySelector<HTMLButtonElement>('[data-testid="cash-journal"]')!.click();
    expect(api.dayReportPdf).not.toHaveBeenCalled();
    expect(api.journalCsv).not.toHaveBeenCalled();
    expect(input.getAttribute('aria-invalid')).toBe('true');
  });

  it('r101 follow-up: left open past midnight, an emptied day comes back as the new today and the journal reads that day', async () => {
    pinCalendar('2026-12-15');
    try {
      const { fixture, api, el } = render([]);
      api.journalCsv.and.returnValue(EMPTY);
      await fixture.whenStable();
      fixture.detectChanges();
      const input = el.querySelector<HTMLInputElement>('#cash-supervisor-date')!;
      expect(input.value).toBe('15/12/2026');
      expect(input.getAttribute('max')).toBe('2026-12-15');
      expect(crossMidnight()).toBe('2026-12-16');
      // The clock is read on its own within the minute; the day shown, never picked, follows it and reloads.
      jasmine.clock().tick(LOCAL_DAY_CHECK_MS);
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      expect(input.getAttribute('max')).toBe('2026-12-16');
      expect(fixture.componentInstance.date()).toBe('2026-12-16');
      expect(input.value).toBe('16/12/2026');
      expect(api.list.calls.mostRecent().args[0]).toBe('2026-12-16');
      input.value = '';
      input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
      fixture.detectChanges();
      input.dispatchEvent(new Event('blur'));
      fixture.detectChanges();
      await fixture.whenStable();
      expect(input.value).toBe('16/12/2026');
      expect(fixture.componentInstance.date()).toBe('2026-12-16');
      expect(api.list.calls.mostRecent().args[0]).toBe('2026-12-16');
      el.querySelector<HTMLButtonElement>('[data-testid="cash-journal"]')!.click();
      expect(api.journalCsv).toHaveBeenCalledOnceWith('2026-12-16');
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('day change: a day the supervisor picked stays put past midnight; only the max moves', async () => {
    pinCalendar('2026-12-15', 23);
    try {
      const { fixture, api, el } = render([]);
      api.journalCsv.and.returnValue(EMPTY);
      await fixture.whenStable();
      fixture.componentInstance.pick('2026-12-10');
      fixture.detectChanges();
      await fixture.whenStable();
      const loads = api.list.calls.count();
      crossMidnight();
      jasmine.clock().tick(LOCAL_DAY_CHECK_MS);
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      const input = el.querySelector<HTMLInputElement>('#cash-supervisor-date')!;
      expect(input.getAttribute('max')).toBe('2026-12-16');
      expect(fixture.componentInstance.date()).toBe('2026-12-10');
      expect(api.list.calls.count()).toBe(loads);
      el.querySelector<HTMLButtonElement>('[data-testid="cash-journal"]')!.click();
      expect(api.journalCsv).toHaveBeenCalledOnceWith('2026-12-10');
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it("review of #1687: at midnight the previous day's removed lines leave the screen before the new day answers", async () => {
    pinCalendar('2026-12-15', 23);
    try {
      const line = { id: 'rl-1' } as unknown as RemovedInvoiceLine;
      const { fixture, api } = render([], [line]);
      await fixture.whenStable();
      expect(fixture.componentInstance.removed().length).toBe(1);
      const later = new Subject<RemovedInvoiceLine[]>();
      api.removedLines.and.returnValue(later);
      api.list.and.returnValue(new Subject<CashSession[]>());
      crossMidnight();
      jasmine.clock().tick(LOCAL_DAY_CHECK_MS);
      fixture.detectChanges();
      await fixture.whenStable();
      expect(fixture.componentInstance.date()).toBe('2026-12-16');
      expect(fixture.componentInstance.removed()).toEqual([]);
      expect(fixture.componentInstance.sessions()).toEqual([]);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('review of 56976c7: emptied before midnight, left after it by the Journal click itself: the CSV is for the new day', async () => {
    pinCalendar('2026-12-15', 23);
    try {
      const { fixture, api, el } = render([]);
      api.journalCsv.and.returnValue(EMPTY);
      // Attached to the application as the page is: the field re-renders the page itself on blur.
      fixture.autoDetectChanges();
      await fixture.whenStable();
      const input = el.querySelector<HTMLInputElement>('#cash-supervisor-date')!;
      input.dispatchEvent(new Event('focus'));
      input.value = '';
      input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
      fixture.detectChanges();
      expect(crossMidnight()).toBe('2026-12-16');
      // The mousedown on Journal blurs the field; the click follows with no render in between.
      input.dispatchEvent(new Event('blur'));
      el.querySelector<HTMLButtonElement>('[data-testid="cash-journal"]')!.click();
      expect(api.journalCsv).toHaveBeenCalledOnceWith('2026-12-16');
      expect(fixture.componentInstance.date()).toBe('2026-12-16');
      expect(input.value).toBe('16/12/2026');
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('review of 56976c7: opened just after midnight, the clock built before it, the day shown and its max are both the new day before any touch', async () => {
    pinCalendar('2026-12-15', 23);
    try {
      const api = jasmine.createSpyObj<CashSessionService>('CashSessionService', [
        'list',
        'leftOpen',
        'removedLines',
        'reopen',
        'review',
        'dayReportPdf',
        'journalCsv',
      ]);
      api.list.and.returnValue(of([]));
      api.removedLines.and.returnValue(of([]));
      api.leftOpen.and.returnValue(of([]));
      TestBed.configureTestingModule({
        imports: [CashSupervisorComponent, TranslateTestingModule.forRoot()],
        providers: [
          provideRouter([]),
          { provide: CashSessionService, useValue: api },
          {
            provide: ToastService,
            useValue: jasmine.createSpyObj<ToastService>('ToastService', ['error']),
          },
        ],
      });
      // The clock is built (by another page) before midnight; this page opens after it, before any tick.
      const clock = TestBed.inject(LocalDayService);
      expect(clock.today()).toBe('2026-12-15');
      crossMidnight();
      const fixture = TestBed.createComponent(CashSupervisorComponent);
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
        '#cash-supervisor-date',
      )!;
      expect(fixture.componentInstance.date()).toBe('2026-12-16');
      expect(input.getAttribute('max')).toBe('2026-12-16');
      expect(input.value).toBe('16/12/2026');
      expect(api.list).toHaveBeenCalledWith('2026-12-16');
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('QA R101-13: the day field sits with its label, at the fixed width of the cash pickers', async () => {
    const { fixture, el } = render([]);
    fixture.detectChanges();
    await fixture.whenStable();
    const input = el.querySelector<HTMLInputElement>('#cash-supervisor-date')!;
    const group = input.closest('.cash-session-day')!;
    expect(group.querySelector('label[for="cash-supervisor-date"]')).not.toBeNull();
    const rem = parseFloat(getComputedStyle(document.documentElement).fontSize);
    expect(input.getBoundingClientRect().width).toBeCloseTo(11 * rem, 0);
  });

  it("lists every till of the day; reopen and review are offered on another cashier's closed till only", () => {
    const { el } = render([
      session({ id: 'a', mine: false, status: 'CLOSED', closeRound: 1 }),
      session({ id: 'b', mine: false, status: 'OPEN' }),
      session({ id: 'c', mine: true, status: 'CLOSED', closeRound: 1 }),
    ]);
    expect(el.querySelectorAll('[data-testid^="cash-supervisor-row-"]').length).toBe(3);
    expect(el.querySelector('[data-testid="cash-reopen-a"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="cash-review-a"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="cash-reopen-b"]')).toBeNull();
    expect(el.querySelector('[data-testid="cash-reopen-c"]')).toBeNull();
  });

  it('PR 10 review: a shortage and a surplus that sum to zero are flagged, with the cash difference', () => {
    const { el, fixture } = render([
      session({
        id: 'a',
        mine: false,
        status: 'CLOSED',
        closeRound: 1,
        totalDifference: 0,
        cashDifference: -500,
        differenceLines: 2,
      }),
      session({
        id: 'b',
        mine: false,
        status: 'CLOSED',
        closeRound: 1,
        totalDifference: 0,
        cashDifference: 0,
        differenceLines: 0,
      }),
    ]);
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      BILLING: { CASH_SESSION: { CASH_DIFFERENCE_VALUE: 'Écart espèces : {{ amount }}' } },
    });
    translate.use('fr');
    fixture.detectChanges();
    const differing = el.querySelector('[data-testid="cash-difference-a"]') as HTMLElement;
    expect(differing.classList).toContain('gap');
    expect(differing.textContent).toContain('500');
    expect(el.querySelector('[data-testid="cash-difference-flag-a"]')).not.toBeNull();
    const balanced = el.querySelector('[data-testid="cash-difference-b"]') as HTMLElement;
    expect(balanced.classList).not.toContain('gap');
    // The table keeps seven columns: the difference sits under the cash to count.
    expect(el.querySelectorAll('[data-testid="cash-supervisor-table"] thead th').length).toBe(7);
    expect(el.querySelector('[data-testid="cash-difference-flag-b"]')).toBeNull();
  });

  it('PR 10 review (QA D2703): the lines removed from invoices that day are listed with who and why', () => {
    const { el, api } = render(
      [session({ id: 'a', mine: false, status: 'OPEN' })],
      [
        {
          id: 'r1',
          invoiceNumber: 'TWP-2026-000040',
          line: 'Radiographie thorax',
          quantity: 1,
          unitPrice: 0,
          reason: 'Acte non réalisé',
          removedByName: 'Awa Caisse',
        },
      ],
    );
    expect(api.removedLines).toHaveBeenCalled();
    const row = el.querySelector('[data-testid="cash-removed-line-r1"]') as HTMLElement;
    expect(row.textContent).toContain('TWP-2026-000040');
    expect(row.textContent).toContain('Radiographie thorax');
    expect(row.textContent).toContain('Acte non réalisé');
    expect(row.textContent).toContain('Awa Caisse');
  });

  it('no removed line, no section', () => {
    const { el } = render([session({ id: 'a', mine: false, status: 'OPEN' })]);
    expect(el.querySelector('[data-testid="cash-removed-lines"]')).toBeNull();
  });

  const reopened = (mine: boolean) =>
    session({
      id: 'r',
      mine,
      status: 'OPEN',
      closeRound: 1,
      countedRound: 0,
      cashDifference: null,
      differenceLines: 0,
      reopenedAt: '2026-11-20T18:30:00',
      counts: [
        {
          closeRound: 1,
          method: 'CASH',
          operator: null,
          expected: 7600,
          counted: 7500,
          difference: -100,
          explanation: 'Billet de 100 manquant',
        },
      ],
      history: [
        {
          closeRound: 1,
          closedAt: '2026-11-20T18:00:00',
          cashExpected: 7600,
          cashCounted: 7500,
          cashDifference: -100,
          totalDifference: -100,
          differenceLines: 1,
        },
      ],
    });

  it('QA D3982 (r77): a reopened till shows no old count or variance; its earlier close is history', () => {
    const { el, fixture } = render([reopened(false)]);
    const c = fixture.componentInstance;
    const s = c.sessions()[0];
    expect(c.countedOf(s, s.methods[0])).toBeNull();
    expect(c.explanationsOf(s)).toEqual([]);
    expect(el.querySelector('[data-testid="cash-difference-r"]')).toBeNull();
    expect(el.querySelector('[data-testid="cash-difference-flag-r"]')).toBeNull();
    c.toggle(s);
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="cash-history-round-1"]')).not.toBeNull();
  });

  it('QA D6207 (r94): every till left open on an earlier day is flagged with its cashier, whatever day is shown', () => {
    const stale = session({
      id: 'old',
      till: 'RECEPTION',
      mine: false,
      businessDate: '2026-11-28',
      cashierName: 'Test Accueil A',
      cashToCount: 8000,
    });
    const { fixture, api, el } = render([], [], [stale]);
    const row = el.querySelector('[data-testid="cash-left-open-old"]');
    expect(row?.textContent).toContain('Test Accueil A');
    (el.querySelector('[data-testid="cash-left-open-show-old"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(api.list).toHaveBeenCalledWith('2026-11-28');
  });

  it('QA r129 B-01: a reopened till of an earlier day joins the « left open » list at once', () => {
    const closed = session({ id: 'a', mine: false, status: 'CLOSED', closeRound: 1 });
    const { fixture, api, el } = render([closed]);
    expect(el.querySelector('[data-testid="cash-left-open"]')).toBeNull();
    api.leftOpen.and.returnValue(of([session({ id: 'a', mine: false, status: 'OPEN' })]));
    const c = fixture.componentInstance;
    c.ask(closed, 'reopen');
    c.note.set('Paiement oublié');
    c.submitAsk();
    fixture.detectChanges();
    expect(api.leftOpen).toHaveBeenCalledTimes(2);
    expect(el.querySelector('[data-testid="cash-left-open-a"]')).not.toBeNull();
  });

  it('reopening needs a reason', () => {
    const closed = session({ id: 'a', mine: false, status: 'CLOSED', closeRound: 1 });
    const { fixture, api } = render([closed]);
    const c = fixture.componentInstance;
    c.ask(closed, 'reopen');
    c.submitAsk();
    expect(api.reopen).not.toHaveBeenCalled();
    expect(c.noteRefused()).toBeTrue();
    c.note.set('Paiement oublié');
    c.submitAsk();
    expect(api.reopen).toHaveBeenCalledWith('a', 'Paiement oublié');
  });
});
