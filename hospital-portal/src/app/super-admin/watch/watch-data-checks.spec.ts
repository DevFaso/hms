import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';

import { WatchDataCheckState, WatchFunctionState } from '../../services/watch.model';
import { WatchDataChecksComponent } from './watch-data-checks';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const check = (overrides: Partial<WatchDataCheckState> = {}): WatchDataCheckState => ({
  check: 'INVOICE_TOTAL_NOT_ITS_LINES',
  agent: 'BILLING',
  state: 'CLEAN',
  ranAt: '2026-12-24T10:00:00',
  found: 0,
  more: false,
  hospitals: [],
  ...overrides,
});

const found = (overrides: Partial<WatchDataCheckState> = {}): WatchDataCheckState =>
  check({
    state: 'FOUND',
    found: 3,
    hospitals: [
      { hospitalId: 'h-1', count: 2, recordIds: ['i-1', 'i-2'] },
      { hospitalId: 'h-2', count: 1, recordIds: ['i-3'] },
    ],
    ...overrides,
  });

describe('WatchDataChecksComponent', () => {
  let fixture: ComponentFixture<WatchDataChecksComponent>;

  function show(checks: WatchDataCheckState[], functions: WatchFunctionState[] = []): HTMLElement {
    fixture = TestBed.createComponent(WatchDataChecksComponent);
    fixture.componentRef.setInput('checks', checks);
    fixture.componentRef.setInput('functions', functions);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  const card = (el: HTMLElement, agent: string): HTMLElement =>
    el.querySelector<HTMLElement>(`[data-testid="data-card-${agent}"]`)!;
  const summary = (el: HTMLElement, agent: string): string =>
    card(el, agent).querySelector('[data-testid="summary"]')!.textContent!.trim();

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [WatchDataChecksComponent, TranslateTestingModule.forRoot()],
    });
  });

  it('says what each agent checks, one card per agent', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      WATCH: {
        DATA_CHECK: {
          INVOICE_TOTAL_NOT_ITS_LINES: 'Le total est la somme des lignes.',
          INVOICE_REFUNDED_ABOVE_RECEIVED: 'Jamais plus remboursé que reçu.',
          MESSAGE_NOT_SENT: 'Aucun message en attente.',
        },
      },
    });
    translate.use('fr');
    const el = show([
      check(),
      check({ check: 'INVOICE_REFUNDED_ABOVE_RECEIVED' }),
      check({ check: 'MESSAGE_NOT_SENT', agent: 'MESSAGES' }),
    ]);

    expect(el.querySelectorAll('.card').length).toBe(2);
    const billing = card(el, 'BILLING');
    expect(billing.querySelectorAll('li[data-state]').length).toBe(2);
    expect(Array.from(billing.querySelectorAll('.what')).map((what) => what.textContent)).toEqual([
      'Le total est la somme des lignes.',
      'Jamais plus remboursé que reçu.',
    ]);
    expect(card(el, 'MESSAGES').querySelector('.what')!.textContent).toBe(
      'Aucun message en attente.',
    );
  });

  it('says all fine only when every check of the agent ran and found nothing', () => {
    const el = show([check(), check({ check: 'INVOICE_REFUNDED_ABOVE_RECEIVED' })]);

    expect(card(el, 'BILLING').dataset['summary']).toBe('CLEAN');
    expect(summary(el, 'BILLING')).toBe('WATCH.DATA.SUMMARY.CLEAN');
    expect(el.querySelector('.ids')).toBeNull();
  });

  it('says that requests succeed but a data check found records, with their ids by hospital', () => {
    const el = show(
      [found(), check({ check: 'INVOICE_REFUNDED_ABOVE_RECEIVED' })],
      [{ agent: 'BILLING', function: 'INVOICES', state: 'WORKING', usesToday: 9 }],
    );

    expect(card(el, 'BILLING').dataset['summary']).toBe('FOUND');
    expect(summary(el, 'BILLING')).toBe('WATCH.DATA.SUMMARY.FOUND');
    const row = el.querySelector<HTMLElement>(
      '[data-testid="data-check-INVOICE_TOTAL_NOT_ITS_LINES"]',
    )!;
    expect(row.dataset['state']).toBe('FOUND');
    const hospitals = row.querySelectorAll('.hospital');
    expect(hospitals.length).toBe(2);
    expect(hospitals[0].textContent).toContain('h-1');
    expect(
      Array.from(hospitals[0].querySelectorAll('.ids code')).map((id) => id.textContent),
    ).toEqual(['i-1', 'i-2']);
    expect(hospitals[1].textContent).toContain('i-3');
    expect(row.querySelector('[data-testid="more"]')).toBeNull();
    // The check beside it found nothing and says so on its own line.
    expect(
      el.querySelector<HTMLElement>('[data-testid="data-check-INVOICE_REFUNDED_ABOVE_RECEIVED"]')!
        .dataset['state'],
    ).toBe('CLEAN');
  });

  it('does not say that requests succeed when the agent also has a request issue', () => {
    const el = show(
      [found()],
      [{ agent: 'BILLING', function: 'CASH_DESK', state: 'ISSUE', usesToday: 4 }],
    );

    expect(summary(el, 'BILLING')).toBe('WATCH.DATA.SUMMARY.FOUND_TOO');
  });

  it('does not say that requests succeed for an agent nobody used today', () => {
    const el = show(
      [found()],
      [{ agent: 'BILLING', function: 'INVOICES', state: 'NOT_USED', usesToday: 0 }],
    );

    expect(summary(el, 'BILLING')).toBe('WATCH.DATA.SUMMARY.FOUND_TOO');
  });

  it('does not say that requests succeed for an agent that follows no request', () => {
    const el = show(
      [found({ check: 'MESSAGE_NOT_SENT', agent: 'MESSAGES' })],
      [{ agent: 'BILLING', function: 'INVOICES', state: 'WORKING', usesToday: 9 }],
    );

    expect(summary(el, 'MESSAGES')).toBe('WATCH.DATA.SUMMARY.FOUND_TOO');
  });

  it('adds up what several checks found', () => {
    const el = show([
      found(),
      found({
        check: 'INVOICE_REFUNDED_ABOVE_RECEIVED',
        found: 1,
        hospitals: [{ hospitalId: null, count: 1, recordIds: ['i-9'] }],
      }),
    ]);

    expect(fixture.componentInstance.cards()[0].found).toBe('4');
    expect(el.querySelector('[data-testid="more"]')).toBeNull();
    expect(el.textContent).toContain('WATCH.DATA.NO_HOSPITAL');
  });

  it('counts an invoice that breaks both billing rules as one wrong record', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      WATCH: { DATA: { SUMMARY: { FOUND_TOO: 'Trouvés : {{ count }}.' } } },
    });
    translate.use('fr');
    const el = show([
      found({ found: 1, hospitals: [{ hospitalId: 'h-1', count: 1, recordIds: ['i-1'] }] }),
      found({
        check: 'INVOICE_REFUNDED_ABOVE_RECEIVED',
        found: 2,
        hospitals: [{ hospitalId: 'h-1', count: 2, recordIds: ['i-1', 'i-2'] }],
      }),
    ]);

    expect(summary(el, 'BILLING')).toBe('Trouvés : 2.');
    // Each rule still lists what it found.
    const counts = Array.from(el.querySelectorAll('[data-testid="count"]')).map(
      (count) => count.textContent,
    );
    expect(counts).toEqual(['1', '2']);
  });

  it('shows 50+ and never a bare 50 when a check has more records than it lists', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      WATCH: { DATA: { SUMMARY: { FOUND_TOO: 'Trouvés : {{ count }}.' } } },
    });
    translate.use('fr');
    const fifty = Array.from({ length: 50 }, (_, place) => `i-${place}`);
    const el = show([
      found({
        found: 50,
        more: true,
        hospitals: [{ hospitalId: 'h-1', count: 50, recordIds: fifty }],
      }),
      found({
        check: 'INVOICE_REFUNDED_ABOVE_RECEIVED',
        found: 1,
        hospitals: [{ hospitalId: 'h-1', count: 1, recordIds: ['i-other'] }],
      }),
    ]);

    expect(summary(el, 'BILLING')).toBe('Trouvés : 51+.');
    const counts = Array.from(el.querySelectorAll('[data-testid="count"]')).map(
      (count) => count.textContent,
    );
    expect(counts).toEqual(['50+', '1']);
    expect(el.querySelectorAll('[data-testid="more"]').length).toBe(1);
  });

  it('lists records for information with their ids and never counts them as wrong', () => {
    const el = show([
      check({ check: 'STOCK_BELOW_ZERO', agent: 'PHARMACY' }),
      check({
        check: 'MEDICINE_WITHOUT_STRENGTH',
        agent: 'PHARMACY',
        state: 'NOTED',
        found: 2,
        hospitals: [{ hospitalId: null, count: 2, recordIds: ['m-1', 'm-2'] }],
      }),
    ]);

    expect(card(el, 'PHARMACY').dataset['summary']).toBe('CLEAN');
    expect(summary(el, 'PHARMACY')).toBe('WATCH.DATA.SUMMARY.CLEAN_NOTED');
    expect(fixture.componentInstance.cards()[0].found).toBe('0');
    const row = el.querySelector<HTMLElement>(
      '[data-testid="data-check-MEDICINE_WITHOUT_STRENGTH"]',
    )!;
    expect(row.dataset['state']).toBe('NOTED');
    expect(row.querySelector('[data-testid="count"]')!.textContent).toBe('2');
    expect(Array.from(row.querySelectorAll('.ids code')).map((id) => id.textContent)).toEqual([
      'm-1',
      'm-2',
    ]);
  });

  it('counts only the wrong records of an agent that also lists some for information', () => {
    const el = show([
      found({
        check: 'STOCK_BELOW_ZERO',
        agent: 'PHARMACY',
        found: 1,
        hospitals: [{ hospitalId: 'h-1', count: 1, recordIds: ['s-1'] }],
      }),
      check({
        check: 'MEDICINE_WITHOUT_STRENGTH',
        agent: 'PHARMACY',
        state: 'NOTED',
        found: 50,
        more: true,
        hospitals: [{ hospitalId: null, count: 2, recordIds: ['m-1', 'm-2'] }],
      }),
    ]);

    expect(card(el, 'PHARMACY').dataset['summary']).toBe('FOUND');
    expect(fixture.componentInstance.cards()[0].found).toBe('1');
  });

  it('does not let a list for information hide a check that did not run', () => {
    const el = show([
      check({ check: 'STOCK_BELOW_ZERO', agent: 'PHARMACY', state: 'FAILED' }),
      check({ check: 'MEDICINE_WITHOUT_STRENGTH', agent: 'PHARMACY', state: 'NOTED', found: 1 }),
    ]);

    expect(card(el, 'PHARMACY').dataset['summary']).toBe('NOT_RUN');
    expect(summary(el, 'PHARMACY')).toBe('WATCH.DATA.SUMMARY.NOT_RUN');
  });

  it('never shows a check of something switched off on this server as all fine', () => {
    const el = show([
      check({ check: 'MESSAGE_NOT_SENT', agent: 'MESSAGES', state: 'OFF', ranAt: null }),
    ]);

    expect(card(el, 'MESSAGES').dataset['summary']).toBe('NOT_RUN');
    expect(card(el, 'MESSAGES').querySelector('.result b')!.textContent).toBe('OFF');
    expect(el.querySelector('.ids')).toBeNull();
  });

  it('never shows a check that did not run, or could not, as all fine', () => {
    const el = show([
      check({ state: 'NOT_RUN', ranAt: null }),
      check({ check: 'INVOICE_REFUNDED_ABOVE_RECEIVED' }),
      check({ check: 'STOCK_BELOW_ZERO', agent: 'PHARMACY', state: 'FAILED' }),
    ]);

    expect(card(el, 'BILLING').dataset['summary']).toBe('NOT_RUN');
    expect(summary(el, 'BILLING')).toBe('WATCH.DATA.SUMMARY.NOT_RUN');
    expect(
      el.querySelector('[data-testid="data-check-INVOICE_TOTAL_NOT_ITS_LINES"] .result b')!
        .textContent,
    ).toBe('NOT_RUN');
    expect(card(el, 'PHARMACY').dataset['summary']).toBe('NOT_RUN');
    expect(card(el, 'PHARMACY').querySelector('.result b')!.textContent).toBe('FAILED');
  });

  it('puts records found before a check that did not run', () => {
    const el = show([
      found(),
      check({ check: 'INVOICE_REFUNDED_ABOVE_RECEIVED', state: 'NOT_RUN' }),
    ]);

    expect(card(el, 'BILLING').dataset['summary']).toBe('FOUND');
  });
});
