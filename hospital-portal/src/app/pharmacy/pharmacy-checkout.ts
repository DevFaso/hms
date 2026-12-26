import { MedicationLabelPipe } from './catalog-label';
import { FiscalNoticeComponent } from '../shared/fiscal-notice/fiscal-notice.component';
import { CountUnitPipe } from '../shared/pipes/count-unit.pipe';
import { map } from 'rxjs';
import { allRows } from '../shared/all-pages';
import { refusalReason } from '../shared/refusal-reason';
import {
  newPaymentRequestKey,
  paymentOutcomeUnknown,
  PAYMENT_OUTCOME_UNKNOWN_KEY,
  retryPaymentWithSameKey,
} from '../shared/payment-request-key';
import {
  Component,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  PharmacyService,
  DispenseResponse,
  PharmacyPaymentMethod,
  PharmacyPaymentRequest,
  PharmacyPaymentResponse,
  PharmacyResponse,
} from '../services/pharmacy.service';
import { AuthService } from '../auth/auth.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { ToastService } from '../core/toast.service';
import { CfaPipe } from '../shared/pipes/cfa.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { PluralKeyPipe } from '../shared/pipes/plural-key.pipe';
import { PatientIdLineComponent } from '../shared/patient-id-line/patient-id-line.component';
import { cfaAmountMessageKey, cfaAmountProblem } from '../shared/cfa-amount';
import { FieldRefusal, refuseFields } from '../shared/forms/invalid-fields';
import { withUnreadableNumbers } from '../shared/forms/number-entry';
import {
  MOBILE_MONEY_OPERATORS,
  MobileMoneyOperator,
  containsCardNumber,
  mobileMoneyOperatorLabelKey,
} from '../shared/mobile-money-operator';

/** The payment fields the checkout may refuse. */
const CHECKOUT_FIELDS = ['amount', 'operator', 'ref'];

/**
 * T-43 / T-44: pharmacy checkout and printable receipt. QA D4186 (r81): the fill picker is searched and
 * shows each amount, and the payments of the pharmacy are listed below so a receipt is reopened and
 * reprinted as first charged.
 *
 * Pharmacist picks the dispense from the pharmacy's recent fills (QA D416:
 * no more typing a dispense UUID), selects payment method (Espèces / Mobile Money / Assurance),
 * posts to the backend, and the printable receipt slides in. Patient-facing text
 * is in French and is hardcoded in the template for now; moving copy to
 * ngx-translate keys is a follow-up task.
 */
/** The fill picker, refused when blank (QA D1306). */
const DISPENSE_PICK_IDS = ['dispenseId'];

/**
 * Review of #1408: what a paid fill still owes its patient (the insurer's share fell after they paid), or null.
 * A fill with this is offered at the checkout as a top-up of exactly that amount.
 */
export function topUpDue(d: DispenseResponse | null | undefined): number | null {
  const due = d?.patientDueAmount;
  return d?.paid === true && typeof due === 'number' && due > 0 ? due : null;
}

/** QA D4186: how many payments one page of the receipt history loads. */
const HISTORY_PAGE_SIZE = 20;

/** Lower case, without accents: « Kaboré » is found by « kabore ». */
function folded(text: string | null | undefined): string {
  return (text ?? '').normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
}

/**
 * What the pharmacy checkout takes. QA D1611 (round 44): never INSURANCE. It
 * printed "Total payé" and counted the insurer's share as collected, with no
 * claim to the payer; the server refuses it now. The insurer's share of a
 * dispense is a pharmacy claim, not a checkout payment.
 */
export const PHARMACY_CHECKOUT_METHODS: readonly {
  value: PharmacyPaymentMethod;
  labelKey: string;
}[] = [
  { value: 'CASH', labelKey: 'PORTAL.ENUM.PAYMENT_METHOD.CASH' },
  { value: 'MOBILE_MONEY', labelKey: 'PORTAL.ENUM.PAYMENT_METHOD.MOBILE_MONEY' },
];

import { PhonePipe } from '../shared/pipes/phone.pipe';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
import { isRecordAbsent } from '../shared/load-failure';
@Component({
  selector: 'app-pharmacy-checkout',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    NumberEntryDirective,
    MedicationLabelPipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    CfaPipe,
    CountUnitPipe,
    PhonePipe,
    DateTimePipe,
    PluralKeyPipe,
    PatientIdLineComponent,
    FiscalNoticeComponent,
  ],
  templateUrl: './pharmacy-checkout.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './pharmacy-checkout.scss',
})
export class PharmacyCheckoutComponent implements OnInit {
  readonly capabilities = inject(ActingCapabilitiesService);
  private readonly svc = inject(PharmacyService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  dispenseId = '';
  amount: number | null = null;
  paymentMethod: PharmacyPaymentMethod = 'CASH';
  referenceNumber = '';
  /** Billing plan PR 9: Orange Money and Moov Money are totalled apart at the close. */
  mobileMoneyOperator: MobileMoneyOperator | null = null;
  readonly mobileMoneyOperators = MOBILE_MONEY_OPERATORS;
  readonly operatorLabelKey = mobileMoneyOperatorLabelKey;
  notes = '';

  loading = signal(false);
  /**
   * Billing plan PR 11 (QA D2430): one key per dispense loaded for checkout, sent with every press, so a
   * payment whose answer was lost is answered again, not recorded twice. Kept while the same dispense stays.
   */
  paymentKey: string | undefined;
  /** The fill and the amount the key was made for: a top-up is another payment, so it gets its own key. */
  private keyedDispenseId: string | null = null;
  readonly topUpDue = topUpDue;
  /** QA D416: the cashier picks a fill from the pharmacy's list. */
  pharmacies = signal<PharmacyResponse[]>([]);
  selectedPharmacyId = signal('');
  dispenses = signal<DispenseResponse[]>([]);
  dispensesLoading = signal(false);
  /** The pharmacy directory could not be read: no pharmacy, so no dispense was ever asked for. */
  readonly pharmaciesLoadFailed = signal(false);
  readonly pharmaciesLoading = signal(false);
  /** A lookup answered: only then can the till say there is nothing to collect. */
  readonly dispensesAnswered = signal(false);
  /** QA r117: the last read failed; said as such with a retry, never as an empty list. */
  readonly dispensesLoadFailed = signal(false);
  /** Only the latest read's answer is applied; an older one landing late changes nothing. */
  private dispensesRequest = 0;
  dispense = signal<DispenseResponse | null>(null);
  receipt = signal<PharmacyPaymentResponse | null>(null);

  /**
   * QA D4186 (r81): the fill was chosen in one long drop-down with no search and no amount. What the
   * cashier types narrows the list by the patient's name, the record number or the medication.
   */
  readonly dispenseSearch = signal('');
  readonly shownDispenses = computed(() => {
    const term = folded(this.dispenseSearch().trim());
    const picked = this.dispenseId;
    return this.dispenses().filter(
      (d) =>
        !term ||
        d.id === picked ||
        folded(`${d.patientName ?? ''} ${d.patientMrn ?? ''} ${d.medicationName ?? ''}`).includes(
          term,
        ),
    );
  });

  /**
   * QA D4186 (r81): a paid receipt could not be opened again: after « Nouveau paiement » or a reload the paid
   * fill left the picker and no page showed it. The pharmacy's payments, newest first, each reopened and
   * reprinted as first charged (a « Duplicata »).
   */
  readonly history = signal<PharmacyPaymentResponse[]>([]);
  readonly historyLoading = signal(false);
  readonly historyFailed = signal(false);
  readonly historyMore = signal(false);
  readonly historySearch = signal('');
  private historyPage = 0;
  readonly shownHistory = computed(() => {
    const term = folded(this.historySearch().trim());
    return this.history().filter(
      (p) =>
        !term ||
        folded(
          `${p.receiptNumber ?? ''} ${p.receipt?.patientName ?? ''} ${p.receipt?.patientMrn ?? ''} ${
            p.receipt?.medicationName ?? ''
          } ${p.referenceNumber ?? ''}`,
        ).includes(term),
    );
  });

  readonly methods = PHARMACY_CHECKOUT_METHODS;

  ngOnInit(): void {
    this.loadPharmacies();
  }

  loadPharmacies(): void {
    this.pharmaciesLoading.set(true);
    // QA D1347: every pharmacy (all pages), not the first 100.
    allRows((page, size) => this.svc.listStores(page, size)).subscribe({
      next: (list) => {
        this.pharmacies.set(list);
        this.pharmaciesLoadFailed.set(false);
        this.pharmaciesLoading.set(false);
        if (list.length > 0) {
          this.selectPharmacy(list[0].id);
        } else {
          // The directory answered and holds no pharmacy: nothing to collect is the truth.
          this.dispensesAnswered.set(true);
        }
      },
      error: () => {
        // Without a pharmacy no dispense is asked for: this is the failure the till must show.
        this.pharmaciesLoadFailed.set(true);
        this.pharmaciesLoading.set(false);
        this.toast.error(this.translate.instant('PHARMACY.PHARMACIES_LOAD_FAILED'));
      },
    });
  }

  selectPharmacy(id: string): void {
    this.selectedPharmacyId.set(id);
    this.dispenseId = '';
    this.dispense.set(null);
    this.dispenseSearch.set('');
    this.historySearch.set('');
    this.loadDispenses();
    this.loadHistory();
  }

  /** QA D4186: the first page of the pharmacy's payments (newest first), or the next one. */
  loadHistory(more = false): void {
    const pharmacyId = this.selectedPharmacyId();
    if (!pharmacyId) {
      this.history.set([]);
      return;
    }
    const page = more ? this.historyPage + 1 : 0;
    this.historyLoading.set(true);
    this.historyFailed.set(false);
    this.svc.listPaymentsByPharmacy(pharmacyId, page, HISTORY_PAGE_SIZE).subscribe({
      next: (res) => {
        if (pharmacyId !== this.selectedPharmacyId()) return;
        const rows = res?.data?.content ?? [];
        this.historyPage = page;
        this.history.set(more ? [...this.history(), ...rows] : rows);
        this.historyMore.set(page + 1 < (res?.data?.totalPages ?? 0));
        this.historyLoading.set(false);
      },
      error: () => {
        if (pharmacyId !== this.selectedPharmacyId()) return;
        this.historyFailed.set(true);
        this.historyLoading.set(false);
      },
    });
  }

  /**
   * QA D4186: opens a payment of the history as its receipt. Read again from the server, so the lines are
   * the ones kept when it was taken; the answer is marked as a duplicate.
   */
  reopenReceipt(payment: PharmacyPaymentResponse): void {
    this.loading.set(true);
    this.svc.getPayment(payment.id).subscribe({
      next: (res) => {
        this.dispenseId = '';
        this.dispense.set(null);
        this.receipt.set(res?.data ?? payment);
        this.loading.set(false);
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('R81_DISPENSING.HISTORY.OPEN_FAILED'),
        );
        this.loading.set(false);
      },
    });
  }

  /** QA D4186: a receipt read again later is a duplicate; the answer to a payment just taken is not. */
  isDuplicate(receipt: PharmacyPaymentResponse): boolean {
    return receipt.receipt?.duplicate === true;
  }

  /**
   * QA D416: the pharmacy's recent fills that can still be paid. A cancelled
   * one cannot be, and (QA D843) a paid one is not offered again: the server
   * already refuses a second charge, the cashier must not be shown one. Review of
   * #1408: unless its patient now owes more (the insurer's share fell): it is
   * offered as a top-up.
   */
  loadDispenses(): void {
    const pharmacyId = this.selectedPharmacyId();
    const request = ++this.dispensesRequest;
    if (!pharmacyId) {
      this.dispenses.set([]);
      return;
    }
    this.dispensesAnswered.set(false);
    this.dispensesLoading.set(true);
    // QA D1347: every dispense of the pharmacy (all pages), not the 50 newest:
    // an older unpaid dispense was never offered at the till.
    allRows((page, size) =>
      this.svc.listDispensesByPharmacy(pharmacyId, page, size).pipe(map((r) => r?.data)),
    ).subscribe({
      next: (rows) => {
        if (request !== this.dispensesRequest) return;
        this.dispenses.set(
          rows.filter((d) => d.status !== 'CANCELLED' && (d.paid !== true || topUpDue(d) !== null)),
        );
        this.dispensesLoadFailed.set(false);
        this.dispensesAnswered.set(true);
        this.dispensesLoading.set(false);
      },
      error: () => {
        if (request !== this.dispensesRequest) return;
        // QA r117: the till offers nothing it could not read, and says the read failed: an empty
        // select under « aucune délivrance à encaisser » sent a patient away unpaid.
        this.dispenses.set([]);
        this.dispensesLoadFailed.set(true);
        this.dispensesLoading.set(false);
        this.toast.error(this.translate.instant('PHARMACY_CHECKOUT.DISPENSES_LOAD_FAILED'));
      },
    });
  }

  /** QA D416: picking a fill loads it, priced by the server. */
  pickDispense(id: string): void {
    this.dispenseId = id;
    if (!id) {
      this.dispense.set(null);
      this.amount = null;
      return;
    }
    this.loadDispense();
  }

  /** QA D843: this dispense already carries a payment and owes nothing more; nothing is taken twice. */
  isPaid(): boolean {
    return this.dispense()?.paid === true && !this.isTopUp();
  }

  /** Review of #1408: a paid fill whose patient owes more; the checkout takes exactly that. */
  isTopUp(): boolean {
    return topUpDue(this.dispense()) !== null;
  }

  /** QA D264: the server priced this dispense, so the amount is fixed. */
  hasCharge(): boolean {
    const charge = this.dispense()?.chargeAmount;
    return charge !== null && charge !== undefined;
  }

  loadDispense(): void {
    if (!this.dispenseId) {
      // QA D1306 (round 28): the fill picker is marked, not only a toast.
      const message = this.translate.instant('PHARMACY.CHECKOUT_DISPENSE_ID_REQUIRED');
      refuseFields(this.host.nativeElement, DISPENSE_PICK_IDS, DISPENSE_PICK_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], DISPENSE_PICK_IDS, '');
    this.loading.set(true);
    this.svc.getDispense(this.dispenseId).subscribe({
      next: (res) => {
        const loaded = res?.data ?? null;
        // QA D264: the amount is the dispense's charge, never a typed figure.
        // QA D3408 (r70): with an insurer share, the patient pays the rest only.
        // Review of #1408: on a top-up, exactly what the patient still owes.
        const amount =
          topUpDue(loaded) ?? loaded?.patientShareAmount ?? loaded?.chargeAmount ?? null;
        const keyedFor = loaded ? `${loaded.id}:${topUpDue(loaded) === null ? '' : amount}` : null;
        if (keyedFor !== this.keyedDispenseId) {
          this.keyedDispenseId = keyedFor;
          this.paymentKey = loaded ? newPaymentRequestKey() : undefined;
        }
        this.dispense.set(loaded);
        this.amount = amount;
        this.loading.set(false);
      },
      error: (err) => {
        // QA r121 S-1: "not found" only on the server's 404; any other failure is a failed read.
        this.toast.error(
          refusalReason(err) ??
            this.translate.instant(
              isRecordAbsent(err)
                ? 'PHARMACY.CHECKOUT_DISPENSE_NOT_FOUND'
                : 'COMMON.RECORD_LOAD_FAILED',
            ),
        );
        this.dispense.set(null);
        this.loading.set(false);
      },
    });
  }

  submit(): void {
    if (!this.capabilities.canWrite('moneyWrite')) return;
    const d = this.dispense();
    if (!d) {
      this.toast.error(this.translate.instant('PHARMACY.CHECKOUT_LOAD_DISPENSE_FIRST'));
      return;
    }
    if (d.paid === true && topUpDue(d) === null) {
      this.toast.error(this.translate.instant('PHARMACY_CHECKOUT.ALREADY_PAID'));
      return;
    }
    // QA D204 / D1089: an amount first, then whole francs (the franc CFA has no minor unit).
    const amount = this.amount;
    const amountProblem = cfaAmountProblem(amount);
    // QA D1306 (round 28): every refused field is marked (aria-invalid, its
    // own reason under it, focus on the first) in one press; a toast alone
    // named none of them.
    const refusals: FieldRefusal[] = [];
    if (amountProblem || amount === null) {
      refusals.push({
        id: 'amount',
        message: this.translate.instant(
          cfaAmountMessageKey(amountProblem ?? 'required', 'PHARMACY.CHECKOUT_INVALID_AMOUNT'),
        ),
      });
    }
    // QA D1033: a mobile-money payment is recorded with the transaction
    // reference the patient's phone shows; the server refuses one without it.
    if (this.paymentMethod === 'MOBILE_MONEY' && !this.mobileMoneyOperator) {
      refusals.push({
        id: 'operator',
        message: this.translate.instant('MOBILE_MONEY.OPERATOR_REQUIRED'),
      });
    }
    if (this.paymentMethod === 'MOBILE_MONEY' && !this.referenceNumber.trim()) {
      refusals.push({
        id: 'ref',
        message: this.translate.instant('PHARMACY_CHECKOUT.REFERENCE_REQUIRED'),
      });
    } else if (containsCardNumber(this.referenceNumber)) {
      // Owner decision D-15: never a card number (the server refuses it too).
      refusals.push({
        id: 'ref',
        message: this.translate.instant('MOBILE_MONEY.CARD_NUMBER_REFUSED'),
      });
    }
    // An unreadable amount ("1500,5" in a Firefox or Safari field) reads as
    // empty: it is refused as such, not as an amount left out.
    const checked = withUnreadableNumbers(
      this.host.nativeElement,
      CHECKOUT_FIELDS,
      refusals,
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    if (checked.length > 0 || amount === null) {
      refuseFields(this.host.nativeElement, checked, CHECKOUT_FIELDS);
      this.toast.error(checked.map((r) => r.message).join(' '));
      return;
    }
    refuseFields(this.host.nativeElement, [], CHECKOUT_FIELDS);
    const hospitalId = this.auth.getHospitalId();
    const userId = this.auth.getUserId();
    if (!hospitalId || !userId) {
      this.toast.error(this.translate.instant('PHARMACY.CHECKOUT_USER_OR_HOSPITAL_MISSING'));
      return;
    }

    const req: PharmacyPaymentRequest = {
      dispenseId: d.id,
      patientId: d.patientId,
      hospitalId,
      paymentMethod: this.paymentMethod,
      amount,
      currency: 'XOF',
      referenceNumber: this.referenceNumber.trim() || undefined,
      ...(this.paymentMethod === 'MOBILE_MONEY' && this.mobileMoneyOperator
        ? { mobileMoneyOperator: this.mobileMoneyOperator }
        : {}),
      receivedBy: userId,
      notes: this.notes || undefined,
      ...(this.paymentKey ? { clientRequestId: this.paymentKey } : {}),
    };

    this.loading.set(true);
    this.svc
      .createPayment(req)
      .pipe(retryPaymentWithSameKey(this.paymentKey))
      .subscribe({
        next: (res) => {
          this.receipt.set(res?.data ?? null);
          this.toast.success(this.translate.instant('PHARMACY.PAYMENT_RECORDED'));
          this.loading.set(false);
        },
        error: (err) => {
          if (paymentOutcomeUnknown(err)) {
            // QA D2430: no answer is not a failure; pressing again with the same key records nothing twice.
            this.toast.warning(this.translate.instant(PAYMENT_OUTCOME_UNKNOWN_KEY));
          } else {
            this.toast.error(
              refusalReason(err) ?? this.translate.instant('PHARMACY.PAYMENT_FAILED'),
            );
          }
          this.loading.set(false);
        },
      });
  }

  /** QA D2310: the quantity the receipt prints: the server's line, else the dispense on screen. */
  receiptQuantity(receipt: PharmacyPaymentResponse): number | null {
    const quantity = receipt.receipt?.quantity ?? this.dispense()?.quantityDispensed ?? null;
    return quantity !== null && quantity > 0 ? quantity : null;
  }

  printReceipt(): void {
    window.print();
  }

  reset(): void {
    this.loadDispenses();
    this.loadHistory();
    this.dispenseSearch.set('');
    this.dispenseId = '';
    this.amount = null;
    this.paymentMethod = 'CASH';
    this.referenceNumber = '';
    this.mobileMoneyOperator = null;
    this.notes = '';
    this.dispense.set(null);
    this.receipt.set(null);
  }

  methodLabel(m: PharmacyPaymentMethod): string {
    const key = this.methods.find((x) => x.value === m)?.labelKey;
    return key ? this.translate.instant(key) : m;
  }
}
