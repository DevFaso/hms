import { FiscalNoticeComponent } from '../../shared/fiscal-notice/fiscal-notice.component';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Observable, catchError, forkJoin, map, of } from 'rxjs';

import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { BillingService, OpenPayerShare } from '../../services/billing.service';
import {
  ClaimBatch,
  ClaimLine,
  ClaimRefusalClass,
  ClaimRefusalResolution,
  ClaimWriteOffReason,
  InsurerClaimsService,
  REFUSAL_RESOLUTIONS,
} from '../../services/insurer-claims.service';
import { CfaPipe } from '../../shared/pipes/cfa.pipe';
import { formatCfa } from '../../shared/i18n/app-locale';
import { DayMonthPipe } from '../../shared/pipes/day-month.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { containsCardNumber } from '../../shared/mobile-money-operator';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { saveResponse } from '../../shared/download-file';
import { allPages } from '../../shared/all-pages';
import { newPaymentRequestKey } from '../../shared/payment-request-key';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { localDateString } from '../../shared/date-utils';
import { ClaimsNavComponent } from './claims-nav.component';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { LocalDayService, followingToday } from '../../shared/local-day.service';
/** The calendar day after {@code day} (yyyy-MM-dd), or null when there is none. */
export function dayAfter(day: string | null | undefined): string | null {
  const parts = /^(\d{4})-(\d{2})-(\d{2})/.exec(day ?? '');
  if (!parts) return null;
  return localDateString(new Date(Number(parts[1]), Number(parts[2]) - 1, Number(parts[3]) + 1));
}

/** A whole number of francs typed in a field, or null when it is not one. */
/** The controls a server field names, by the field (QA D1341). */
const FIELD_IDS: Readonly<Record<string, readonly string[]>> = {
  submittedOn: ['claim-submitted-on', 'claim-send-date-new'],
  payerReference: ['claim-payer-reference'],
  receivedOn: ['claim-received-on'],
  decidedOn: ['claim-action-decided-on'],
  reason: ['claim-cancel-reason', 'claim-action-reason', 'claim-send-date-reason'],
  amount: ['claim-action-amount'],
  reasonClass: ['claim-action-class'],
  resolution: ['claim-action-resolution'],
  writeOffReason: ['claim-action-code'],
  supportingDocument: ['claim-action-document'],
};

export function wholeFrancs(raw: string | number | null | undefined): number | null {
  const text = String(raw ?? '')
    .replace(/[\s\u00a0\u202f]/g, '')
    .trim();
  if (!/^\d+$/.test(text)) return null;
  const value = Number(text);
  return Number.isSafeInteger(value) && value > 0 ? value : null;
}

/**
 * Insurer claims PRs 2 to 4 (QA D3983): one bordereau. As a draft: its lines with what to check before sending,
 * the open shares of the payer that can still be added, the documents attached to each act, then « Envoyer ». Once
 * sent: its number and dates, the PDF and CSV for the payer, the day the payer received it, and line by line what
 * the payer paid or refused, with the refusal form (the class of the reason decides what may follow) and the
 * write-off request. The server checks every step again.
 */
@Component({
  selector: 'app-claim-batch-detail',
  standalone: true,
  imports: [
    DateFieldDirective,
    FiscalNoticeComponent,
    CommonModule,
    FormsModule,
    RouterLink,
    TranslateModule,
    FormControlStyleDirective,
    CfaPipe,
    DayMonthPipe,
    DateTimePipe,
    ServerTimePipe,
    KeyLabelPipe,
    ClaimsNavComponent,
    SubmitGuardDirective,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './claim-batch-detail.component.html',
  styleUrl: './insurer-claims.scss',
})
export class ClaimBatchDetailComponent {
  private readonly claims = inject(InsurerClaimsService);
  private readonly billing = inject(BillingService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly canBuild = this.roleContext.hasAnyActiveRole([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_ACCOUNTANT',
    'ROLE_BILLING_SPECIALIST',
    'ROLE_CLAIMS_REVIEWER',
  ]);
  /** Hospital admin and accountant: cancel a sent bordereau, re-bill a refused amount to the patient. */
  readonly isFinance = this.roleContext.hasAnyActiveRole([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_ACCOUNTANT',
  ]);

  /** Mirrors the billing list's read route; a claims-only reviewer cannot open it. */
  readonly canOpenInvoice = this.roleContext.hasAnyActiveRole([
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_ACCOUNTANT',
    'ROLE_BILLING_SPECIALIST',
    'ROLE_RECEPTIONIST',
  ]);

  invoiceQuery(invoiceId: string): { invoiceId: string; hospitalId?: string } {
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    return hospitalId ? { invoiceId, hospitalId } : { invoiceId };
  }

  readonly classes: ClaimRefusalClass[] = [
    'PATIENT_SIDE',
    'PROVIDER_FAULT',
    'TARIFF_REDUCTION',
    'DISPUTED',
  ];
  readonly writeOffReasons: ClaimWriteOffReason[] = [
    'IRRECOVERABLE_AFTER_RECOVERY',
    'COMMERCIAL_WAIVER',
    'CONTRACTUAL_ADJUSTMENT',
  ];

  private readonly batchId = this.route.snapshot.paramMap.get('id') ?? '';
  readonly batch = signal<ClaimBatch | null>(null);
  readonly loading = signal(true);
  readonly failed = signal(false);
  readonly busy = signal(false);

  readonly isDraft = computed(() => this.batch()?.status === 'DRAFT');
  readonly isSent = computed(() =>
    ['SUBMITTED', 'PARTIALLY_SETTLED', 'SETTLED'].includes(this.batch()?.status ?? ''),
  );
  readonly lines = computed<ClaimLine[]>(() => this.batch()?.lines ?? []);
  readonly lineGroups = computed(() => {
    const groups = new Map<string, ClaimLine[]>();
    for (const line of this.lines()) {
      // An invoice belongs to one patient. Keep missing identifiers separate.
      const key = line.invoiceId || line.id;
      const group = groups.get(key) ?? [];
      group.push(line);
      groups.set(key, group);
    }
    return Array.from(groups, ([key, lines]) => ({ key, lines }));
  });

  /* Draft: the payer's open shares not on any bordereau. */
  readonly available = signal<OpenPayerShare[]>([]);
  readonly documents = signal<Record<string, string>>({});

  /* Sending. */
  // Follow-up to #1674 (day change): the defaults follow the calendar until the reader types a day.
  readonly submittedOn = followingToday();
  readonly payerReference = signal('');
  readonly receivedOn = signal('');
  /** QA D4852: a recorded receipt is shown; its form opens only to correct it. */
  readonly editingReceipt = signal(false);
  readonly cancelling = signal(false);
  readonly cancelReason = signal('');
  /** QA D4850: finance corrects a wrong send date, with a reason. */
  readonly correctingSendDate = signal(false);
  readonly sendDateNew = signal('');
  readonly sendDateReason = signal('');
  /** The latest day a date field takes: no date of a claim is in the future. */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return this.clock.today();
  }
  /**
   * QA D6206, D6311 (r94): the first day a bordereau may be sent: the day after its period, since care is still
   * given on the period's last day. The server refuses an earlier send date (InsurerClaimDates).
   */
  readonly earliestSendDate = computed(() => {
    const afterPeriod = dayAfter(this.batch()?.periodTo);
    const lastCare = this.lastCareDate();
    if (!afterPeriod) return lastCare;
    return lastCare && lastCare > afterPeriod ? lastCare : afterPeriod;
  });
  /** The latest care the bordereau claims (the service date; the discharge day of a stay), or null. */
  readonly lastCareDate = computed(() => {
    let last: string | null = null;
    for (const line of this.lines()) {
      for (const day of [line.serviceDate, line.dischargeDate]) {
        if (day && (!last || day > last)) last = day;
      }
    }
    return last;
  });
  /**
   * A bordereau sent before the rule on send dates may carry a send date earlier than the care it claims:
   * the ageing then counts days the payer never had it. The page says so and points at the correction.
   */
  readonly sendDateBeforeCare = computed(() => {
    const sent = this.batch()?.submittedOn;
    const lastCare = this.lastCareDate();
    return this.isSent() && !!sent && !!lastCare && sent < lastCare ? lastCare : null;
  });
  /** The period is not over yet: the bordereau cannot be sent today. */
  readonly periodNotOver = computed(() => {
    const earliest = this.earliestSendDate();
    return !!earliest && this.today < earliest;
  });

  /* The payer's answer on one line. */
  readonly acting = signal<{ lineId: string; mode: 'refuse' | 'writeOff' } | null>(null);
  readonly amount = signal('');
  readonly reasonClass = signal<ClaimRefusalClass>('PATIENT_SIDE');
  readonly resolution = signal<ClaimRefusalResolution>('RESUBMIT');
  readonly reason = signal('');
  /**
   * QA D4851: the day of the payer's decision, as on its statement. Review of #1687: a value of the
   * refusal form, set when it opens (start) and never moved under the reader afterwards, midnight
   * included: the day confirmed is the day sent.
   */
  readonly decidedOn = signal('');
  readonly writeOffReason = signal<ClaimWriteOffReason>('COMMERCIAL_WAIVER');
  readonly supportingDocument = signal('');
  private requestKey = newPaymentRequestKey();

  /** What may follow a refusal of the chosen class; re-billing the patient is for finance only. */
  readonly resolutions = computed<ClaimRefusalResolution[]>(() =>
    REFUSAL_RESOLUTIONS[this.reasonClass()].filter(
      (choice) => choice !== 'REBILL_PATIENT' || this.isFinance,
    ),
  );
  readonly needsWriteOff = computed(
    () => this.acting()?.mode === 'writeOff' || this.resolution() === 'WRITE_OFF_REQUEST',
  );

  constructor() {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.failed.set(false);
    this.claims
      .getBatch(this.batchId)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (batch) => {
          this.show(batch);
          this.loading.set(false);
        },
        error: () => {
          this.failed.set(true);
          this.loading.set(false);
        },
      });
  }

  private show(batch: ClaimBatch): void {
    this.batch.set(batch);
    const documents: Record<string, string> = {};
    for (const line of batch.lines ?? []) documents[line.id] = line.attachedDocuments ?? '';
    this.documents.set(documents);
    this.receivedOn.set(batch.payerReceivedOn ?? '');
    this.editingReceipt.set(false);
    if (batch.status === 'DRAFT') this.loadAvailable(batch);
  }

  private loadAvailable(batch: ClaimBatch): void {
    // Every page of the payer's open shares: a share on the second page can be claimed too.
    const open = allPages<OpenPayerShare>(
      (page, size) =>
        this.billing
          .searchHospitalPayerShares({ statuses: ['OPEN'], payerId: batch.payerId, page, size })
          .pipe(map((result) => ({ ...result, number: result?.page }))),
      100,
    );
    // QA D6206, D6311 (r94): only the shares the draft accepts (care dated in its period) are
    // offered; one the server would always refuse is never a button.
    const addable = this.claims.addableShares(this.batchId).pipe(catchError(() => of([])));
    forkJoin({ all: open, addable })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ({ all, addable: ids }) => {
          const accepted = new Set(ids ?? []);
          this.available.set(
            all.rows.filter((share) => !share.claimBatchId && accepted.has(share.id)),
          );
        },
        error: () => this.available.set([]),
      });
  }

  /** Runs one write, shows its answer (the bordereau as it now stands) and tells the user. */
  private run(call: Observable<ClaimBatch>, doneKey: string, after?: () => void): void {
    if (this.busy()) return;
    this.busy.set(true);
    call.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (batch) => {
        this.busy.set(false);
        this.show(batch);
        this.toast.success(this.translate.instant(doneKey));
        after?.();
      },
      error: (err: unknown) => {
        this.busy.set(false);
        this.markRefused(err);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('INSURER_CLAIMS.BATCH.FAILED'),
        );
      },
    });
  }

  /**
   * QA D1341 class: a 400 that names fields marks each control it names with its own reason, not a toast alone.
   * A field can be on two forms (the cancel and the refusal reason): the one on screen is marked.
   */
  private markRefused(err: unknown): void {
    const root = this.host.nativeElement;
    const idByField: Record<string, string> = {};
    for (const [field, ids] of Object.entries(FIELD_IDS)) {
      const shown = ids.find((id) => root.querySelector(`#${id}`) !== null);
      if (shown) idByField[field] = shown;
    }
    const refused = refusedFieldReasons(err, idByField);
    if (refused.length > 0) {
      refuseFields(
        root,
        refused.map(([id, message]) => ({ id, message })),
        Object.values(idByField),
      );
    }
  }

  private refuse(fieldIds: string[], key: string): void {
    const problem = this.translate.instant(key);
    refuseFields(this.host.nativeElement, fieldIds, fieldIds, problem);
    this.toast.error(problem);
  }

  /* ── Draft ── */

  addShare(share: OpenPayerShare): void {
    this.run(
      this.claims.changeShares(this.batchId, { add: [share.id] }),
      'INSURER_CLAIMS.BATCH.SHARE_ADDED',
    );
  }

  async removeShare(line: ClaimLine): Promise<void> {
    const sure = await this.confirm.ask({
      titleKey: 'INSURER_CLAIMS.BATCH.REMOVE_CONFIRM',
      params: { invoice: line.invoiceNumber ?? '' },
      confirmKey: 'INSURER_CLAIMS.BATCH.REMOVE_SHARE',
    });
    if (!sure) return;
    this.run(
      this.claims.changeShares(this.batchId, { remove: [line.shareId] }),
      'INSURER_CLAIMS.BATCH.SHARE_REMOVED',
    );
  }

  setDocuments(line: ClaimLine, value: string): void {
    this.documents.update((all) => ({ ...all, [line.id]: value ?? '' }));
  }

  saveDocuments(line: ClaimLine): void {
    const value = (this.documents()[line.id] ?? '').trim();
    if ((line.attachedDocuments ?? '') === value) return;
    this.run(
      this.claims.setLineDocuments(this.batchId, line.id, value),
      'INSURER_CLAIMS.BATCH.DOCUMENTS_SAVED',
    );
  }

  async submit(): Promise<void> {
    const batch = this.batch();
    if (!batch) return;
    // Review of #1687: the send date checked here is the one sent, whatever the shared clock does
    // while the confirmation is open (an untouched default follows midnight).
    const submittedOn = this.submittedOn();
    if (!submittedOn) {
      this.refuse(['claim-submitted-on'], 'INSURER_CLAIMS.BATCH.DATE_REQUIRED');
      return;
    }
    // QA D6206, D6311 (r94): a bordereau waits for its period to be over (the server refuses it too).
    if (this.periodNotOver()) {
      const problem = this.translate.instant('INSURER_CLAIMS.BATCH.PERIOD_NOT_OVER', {
        date: new DayMonthPipe().transform(this.earliestSendDate(), undefined, true),
      });
      refuseFields(
        this.host.nativeElement,
        ['claim-submitted-on'],
        ['claim-submitted-on'],
        problem,
      );
      this.toast.error(problem);
      return;
    }
    const sure = await this.confirm.ask({
      titleKey: 'INSURER_CLAIMS.BATCH.SUBMIT_CONFIRM',
      messageKey: this.warningPoints().length ? 'INSURER_CLAIMS.BATCH.SUBMIT_WARNINGS' : null,
      params: {
        payer: batch.payerName ?? '',
        amount: formatCfa(batch.claimedTotal, 'XOF'),
        // RT-E-02: the points listed, not the lines they are on.
        count: this.warningPoints().length,
      },
      confirmKey: 'INSURER_CLAIMS.BATCH.SUBMIT',
    });
    if (!sure) return;
    this.run(
      this.claims.submitBatch(this.batchId, {
        submittedOn,
        payerReference: this.payerReference().trim() || null,
      }),
      'INSURER_CLAIMS.BATCH.SUBMITTED',
    );
  }

  /** QA r117 M-07: the points to check, each with the invoices it is on, in the order of the lines. */
  readonly warningPoints = computed(() => {
    const byCode = new Map<string, Set<string>>();
    for (const line of this.batch()?.lines ?? []) {
      for (const code of line.warnings ?? []) {
        const invoices = byCode.get(code) ?? new Set<string>();
        invoices.add(line.invoiceNumber || '—');
        byCode.set(code, invoices);
      }
    }
    return [...byCode].map(([code, invoices]) => ({ code, invoices: [...invoices] }));
  });

  async deleteDraft(): Promise<void> {
    const sure = await this.confirm.ask({
      titleKey: 'INSURER_CLAIMS.BATCH.DELETE_CONFIRM',
      confirmKey: 'COMMON.DELETE',
    });
    if (!sure || this.busy()) return;
    this.busy.set(true);
    this.claims
      .deleteDraft(this.batchId)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('INSURER_CLAIMS.BATCH.DELETED'));
          void this.router.navigate(['/billing/bordereaux']);
        },
        error: (err: unknown) => {
          this.busy.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('INSURER_CLAIMS.BATCH.FAILED'),
          );
        },
      });
  }

  /* ── Sent ── */

  export(format: 'pdf' | 'csv'): void {
    const name = `bordereau-${this.batch()?.number ?? 'brouillon'}.${format}`;
    this.claims
      .exportBatch(this.batchId, format)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (response) => saveResponse(response, name),
        error: (err: unknown) =>
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('INSURER_CLAIMS.BATCH.EXPORT_FAILED'),
          ),
      });
  }

  saveReceipt(): void {
    if (!this.receivedOn()) {
      this.refuse(['claim-received-on'], 'INSURER_CLAIMS.BATCH.DATE_REQUIRED');
      return;
    }
    this.run(
      this.claims.recordPayerReceipt(this.batchId, { receivedOn: this.receivedOn() }),
      'INSURER_CLAIMS.BATCH.RECEIPT_SAVED',
    );
  }

  startSendDateCorrection(): void {
    this.sendDateNew.set(this.batch()?.submittedOn ?? '');
    this.sendDateReason.set('');
    this.cancelling.set(false);
    this.correctingSendDate.set(true);
  }

  async confirmSendDateCorrection(): Promise<void> {
    const submittedOn = this.sendDateNew();
    const reason = this.sendDateReason().trim();
    const missing: string[] = [];
    if (!submittedOn) missing.push('claim-send-date-new');
    if (!reason) missing.push('claim-send-date-reason');
    if (missing.length > 0) {
      this.refuse(missing, 'INSURER_CLAIMS.BATCH.ACTION_REQUIRED');
      return;
    }
    if (containsCardNumber(reason)) {
      this.refuse(['claim-send-date-reason'], 'MOBILE_MONEY.CARD_NUMBER_REFUSED');
      return;
    }
    const sure = await this.confirm.ask({
      titleKey: 'INSURER_CLAIMS.BATCH.SEND_DATE_CONFIRM',
      params: {
        number: this.batch()?.number ?? '',
        date: new DayMonthPipe().transform(submittedOn, undefined, true),
      },
      confirmKey: 'INSURER_CLAIMS.BATCH.CORRECT_SEND_DATE',
    });
    if (!sure) return;
    this.run(
      this.claims.correctSendDate(this.batchId, { submittedOn, reason }),
      'INSURER_CLAIMS.BATCH.SEND_DATE_SAVED',
      () => this.correctingSendDate.set(false),
    );
  }

  async confirmCancel(): Promise<void> {
    const reason = this.cancelReason().trim();
    if (!reason) {
      this.refuse(['claim-cancel-reason'], 'INSURER_CLAIMS.BATCH.REASON_REQUIRED');
      return;
    }
    const sure = await this.confirm.ask({
      titleKey: 'INSURER_CLAIMS.BATCH.CANCEL_CONFIRM',
      params: { number: this.batch()?.number ?? '' },
      confirmKey: 'INSURER_CLAIMS.BATCH.CANCEL',
    });
    if (!sure) return;
    this.run(this.claims.cancelBatch(this.batchId, reason), 'INSURER_CLAIMS.BATCH.CANCELLED', () =>
      this.cancelling.set(false),
    );
  }

  /** Asks for a write-off of {@code amount} of the line; another person will decide it. */
  private askWriteOff(
    line: ClaimLine,
    amount: number,
    reason: string,
    document: string,
    key: string,
  ): void {
    if (this.busy()) return;
    this.busy.set(true);
    this.claims
      .requestWriteOff(line.id, {
        amount,
        reasonCode: this.writeOffReason(),
        reason,
        supportingDocument: document,
        clientRequestId: key,
      })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.acting.set(null);
          this.toast.success(this.translate.instant('INSURER_CLAIMS.BATCH.WRITE_OFF_ASKED'));
          this.load();
        },
        error: (err: unknown) => {
          this.busy.set(false);
          this.markRefused(err);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('INSURER_CLAIMS.BATCH.FAILED'),
          );
        },
      });
  }

  /* ── The payer's answer on a line ── */

  canAct(line: ClaimLine): boolean {
    return this.canBuild && this.isSent() && line.availableAmount > 0;
  }

  start(line: ClaimLine, mode: 'refuse' | 'writeOff'): void {
    this.acting.set({ lineId: line.id, mode });
    this.amount.set(String(line.availableAmount));
    this.reasonClass.set('PATIENT_SIDE');
    this.resolution.set('RESUBMIT');
    this.reason.set('');
    this.decidedOn.set(localDateString());
    this.writeOffReason.set('COMMERCIAL_WAIVER');
    this.supportingDocument.set('');
    this.requestKey = newPaymentRequestKey();
  }

  stop(): void {
    this.acting.set(null);
  }

  setClass(value: ClaimRefusalClass): void {
    this.reasonClass.set(value);
    // The first choice the class allows: never a re-billing the reader did not ask for.
    const allowed = this.resolutions();
    const safe = allowed.find((choice) => choice !== 'REBILL_PATIENT') ?? allowed[0];
    this.resolution.set(safe);
    if (value === 'TARIFF_REDUCTION') this.writeOffReason.set('CONTRACTUAL_ADJUSTMENT');
  }

  async confirmAction(line: ClaimLine): Promise<void> {
    const acting = this.acting();
    if (!acting) return;
    const amount = wholeFrancs(this.amount());
    if (amount == null || amount > line.availableAmount) {
      this.refuse(['claim-action-amount'], 'INSURER_CLAIMS.BATCH.AMOUNT_INVALID');
      return;
    }
    const reason = this.reason().trim();
    const document = this.supportingDocument().trim();
    // Review of #1687: the statement date checked here is the one sent after the confirmation.
    const decidedOn = this.decidedOn();
    // Every blank required field is named at once, not one press at a time.
    const missing: string[] = [];
    if (!reason) missing.push('claim-action-reason');
    if (acting.mode === 'refuse' && !decidedOn) missing.push('claim-action-decided-on');
    if (this.needsWriteOff() && !document) missing.push('claim-action-document');
    if (missing.length > 0) {
      this.refuse(missing, 'INSURER_CLAIMS.BATCH.ACTION_REQUIRED');
      return;
    }
    if (containsCardNumber(reason) || containsCardNumber(document)) {
      this.refuse(['claim-action-reason'], 'MOBILE_MONEY.CARD_NUMBER_REFUSED');
      return;
    }
    const key = this.requestKey ?? '';
    if (acting.mode === 'writeOff') {
      this.askWriteOff(line, amount, reason, document, key);
      return;
    }
    if (this.resolution() === 'REBILL_PATIENT') {
      // The patient will owe this amount: a deliberate step, asked once more.
      const sure = await this.confirm.ask({
        titleKey: 'INSURER_CLAIMS.BATCH.REBILL_CONFIRM',
        params: { amount: formatCfa(amount, 'XOF'), patient: line.patientName ?? '' },
        confirmKey: 'INSURER_CLAIMS.RESOLUTION.REBILL_PATIENT',
      });
      if (!sure) return;
    }
    this.run(
      this.claims.refuseLine(line.id, {
        amount,
        reasonClass: this.reasonClass(),
        reason,
        resolution: this.resolution(),
        decidedOn,
        writeOffReason: this.resolution() === 'WRITE_OFF_REQUEST' ? this.writeOffReason() : null,
        supportingDocument: this.resolution() === 'WRITE_OFF_REQUEST' ? document : null,
        clientRequestId: key,
      }),
      'INSURER_CLAIMS.BATCH.REFUSAL_SAVED',
      () => this.acting.set(null),
    );
  }
}
