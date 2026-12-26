import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { EMPTY, of, Subject, throwError } from 'rxjs';

import { WatchFinding, WatchOverview } from '../../services/watch.model';
import { WatchService } from '../../services/watch.service';
import { ToastService } from '../../core/toast.service';
import { WATCH_BEAT_MS, WATCH_REFRESH_MS, WatchComponent } from './watch';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const finding = (overrides: Partial<WatchFinding> = {}): WatchFinding => ({
  id: 'f-1',
  findingNumber: 1,
  agent: 'BILLING',
  function: 'CASH_DESK',
  rule: 'DUPLICATE_PAYMENT',
  severity: 'CRITICAL',
  status: 'CONFIRMED',
  httpMethod: null,
  route: null,
  responseCode: null,
  referenceId: 'p-1',
  occurrences: 1,
  checks: 1,
  firstSeenAt: '2026-12-22T10:00:00',
  lastSeenAt: '2026-12-22T10:00:00',
  decidedAt: '2026-12-22T10:01:00',
  fixedInPullRequest: null,
  ...overrides,
});

const overview = (overrides: Partial<WatchOverview> = {}): WatchOverview => ({
  enabled: true,
  since: '2026-12-22T08:00:00',
  functions: [
    { agent: 'PHARMACY', function: 'DISPENSING', state: 'WORKING', usesToday: 12 },
    { agent: 'PHARMACY', function: 'STOCK', state: 'NOT_USED', usesToday: 0 },
    { agent: 'PHARMACY', function: 'PHARMACY_SALES', state: 'WORKING', usesToday: 3 },
    { agent: 'BILLING', function: 'INVOICES', state: 'CHECKING', usesToday: 9 },
    { agent: 'BILLING', function: 'CASH_DESK', state: 'ISSUE', usesToday: 4 },
    { agent: 'BILLING', function: 'INSURER_CLAIMS', state: 'NOT_USED', usesToday: 0 },
  ],
  findings: [
    finding({
      id: 'f-2',
      findingNumber: 2,
      function: 'DISPENSING',
      severity: 'HIGH',
      rule: 'DISPENSE_WITHOUT_STOCK_MOVEMENT',
    }),
    finding(),
    finding({ id: 'f-3', findingNumber: null, function: 'INVOICES', status: 'CHECKING' }),
  ],
  ...overrides,
});

describe('WatchComponent', () => {
  let service: jasmine.SpyObj<WatchService>;
  let toast: jasmine.SpyObj<ToastService>;
  let fixture: ComponentFixture<WatchComponent>;

  function open(): HTMLElement {
    fixture = TestBed.createComponent(WatchComponent);
    fixture.detectChanges();
    tick();
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  beforeEach(() => {
    service = jasmine.createSpyObj<WatchService>('WatchService', [
      'overview',
      'workbook',
      'resolve',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['error']);
    TestBed.configureTestingModule({
      imports: [WatchComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: WatchService, useValue: service },
        { provide: ToastService, useValue: toast },
      ],
    });
  });

  it('shows each function with its state, and opens on the one with a confirmed issue', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    const el = open();

    expect(el.querySelectorAll('.knot').length).toBe(6);
    const cash = el.querySelector('[data-testid="knot-CASH_DESK"]')!;
    expect(cash.querySelector('.dot')!.getAttribute('data-state')).toBe('ISSUE');
    expect(cash.getAttribute('aria-pressed')).toBe('true');
    expect(fixture.componentInstance.totals().map((total) => total.count)).toEqual([2, 1, 1, 2]);
    fixture.destroy();
  }));

  it('gives a third agent its own place, with its functions around it', fakeAsync(() => {
    service.overview.and.returnValue(
      of(
        overview({
          functions: [
            ...overview().functions,
            { agent: 'PRESCRIBING', function: 'PRESCRIPTIONS', state: 'WORKING', usesToday: 5 },
            { agent: 'PRESCRIBING', function: 'REFILLS', state: 'NOT_USED', usesToday: 0 },
            { agent: 'PRESCRIBING', function: 'MEDICINE_CHECKS', state: 'ISSUE', usesToday: 2 },
          ],
          findings: [
            finding({
              id: 'f-9',
              function: 'MEDICINE_CHECKS',
              agent: 'PRESCRIBING',
              rule: 'CHECK_FAILED',
              severity: 'HIGH',
              occurrences: 1,
              httpMethod: 'CHECK',
              route: 'adult-paracetamol',
              responseCode: null,
            }),
          ],
        }),
      ),
    );
    const el = open();
    const page = fixture.componentInstance;

    expect(page.agents().map((agent) => [agent.name, agent.x])).toEqual([
      ['PHARMACY', 31],
      ['BILLING', 69],
      ['PRESCRIBING', 31],
    ]);
    const places = [...page.knots(), ...page.agents()].map((place) => `${place.x}:${place.y}`);
    expect(new Set(places).size).withContext('no two share a place').toBe(places.length);
    for (const knot of page.knots()) {
      const agent = page.agents().find((candidate) => candidate.name === knot.agent)!;
      expect(knot.to).withContext(knot.function).toEqual(agent);
      const nearest = page
        .agents()
        .filter((candidate) => candidate.x === agent.x)
        .sort((one, other) => Math.abs(knot.y - one.y) - Math.abs(knot.y - other.y))[0];
      expect(nearest.name).withContext('nearer its own agent than another').toBe(knot.agent);
    }
    expect(page.graphRows()).withContext('six functions on the fuller side').toBe(6);
    expect(el.querySelector('[data-testid="agent-PRESCRIBING"]')!.getAttribute('data-state')).toBe(
      'ISSUE',
    );
    expect(page.steps(page.overview()!.findings[0]).map((step) => step.textKey)).toEqual([
      'WATCH.RULE.CHECK_FAILED',
      'WATCH.STEP.ASK',
      'WATCH.STEP.BROKE_ONCE',
      'WATCH.STEP.CONFIRMED',
    ]);
    fixture.destroy();
  }));

  it('holds seven agents, each beside its own functions, and grows with its fuller side', fakeAsync(() => {
    const names = [
      'PHARMACY',
      'BILLING',
      'PRESCRIBING',
      'LAB',
      'STAYS',
      'BLOOD_BANK',
      'SIGN_IN',
    ] as const;
    const functions = [
      'DISPENSING',
      'STOCK',
      'PHARMACY_SALES',
      'INVOICES',
      'CASH_DESK',
      'INSURER_CLAIMS',
      'PRESCRIPTIONS',
      'REFILLS',
      'MEDICINE_CHECKS',
      'LAB_ORDERS',
      'LAB_RESULTS',
      'LAB_BENCH',
      'ADMISSIONS',
      'DISCHARGES',
      'TRANSFERS',
      'BLOOD_STOCK',
      'BLOOD_REQUESTS',
      'TRANSFUSIONS',
      'SIGNING_IN',
      'SECOND_STEP',
      'ACCOUNT_ACCESS',
    ] as const;
    service.overview.and.returnValue(
      of(
        overview({
          functions: functions.map((name, index) => ({
            agent: names[Math.floor(index / 3)],
            function: name,
            state: 'WORKING',
            usesToday: 1,
          })),
          findings: [
            finding({
              agent: 'SIGN_IN',
              function: 'SIGNING_IN',
              rule: 'LOCKOUT_BURST',
              severity: 'HIGH',
              httpMethod: 'LOCK',
              route: 'account-locks',
            }),
          ],
        }),
      ),
    );
    const el = open();
    const page = fixture.componentInstance;

    expect(el.querySelectorAll('.knot').length).toBe(21);
    expect(page.agents().map((agent) => agent.x)).toEqual([31, 69, 31, 69, 31, 69, 31]);
    const places = [...page.knots(), ...page.agents()].map((place) => `${place.x}:${place.y}`);
    expect(new Set(places).size).withContext('no two share a place').toBe(places.length);
    for (const place of [...page.knots(), ...page.agents()]) {
      expect(place.y).toBeGreaterThan(0);
      expect(place.y).toBeLessThan(100);
    }
    expect(page.graphRows()).withContext('four agents on the fuller side').toBe(12);
    expect(page.steps(page.overview()!.findings[0]).map((step) => step.textKey)).toEqual([
      'WATCH.RULE.LOCKOUT_BURST',
      'WATCH.STEP.ASK',
      'WATCH.STEP.BURST_SEEN',
      'WATCH.STEP.CONFIRMED',
    ]);
    fixture.destroy();
  }));

  it('says that everything works only of an agent whose every function was used', fakeAsync(() => {
    service.overview.and.returnValue(
      of(
        overview({
          functions: [
            { agent: 'PHARMACY', function: 'DISPENSING', state: 'WORKING', usesToday: 12 },
            { agent: 'PHARMACY', function: 'STOCK', state: 'WORKING', usesToday: 1 },
            { agent: 'BILLING', function: 'INVOICES', state: 'WORKING', usesToday: 9 },
            { agent: 'BILLING', function: 'CASH_DESK', state: 'NOT_USED', usesToday: 0 },
            { agent: 'PRESCRIBING', function: 'REFILLS', state: 'NOT_USED', usesToday: 0 },
          ],
          findings: [],
        }),
      ),
    );
    open();

    expect(
      fixture.componentInstance
        .script()
        .filter((line) => line.speaker !== 'MAIN')
        .map((line) => [line.speaker, line.textKey]),
    ).toEqual([
      ['PHARMACY', 'WATCH.STEP.ALL_GOOD'],
      ['BILLING', 'WATCH.STEP.PART_USED'],
      ['PRESCRIBING', 'WATCH.STEP.NOTHING_SEEN'],
    ]);
    fixture.destroy();
  }));

  it('shows the agents talking in turn, and stops moving when asked', fakeAsync(() => {
    service.overview.and.returnValue(
      of(
        overview({
          findings: [finding({ id: 'f-3', function: 'INVOICES', status: 'CHECKING' })],
        }),
      ),
    );
    const el = open();
    const page = fixture.componentInstance;
    page.moving.set(true);
    fixture.detectChanges();

    expect(page.script().map((line) => [line.speaker, line.textKey])).toEqual([
      ['PHARMACY', 'WATCH.STEP.PART_USED'],
      ['MAIN', 'WATCH.STEP.NOTED'],
      ['BILLING', 'WATCH.RULE.DUPLICATE_PAYMENT'],
      ['MAIN', 'WATCH.STEP.ASK'],
      ['BILLING', 'WATCH.STEP.UNDECIDED'],
    ]);
    const bubble = (): string => el.querySelector('[data-testid="bubble"]')!.textContent!;
    expect(bubble()).toContain('WATCH.STEP.PART_USED');
    expect(el.querySelectorAll('.reading').length).withContext('the functions in use').toBe(4);

    tick(WATCH_BEAT_MS * 2);
    fixture.detectChanges();
    expect(bubble()).toContain('WATCH.RULE.DUPLICATE_PAYMENT');
    expect(bubble()).withContext('names the function').toContain('INVOICES');
    expect(el.querySelector('.packet')).not.toBeNull();

    page.moving.set(false);
    fixture.detectChanges();
    tick(WATCH_BEAT_MS * 3);
    fixture.detectChanges();
    expect(bubble()).withContext('paused on the same sentence').toContain('DUPLICATE_PAYMENT');
    expect(el.querySelectorAll('.packet, .reading').length).toBe(0);
    fixture.destroy();
  }));

  it('lists only confirmed issues, the most serious first, and filters by severity', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    open();
    const page = fixture.componentInstance;

    expect(page.rows().map((row) => row.id)).toEqual(['f-1', 'f-2']);
    page.sheet.set('HIGH');
    expect(page.rows().map((row) => row.id)).toEqual(['f-2']);
    fixture.destroy();
  }));

  it('refreshes by itself, keeps the last picture when a refresh fails and says so', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    const el = open();
    service.overview.and.returnValue(throwError(() => new Error('down')));
    tick(WATCH_REFRESH_MS);
    fixture.detectChanges();

    expect(service.overview).toHaveBeenCalledTimes(2);
    expect(el.querySelector('[role="alert"]')).not.toBeNull();
    expect(el.querySelectorAll('.knot').length).toBe(6);
    fixture.destroy();
  }));

  it('says the agents are off and stops asking', fakeAsync(() => {
    service.overview.and.returnValue(of(overview({ enabled: false, functions: [], findings: [] })));
    const el = open();
    tick(WATCH_REFRESH_MS * 3);

    expect(el.querySelector('[data-testid="watch-off"]')).not.toBeNull();
    expect(service.overview).toHaveBeenCalledTimes(1);
    fixture.destroy();
  }));

  it('says a failed action counts without a repeat, and a failed read only once it repeats', () => {
    const page = TestBed.createComponent(WatchComponent).componentInstance;
    const said = (overrides: Partial<WatchFinding>) =>
      page.steps(finding({ rule: 'SERVER_ERROR', ...overrides })).map((step) => step.textKey);

    expect(said({ severity: 'HIGH', occurrences: 1 })).toContain('WATCH.STEP.FAILED_ACTION');
    expect(said({ severity: 'HIGH', occurrences: 2 })).toContain('WATCH.STEP.REPEATED');
    expect(said({ severity: 'MEDIUM', occurrences: 1 })).toContain('WATCH.STEP.REPEATED');
    expect(said({ severity: 'HIGH', rule: 'DATABASE_REFUSAL' })).toContain(
      'WATCH.STEP.FAILED_ACTION',
    );
  });

  it('marks an issue as fixed only after the question is confirmed, with the pull request typed', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    service.resolve.and.returnValue(of(finding({ status: 'RESOLVED' })));
    const el = open();
    const press = (what: string): void => {
      el.querySelector<HTMLButtonElement>(what)!.click();
      tick();
      fixture.detectChanges();
    };

    press('.data-table button');
    press('[data-testid="confirm-dialog-cancel"]');
    expect(service.resolve).not.toHaveBeenCalled();
    expect(el.querySelector('app-confirm-dialog')).toBeNull();

    press('.data-table button');
    const typed = el.querySelector<HTMLInputElement>('#watch-pull-request')!;
    const type = (text: string): string => {
      typed.value = text;
      typed.dispatchEvent(new Event('input'));
      return typed.value;
    };
    // The browser applies a limit on the field before the text is read: a pasted « PR #1790 » would lose a digit.
    expect(typed.hasAttribute('maxlength')).withContext('no limit on the field itself').toBeFalse();
    expect(type('PR #1790')).toBe('1790');
    expect(type(' #1781 ')).toBe('1781');
    for (const refused of [
      'Awa #1790',
      '1790.9',
      'PR #1790 (V771)',
      'V771 fixed by PR #1790',
      '12345678',
      '17 81',
      'PR #',
      '#',
      'pr',
    ]) {
      expect(type(refused))
        .withContext(`${refused} is refused, and nothing is read out of it`)
        .toBe('1781');
    }
    expect(type('')).withContext('no pull request').toBe('');
    expect(type('1781')).toBe('1781');
    press('[data-testid="confirm-dialog-confirm"]');
    expect(service.resolve).toHaveBeenCalledOnceWith('f-1', 1781);

    press('.data-table button');
    press('[data-testid="confirm-dialog-confirm"]');
    expect(service.resolve).toHaveBeenCalledWith('f-1', null);
    fixture.destroy();
  }));

  it('names the pull request that fixed an issue', () => {
    const page = TestBed.createComponent(WatchComponent).componentInstance;
    const last = (overrides: Partial<WatchFinding>) =>
      page.steps(finding({ status: 'RESOLVED', ...overrides })).at(-1);

    expect(last({ fixedInPullRequest: 1781 })).toEqual({
      speaker: 'MAIN',
      textKey: 'WATCH.STEP.RESOLVED_IN',
      params: { number: 1781 },
    });
    expect(last({})?.textKey).toBe('WATCH.STEP.RESOLVED');
  });

  it('puts the confirmed issues first and says how many reports it leaves out', fakeAsync(() => {
    const seen = (id: string, overrides: Partial<WatchFinding>) =>
      finding({ id, severity: 'MEDIUM', status: 'DISMISSED', ...overrides });
    service.overview.and.returnValue(
      of(
        overview({
          findings: [
            seen('old', {}),
            seen('checking', { status: 'CHECKING' }),
            seen('medium', { status: 'CONFIRMED' }),
            seen('critical', { status: 'CONFIRMED', severity: 'CRITICAL' }),
          ],
        }),
      ),
    );
    const el = open();

    expect(fixture.componentInstance.selectedFindings().map((row) => row.id)).toEqual([
      'critical',
      'medium',
      'checking',
    ]);
    expect(fixture.componentInstance.notShown()).toBe(1);
    expect(el.querySelector('[data-testid="not-shown"]')).not.toBeNull();
    fixture.destroy();
  }));

  it('asks to correct the record first, since a record is reported only once', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    const el = open();
    const question = (about: WatchFinding): string => {
      fixture.componentInstance.askFixed(about);
      fixture.detectChanges();
      return el.querySelector('.dialog-body')!.textContent!;
    };

    expect(question(finding())).toContain('WATCH.RESOLVE_RECORD_MESSAGE');
    expect(question(finding({ referenceId: null, route: '/invoices' }))).toContain(
      'WATCH.RESOLVE_MESSAGE',
    );
    fixture.destroy();
  }));

  it('drops an answer asked for before the issue was marked as fixed', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    service.resolve.and.returnValue(of(finding({ status: 'RESOLVED' })));
    open();
    const late = new Subject<WatchOverview>();
    service.overview.and.returnValue(late);
    tick(WATCH_REFRESH_MS);

    service.overview.and.returnValue(of(overview({ findings: [] })));
    fixture.componentInstance.resolve(finding());
    tick();
    late.next(overview());

    expect(fixture.componentInstance.overview()?.findings).toEqual([]);
    fixture.destroy();
  }));

  it('is ready again when a download is cancelled', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    service.workbook.and.returnValue(EMPTY);
    open();
    fixture.componentInstance.download();

    expect(fixture.componentInstance.busy()).toBeFalse();
    expect(toast.error).not.toHaveBeenCalled();
    fixture.destroy();
  }));

  it('says so when the Excel file cannot be downloaded', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    service.workbook.and.returnValue(throwError(() => new Error('down')));
    open();
    fixture.componentInstance.download();

    expect(toast.error).toHaveBeenCalled();
    expect(fixture.componentInstance.busy()).toBeFalse();
    fixture.destroy();
  }));

  it('shows the data checks, and an agent whose requests all work says what its data check found', fakeAsync(() => {
    service.overview.and.returnValue(
      of(
        overview({
          functions: [{ agent: 'LAB', function: 'LAB_BENCH', state: 'WORKING', usesToday: 2 }],
          findings: [],
          dataChecks: [
            {
              check: 'QC_ACCEPTED_AGAINST_ITS_OWN_RULE',
              agent: 'LAB',
              state: 'FOUND',
              ranAt: '2026-12-24T10:00:00',
              found: 2,
              more: false,
              hospitals: [{ hospitalId: 'h-1', count: 2, recordIds: ['q-1', 'q-2'] }],
            },
          ],
        }),
      ),
    );
    const el = open();

    expect(el.querySelector('[data-testid="data-card-LAB"]')!.textContent).toContain('q-2');
    expect(fixture.componentInstance.script().map((line) => line.textKey)).toEqual([
      'WATCH.STEP.DATA_FOUND',
      'WATCH.STEP.NOTED',
    ]);
    expect(fixture.componentInstance.script()[0].params).toEqual({ count: '2' });
    fixture.destroy();
  }));

  it('does not say that its requests succeed when nobody used the agent today, and says 50+ for a capped check', fakeAsync(() => {
    service.overview.and.returnValue(
      of(
        overview({
          functions: [{ agent: 'LAB', function: 'LAB_BENCH', state: 'NOT_USED', usesToday: 0 }],
          findings: [],
          dataChecks: [
            {
              check: 'QC_ACCEPTED_AGAINST_ITS_OWN_RULE',
              agent: 'LAB',
              state: 'FOUND',
              ranAt: '2026-12-24T10:00:00',
              found: 50,
              more: true,
              hospitals: [
                {
                  hospitalId: 'h-1',
                  count: 50,
                  recordIds: Array.from({ length: 50 }, (_, place) => `q-${place}`),
                },
              ],
            },
          ],
        }),
      ),
    );
    open();

    expect(fixture.componentInstance.script().map((line) => line.textKey)).toEqual([
      'WATCH.STEP.DATA_FOUND_ONLY',
      'WATCH.STEP.NOTED',
    ]);
    expect(fixture.componentInstance.script()[0].params).toEqual({ count: '50+' });
    fixture.destroy();
  }));

  it('shows no data check section for a server that sends none', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    const el = open();

    expect(el.querySelector('app-watch-data-checks')).toBeNull();
    fixture.destroy();
  }));
});
