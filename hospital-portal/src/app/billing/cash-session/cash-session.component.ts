import { TillsLeftOpenComponent } from './tills-left-open.component';
import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import {
  CashCount,
  CashMethodLine,
  CashSession,
  CashSessionService,
  CashTill,
  countedRoundOf,
} from '../../services/cash-session.service';
import { CfaPipe } from '../../shared/pipes/cfa.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { formatCfa } from '../../shared/i18n/app-locale';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { isMobileMoney, mobileMoneyOperatorLabelKey } from '../../shared/mobile-money-operator';
import { ToastService } from '../../core/toast.service';
import { refusalReason } from '../../shared/refusal-reason';
import { saveResponse } from '../../shared/download-file';
import { FieldRefusal, refuseFields } from '../../shared/forms/invalid-fields';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { LocalDayService, followingToday } from '../../shared/local-day.service';
import { withUnreadableNumbers } from '../../shared/forms/number-entry';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';
/** The key of a method line: the method, and the operator for mobile money. */
export function cashLineKey(method: string, operator?: string | null): string {
  return `${method}|${method === 'MOBILE_MONEY' ? (operator ?? '') : ''}`;
}

/** What the cashier typed for one method. */
interface Typed {
  counted: number | null;
  explanation: string;
}

/**
 * Billing-money plan PR 10 (QA r65 D2325, D2714, D2672): « Ma caisse du jour ». Each till the signed-in user took money
 * at today (billing, reception, pharmacy): per method the money in, the money out and what is expected; the cash to
 * count on its own (never mixed with card or mobile money); the counted amounts, the difference and its explanation;
 * then « Clôturer la caisse ». A closed till shows its counts and takes no new payment until a manager reopens it.
 */
@Component({
  selector: 'app-cash-session',
  standalone: true,
  imports: [
    NumberEntryDirective,
    DateFieldDirective,
    FormControlStyleDirective,
    CommonModule,
    FormsModule,
    TranslatePipe,
    CfaPipe,
    ServerTimePipe,
    KeyLabelPipe,
    DateTimePipe,
    TillsLeftOpenComponent,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './cash-session.component.html',
  styleUrl: './cash-session.component.scss',
})
export class CashSessionComponent {
  private readonly api = inject(CashSessionService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly confirm = inject(ConfirmService);

  /** Only this till (the pharmacy page shows the PHARMACY till); every till when empty. */
  readonly till = input<CashTill | null>(null);

  private readonly clock = inject(LocalDayService);
  get maxDate(): string {
    return this.clock.today();
  }
  readonly isMobileMoney = isMobileMoney;
  readonly operatorLabelKey = mobileMoneyOperatorLabelKey;
  /** The day shown: the clock read now (so it never passes the max the page draws), then the reader's. */
  // Follow-up to #1674 (day change): the day shown follows the calendar past midnight until the reader picks one.
  readonly date = followingToday(() => this.load());
  readonly all = signal<CashSession[]>([]);
  readonly loading = signal(false);
  readonly failed = signal(false);
  readonly busy = signal<string | null>(null);
  /** What was typed per session and method line. */
  readonly typed = signal<Record<string, Typed>>({});
  /** Per session, the refusal shown under its form (a missing count or explanation). */
  readonly refusals = signal<Record<string, string>>({});

  readonly sessions = computed(() => {
    const only = this.till();
    return this.all().filter((s) => !only || s.till === only);
  });

  /**
   * QA D6207 (r94): the caller's own tills still open from a day already over: « Ma caisse » is one's
   * own till, so a supervisor sees other cashiers' tills on « Caisses du jour » only (review of #1564).
   */
  private readonly allLeftOpen = signal<CashSession[]>([]);
  readonly leftOpen = computed(() => {
    const only = this.till();
    return this.allLeftOpen().filter((s) => s.mine && (!only || s.till === only));
  });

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

  /** Only the session's cashier closes it, while it is open. */
  canClose(s: CashSession): boolean {
    return s.mine && s.status === 'OPEN';
  }

  private typedKey(s: CashSession, line: { method: string; operator?: string | null }): string {
    return `${s.id}|${cashLineKey(line.method, line.operator)}`;
  }

  countedOf(s: CashSession, line: CashMethodLine): number | null {
    return this.typed()[this.typedKey(s, line)]?.counted ?? null;
  }

  explanationOf(s: CashSession, line: CashMethodLine): string {
    return this.typed()[this.typedKey(s, line)]?.explanation ?? '';
  }

  setCounted(s: CashSession, line: CashMethodLine, value: number | string | null): void {
    const counted = value === null || value === '' ? null : Number(value);
    const key = this.typedKey(s, line);
    this.typed.update((all) => ({
      ...all,
      [key]: { explanation: all[key]?.explanation ?? '', counted },
    }));
  }

  setExplanation(s: CashSession, line: CashMethodLine, value: string): void {
    const key = this.typedKey(s, line);
    this.typed.update((all) => ({
      ...all,
      [key]: { counted: all[key]?.counted ?? null, explanation: value },
    }));
  }

  /** The difference the typed amount makes (null while nothing is typed). */
  differenceOf(s: CashSession, line: CashMethodLine): number | null {
    const counted = this.countedOf(s, line);
    return counted === null || Number.isNaN(counted) ? null : counted - Number(line.expected ?? 0);
  }

  /** The latest close's count of a line (closed or reviewed sessions). */
  lastCount(s: CashSession, line: CashMethodLine): CashCount | null {
    return (
      s.counts.find(
        (c) =>
          c.closeRound === countedRoundOf(s) &&
          cashLineKey(c.method, c.operator) === cashLineKey(line.method, line.operator),
      ) ?? null
    );
  }

  /**
   * QA D3982 (r77): the counts of every close but the current one: all of them while a reopened till is open
   * again, the earlier ones once it is closed again. History, never the current figures.
   */
  earlierCounts(s: CashSession): CashCount[] {
    const current = countedRoundOf(s);
    return s.counts.filter((c) => c.closeRound !== current);
  }

  /** The id of a line's counted-amount input (a refusal marks and focuses it). */
  countId(s: CashSession, line: { method: string; operator?: string | null }): string {
    return `cash-count-${s.id}-${line.method}-${line.operator ?? ''}`;
  }

  /** The id of a line's explanation input. */
  explanationId(s: CashSession, line: { method: string; operator?: string | null }): string {
    return `cash-explanation-${s.id}-${line.method}-${line.operator ?? ''}`;
  }

  methodKey(line: { method?: string | null }): string {
    return line.method ?? '';
  }

  /**
   * QA D3256 (r70): a signed amount with the minus sign (U+2212) the totals use, never a hyphen: « −100 F CFA ».
   */
  signedCfa(value: number | null | undefined): string {
    if (value === null || value === undefined) return '';
    return value < 0 ? `\u2212${formatCfa(-value)}` : formatCfa(value);
  }

  async close(s: CashSession): Promise<void> {
    if (this.busy()) return;
    const allIds = s.methods.flatMap((line) => [
      this.countId(s, line),
      this.explanationId(s, line),
    ]);
    // A count the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused as such, not as a count left out.
    const problems = withUnreadableNumbers(
      this.host.nativeElement,
      allIds,
      this.closeProblems(s),
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    // Every refused count or explanation is marked at once, each under its own reason, the first focused.
    refuseFields(this.host.nativeElement, problems, allIds);
    this.refusals.update((all) => ({ ...all, [s.id]: problems[0]?.message ?? '' }));
    if (problems.length > 0) {
      return;
    }
    // QA D3256 (r70): the cashier cannot reopen a closed till; the close is confirmed on the counted figures.
    const counted = s.methods.reduce((sum, line) => sum + (this.countedOf(s, line) ?? 0), 0);
    const sure = await this.confirm.ask({
      titleKey: 'R70_MONEY.CASH.CLOSE_CONFIRM_TITLE',
      messageKey: 'R70_MONEY.CASH.CLOSE_CONFIRM_MESSAGE',
      params: {
        counted: formatCfa(counted),
        expected: formatCfa(s.totalExpected),
        difference: this.signedCfa(counted - (s.totalExpected ?? 0)),
      },
      confirmKey: 'BILLING.CASH_SESSION.CLOSE',
    });
    if (!sure || this.busy()) return;
    this.busy.set(s.id);
    const counts = s.methods.map((line) => ({
      method: line.method,
      operator: line.operator ?? null,
      counted: this.countedOf(s, line),
      explanation: this.explanationOf(s, line).trim() || undefined,
    }));
    this.api
      .close(s.id, counts)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (closed) => {
          this.busy.set(null);
          this.replace(closed);
          // QA r129 B-01: a till of an earlier day, once closed, leaves the « left open » list at once.
          this.allLeftOpen.update((list) => list.filter((open) => open.id !== closed.id));
          this.toast.success(this.translate.instant('BILLING.CASH_SESSION.CLOSED_TOAST'));
        },
        error: (err: unknown) => {
          this.busy.set(null);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('BILLING.CASH_SESSION.CLOSE_FAILED'),
          );
          this.load();
        },
      });
  }

  /** Every method counted, in whole francs; a difference explained. Empty: it may be sent. */
  private closeProblems(s: CashSession): FieldRefusal[] {
    const refusals: FieldRefusal[] = [];
    for (const line of s.methods) {
      const counted = this.countedOf(s, line);
      const method = this.lineLabel(line);
      if (counted === null || Number.isNaN(counted)) {
        refusals.push({
          id: this.countId(s, line),
          message: this.translate.instant('BILLING.CASH_SESSION.COUNT_REQUIRED', { method }),
        });
      } else if (counted < 0 || !Number.isInteger(counted)) {
        refusals.push({
          id: this.countId(s, line),
          message: this.translate.instant('BILLING.CASH_SESSION.COUNT_WHOLE', { method }),
        });
      } else if (this.differenceOf(s, line) !== 0 && !this.explanationOf(s, line).trim()) {
        refusals.push({
          id: this.explanationId(s, line),
          message: this.translate.instant('BILLING.CASH_SESSION.EXPLANATION_REQUIRED', { method }),
        });
      }
    }
    return refusals;
  }

  private lineLabel(line: { method: string; operator?: string | null }): string {
    if (isMobileMoney(line.method)) {
      return this.translate.instant(mobileMoneyOperatorLabelKey(line.operator ?? null));
    }
    return this.translate.instant(`BILLING.PAYMENT_METHODS.${line.method}`);
  }

  printSheet(s: CashSession): void {
    this.api.sessionPdf(s.id).subscribe({
      next: (res) => saveResponse(res, `feuille-de-caisse-${s.businessDate}.pdf`),
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.PDF_FAILED')),
    });
  }

  private replace(updated: CashSession): void {
    this.all.update((list) => list.map((s) => (s.id === updated.id ? updated : s)));
  }

  private load(): void {
    const seq = ++this.request;
    this.loading.set(true);
    this.failed.set(false);
    this.api
      .leftOpen(true)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (rows) => {
          if (seq === this.request) this.allLeftOpen.set(Array.isArray(rows) ? rows : []);
        },
        error: () => {
          if (seq === this.request) this.allLeftOpen.set([]);
        },
      });
    this.api
      .mine(this.date())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (rows) => {
          if (seq !== this.request) return;
          this.all.set(rows ?? []);
          this.loading.set(false);
        },
        error: () => {
          if (seq !== this.request) return;
          this.all.set([]);
          this.failed.set(true);
          this.loading.set(false);
        },
      });
  }
}
