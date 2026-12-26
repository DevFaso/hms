import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';

import { CashClosingComponent } from './cash-closing.component';
import { BillingService, CashClosing } from '../../services/billing.service';
import {
  clearEarlierDayThenLeave,
  clearOnTodayThenLeave,
  clearThenTypeADay,
} from '../../testing/day-picker-clear';

/** QA D1059: the cashier's daily cash closing. */
import { LOCAL_DAY_CHECK_MS } from '../../shared/local-day.service';
import { crossMidnight, pinCalendar } from '../../testing/local-day-clock';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('CashClosingComponent (QA D1059)', () => {
  const closing: CashClosing = {
    date: '2026-10-29',
    cashierName: 'Awa Billing',
    byMethod: [
      { source: 'BILLING', method: 'CASH', count: 2, amount: 4500 },
      {
        source: 'PHARMACY',
        method: 'MOBILE_MONEY',
        operator: 'ORANGE_MONEY',
        count: 1,
        amount: 3600,
      },
    ],
    entries: [
      { id: 'p1', source: 'BILLING', amount: 1500, status: 'CONFIRMED', method: 'CASH' },
      { id: 'p2', source: 'BILLING', amount: 3000, status: 'CONFIRMED', method: 'CASH' },
      { id: 'p3', source: 'PHARMACY', amount: 3600, status: 'POSTED', method: 'MOBILE_MONEY' },
      { id: 'p4', source: 'BILLING', amount: 500, status: 'REVERSED', method: 'CASH' },
    ],
    receivedCount: 3,
    receivedAmount: 8100,
    reversedCount: 1,
    reversedAmount: 500,
  };

  function render(answer: CashClosing) {
    const billing = jasmine.createSpyObj<BillingService>('BillingService', ['getCashClosing']);
    billing.getCashClosing.and.returnValue(of(answer));
    TestBed.configureTestingModule({
      imports: [CashClosingComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: BillingService, useValue: billing }],
    });
    const fixture = TestBed.createComponent(CashClosingComponent);
    fixture.detectChanges();
    return { fixture, billing, el: fixture.nativeElement as HTMLElement };
  }

  it("loads today's closing, then the day the cashier picks", () => {
    const { fixture, billing } = render(closing);
    expect(billing.getCashClosing).toHaveBeenCalledTimes(1);
    fixture.componentInstance.pick('2026-10-28');
    expect(billing.getCashClosing).toHaveBeenCalledWith('2026-10-28');
  });

  it('typing over a historical date keeps the day and reloads only on a complete date (R100 review)', async () => {
    const { fixture, billing, el } = render(closing);
    const input = el.querySelector<HTMLInputElement>('input[data-date-field]')!;
    const type = (text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type('28/10/2026');
    expect(fixture.componentInstance.date()).toBe('2026-10-28');
    expect(billing.getCashClosing).toHaveBeenCalledTimes(2);
    // Overwrite it character by character: every intermediate text is incomplete or impossible.
    for (const draft of ['2', '27', '27/', '27/1', '27/10', '27/10/', '27/10/2', '27/10/202']) {
      type(draft);
      expect(fixture.componentInstance.date()).withContext(draft).toBe('2026-10-28');
      expect(billing.getCashClosing).withContext(draft).toHaveBeenCalledTimes(2);
    }
    type('27/10/2026');
    expect(fixture.componentInstance.date()).toBe('2026-10-27');
    expect(billing.getCashClosing).toHaveBeenCalledTimes(3);
    expect(billing.getCashClosing.calls.mostRecent().args[0]).toBe('2026-10-27');
  });

  it('QA R101-05: the emptied box stays empty; another day typed there is that day, loaded once', async () => {
    const { fixture, billing, el } = render(closing);
    await clearThenTypeADay(fixture as never, el, '#cash-closing-date', billing.getCashClosing);
  });

  it('clearing a historical date, then leaving the box, goes back to today and reloads once (R100 review)', async () => {
    const { fixture, billing, el } = render(closing);
    await clearEarlierDayThenLeave(
      fixture as never,
      el,
      '#cash-closing-date',
      billing.getCashClosing,
    );
  });

  it('clearing the box while the till is already on today, then leaving it, writes today back: one load', async () => {
    const { fixture, billing, el } = render(closing);
    await clearOnTodayThenLeave(fixture as never, el, '#cash-closing-date', billing.getCashClosing);
  });

  it('day change: past midnight the max and an untouched day move to the new day and reload once', async () => {
    pinCalendar('2026-12-15', 23);
    try {
      const { fixture, billing } = render(closing);
      expect(fixture.componentInstance.maxDate).toBe('2026-12-15');
      expect(billing.getCashClosing).toHaveBeenCalledOnceWith('2026-12-15');
      crossMidnight();
      jasmine.clock().tick(LOCAL_DAY_CHECK_MS);
      fixture.detectChanges();
      await fixture.whenStable();
      expect(fixture.componentInstance.maxDate).toBe('2026-12-16');
      expect(fixture.componentInstance.date()).toBe('2026-12-16');
      expect(billing.getCashClosing.calls.mostRecent().args[0]).toBe('2026-12-16');
      expect(billing.getCashClosing).toHaveBeenCalledTimes(2);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('totals per till and method, lists every payment, and keeps a reversed one out of the total', () => {
    const { el } = render(closing);
    expect(el.querySelectorAll('[data-testid="cash-closing-totals"] tbody tr').length).toBe(2);
    expect(el.querySelectorAll('[data-testid="cash-closing-entries"] tbody tr').length).toBe(4);
    expect(el.querySelectorAll('[data-testid="cash-closing-entries"] tr.reversed').length).toBe(1);
    expect(el.querySelector('[data-testid="cash-closing-total"]')?.textContent).toContain('8');
  });

  it('counts a refund handed back as money out, and shows what should be in the till (QA D1900)', () => {
    const { el } = render({
      ...closing,
      byMethod: [
        { source: 'BILLING', method: 'CASH', direction: 'IN', count: 1, amount: 2000 },
        { source: 'BILLING', method: 'CASH', direction: 'OUT', count: 1, amount: 500 },
      ],
      entries: [
        {
          id: 'p1',
          source: 'BILLING',
          amount: 2000,
          status: 'CONFIRMED',
          method: 'CASH',
          direction: 'IN',
        },
        {
          id: 'r1',
          source: 'BILLING',
          amount: 500,
          status: 'PAID',
          method: 'CASH',
          direction: 'OUT',
        },
      ],
      receivedCount: 1,
      receivedAmount: 2000,
      reversedCount: 0,
      reversedAmount: 0,
      refundedCount: 1,
      refundedAmount: 500,
      netAmount: 1500,
    });
    expect(el.querySelectorAll('[data-testid="cash-closing-entries"] tr.money-out').length).toBe(1);
    expect(
      el.querySelectorAll('[data-testid="cash-closing-totals"] tbody tr.money-out').length,
    ).toBe(1);
    expect(el.querySelector('[data-testid="cash-closing-refunded"]')?.textContent).toContain('−');
    expect(el.querySelector('[data-testid="cash-closing-net"]')?.textContent).toContain('1');
  });

  it('billing plan PR 9: totals Orange Money and Moov Money apart, and names an older row "not stated"', () => {
    const { el } = render({
      ...closing,
      byMethod: [
        {
          source: 'BILLING',
          method: 'MOBILE_MONEY',
          operator: 'ORANGE_MONEY',
          count: 2,
          amount: 3000,
        },
        {
          source: 'BILLING',
          method: 'MOBILE_MONEY',
          operator: 'MOOV_MONEY',
          count: 1,
          amount: 500,
        },
        { source: 'BILLING', method: 'MOBILE_MONEY', operator: null, count: 1, amount: 700 },
      ],
    });
    const operators = Array.from(
      el.querySelectorAll('[data-testid="cash-closing-operator"]'),
      (n) => n.textContent?.trim(),
    );
    expect(operators).toEqual([
      '— MOBILE_MONEY.OPERATOR.ORANGE_MONEY',
      '— MOBILE_MONEY.OPERATOR.MOOV_MONEY',
      '— MOBILE_MONEY.OPERATOR.NOT_STATED',
    ]);
  });

  it('says so when nothing was received', () => {
    const { el } = render({ ...closing, entries: [], byMethod: [], receivedCount: 0 });
    expect(el.querySelector('[data-testid="cash-closing-empty"]')).not.toBeNull();
  });
});
