import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of, throwError } from 'rxjs';
import {
  MAX_PERIOD_DAYS,
  StockConsumptionComponent,
  csvCell,
  periodDays,
} from './stock-consumption';
import { LocalDayService, shiftDay } from '../shared/local-day.service';
import { localDateString } from '../shared/date-utils';
import { crossMidnight, pinCalendar } from '../testing/local-day-clock';
import { clearTypeThenLeaveEmpty } from '../testing/day-picker-clear';
import { StockConsumptionReport, StockCountService } from '../services/stock-count.service';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const report: StockConsumptionReport = {
  from: '2026-10-29',
  to: '2026-11-27',
  items: [
    {
      inventoryItemId: 'i-1',
      medicationName: 'Amoxicilline 500 mg',
      form: 'CAPSULE',
      unit: 'gélule',
      issuedQuantity: 51,
      returnedQuantity: 3,
      unitHistoryComparable: true,
      sourceMovements: 9,
    },
    {
      inventoryItemId: 'i-1',
      medicationName: 'Amoxicilline 500 mg',
      form: 'CAPSULE',
      unit: null,
      issuedQuantity: 14,
      returnedQuantity: 0,
      unitHistoryComparable: false,
      sourceMovements: 4,
    },
    {
      inventoryItemId: 'i-2',
      medicationName: 'Métronidazole 250 mg',
      unit: 'comprimé',
      issuedQuantity: 1,
      returnedQuantity: 0,
      unitHistoryComparable: true,
      sourceMovements: 1,
    },
  ],
};

/** QA D4183 (r81): the consumption report had no screen; QA D4192: old movements were a blank line. */
describe('StockConsumptionComponent (QA D4183, D4192)', () => {
  let api: jasmine.SpyObj<StockCountService>;
  let toast: jasmine.SpyObj<ToastService>;
  let fixture: ComponentFixture<StockConsumptionComponent>;
  let el: HTMLElement;

  function render(): StockConsumptionComponent {
    api = jasmine.createSpyObj<StockCountService>('StockCountService', ['stores', 'consumption']);
    api.stores.and.returnValue(of([{ pharmacyId: 'p-1', pharmacyName: 'Pharmacie principale' }]));
    api.consumption.and.returnValue(of(report));
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      imports: [StockConsumptionComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: StockCountService, useValue: api },
        { provide: ToastService, useValue: toast },
      ],
    });
    fixture = TestBed.createComponent(StockConsumptionComponent);
    fixture.detectChanges();
    el = fixture.nativeElement as HTMLElement;
    return fixture.componentInstance;
  }

  it('review of #1687: only « Au » moved to the first day (a one-day report), the period stays whole past midnight', () => {
    pinCalendar('2026-12-15', 23);
    try {
      const c = render();
      expect(c.from).toBe('2026-11-16');
      c.to = c.from;
      const reads = api.consumption.calls.count();
      crossMidnight();
      TestBed.inject(LocalDayService).refresh();
      TestBed.tick();
      expect(c.from).toBe('2026-11-16');
      expect(c.to).toBe('2026-11-16');
      expect(api.consumption.calls.count()).toBe(reads);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('day change: the untouched period moves at midnight, both ends, and is read once', async () => {
    pinCalendar('2026-12-15', 23);
    try {
      const c = render();
      const reads = api.consumption.calls.count();
      crossMidnight();
      TestBed.inject(LocalDayService).refresh();
      TestBed.tick();
      await Promise.resolve();
      expect(c.from).toBe('2026-11-17');
      expect(c.to).toBe('2026-12-16');
      expect(api.consumption.calls.count()).toBe(reads + 1);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('QA R101-18: an emptied bound reads nothing; typed or left empty, the report is read once', async () => {
    const c = render();
    const to = el.querySelector<HTMLInputElement>('#consumptionTo')!;
    const day = await clearTypeThenLeaveEmpty(fixture, to, () => api.consumption.calls.count());
    const asked = api.consumption.calls.allArgs().map((args) => args[2]);
    expect(asked.slice(-2)).toEqual([day, c.defaultTo]);
    expect(c.to).toBe(c.defaultTo);
  });

  /** A period other than the default is on screen; one bound is emptied and left. Returns the reads it cost. */
  async function clearBoundOfPeriod(
    id: string,
    from: string,
    to: string,
  ): Promise<{
    c: StockConsumptionComponent;
    reads: number;
  }> {
    const c = render();
    c.from = from;
    c.to = to;
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    await fixture.whenStable();
    const before = api.consumption.calls.count();
    const input = el.querySelector<HTMLInputElement>(id)!;
    input.value = '';
    input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
    fixture.detectChanges();
    input.dispatchEvent(new Event('blur'));
    fixture.detectChanges();
    await fixture.whenStable();
    return { c, reads: api.consumption.calls.count() - before };
  }

  /** A whole month ending `days` days before the default start (29 days ago), whatever day the spec runs on. */
  function olderMonth(days: number): { from: string; to: string } {
    const to = shiftDay(localDateString(), -29 - days);
    return { from: shiftDay(to, -30), to };
  }

  it('review of #1670: the start of an older period, emptied and left, never lands after the end', async () => {
    // r101 follow-up: the period is taken from the default start, not written for one month of the year.
    const { from, to } = olderMonth(31);
    const { c, reads } = await clearBoundOfPeriod('#consumptionFrom', from, to);
    // The default start (29 days ago) is after the end: the start goes back to the day it held.
    expect(c.from).toBe(from);
    expect(c.to).toBe(to);
    expect(reads).toBe(1);
    expect(api.consumption.calls.mostRecent().args).toEqual(['p-1', from, to]);
  });

  it("r101 follow-up: the end of a month over a year back, emptied and left, keeps its day: today would stretch the period past the server's year", async () => {
    const { from, to } = olderMonth(400);
    const { c, reads } = await clearBoundOfPeriod('#consumptionTo', from, to);
    expect(periodDays(from, c.defaultTo)).toBeGreaterThan(MAX_PERIOD_DAYS);
    expect(c.from).toBe(from);
    expect(c.to).toBe(to);
    expect(reads).toBe(1);
    expect(api.consumption.calls.mostRecent().args).toEqual(['p-1', from, to]);
  });

  it('r101 follow-up: the start, emptied and left, keeps its day when the default start would make the period longer than a year', async () => {
    // QA R105-06: a period the server reads (at most a year), which the default start (29 days
    // ago) would stretch past a year.
    const from = shiftDay(localDateString(), 1);
    const to = shiftDay(localDateString(), 360);
    const { c, reads } = await clearBoundOfPeriod('#consumptionFrom', from, to);
    expect(periodDays(c.defaultFrom, to)).toBeGreaterThan(MAX_PERIOD_DAYS);
    expect(c.from).toBe(from);
    expect(c.to).toBe(to);
    expect(reads).toBe(1);
  });

  it("r101 review: a store picked while a bound shows a refused day reads nothing, and the other store's report goes", async () => {
    const c = render();
    api.stores.and.returnValue(
      of([
        { pharmacyId: 'p-1', pharmacyName: 'Pharmacie principale' },
        { pharmacyId: 'p-2', pharmacyName: 'Pharmacie annexe' },
      ]),
    );
    c.stores.set([
      { pharmacyId: 'p-1', pharmacyName: 'Pharmacie principale' },
      { pharmacyId: 'p-2', pharmacyName: 'Pharmacie annexe' },
    ]);
    // A read of store A still in flight when the store changes.
    const pending = new Subject<StockConsumptionReport>();
    api.consumption.and.returnValue(pending);
    c.load();
    expect(c.report()).not.toBeNull();
    const from = el.querySelector<HTMLInputElement>('#consumptionFrom')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const before = api.consumption.calls.count();
    c.selectedStoreId = 'p-2';
    c.load();
    fixture.detectChanges();
    expect(api.consumption.calls.count()).toBe(before);
    expect(c.report()).toBeNull();
    expect(c.loading()).toBeFalse();
    // Store A's late answer is dropped: nothing of A is ever shown under B's name.
    pending.next(report);
    expect(c.report()).toBeNull();
    expect(el.querySelector('[data-testid="consumption-row"]')).toBeNull();
    expect(from.getAttribute('aria-invalid')).toBe('true');
  });

  it('r101 review: a report opened just after midnight, the clock built before it, ends on the new day', () => {
    render();
    jasmine.clock().install();
    try {
      const tomorrow = crossMidnight();
      const late = TestBed.createComponent(StockConsumptionComponent);
      late.detectChanges();
      expect(late.componentInstance.to).toBe(tomorrow);
      expect(late.componentInstance.from).toBe(shiftDay(tomorrow, -29));
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('r101 review: a refused read says the period is to be corrected, not that nothing was issued, and a bound put back as it was reads again', async () => {
    const c = render();
    c.stores.set([
      { pharmacyId: 'p-1', pharmacyName: 'Pharmacie principale' },
      { pharmacyId: 'p-2', pharmacyName: 'Pharmacie annexe' },
    ]);
    // The page's first write into its fields (NgModel's, asynchronous) has settled.
    await fixture.whenStable();
    fixture.detectChanges();
    const from = el.querySelector<HTMLInputElement>('#consumptionFrom')!;
    const type = (text: string) => {
      from.value = text;
      from.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    // A start the reader typed (so the field remembers it as its last emitted day), inside the period.
    const startIso = shiftDay(c.to, -5);
    const start = startIso.split('-').reverse().join('/');
    type(start);
    expect(c.from).toBe(startIso);
    type('31/02/2026');
    c.selectedStoreId = 'p-2';
    c.load();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(c.refused()).toBeTrue();
    expect(el.querySelector('[data-testid="consumption-refused"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="consumption-empty"]')).toBeNull();
    // Put back exactly as it was: no model change is emitted, the field's own change still reads.
    const before = api.consumption.calls.count();
    type(start);
    expect(api.consumption.calls.count()).toBe(before);
    from.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(api.consumption.calls.count()).toBe(before + 1);
    expect(api.consumption.calls.mostRecent().args).toEqual(['p-2', startIso, c.to]);
    expect(c.refused()).toBeFalse();
    expect(el.querySelector('[data-testid="consumption-refused"]')).toBeNull();
  });

  it('QA R105-06: « Au » more than a year after « Du » is refused on the field and nothing is read', () => {
    const c = render();
    fixture.detectChanges();
    const from = el.querySelector<HTMLInputElement>('#consumptionFrom')!;
    const to = el.querySelector<HTMLInputElement>('#consumptionTo')!;
    // The page's own period (the last 30 days): « Au » may be at most a year after « Du ».
    expect(to.getAttribute('max')).toBe(shiftDay(c.from, MAX_PERIOD_DAYS));
    expect(from.getAttribute('min')).toBe(shiftDay(c.to, -MAX_PERIOD_DAYS));

    const before = api.consumption.calls.count();
    const late = shiftDay(c.from, MAX_PERIOD_DAYS + 1);
    to.value = late.split('-').reverse().join('/');
    to.dispatchEvent(new Event('input'));
    to.dispatchEvent(new Event('blur'));
    fixture.detectChanges();
    expect(to.getAttribute('aria-invalid')).toBe('true');
    c.load();
    expect(api.consumption.calls.count()).toBe(before);

    // A year to the day (366 days, both ends counted) is the longest the server reads: accepted.
    const last = shiftDay(c.from, MAX_PERIOD_DAYS);
    to.value = last.split('-').reverse().join('/');
    to.dispatchEvent(new Event('input'));
    to.dispatchEvent(new Event('blur'));
    fixture.detectChanges();
    expect(to.getAttribute('aria-invalid')).not.toBe('true');
    expect(c.to).toBe(last);
    expect(periodDays(c.from, c.to)).toBe(MAX_PERIOD_DAYS);
  });

  it('counts the days of a period as the server does, reversed ones negative', () => {
    expect(periodDays('2026-01-01', '2026-01-01')).toBe(0);
    expect(periodDays('2025-12-15', '2026-12-15')).toBe(365);
    expect(periodDays('2026-03-29', '2026-03-30')).toBe(1);
    expect(periodDays('2026-02-01', '2026-01-31')).toBe(-1);
  });

  it('r101 follow-up: « Réessayer » outside the fields never reads a period while a bound shows a day the field refuses', async () => {
    const c = render();
    api.consumption.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500, error: {} })),
    );
    c.load();
    fixture.detectChanges();
    await fixture.whenStable();
    const from = el.querySelector<HTMLInputElement>('#consumptionFrom')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const before = api.consumption.calls.count();
    el.querySelector<HTMLButtonElement>('[data-testid="consumption-error"] button')!.click();
    fixture.detectChanges();
    expect(api.consumption.calls.count()).toBe(before);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    // Review of 56976c7: the server's error gives way to the correction notice (nothing was asked).
    expect(el.querySelector('[data-testid="consumption-error"]')).toBeNull();
    expect(el.querySelector('[data-testid="consumption-refused"]')).not.toBeNull();
  });

  it('review of #1670: the end of a later period, emptied and left, never lands before the start', async () => {
    const { c, reads } = await clearBoundOfPeriod('#consumptionTo', '2099-01-01', '2099-01-31');
    // The default end (today) is before 01/01/2099: the end goes back to the day it held.
    expect(c.from).toBe('2099-01-01');
    expect(c.to).toBe('2099-01-31');
    expect(reads).toBe(1);
    expect(api.consumption.calls.mostRecent().args).toEqual(['p-1', '2099-01-01', '2099-01-31']);
  });

  it('reads the last thirty days of the first store, and lists each medicine with its unit', () => {
    const c = render();
    expect(api.consumption).toHaveBeenCalledOnceWith('p-1', c.from, c.to);
    const days = (Date.parse(c.to) - Date.parse(c.from)) / 86_400_000;
    expect(days).toBe(29);
    const rows = Array.from(el.querySelectorAll('[data-testid="consumption-row"]')).map(
      (row) => row.textContent ?? '',
    );
    expect(rows.length).toBe(3);
    expect(rows[0]).toContain('Amoxicilline 500 mg');
    expect(rows[0]).toContain('51 gélules');
    expect(rows[0]).toContain('48 gélules');
    // One tablet stays in the singular.
    expect(rows[2]).toContain('1 comprimé');
    expect(rows[2]).not.toContain('1 comprimés');
  });

  it('QA D4192: movements older than the unit snapshot show their quantities and say the unit was not recorded', () => {
    render();
    const old = el.querySelectorAll('[data-testid="consumption-row"]')[1];
    expect(old.querySelector('[data-testid="consumption-unit-unknown"]')).not.toBeNull();
    const cells = Array.from(old.querySelectorAll('td')).map((cell) => cell.textContent!.trim());
    expect(cells).toEqual(['14', '0', '14', '4']);
  });

  it('filters by medicine, and reads again when the store or the period changes', () => {
    const c = render();
    c.search = 'métro';
    expect(c.visible().map((line) => line.medicationName)).toEqual(['Métronidazole 250 mg']);
    c.from = '2026-11-01';
    c.load();
    expect(api.consumption).toHaveBeenCalledWith('p-1', '2026-11-01', c.to);
  });

  it('shows the server’s refusal of a period it does not take', () => {
    const c = render();
    api.consumption.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: 'Choisissez une période valide de 366 jours au maximum.' },
          }),
      ),
    );
    c.from = '2020-01-01';
    c.load();
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="consumption-error"]')!.textContent).toContain(
      'Choisissez une période valide de 366 jours au maximum.',
    );
  });

  it('exports what is shown as a CSV file a spreadsheet opens, old movements labelled', async () => {
    const c = render();
    let saved: Blob | undefined;
    spyOn(URL, 'createObjectURL').and.callFake((blob: Blob | MediaSource) => {
      saved = blob as Blob;
      return 'blob:x';
    });
    spyOn(URL, 'revokeObjectURL');
    spyOn(HTMLAnchorElement.prototype, 'click');
    c.exportCsv();
    const bytes = new Uint8Array(await saved!.arrayBuffer());
    // The UTF-8 mark comes first: the accents are read by a spreadsheet.
    expect(Array.from(bytes.slice(0, 3))).toEqual([0xef, 0xbb, 0xbf]);
    const text = new TextDecoder().decode(bytes);
    expect(text).toContain('Pharmacie principale');
    expect(text).toContain('Amoxicilline 500 mg;PHARMACY.FORM_OPTION.CAPSULE;gélule;51;3;48;9');
    expect(text).toContain('STOCK_CONSUMPTION.UNIT_NOT_RECORDED;14;0;14;4');
  });

  it('quotes a CSV cell that holds a separator and never lets a cell start a formula', () => {
    expect(csvCell('a;b')).toBe('"a;b"');
    expect(csvCell('dit "x"')).toBe('"dit ""x"""');
    expect(csvCell('=SOMME(A1)')).toBe("'=SOMME(A1)");
    expect(csvCell(-4)).toBe('-4');
    expect(csvCell(null)).toBe('');
  });
});
