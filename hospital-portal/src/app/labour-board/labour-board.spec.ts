import {
  ComponentFixture,
  TestBed,
  fakeAsync,
  tick,
  discardPeriodicTasks,
} from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Observable, Subject, of, throwError } from 'rxjs';

import {
  LABOUR_BOARD_REFRESH_SECONDS,
  LABOUR_BOARD_STALE_AFTER_SECONDS,
  LabourBoardComponent,
  boardDuration,
} from './labour-board';
import { LaborService, LabourBoard, LabourBoardRow } from '../services/labor.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const PATIENT = '11111111-2222-3333-4444-555555555555';

function isoAgo(minutes: number): string {
  return new Date(Date.now() - minutes * 60_000).toISOString().slice(0, 19);
}

function row(overrides: Partial<LabourBoardRow> = {}): LabourBoardRow {
  return {
    episodeId: 'e1',
    patientId: PATIENT,
    patientName: 'Synthetic Woman',
    admittedAt: isoAgo(125),
    entryCount: 1,
    latestObservationAt: isoAgo(20),
    fetalHeartRateBpm: 138,
    fetalHeartRateAt: isoAgo(20),
    alerts: [],
    highestSeverity: null,
    chartRestricted: false,
    ...overrides,
  };
}

function board(...rows: LabourBoardRow[]): LabourBoard {
  return { generatedAt: isoAgo(0), rows };
}

describe('boardDuration', () => {
  it('words minutes under an hour and hours and minutes after', () => {
    expect(boardDuration(0)).toEqual({
      unit: 'MINUTES',
      params: { days: 0, hours: 0, minutes: 0 },
    });
    expect(boardDuration(59)?.unit).toBe('MINUTES');
    expect(boardDuration(125)).toEqual({
      unit: 'HOURS',
      params: { days: 0, hours: 2, minutes: 5 },
    });
  });

  it('QA DF-02: counts days from a day on, never « 114 h »', () => {
    expect(boardDuration(23 * 60 + 59)?.unit).toBe('HOURS');
    expect(boardDuration(24 * 60)).toEqual({
      unit: 'DAYS',
      params: { days: 1, hours: 0, minutes: 0 },
    });
    expect(boardDuration(114 * 60 + 2)).toEqual({
      unit: 'DAYS',
      params: { days: 4, hours: 18, minutes: 2 },
    });
  });

  it('says nothing for a time that cannot be counted', () => {
    expect(boardDuration(null)).toBeNull();
    expect(boardDuration(-1)).toBeNull();
    expect(boardDuration(Number.NaN)).toBeNull();
  });
});

describe('LabourBoardComponent', () => {
  let answers: Observable<LabourBoard>[];
  let laborService: jasmine.SpyObj<LaborService>;
  let fixture: ComponentFixture<LabourBoardComponent>;

  function create(...queued: Observable<LabourBoard>[]): void {
    answers = queued;
    laborService = jasmine.createSpyObj<LaborService>('LaborService', ['board']);
    laborService.board.and.callFake(() => answers.shift() ?? of(board()));
    TestBed.configureTestingModule({
      imports: [LabourBoardComponent, TranslateTestingModule.forRoot()],
      providers: [provideRouter([]), { provide: LaborService, useValue: laborService }],
    });
    fixture = TestBed.createComponent(LabourBoardComponent);
    fixture.detectChanges();
  }

  function el(testId: string): HTMLElement | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  function all(testId: string): HTMLElement[] {
    return [...fixture.nativeElement.querySelectorAll(`[data-testid="${testId}"]`)];
  }

  function nextRefresh(): void {
    tick(LABOUR_BOARD_REFRESH_SECONDS * 1000);
    fixture.detectChanges();
  }

  it('shows each woman with her time since admission, her values and a link into her labour', fakeAsync(() => {
    create(of(board(row())));

    expect(all('labour-board-row').length).toBe(1);
    expect(el('labour-board-row')!.textContent).toContain('Synthetic Woman');
    expect(fixture.componentInstance.sinceAdmission(row())).toEqual({
      unit: 'HOURS',
      params: { days: 0, hours: 2, minutes: 5 },
    });
    expect(el('labour-board-since')).not.toBeNull();
    expect(el('labour-board-fhr')!.textContent).toContain('138');
    // Nothing measured is a dash, never a zero.
    expect(el('labour-board-dilation')!.textContent!.trim()).toBe('—');
    expect(el('labour-board-bp')!.textContent!.trim()).toBe('—');
    const link = el('labour-board-open') as HTMLAnchorElement;
    expect(link.getAttribute('href')).toBe(`/maternity?tab=labor&patientId=${PATIENT}`);
    expect(el('labour-board-updated')!.textContent).toContain('LABOUR_BOARD.LAST_UPDATED');
    expect(el('labour-board-stale')).toBeNull();
    discardPeriodicTasks();
  }));

  it('QA DF-01: every charted value shows its day with its hour, today\u2019s included', fakeAsync(() => {
    const fiveDaysAgo = isoAgo(5 * 24 * 60);
    const justNow = isoAgo(0);
    create(of(board(row({ pulseBpm: 80, pulseAt: fiveDaysAgo, fetalHeartRateAt: justNow }))));

    expect(el('labour-board-pulse')!.textContent).toContain(fiveDaysAgo.slice(0, 4));
    // Always the day: a view left open over midnight never turns into a bare hour of yesterday.
    expect(el('labour-board-fhr')!.textContent).toContain(justNow.slice(0, 4));
    discardPeriodicTasks();
  }));

  it('says each alert in words (level, kind, sentence), in the order the server gave', fakeAsync(() => {
    create(
      of(
        board(
          row({
            episodeId: 'urgent',
            highestSeverity: 'URGENT',
            alerts: [
              {
                type: 'FETAL_HEART_RATE',
                severity: 'URGENT',
                code: 'labor-fetal-bradycardia',
                message: 'Fetal heart rate 92 bpm.',
                observedAt: isoAgo(4),
              },
              {
                type: 'MATERNAL_VITALS',
                severity: 'CAUTION',
                code: 'labor-maternal-fever',
                message: 'Temperature 38.5.',
                observedAt: isoAgo(30),
              },
            ],
          }),
          row({ episodeId: 'quiet' }),
        ),
      ),
    );

    const cards = all('labour-board-row');
    expect(cards.map((card) => card.getAttribute('data-severity'))).toEqual(['URGENT', 'NONE']);
    const levels = all('labour-board-level').map((level) => level.textContent!.trim());
    expect(levels[0]).toContain('LABOUR_BOARD.LEVEL_URGENT');
    expect(levels[1]).toContain('LABOUR_BOARD.LEVEL_NONE');
    const alerts = [...el('labour-board-alerts')!.querySelectorAll('li')].map(
      (item) => item.textContent ?? '',
    );
    expect(alerts.length).toBe(2);
    expect(alerts[0]).toContain('LABOUR_BOARD.SEVERITY_URGENT');
    expect(alerts[0]).toContain('LABOR.ALERT_FETAL_HEART_RATE');
    expect(alerts[0]).toContain('Fetal heart rate 92 bpm.');
    expect(alerts[1]).toContain('LABOUR_BOARD.SEVERITY_CAUTION');
    expect(el('labour-board-summary')).not.toBeNull();
    expect(fixture.componentInstance.urgentCount()).toBe(1);
    discardPeriodicTasks();
  }));

  it('marks an observation overdue by the labour list rule, and only then', fakeAsync(() => {
    create(
      of(
        board(
          row({ episodeId: 'late', admittedAt: isoAgo(600), latestObservationAt: isoAgo(245) }),
          row({ episodeId: 'never', admittedAt: isoAgo(250), latestObservationAt: null }),
          row({ episodeId: 'recent', admittedAt: isoAgo(600), latestObservationAt: isoAgo(30) }),
        ),
      ),
    );

    const overdue = all('labour-board-row').map(
      (card) => !!card.querySelector('[data-testid="labour-board-overdue"]'),
    );
    expect(overdue).toEqual([true, true, false]);
    expect(all('labour-board-last-observation')[1].textContent).toContain(
      'LABOUR_BOARD.NOTHING_CHARTED',
    );
    discardPeriodicTasks();
  }));

  it('shows a restricted chart with who and since when only', fakeAsync(() => {
    create(of(board(row({ chartRestricted: true, fetalHeartRateBpm: null, alerts: [] }))));

    expect(el('labour-board-restricted')).not.toBeNull();
    expect(el('labour-board-restricted-note')).not.toBeNull();
    expect(el('labour-board-fhr')).toBeNull();
    expect(el('labour-board-level')).toBeNull();
    expect(el('labour-board-overdue')).toBeNull();
    expect(el('labour-board-row')!.textContent).toContain('Synthetic Woman');
    expect(el('labour-board-open')).not.toBeNull();
    discardPeriodicTasks();
  }));

  it('asks again on its own and replaces the rows', fakeAsync(() => {
    create(of(board(row())), of(board(row(), row({ episodeId: 'e2', patientName: 'Second' }))));
    expect(all('labour-board-row').length).toBe(1);

    nextRefresh();

    expect(laborService.board).toHaveBeenCalledTimes(2);
    expect(all('labour-board-row').length).toBe(2);
    expect(el('labour-board-stale')).toBeNull();
    discardPeriodicTasks();
  }));

  it('a failed refresh keeps the last rows and says they are out of date', fakeAsync(() => {
    create(
      of(board(row())),
      throwError(() => new Error('offline')),
      of(board(row())),
    );

    nextRefresh();

    const stale = el('labour-board-stale');
    expect(stale).not.toBeNull();
    expect(stale!.getAttribute('role')).toBe('alert');
    expect(stale!.textContent).toContain('LABOUR_BOARD.STALE_TITLE');
    expect(all('labour-board-row').length).toBe(1);
    expect(el('labour-board-fhr')!.textContent).toContain('138');
    expect(el('labour-board-empty')).toBeNull();

    nextRefresh();

    expect(el('labour-board-stale')).toBeNull();
    expect(all('labour-board-row').length).toBe(1);
    discardPeriodicTasks();
  }));

  it('an empty ward whose refresh fails stays « nobody at that time », marked out of date', fakeAsync(() => {
    create(
      of(board()),
      throwError(() => new Error('offline')),
    );
    expect(el('labour-board-empty')!.textContent).toContain('LABOUR_BOARD.EMPTY');

    nextRefresh();

    expect(el('labour-board-stale')).not.toBeNull();
    expect(el('labour-board-empty')!.textContent).toContain('LABOUR_BOARD.EMPTY_STALE');
    discardPeriodicTasks();
  }));

  it('a board that could not be read at all is an error with a retry, never an empty ward', fakeAsync(() => {
    create(
      throwError(() => new Error('offline')),
      of(board(row())),
    );

    expect(el('labour-board-failed')).not.toBeNull();
    expect(el('labour-board-failed')!.getAttribute('role')).toBe('alert');
    expect(el('labour-board-empty')).toBeNull();
    expect(all('labour-board-row').length).toBe(0);
    expect(el('labour-board-updated')!.textContent).toContain('LABOUR_BOARD.NOT_YET_UPDATED');

    (el('labour-board-failed')!.querySelector('button') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(el('labour-board-failed')).toBeNull();
    expect(all('labour-board-row').length).toBe(1);
    discardPeriodicTasks();
  }));

  it('an answer that is not a board is a failed refresh, not an empty ward', fakeAsync(() => {
    create(of(board(row())), of(null as unknown as LabourBoard));

    nextRefresh();

    expect(el('labour-board-stale')).not.toBeNull();
    expect(all('labour-board-row').length).toBe(1);
    discardPeriodicTasks();
  }));

  it('a refresh that never answers ends up said out of date, and is not asked twice', fakeAsync(() => {
    const hanging = new Subject<LabourBoard>();
    create(of(board(row())), hanging);

    nextRefresh();
    expect(laborService.board).toHaveBeenCalledTimes(2);
    expect(el('labour-board-stale')).toBeNull();

    tick((LABOUR_BOARD_STALE_AFTER_SECONDS + LABOUR_BOARD_REFRESH_SECONDS) * 1000);
    fixture.detectChanges();

    expect(laborService.board).toHaveBeenCalledTimes(2);
    expect(el('labour-board-stale')).not.toBeNull();
    expect(all('labour-board-row').length).toBe(1);
    discardPeriodicTasks();
  }));

  it('stops asking once the screen is left', fakeAsync(() => {
    create(of(board(row())));

    fixture.destroy();
    tick(LABOUR_BOARD_REFRESH_SECONDS * 3000);

    expect(laborService.board).toHaveBeenCalledTimes(1);
  }));
});
