import { TillsLeftOpenComponent } from './tills-left-open.component';
import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import {
  CashSession,
  CashSessionService,
  RemovedInvoiceLine,
  countedRoundOf,
} from '../../services/cash-session.service';
import { CfaPipe } from '../../shared/pipes/cfa.pipe';
import { PluralKeyPipe } from '../../shared/pipes/plural-key.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { isMobileMoney, mobileMoneyOperatorLabelKey } from '../../shared/mobile-money-operator';
import { ToastService } from '../../core/toast.service';
import { refusalReason } from '../../shared/refusal-reason';
import { saveResponse } from '../../shared/download-file';
import { cashLineKey } from './cash-session.component';
import { refuseFields } from '../../shared/forms/invalid-fields';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { LocalDayService, followingToday } from '../../shared/local-day.service';
/** The note field a reopen without a reason marks. */
const NOTE_FIELD_ID = 'cash-supervisor-note';

/** A supervisor's action on one session, with its note. */
interface PendingAction {
  session: CashSession;
  mode: 'reopen' | 'review';
}

/**
 * Billing-money plan PR 10 (QA r65 D2326, D2672): « Caisses du jour », for the hospital admin and the accountant.
 * Every till of the hospital on a day (billing, reception, pharmacy), open ones flagged, each with what it expects,
 * what was counted and the difference; « Rouvrir » (with a reason) and « Marquer vérifiée », never on one's own
 * till; the day report (PDF) and the journal (CSV) of every movement.
 */
@Component({
  selector: 'app-cash-supervisor',
  standalone: true,
  imports: [
    DateFieldDirective,
    FormControlStyleDirective,
    CommonModule,
    FormsModule,
    RouterLink,
    TranslatePipe,
    CfaPipe,
    ServerTimePipe,
    KeyLabelPipe,
    PluralKeyPipe,
    DateTimePipe,
    TillsLeftOpenComponent,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './cash-supervisor.component.html',
  styleUrl: './cash-session.component.scss',
})
export class CashSupervisorComponent {
  private readonly api = inject(CashSessionService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  private readonly clock = inject(LocalDayService);
  get maxDate(): string {
    return this.clock.today();
  }
  readonly isMobileMoney = isMobileMoney;
  readonly operatorLabelKey = mobileMoneyOperatorLabelKey;
  /** The day shown: the clock read now (so it never passes the max the page draws), then the reader's. */
  // Follow-up to #1674 (day change): the day shown follows the calendar past midnight until the reader picks one.
  readonly date = followingToday(() => this.load());
  readonly sessions = signal<CashSession[]>([]);
  /** PR 10 review (QA D2703): the lines taken off draft invoices that day, each with its reason. */
  readonly removed = signal<RemovedInvoiceLine[]>([]);
  /** QA D6207 (r94): every till of the hospital still open from a day already over. */
  readonly leftOpen = signal<CashSession[]>([]);
  readonly loading = signal(false);
  readonly failed = signal(false);
  readonly expanded = signal<string | null>(null);
  readonly pending = signal<PendingAction | null>(null);
  readonly note = signal('');
  readonly noteRefused = signal(false);
  readonly busy = signal(false);
  private request = 0;

  constructor() {
    this.load();
  }

  pick(value: string): void {
    // These pages always need a day. The field never hands over an empty or half-typed one: it
    // emits nothing while emptied or incomplete, and today (`emptyDefault`) when left empty.
    this.date.set(value || this.clock.freshToday());
    this.load();
  }

  toggle(s: CashSession): void {
    this.expanded.set(this.expanded() === s.id ? null : s.id);
  }

  /**
   * The current close's counted amount of a line, or null while not counted. QA D3982 (r77): a reopened till is
   * open again, so its last count is history, not its current figure.
   */
  countedOf(s: CashSession, line: { method: string; operator?: string | null }): number | null {
    const key = cashLineKey(line.method, line.operator);
    const current = countedRoundOf(s);
    const count = s.counts.find(
      (c) => c.closeRound === current && cashLineKey(c.method, c.operator) === key,
    );
    return count ? count.counted : null;
  }

  explanationsOf(s: CashSession): string[] {
    const current = countedRoundOf(s);
    return s.counts
      .filter((c) => c.closeRound === current && c.explanation)
      .map((c) => c.explanation as string);
  }

  ask(session: CashSession, mode: 'reopen' | 'review'): void {
    this.pending.set({ session, mode });
    this.note.set('');
    this.noteRefused.set(false);
  }

  cancelAsk(): void {
    this.pending.set(null);
  }

  submitAsk(): void {
    const action = this.pending();
    if (!action || this.busy()) return;
    const note = this.note().trim();
    if (action.mode === 'reopen' && !note) {
      this.noteRefused.set(true);
      refuseFields(
        this.host.nativeElement,
        [NOTE_FIELD_ID],
        [NOTE_FIELD_ID],
        this.translate.instant('BILLING.CASH_SESSION.REOPEN_REASON_REQUIRED'),
      );
      return;
    }
    refuseFields(this.host.nativeElement, [], [NOTE_FIELD_ID]);
    this.busy.set(true);
    const op =
      action.mode === 'reopen'
        ? this.api.reopen(action.session.id, note)
        : this.api.review(action.session.id, note);
    op.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (updated) => {
        this.busy.set(false);
        this.pending.set(null);
        this.sessions.update((list) => list.map((s) => (s.id === updated.id ? updated : s)));
        // QA r129 B-01: a reopened till of an earlier day joins the « left open » list at once.
        if (action.mode === 'reopen') this.loadLeftOpen(this.request);
        this.toast.success(
          this.translate.instant(
            action.mode === 'reopen'
              ? 'BILLING.CASH_SESSION.REOPENED_TOAST'
              : 'BILLING.CASH_SESSION.REVIEWED_TOAST',
          ),
        );
      },
      error: (err: unknown) => {
        this.busy.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('BILLING.CASH_SESSION.ACTION_FAILED'),
        );
      },
    });
  }

  dayReport(): void {
    this.api.dayReportPdf(this.date()).subscribe({
      next: (res) => saveResponse(res, `rapport-caisses-${this.date()}.pdf`),
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.PDF_FAILED')),
    });
  }

  journal(): void {
    this.api.journalCsv(this.date()).subscribe({
      next: (res) => saveResponse(res, `journal-caisses-${this.date()}.csv`),
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('BILLING.CASH_SESSION.EXPORT_FAILED'),
        ),
    });
  }

  /** The day the tills and removed lines on screen were read for. */
  private shownDay = '';

  private load(): void {
    const seq = ++this.request;
    // Review of #1687: another day's tills and removed lines (their quantities and prices) are
    // never shown under this day while its reads are in flight (the day moves alone at midnight).
    const day = this.date();
    if (day !== this.shownDay) {
      this.sessions.set([]);
      this.removed.set([]);
      this.shownDay = day;
    }
    this.loading.set(true);
    this.failed.set(false);
    this.api
      .list(this.date())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (rows) => {
          if (seq !== this.request) return;
          this.sessions.set(rows ?? []);
          this.loading.set(false);
        },
        error: () => {
          if (seq !== this.request) return;
          this.sessions.set([]);
          this.failed.set(true);
          this.loading.set(false);
        },
      });
    this.loadLeftOpen(seq);
    this.api
      .removedLines(this.date())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (rows) => {
          if (seq === this.request) this.removed.set(rows ?? []);
        },
        error: () => {
          if (seq === this.request) this.removed.set([]);
        },
      });
  }

  private loadLeftOpen(seq: number): void {
    this.api
      .leftOpen()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (rows) => {
          if (seq === this.request) this.leftOpen.set(Array.isArray(rows) ? rows : []);
        },
        error: () => {
          if (seq === this.request) this.leftOpen.set([]);
        },
      });
  }
}
