import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';
import { EMPTY, of, Subject, throwError } from 'rxjs';

import { WatchFinding, WatchOverview } from '../../services/watch.model';
import { WatchService } from '../../services/watch.service';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { ToastService } from '../../core/toast.service';
import { WATCH_REFRESH_MS, WatchComponent } from './watch';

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
  let confirm: jasmine.SpyObj<ConfirmService>;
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
    confirm = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['error']);
    TestBed.configureTestingModule({
      imports: [WatchComponent, TranslateModule.forRoot()],
      providers: [
        { provide: WatchService, useValue: service },
        { provide: ConfirmService, useValue: confirm },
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
  });

  it('marks an issue as fixed only after the question is confirmed', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    service.resolve.and.returnValue(of(finding({ status: 'RESOLVED' })));
    open();

    confirm.ask.and.resolveTo(false);
    void fixture.componentInstance.resolve(finding());
    tick();
    expect(service.resolve).not.toHaveBeenCalled();

    confirm.ask.and.resolveTo(true);
    void fixture.componentInstance.resolve(finding());
    tick();
    expect(service.resolve).toHaveBeenCalledOnceWith('f-1');
    fixture.destroy();
  }));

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
    confirm.ask.and.resolveTo(false);
    open();

    void fixture.componentInstance.resolve(finding());
    void fixture.componentInstance.resolve(finding({ referenceId: null, route: '/invoices' }));
    tick();

    expect(confirm.ask.calls.allArgs().map(([question]) => question.messageKey)).toEqual([
      'WATCH.RESOLVE_RECORD_MESSAGE',
      'WATCH.RESOLVE_MESSAGE',
    ]);
    fixture.destroy();
  }));

  it('drops an answer asked for before the issue was marked as fixed', fakeAsync(() => {
    service.overview.and.returnValue(of(overview()));
    service.resolve.and.returnValue(of(finding({ status: 'RESOLVED' })));
    confirm.ask.and.resolveTo(true);
    open();
    const late = new Subject<WatchOverview>();
    service.overview.and.returnValue(late);
    tick(WATCH_REFRESH_MS);

    service.overview.and.returnValue(of(overview({ findings: [] })));
    void fixture.componentInstance.resolve(finding());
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
});
