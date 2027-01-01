import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import {
  Component,
  ElementRef,
  OnInit,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  ReportDefinitionResponse,
  ReportPeriod,
  ReportRunResponse,
  ReportType,
  ReportsService,
} from './reports.service';
import { ToastService } from '../core/toast.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { PluralKeyPipe } from '../shared/pipes/plural-key.pipe';
import { refusalReason } from '../shared/refusal-reason';
import { focusFirstInvalid, refuseFields } from '../shared/forms/invalid-fields';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { frenchFirst } from '../shared/i18n/app-locale';
import { missingRequiredMessage } from '../shared/required-fields';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
/**
 * QA D855: the address shape the server accepts (EmailAddresses.isDeliverable),
 * so a typo is caught on the field before the round trip.
 */
const DELIVERABLE_EMAIL = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;

/** Create-form controls in reading order, including server-validated selects. */
const REPORT_FIELD_IDS = ['rep-name', 'rep-type', 'rep-period', 'rep-recipients'] as const;
const SERVER_REPORT_FIELDS = [
  ['name', 'rep-name'],
  ['reportType', 'rep-type'],
  ['period', 'rep-period'],
] as const;

/** QA D4023: how many closed periods the run dialog offers, newest first. */
const RUN_PERIOD_CHOICES: Readonly<Record<ReportPeriod, number>> = {
  DAILY: 31,
  WEEKLY: 12,
  MONTHLY: 12,
};

function pad(value: number): string {
  return String(value).padStart(2, '0');
}

/**
 * QA D4023: the tokens of the periods that have closed by {@code today}, newest first, in the server's format
 * (ReportGenerationService.priorPeriodToken): 2026-11-27 for a day, 2026-W47 for an ISO week, 202610 for a month.
 * The first one is the period the server runs when none is named.
 */
export function closedPeriodTokens(period: ReportPeriod, today: Date, count: number): string[] {
  // Calendar arithmetic on the reader's own dates (built from parts, never parsed).
  const year = today.getFullYear();
  const month = today.getMonth();
  const day = today.getDate();
  const tokens: string[] = [];
  for (let i = 1; i <= count; i++) {
    if (period === 'MONTHLY') {
      const first = new Date(year, month - i, 1);
      tokens.push(`${first.getFullYear()}${pad(first.getMonth() + 1)}`);
    } else if (period === 'DAILY') {
      const date = new Date(year, month, day - i);
      tokens.push(`${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`);
    } else {
      // ISO 8601: the week of the Thursday of that week, in the Thursday's year.
      const weekStart = new Date(year, month, day - 7 * i);
      const weekday = (weekStart.getDay() + 6) % 7;
      const thursday = new Date(
        weekStart.getFullYear(),
        weekStart.getMonth(),
        weekStart.getDate() - weekday + 3,
      );
      const weekYear = thursday.getFullYear();
      const firstThursdayWeekday = (new Date(weekYear, 0, 4).getDay() + 6) % 7;
      // Days since 4 January, by calendar date (a daylight-saving hour never shifts it).
      const days = Math.round((thursday.getTime() - new Date(weekYear, 0, 4).getTime()) / 86400000);
      const week = 1 + Math.round((days - 3 + firstThursdayWeekday) / 7);
      tokens.push(`${weekYear}-W${pad(week)}`);
    }
  }
  return tokens;
}

/** QA D4023: what « Exécuter » did, said on the page and not only in a toast. */
export interface RunNotice {
  definitionId: string;
  name: string;
  period: string;
  rows: number;
}

/**
 * Scheduled reports (P3 #25a): the admin page for aggregate-only CSV
 * reports emailed each closed period. First caller of every /reports
 * endpoint. Content is counts per day — never patient rows — because
 * email must not carry PHI.
 */
@Component({
  selector: 'app-reports',
  standalone: true,
  imports: [
    DateTimePipe,
    SubmitGuardDirective,
    ServerTimePipe,
    PluralKeyPipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    ModalDialogDirective,
  ],
  templateUrl: './reports.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './reports.scss',
})
export class ReportsComponent implements OnInit {
  private readonly reportsService = inject(ReportsService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /* ── List state ─────────────── */
  definitions = signal<ReportDefinitionResponse[]>([]);
  loading = signal(false);
  actingOnId = signal<string | null>(null);

  /* ── Run history ────────────── */
  expandedId = signal<string | null>(null);
  runs = signal<ReportRunResponse[]>([]);
  runsLoading = signal(false);

  /* ── Run dialog (QA D4023) ──── */
  /** The report whose period is being chosen; null when the dialog is closed. */
  runFor = signal<ReportDefinitionResponse | null>(null);
  runToken = signal('');
  /** The periods already sent for the report in the dialog: the server refuses them again. */
  runSentTokens = signal<ReadonlySet<string>>(new Set());
  runNotice = signal<RunNotice | null>(null);

  /* ── Create modal ───────────── */
  showCreate = signal(false);
  saving = signal(false);
  name = signal('');
  reportType = signal<ReportType>('ENCOUNTER_ACTIVITY');
  period = signal<ReportPeriod>('MONTHLY');
  recipients = signal('');
  /** QA D855: why the recipients were refused, shown under the field. */
  recipientsError = signal<string | null>(null);

  readonly reportTypes: ReportType[] = [
    'ENCOUNTER_ACTIVITY',
    'APPOINTMENT_ACTIVITY',
    'TOP_DIAGNOSES',
  ];
  readonly periods: ReportPeriod[] = ['DAILY', 'WEEKLY', 'MONTHLY'];

  /** Render known report tokens without changing the identifier sent to the server. */
  periodLabel(token: string, period: ReportPeriod): string {
    const language = this.translate.getCurrentLang() || 'fr';
    const locale = language === 'en' || language === 'es' ? language : 'fr';
    if (period === 'MONTHLY' && /^\d{6}$/.test(token)) {
      const year = Number(token.slice(0, 4));
      const month = Number(token.slice(4));
      if (year < 100 || month < 1 || month > 12) return token;
      return frenchFirst(
        new Intl.DateTimeFormat(locale, {
          month: 'long',
          year: 'numeric',
          timeZone: 'UTC',
        }).format(new Date(`${token.slice(0, 4)}-${token.slice(4)}-01T00:00:00Z`)),
        locale,
      );
    }
    if (period === 'DAILY' && /^\d{4}-\d{2}-\d{2}$/.test(token)) {
      const date = new Date(`${token}T00:00:00Z`);
      if (
        !Number.isFinite(date.getTime()) ||
        date.getUTCFullYear() !== Number(token.slice(0, 4)) ||
        date.getUTCMonth() + 1 !== Number(token.slice(5, 7)) ||
        date.getUTCDate() !== Number(token.slice(8, 10))
      )
        return token;
      return frenchFirst(
        new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeZone: 'UTC' }).format(date),
        locale,
      );
    }
    if (period === 'WEEKLY') {
      const week = /^(\d{4})-W(\d{2})$/.exec(token);
      if (!week) return token;
      const year = Number(week[1]);
      const number = Number(week[2]);
      if (year < 100 || number < 1 || number > 53) return token;
      const firstDay = new Date(`${week[1]}-01-01T00:00:00Z`).getUTCDay();
      const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
      if (number === 53 && firstDay !== 4 && !(firstDay === 3 && leap)) return token;
      return this.translate.instant('REPORTS.WEEK_LABEL', { week: number, year: week[1] });
    }
    return token;
  }

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.reportsService.list().subscribe({
      next: (list) => {
        this.definitions.set(list);
        this.loading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('REPORTS.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  openCreate(): void {
    this.name.set('');
    this.reportType.set('ENCOUNTER_ACTIVITY');
    this.period.set('MONTHLY');
    this.recipients.set('');
    this.recipientsError.set(null);
    this.showCreate.set(true);
  }

  submitCreate(): void {
    const root = this.host.nativeElement;
    if (!this.name().trim() || !this.recipients().trim()) {
      // QA D1306 (round 28): the blank fields are marked, not only a toast.
      // QA D1358: name the blank fields, not a fixed list.
      const message =
        missingRequiredMessage(this.translate, [
          { labelKey: 'COMMON.NAME', value: this.name() },
          { labelKey: 'REPORTS.RECIPIENTS', value: this.recipients() },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED');
      const blank = [
        this.name().trim() ? null : 'rep-name',
        this.recipients().trim() ? null : 'rep-recipients',
      ].filter((id): id is string => id !== null);
      refuseFields(root, blank, REPORT_FIELD_IDS, this.translate.instant('COMMON.FIELD_REQUIRED'));
      this.toast.error(message);
      return;
    }
    // The address check below is marked by the template's own binding.
    refuseFields(root, [], REPORT_FIELD_IDS, '');
    const invalid = this.recipients()
      .split(',')
      .map((a) => a.trim())
      .find((a) => a !== '' && !DELIVERABLE_EMAIL.test(a));
    if (invalid !== undefined) {
      this.recipientsError.set(
        this.translate.instant('REPORTS.RECIPIENT_INVALID', { address: invalid }),
      );
      // QA D1306 (round 28): focus the field the template marks, not only the message.
      focusFirstInvalid(root, ['rep-recipients']);
      return;
    }
    this.recipientsError.set(null);
    if (this.saving()) return;
    this.saving.set(true);
    this.reportsService
      .create({
        name: this.name().trim(),
        reportType: this.reportType(),
        period: this.period(),
        recipients: this.recipients().trim(),
      })
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('REPORTS.CREATED'));
          this.showCreate.set(false);
          this.saving.set(false);
          this.load();
        },
        error: (err) => {
          const fieldErrors = err?.error?.fieldErrors;
          const refused = SERVER_REPORT_FIELDS.flatMap(([field, id]) => {
            const message = fieldErrors?.[field];
            return typeof message === 'string' && message.trim() ? [{ id, message }] : [];
          });
          refuseFields(
            root,
            refused,
            SERVER_REPORT_FIELDS.map(([, id]) => id),
          );
          const recipientsReason = fieldErrors?.recipients;
          const hasRecipientsReason =
            typeof recipientsReason === 'string' && recipientsReason.trim() !== '';
          if (hasRecipientsReason) {
            this.recipientsError.set(recipientsReason);
          }
          const handled = new Set<string>([
            'recipients',
            ...SERVER_REPORT_FIELDS.map(([field]) => field),
          ]);
          const unhandled = Object.entries(fieldErrors ?? {})
            .filter(([field]) => !handled.has(field))
            .map(([, reason]) => reason)
            .filter(
              (reason): reason is string => typeof reason === 'string' && reason.trim() !== '',
            );
          if (unhandled.length > 0 || (refused.length === 0 && !hasRecipientsReason)) {
            this.toast.error(
              unhandled.length > 0
                ? unhandled.join('. ')
                : (refusalReason(err) ?? this.translate.instant('REPORTS.CREATE_FAILED')),
            );
          }
          const invalidIds: string[] = refused.map(({ id }) => id);
          if (hasRecipientsReason) invalidIds.push('rep-recipients');
          focusFirstInvalid(root, invalidIds);
          this.saving.set(false);
        },
      });
  }

  toggleRuns(definition: ReportDefinitionResponse): void {
    if (this.expandedId() === definition.id) {
      this.expandedId.set(null);
      return;
    }
    this.expandedId.set(definition.id);
    this.runs.set([]);
    this.runsLoading.set(true);
    this.reportsService.runs(definition.id).subscribe({
      next: (list) => {
        this.runs.set(list);
        this.runsLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('REPORTS.RUNS_LOAD_FAILED'));
        this.runsLoading.set(false);
      },
    });
  }

  /** The closed periods the run dialog offers for this report, newest first. */
  runChoices(definition: ReportDefinitionResponse): string[] {
    return closedPeriodTokens(definition.period, new Date(), RUN_PERIOD_CHOICES[definition.period]);
  }

  /**
   * QA D4023: « Exécuter » asks which period. A second run of the same period was refused with « Choisissez une
   * autre période » on a page that had no period choice. Periods already sent are marked and cannot be picked.
   */
  openRun(definition: ReportDefinitionResponse): void {
    if (this.actingOnId()) return;
    const choices = this.runChoices(definition);
    this.runFor.set(definition);
    this.runSentTokens.set(new Set());
    this.runToken.set(choices[0]);
    this.reportsService.runs(definition.id).subscribe({
      next: (list) => {
        if (this.runFor()?.id !== definition.id) return;
        const sent = new Set(
          list.filter((run) => run.status !== 'FAILED').map((run) => run.periodToken),
        );
        this.runSentTokens.set(sent);
        // Start on the newest period not sent yet.
        const open = choices.find((token) => !sent.has(token));
        if (open && sent.has(this.runToken())) this.runToken.set(open);
      },
      // The marks are a help: the server still refuses a period already sent.
      error: () => undefined,
    });
  }

  closeRun(): void {
    this.runFor.set(null);
  }

  confirmRun(): void {
    const definition = this.runFor();
    const token = this.runToken();
    if (!definition) return;
    const root = this.host.nativeElement;
    if (!token || this.runSentTokens().has(token)) {
      // Said on the period field, never a silently disabled button.
      const reason = token ? 'REPORTS.RUN_ALREADY_SENT_REFUSAL' : 'COMMON.FIELD_REQUIRED';
      refuseFields(
        root,
        [{ id: 'rep-run-period', message: this.translate.instant(reason) }],
        ['rep-run-period'],
      );
      focusFirstInvalid(root, ['rep-run-period']);
      return;
    }
    refuseFields(root, [], ['rep-run-period'], '');
    // QA D4703: the dialog stays open until the server answers, so a refusal is said on the period field.
    this.runNow(definition, token);
  }

  runNow(definition: ReportDefinitionResponse, periodToken?: string): void {
    if (this.actingOnId()) return;
    this.actingOnId.set(definition.id);
    this.runNotice.set(null);
    this.reportsService.runNow(definition.id, periodToken).subscribe({
      next: (run) => {
        this.actingOnId.set(null);
        if (this.runFor()?.id === definition.id) this.runFor.set(null);
        if (run.status === 'SUCCEEDED') {
          this.toast.success(this.translate.instant('REPORTS.RUN_SENT'));
          this.runNotice.set({
            definitionId: definition.id,
            name: definition.name,
            period: this.periodLabel(run.periodToken, definition.period),
            rows: run.rowCount ?? 0,
          });
        } else {
          this.toast.error(run.errorMessage ?? this.translate.instant('REPORTS.RUN_NOW_FAILED'));
        }
        // The new run is in the history: open it there (reload it when it is already open).
        if (this.expandedId() === definition.id) this.expandedId.set(null);
        this.toggleRuns(definition);
      },
      error: (err) => {
        this.actingOnId.set(null);
        // QA D4703: a refusal (a period that has not ended, already sent, unreadable, a stopped report) is said
        // on the period field of the open dialog, in the server's words.
        const reason = refusalReason(err);
        if (reason && this.runFor()?.id === definition.id) {
          const root = this.host.nativeElement;
          refuseFields(root, [{ id: 'rep-run-period', message: reason }], ['rep-run-period']);
          focusFirstInvalid(root, ['rep-run-period']);
          return;
        }
        this.toast.error(
          reason ?? err?.error?.message ?? this.translate.instant('REPORTS.RUN_NOW_FAILED'),
        );
      },
    });
  }

  async toggleActive(definition: ReportDefinitionResponse): Promise<void> {
    if (this.actingOnId()) return;
    // QA CX-010: one click stopped a scheduled report; turning it back on asks nothing.
    if (definition.active) {
      const confirmed = await this.confirm.ask({
        titleKey: 'REPORTS.DEACTIVATE_CONFIRM',
        params: { name: definition.name },
        confirmKey: 'COMMON.CONFIRM',
      });
      if (!confirmed) return;
    }
    this.actingOnId.set(definition.id);
    const call = definition.active
      ? this.reportsService.deactivate(definition.id)
      : this.reportsService.reactivate(definition.id);
    call.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(definition.active ? 'REPORTS.DEACTIVATED' : 'REPORTS.REACTIVATED'),
        );
        this.actingOnId.set(null);
        this.load();
      },
      error: (err) => {
        this.toast.error(err?.error?.message ?? this.translate.instant('REPORTS.ACTION_FAILED'));
        this.actingOnId.set(null);
      },
    });
  }

  statusClass(status: string): string {
    return 'run-status-' + status.toLowerCase();
  }
}
