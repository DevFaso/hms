import { TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';
import { of } from 'rxjs';

import { CashClosingComponent } from './cash-closing.component';
import { BillingService, CashClosing } from '../../services/billing.service';

/** QA D1059: the cashier's daily cash closing. */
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
      imports: [CashClosingComponent, TranslateModule.forRoot()],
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

  it('clearing a historical date goes back to today and reloads, shown in the field (R100 review)', async () => {
    const { fixture, billing, el } = render(closing);
    const input = el.querySelector<HTMLInputElement>('input[data-date-field]')!;
    const type = async (text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      await fixture.whenStable();
    };
    await type('28/10/2026');
    expect(fixture.componentInstance.date()).toBe('2026-10-28');
    await type('');
    const today = fixture.componentInstance.maxDate;
    expect(fixture.componentInstance.date()).toBe(today);
    expect(billing.getCashClosing).toHaveBeenCalledWith(today);
    fixture.detectChanges();
    await fixture.whenStable();
    expect(input.value).not.toBe('');
  });

  it('clearing the box while the till is already on today writes today back into the box', async () => {
    const { fixture, billing, el } = render(closing);
    fixture.detectChanges();
    await fixture.whenStable();
    const input = el.querySelector<HTMLInputElement>('input[data-date-field]')!;
    const shown = input.value;
    expect(shown).not.toBe('');
    const before = billing.getCashClosing.calls.count();
    input.value = '';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(fixture.componentInstance.date()).toBe(fixture.componentInstance.maxDate);
    expect(input.value).toBe(shown);
    expect(billing.getCashClosing.calls.count()).toBe(before + 1);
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
