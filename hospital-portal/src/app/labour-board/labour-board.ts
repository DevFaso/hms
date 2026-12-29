import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { interval } from 'rxjs';
import { alertSeverityClass, alertsToRead } from '../maternity/alert-display';
import { LaborService, LabourBoard, LabourBoardRow } from '../services/labor.service';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { elapsedWholeMinutes, labourNeedsReview } from '../shared/work-ageing';
import { hospitalNow } from '../shared/hospital-clock';

/** How often the board asks again, and how often the elapsed times are recounted. */
export const LABOUR_BOARD_REFRESH_SECONDS = 30;
/** Without an answer for this long the board says it is out of date, whatever the reason. */
export const LABOUR_BOARD_STALE_AFTER_SECONDS = LABOUR_BOARD_REFRESH_SECONDS * 3;

/**
 * A duration as the board words it: minutes under an hour, hours and minutes under a day, then
 * days and hours (QA DF-02: « 114 h 2 min » made the reader divide by 24).
 */
export interface BoardDuration {
  /** The suffix of the sentence's key (`…_MINUTES`, `…_HOURS`, `…_DAYS`). */
  unit: 'MINUTES' | 'HOURS' | 'DAYS';
  params: { days: number; hours: number; minutes: number };
}

export function boardDuration(totalMinutes: number | null): BoardDuration | null {
  if (totalMinutes === null || !Number.isFinite(totalMinutes) || totalMinutes < 0) return null;
  const minutes = totalMinutes % 60;
  const totalHours = Math.floor(totalMinutes / 60);
  if (totalHours >= 24) {
    return {
      unit: 'DAYS',
      params: { days: Math.floor(totalHours / 24), hours: totalHours % 24, minutes },
    };
  }
  return {
    unit: totalHours === 0 ? 'MINUTES' : 'HOURS',
    params: { days: 0, hours: totalHours, minutes },
  };
}

/**
 * The labour board: every woman in labour at the acting hospital on one screen, most urgent first
 * (the server's order: an urgent alert, then a caution, then the woman nobody has observed for the
 * longest time). It asks again on its own, shows when it was last updated, and never passes a
 * failed refresh off as news: the last rows stay, under a notice that they are out of date. A board
 * that could not be read at all is an error with a retry, never « nobody in labour ».
 *
 * No clinical rule lives here. The alerts are the partograph's, as the server stored them; the
 * overdue mark is the labour list's own rule (`labourNeedsReview`).
 */
@Component({
  selector: 'app-labour-board',
  standalone: true,
  imports: [TranslatePipe, RouterLink, DateTimePipe, ServerTimePipe, MeasurePipe],
  templateUrl: './labour-board.html',
  styleUrl: './labour-board.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LabourBoardComponent implements OnInit {
  private readonly laborService = inject(LaborService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly alertSeverityClass = alertSeverityClass;
  protected readonly alertsToRead = alertsToRead;
  protected readonly refreshSeconds = LABOUR_BOARD_REFRESH_SECONDS;

  /** The last board the server answered; null until the first answer. Kept through a failed refresh. */
  readonly board = signal<LabourBoard | null>(null);
  /** When that answer arrived, on this device's clock. */
  readonly lastUpdatedAt = signal<Date | null>(null);
  /** The newest attempt failed: the rows shown, if any, are the ones of {@link lastUpdatedAt}. */
  readonly refreshFailed = signal(false);
  readonly loading = signal(false);
  /** Recounted on every tick, so the elapsed times move between two answers. */
  readonly now = signal(new Date());

  /** The rows shown are not current: the last attempt failed, or no answer came for too long. */
  readonly stale = computed(() => {
    const updated = this.lastUpdatedAt();
    if (!updated) return false;
    return (
      this.refreshFailed() ||
      this.now().getTime() - updated.getTime() > LABOUR_BOARD_STALE_AFTER_SECONDS * 1000
    );
  });

  readonly rows = computed(() => this.board()?.rows ?? []);
  readonly urgentCount = computed(
    () => this.rows().filter((row) => row.highestSeverity === 'URGENT').length,
  );

  private requestId = 0;

  ngOnInit(): void {
    this.refresh();
    interval(LABOUR_BOARD_REFRESH_SECONDS * 1000)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.now.set(new Date());
        // A request still on its way is left to answer; the stale notice covers one that never does.
        if (!this.loading()) this.refresh();
      });
  }

  refresh(): void {
    const request = ++this.requestId;
    this.loading.set(true);
    this.laborService
      .board()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (board) => {
          if (request !== this.requestId) return;
          const complete = !!board && Array.isArray(board.rows);
          if (complete) {
            this.board.set(board);
            this.lastUpdatedAt.set(hospitalNow());
          }
          // An answer that is not a board is a failed refresh, not an empty ward.
          this.refreshFailed.set(!complete);
          this.now.set(new Date());
          this.loading.set(false);
        },
        error: () => {
          if (request !== this.requestId) return;
          this.refreshFailed.set(true);
          this.now.set(new Date());
          this.loading.set(false);
        },
      });
  }

  sinceAdmission(row: LabourBoardRow): BoardDuration | null {
    return boardDuration(elapsedWholeMinutes(row.admittedAt, this.now()));
  }

  ago(time: string | null | undefined): BoardDuration | null {
    return boardDuration(elapsedWholeMinutes(time ?? null, this.now()));
  }

  /** The labour list's own rule: no observation for longer than its interval since the last one, or since admission. */
  observationOverdue(row: LabourBoardRow): boolean {
    if (row.chartRestricted || !row.admittedAt) return false;
    return labourNeedsReview(
      row.admittedAt,
      row.latestObservationAt ? [row.latestObservationAt] : [],
      this.now(),
    );
  }

  hasBloodPressure(row: LabourBoardRow): boolean {
    return typeof row.systolicBpMmHg === 'number' || typeof row.diastolicBpMmHg === 'number';
  }

  hasGravidaPara(row: LabourBoardRow): boolean {
    return typeof row.gravida === 'number' && typeof row.para === 'number';
  }
}
