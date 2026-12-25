import { allRows, PageSlice } from '../../shared/all-pages';
import { refusalReason } from '../../shared/refusal-reason';
import {
  newPaymentRequestKey,
  paymentOutcomeUnknown,
  PAYMENT_OUTCOME_UNKNOWN_KEY,
  retryPaymentWithSameKey,
} from '../../shared/payment-request-key';
import {
  Component,
  Input,
  Output,
  EventEmitter,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { CfaPipe } from '../../shared/pipes/cfa.pipe';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { ReceptionQueueItem, ReceptionService } from '../reception.service';
import { ToastService } from '../../core/toast.service';
import { DocumentContextService } from '../../core/document-context.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { DialogFocusDirective } from '../../shared/a11y/dialog-focus.directive';
import { DESK_PAYMENT_METHODS, deskMethodNeedsReference } from '../desk-payment-methods';
import { BillingService, PaymentRow } from '../../services/billing.service';
import { saveResponse } from '../../shared/download-file';
import { FieldRefusal, refuseFields } from '../../shared/forms/invalid-fields';
import { withUnreadableNumbers } from '../../shared/forms/number-entry';
import { amountStillDue, pendingDeclared } from '../../shared/payment-prefill';
import { formatCfa } from '../../shared/i18n/app-locale';

/** The fields the collect dialog may refuse. */
const PAY_FIELDS = ['invSelect', 'payAmt', 'payOperator', 'payRef'];
import {
  CFA_AMOUNT_REQUIRED_KEY,
  cfaAmountMessageKey,
  cfaAmountProblem,
} from '../../shared/cfa-amount';
import { PluralKeyPipe } from '../../shared/pipes/plural-key.pipe';
import { DashPipe } from '../../shared/pipes/dash.pipe';
import {
  MOBILE_MONEY_OPERATORS,
  MobileMoneyOperator,
  containsCardNumber,
  isMobileMoney,
} from '../../shared/mobile-money-operator';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';
import { ListLoadFailedComponent } from '../../shared/list-load-failed/list-load-failed.component';

interface OpenInvoice {
  id: string;
  invoiceNumber: string;
  totalAmount: number;
  amountPaid: number;
  balanceDue: number;
  status: string;
  currency?: string | null;
}

@Component({
  selector: 'app-payment-pending-panel',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    NumberEntryDirective,
    DashPipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    CfaPipe,
    DialogFocusDirective,
    PluralKeyPipe,
  ],
  templateUrl: './payment-pending-panel.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './payment-pending-panel.component.scss',
})
export class PaymentPendingPanelComponent {
  @Input() items: ReceptionQueueItem[] = [];

  /**
   * QA D4236 (r81): one row per patient, with every visit time of the day: the balance and the invoices are the
   * patient's, so two visits never show as two identical rows.
   */
  get rows(): { item: ReceptionQueueItem; times: string | null }[] {
    const byPatient = new Map<string, { item: ReceptionQueueItem; times: string[] }>();
    for (const item of this.items) {
      const row = byPatient.get(item.patientId);
      if (row) {
        if (item.appointmentTime) row.times.push(item.appointmentTime);
      } else {
        byPatient.set(item.patientId, {
          item,
          times: item.appointmentTime ? [item.appointmentTime] : [],
        });
      }
    }
    return [...byPatient.values()].map(({ item, times }) => ({
      item,
      times: times.length ? times.join(', ') : null,
    }));
  }
  @Output() patientClicked = new EventEmitter<string>();
  @Output() paymentCollected = new EventEmitter<void>();

  private readonly receptionService = inject(ReceptionService);
  /** Review of #1729: another patient's payment lets the previous patient's receipt go. */
  private readonly documentContext = inject(DocumentContextService);
  /** The patient whose documents this page last asked for: a close and reopen of it is no change. */
  private documentSubjectId: string | null = null;
  private readonly http = inject(HttpClient);
  private readonly toast = inject(ToastService);
  /** r96: a platform administrator holding no role at the hospital reads what is owed; a payment is taken by a role held there. */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly translate = inject(TranslateService);
  private readonly billing = inject(BillingService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  payingItem = signal<ReceptionQueueItem | null>(null);
  openInvoices = signal<OpenInvoice[]>([]);
  selectedInvoiceId = signal<string | null>(null);
  payAmount = signal<number | null>(null);
  payMethod = signal<string>('CASH');
  /** QA D948: the operator or policy reference of a Mobile Money or insurance payment. */
  payReference = signal('');
  /** Billing plan PR 9: Orange Money and Moov Money are totalled apart at the close. */
  payOperator = signal<MobileMoneyOperator | null>(null);
  readonly mobileMoneyOperators = MOBILE_MONEY_OPERATORS;
  readonly payIsMobileMoney = computed(() => isMobileMoney(this.payMethod()));
  readonly methods = DESK_PAYMENT_METHODS;
  readonly needsReference = computed(() => deskMethodNeedsReference(this.payMethod()));
  /** The selected invoice's currency (francs CFA unless the invoice says otherwise). */
  readonly selectedCurrency = computed(
    () => this.openInvoices().find((inv) => inv.id === this.selectedInvoiceId())?.currency ?? null,
  );
  paying = signal(false);
  /** Billing plan PR 11 (QA D2430): one key per opening of the collect dialog, sent with every press. */
  payKey: string | undefined;
  loadingInvoices = signal(false);
  /** QA r117: the last read failed; said as such with a retry, never as an empty list. */
  readonly invoicesLoadFailed = signal(false);
  /** Only the latest read's answer is applied; an older one landing late changes nothing. */
  private invoicesRequest = 0;
  /** The patient whose invoices were last asked for; « Réessayer » asks again for the same one. */
  private invoicesPatientId = '';
  /**
   * QA D1321 (round 29): what the patient declared on the selected invoice and
   * staff have not confirmed yet. The dialog says it, prefills only what is
   * still due, and refuses more.
   */
  pending = signal(0);

  openPayDialog(item: ReceptionQueueItem): void {
    if (!this.capabilities.canWrite('moneyWrite')) return;
    // Review of #1729: another patient's payment on the same panel: the previous patient's
    // receipt still on its way is cancelled.
    if (this.documentSubjectId !== item.patientId) this.documentContext.subjectChanged();
    this.documentSubjectId = item.patientId;
    this.payKey = newPaymentRequestKey();
    this.payingItem.set(item);
    this.payAmount.set(null);
    this.payMethod.set('CASH');
    this.payReference.set('');
    this.payOperator.set(null);
    this.selectedInvoiceId.set(null);
    this.pending.set(0);
    this.openInvoices.set([]);
    this.loadInvoices(item.patientId);
  }

  /** An invoice picked in the select (or the only one): prefill what is still due on it. */
  selectInvoice(invoiceId: string | null): void {
    this.selectedInvoiceId.set(invoiceId);
    this.pending.set(0);
    const inv = this.openInvoices().find((i) => i.id === invoiceId);
    this.payAmount.set(inv ? this.balanceOf(inv) : null);
    if (!inv) return;
    this.billing.listPayments(inv.id).subscribe({
      next: (rows) => {
        if (this.selectedInvoiceId() !== inv.id) return;
        const pending = pendingDeclared(rows);
        this.pending.set(pending);
        // Only the untouched prefill moves: an amount the reader typed stays.
        if (pending > 0 && this.payAmount() === this.balanceOf(inv)) {
          this.payAmount.set(amountStillDue(this.balanceOf(inv), pending));
        }
      },
      error: () => this.pending.set(0),
    });
  }

  /** The most the desk may take on the selected invoice: its balance less what is pending. */
  maxCollectable(): number | null {
    const inv = this.openInvoices().find((i) => i.id === this.selectedInvoiceId());
    return inv ? Math.max(this.balanceOf(inv) - this.pending(), 0) : null;
  }

  /** QA r117: « Réessayer » after the patient's invoices could not be read. */
  retryInvoices(): void {
    if (this.invoicesPatientId) this.loadInvoices(this.invoicesPatientId);
  }

  private loadInvoices(patientId: string): void {
    // Another patient's failure is not this one's.
    if (patientId !== this.invoicesPatientId) this.invoicesLoadFailed.set(false);
    this.invoicesPatientId = patientId;
    const request = ++this.invoicesRequest;
    this.loadingInvoices.set(true);
    // QA D1347: every invoice of the patient (all pages), not the 20 newest —
    // an older open invoice was never offered for payment.
    allRows((page, size) =>
      this.http.get<PageSlice<OpenInvoice>>(`/billing-invoices/patient/${patientId}`, {
        params: new HttpParams()
          .set('page', page)
          .set('size', size)
          .append('sort', 'createdAt,desc')
          .append('sort', 'id,desc'),
      }),
    ).subscribe({
      next: (invoices) => {
        if (request !== this.invoicesRequest) return;
        const open = invoices.filter(
          (inv) =>
            inv.status !== 'PAID' &&
            inv.status !== 'CANCELLED' &&
            inv.status !== 'DRAFT' &&
            (inv.balanceDue ?? inv.totalAmount - (inv.amountPaid ?? 0)) > 0,
        );
        this.openInvoices.set(open);
        if (open.length === 1) this.selectInvoice(open[0].id);
        this.invoicesLoadFailed.set(false);
        this.loadingInvoices.set(false);
      },
      error: () => {
        if (request !== this.invoicesRequest) return;
        // QA r117: nothing is offered that could not be read, and the desk is told the read
        // failed: « aucune facture ouverte » would send away a patient who owes.
        this.openInvoices.set([]);
        this.invoicesLoadFailed.set(true);
        this.toast.error(this.translate.instant('RECEPTION.LOAD_INVOICES_FAILED'));
        this.loadingInvoices.set(false);
      },
    });
  }

  /** The amount still due on an invoice. */
  balanceOf(inv: OpenInvoice): number {
    return inv.balanceDue ?? inv.totalAmount - (inv.amountPaid ?? 0);
  }

  closePayDialog(): void {
    this.payingItem.set(null);
  }

  submitPayment(): void {
    if (!this.capabilities.canWrite('moneyWrite')) return;
    const invoiceId = this.selectedInvoiceId();
    const amount = this.payAmount();
    const method = this.payMethod();
    const reference = this.payReference().trim();
    // QA D1089: the button is never dead; an empty field says what is missing.
    // QA D1296 (round 28): every refused field in one press, each with its
    // own reason (the amount's reason was printed under every field, so the
    // invoice was refused only once the amount was valid).
    const amountProblem = cfaAmountProblem(amount);
    const required = this.translate.instant('COMMON.FIELD_REQUIRED');
    const refusals: FieldRefusal[] = [];
    if (!invoiceId) refusals.push({ id: 'invSelect', message: required });
    const max = this.maxCollectable();
    if (amountProblem) {
      refusals.push({
        id: 'payAmt',
        message: this.translate.instant(
          cfaAmountMessageKey(amountProblem, CFA_AMOUNT_REQUIRED_KEY),
        ),
      });
    } else if (max !== null && amount !== null && amount > max) {
      // QA D1321: more than is still due once the patient's declaration is
      // left out — the server refuses it; say it on the field first.
      const currency = this.selectedCurrency();
      refusals.push({
        id: 'payAmt',
        message:
          this.pending() > 0
            ? this.translate.instant('RECEPTION.PAYMENT_EXCEEDS_WITH_PENDING', {
                max: formatCfa(max, currency),
                pending: formatCfa(this.pending(), currency),
              })
            : this.translate.instant('BILLING.PAYMENT_EXCEEDS_BALANCE'),
      });
    }
    if (this.payIsMobileMoney() && !this.payOperator()) {
      refusals.push({
        id: 'payOperator',
        message: this.translate.instant('MOBILE_MONEY.OPERATOR_REQUIRED'),
      });
    }
    if (this.needsReference() && !reference) refusals.push({ id: 'payRef', message: required });
    else if (containsCardNumber(reference)) {
      // Owner decision D-15: never a card number (the server refuses it too).
      refusals.push({
        id: 'payRef',
        message: this.translate.instant('MOBILE_MONEY.CARD_NUMBER_REFUSED'),
      });
    }
    // An unreadable amount ("1500,5" in a Firefox or Safari field) reads as
    // empty: it is refused as such, not as an amount left out.
    const checked = withUnreadableNumbers(
      this.host.nativeElement,
      PAY_FIELDS,
      refusals,
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    if (checked.length > 0 || !invoiceId || !amount) {
      refuseFields(this.host.nativeElement, checked, PAY_FIELDS);
      return;
    }
    refuseFields(this.host.nativeElement, [], PAY_FIELDS);

    this.paying.set(true);
    const key = this.payKey;
    this.receptionService
      .recordPayment(
        invoiceId,
        amount,
        method,
        reference || undefined,
        this.payIsMobileMoney() ? (this.payOperator() ?? undefined) : undefined,
        key,
      )
      .pipe(retryPaymentWithSameKey(key))
      .subscribe({
        next: () => {
          this.paying.set(false);
          this.closePayDialog();
          this.paymentCollected.emit();
          this.toast.success(this.translate.instant('RECEPTION.PAYMENT_RECORDED'));
          this.downloadReceipt(invoiceId);
        },
        error: (err) => {
          this.paying.set(false);
          if (paymentOutcomeUnknown(err)) {
            // QA D2430: no answer is not a failure. The dialog keeps its key: pressing again is safe.
            this.toast.warning(this.translate.instant(PAYMENT_OUTCOME_UNKNOWN_KEY));
          } else {
            this.toast.error(
              refusalReason(err) ?? this.translate.instant('RECEPTION.PAYMENT_FAILED'),
            );
          }
        },
      });
  }

  /**
   * QA D1022: the receipt of the payment just taken, handed to the patient as
   * at check-in (D975). The payment endpoint answers with the invoice, so the
   * newest payment on it is the one recorded here.
   */
  private downloadReceipt(invoiceId: string): void {
    this.billing.listPayments(invoiceId).subscribe({
      next: (payments) => {
        const latest = newestPayment(payments);
        if (!latest) return;
        this.billing.getReceiptPdf(invoiceId, latest.id).subscribe({
          next: (res) => saveResponse(res, 'recu.pdf'),
          error: (err: unknown) =>
            this.toast.error(
              refusalReason(err) ?? this.translate.instant('RECEPTION.RECEIPT_FAILED'),
            ),
        });
      },
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('RECEPTION.RECEIPT_FAILED')),
    });
  }
}

/** The payment recorded last (its creation time, else its payment date). */
export function newestPayment(payments: PaymentRow[]): PaymentRow | null {
  const when = (p: PaymentRow) => p.createdAt ?? p.paymentDate ?? '';
  return [...payments].sort((a, b) => when(b).localeCompare(when(a)))[0] ?? null;
}
