import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextService } from '../core/role-context.service';
import { PharmacyEyebrowComponent } from '../shared/pharmacy-eyebrow/pharmacy-eyebrow.component';
import { AuthService } from '../auth/auth.service';
import { HospitalOfPipe } from '../shared/hospital-names/hospital-of.pipe';
import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { CountUnitPipe, countUnit } from '../shared/pipes/count-unit.pipe';
import { allRows } from '../shared/all-pages';
import { FocusOnRenderDirective } from '../shared/a11y/focus-on-render.directive';
import { refusalReason } from '../shared/refusal-reason';
import { blankFields, refuseFields } from '../shared/forms/invalid-fields';
import { withUnreadableNumbers } from '../shared/forms/number-entry';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { PluralKeyPipe } from '../shared/i18n/plural-key';
import { KeyLabelPipe } from '../shared/pipes/key-label.pipe';
import {
  Component,
  ElementRef,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Observable, combineLatest, map, of } from 'rxjs';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { earlierLotWithStock, fefoFirstLot } from './fefo-lots';
import { ToastService } from '../core/toast.service';
import {
  PharmacyService,
  PharmacyResponse,
  InventoryItemResponse,
  StockLotResponse,
  StockTransactionRequest,
  StockTransactionResponse,
  StockWitnessCandidate,
  ReturnableDispense,
  ReturnableTransfer,
  RETURNED_STOCK_CONDITIONS,
  ReturnedStockCondition,
  QuarantineLine,
} from '../services/pharmacy.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { currentLocale } from '../shared/i18n/app-locale';
import { serverInstant } from '../shared/date-utils';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { joinReasons, missingRequiredMessage } from '../shared/required-fields';
import { PharmacyMoneyService } from '../services/pharmacy-money.service';
import {
  BillingDeferralService,
  DEFAULT_MEDICINE_REFUND_REASONS,
  MedicineRefundReason,
} from '../services/billing-deferral.service';
/** The calendar day of an instant in the reader's zone, as `YYYY-MM-DD` (what a date input holds). */
function localDay(d: Date): string {
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const dd = String(d.getDate()).padStart(2, '0');
  return `${d.getFullYear()}-${mm}-${dd}`;
}

/** QA D1051: a fill reference as stored: an optional lot (older rows: "lot X"), then the minute. */
const RETURN_FILL_REF = /^(?:lot\s+)?(?:(\S+)\s+)?(\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2})$/i;

/**
 * P-06: stock-adjustment uses a single generic form across five transaction types,
 * which lets users record an ADJUSTMENT without a reason code or a TRANSFER
 * without naming a destination. We render a type selector, then conditionally
 * surface only the fields that make sense for the chosen type and enforce
 * type-specific required fields client-side.
 *
 * This is a frontend-only refinement that reuses existing API fields. Backend
 * support for first-class supplier / PO / expiry / cost fields is a follow-up
 * (would require new StockTransactionRequest fields + a Liquibase migration).
 */
type TxType =
  | 'RECEIPT'
  | 'DISPENSE'
  | 'ADJUSTMENT'
  | 'TRANSFER'
  | 'RETURN'
  | 'QUARANTINE'
  | 'DESTRUCTION'
  // QA D2681 (r82): a nurse's draw from a ward store.
  | 'WARD_DRAW'
  // QA R97-35: a pack conversion (no stock moves; never typed on this form).
  | 'CONVERSION'
  // QA R97-28: the discarded remainder of a controlled dose (no stock moves; written by the dose).
  | 'ADMINISTRATION_WASTE';

const ADJUSTMENT_REASON_CODES = [
  'DAMAGE',
  'EXPIRY_WRITE_OFF',
  'CYCLE_COUNT_VARIANCE',
  'CONTROLLED_DISCREPANCY',
] as const;

/**
 * QA D1243: the reasons that only take stock off the shelf. A positive
 * "Détérioration" added two units; a write-off never adds (the server refuses
 * it too). The count variances can go either way.
 */
const WRITE_OFF_REASON_CODES: ReadonlySet<string> = new Set(['DAMAGE', 'EXPIRY_WRITE_OFF']);
/** The client twin of the server's `stockTransaction.writeOff.mustRemove` (field `quantity`). */
const WRITE_OFF_KEY = 'PHARMACY.WRITE_OFF_REMOVES_ONLY';

/** QA D337: reason codes written by other clients, mapped to the form's codes. */
const LEGACY_REASON_CODES: Readonly<Record<string, string>> = {
  DAMAGED: 'DAMAGE',
  EXPIRED: 'EXPIRY_WRITE_OFF',
  EXPIRY: 'EXPIRY_WRITE_OFF',
};

/** Every field the movement form may refuse (QA D1306). */
const TX_FIELD_IDS = [
  'retCondition',
  'txType',
  'txItem',
  'txQty',
  'txWitness',
  'txSecondPerson',
  'txSecondPersonSecret',
  'txLot',
  'trFefo',
  'trDest',
  'rxLot',
  'rxExpiry',
  'adjReason',
  'adjNotes',
  'retDispense',
  'retTransfer',
  'returnTransferFefo',
  'retRef',
];

/** The field each type-specific refusal of {@link validateTyped} is about (QA D1306). */
const TYPED_REFUSAL_FIELD: Readonly<Record<string, string>> = {
  'PHARMACY.RETURN_CONDITION_REQUIRED': 'retCondition',
  'PHARMACY.ADJUSTMENT_REASON_REQUIRED': 'adjReason',
  'PHARMACY.ADJUSTMENT_NOTES_REQUIRED': 'adjNotes',
  [WRITE_OFF_KEY]: 'txQty',
  'PHARMACY.TRANSFER_DESTINATION_REQUIRED': 'trDest',
  'PHARMACY.FEFO_REASON_REQUIRED': 'trFefo',
  'PHARMACY.RETURN_DISPENSE_REQUIRED': 'retDispense',
  'PHARMACY.RETURN_SOURCE_REQUIRED': 'retTransfer',
  'PHARMACY.RETURN_EXCEEDS_TRANSFER': 'txQty',
  'PHARMACY.RETURN_REFERENCE_REQUIRED': 'retRef',
  'PHARMACY.RETURN_EXCEEDS_DISPENSE': 'txQty',
  'PHARMACY.RECEIPT_LOT_REQUIRED': 'rxLot',
  'PHARMACY.RECEIPT_EXPIRY_REQUIRED': 'rxExpiry',
  'PHARMACY.RECEIPT_LOT_EXPIRED': 'rxExpiry',
  'PHARMACY.LOT_REQUIRED_FOR_MOVEMENT': 'txLot',
  'PHARMACY.WITNESS_REQUIRED': 'txWitness',
  'PHARMACY.SECOND_PERSON_REQUIRED': 'txSecondPerson',
  'PHARMACY.SECOND_PERSON_CONFIRM_REQUIRED': 'txSecondPersonSecret',
};

import { WitnessConfirmComponent } from './witness-confirm/witness-confirm.component';
import { CatalogFormPipe } from './catalog-label';
import { inHospitalZone } from '../shared/hospital-clock';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { textMatches } from '../shared/person-search';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
@Component({
  selector: 'app-stock-adjustment',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    NumberEntryDirective,
    DateFieldDirective,
    PharmacyEyebrowComponent,
    HospitalOfPipe,
    CatalogFormPipe,
    WitnessConfirmComponent,
    FormControlStyleDirective,
    CountUnitPipe,
    FocusOnRenderDirective,
    DateTimePipe,
    DashPipe,
    SubmitGuardDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    PluralKeyPipe,
    KeyLabelPipe,
  ],
  templateUrl: './stock-adjustment.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './stock-adjustment.scss',
})
export class StockAdjustmentComponent implements OnInit {
  private readonly svc = inject(PharmacyService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  readonly capabilities = inject(ActingCapabilitiesService);
  /**
   * Lane K-W12: a platform administrator reads this page; its writes go through a role held at the
   * hospital (the server gates them with ClinicalActor.actsWithOwnRole), so they are not offered.
   */
  readonly readsOnly = () => !this.capabilities.canWrite('stockWrite');
  private readonly roleContext = inject(RoleContextService);
  /**
   * R1754-03: what a patient was given is taken back by the pharmacy or its stores (the server's
   * ClinicalActor.requirePatientReturnRole); an administrator alone is not offered the fills.
   */
  readonly canReturnFill = () =>
    this.roleContext.hasAnyActiveRole([
      'ROLE_PHARMACIST',
      'ROLE_PHARMACY_VERIFIER',
      'ROLE_INVENTORY_CLERK',
      'ROLE_STORE_MANAGER',
    ]);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  pharmacies = signal<PharmacyResponse[]>([]);
  /** True once the pharmacy list answered, so an empty list shows a hint, not a blank select (D59). */
  pharmaciesLoaded = signal(false);
  /** QA r117: the pharmacies could not be read; said as such with a retry, never as « no pharmacy ». */
  readonly pharmaciesLoadFailed = signal(false);
  readonly pharmaciesLoading = signal(false);
  /** QA r117: the witnesses could not be read; said as such, never as « nobody can witness ». */
  readonly witnessLoadFailed = signal(false);
  readonly witnessLoading = signal(false);
  selectedPharmacyId = '';
  inventoryItems = signal<InventoryItemResponse[]>([]);

  // Recent transactions
  transactions = signal<StockTransactionResponse[]>([]);
  txLoading = signal(false);
  /** The last read of the ledger failed: said in the page with a Retry, never as "no transaction". */
  readonly txLoadFailed = signal(false);
  /**
   * The ledger answered at least once. Until then nothing is known of it: when the pharmacies
   * could not be read the ledger is never asked, and « no movement » would be a guess.
   */
  readonly txAnswered = signal(false);
  /** Only the latest read's answer is applied. */
  private txRequest = 0;
  /** The pharmacy and type the rows on screen answer. */
  private txView: string | null = null;

  // Filter
  filterType = '';
  /** QA D4184: the ledger narrowed to a medicine (or a lot number) and to a period. */
  filterMedicine = '';
  filterFrom = '';
  filterTo = '';
  /** Every type, for the history filter (dispenses are listed, not entered here). */
  readonly transactionTypes: TxType[] = [
    'RECEIPT',
    'DISPENSE',
    'ADJUSTMENT',
    'TRANSFER',
    'RETURN',
    'QUARANTINE',
    'DESTRUCTION',
    'WARD_DRAW',
    'CONVERSION',
    'ADMINISTRATION_WASTE',
  ];
  /**
   * D82: the types this form may record. A dispense leaves stock through the
   * prescription dispense workflow only, and the server refuses it here.
   */
  readonly formTransactionTypes: TxType[] = ['RECEIPT', 'ADJUSTMENT', 'TRANSFER', 'RETURN'];
  /** D82: the selected item's lots; a lot-tracked item moves through one of them. */
  itemLots = signal<StockLotResponse[]>([]);
  readonly adjustmentReasonCodes = ADJUSTMENT_REASON_CODES;
  /** QA D157: colleagues who may witness a controlled-substance movement. */
  witnessCandidates = signal<StockWitnessCandidate[]>([]);
  /**
   * QA R117-D-13: colleagues who may be the second person of a manual adjustment (a drug that is not
   * controlled). Empty once read: nobody else holds a stock role here, and the adjustment is recorded alone.
   */
  secondPersonCandidates = signal<StockWitnessCandidate[]>([]);
  readonly secondPersonLoadFailed = signal(false);
  readonly secondPersonLoading = signal(false);
  /**
   * Review of #1926: who has confirmed, with their own password or code, for the adjustment being typed. One
   * confirmation allows one adjustment: it is spent by the save, and forgotten here when the form opens, when
   * another colleague is picked, and when it runs out.
   */
  readonly secondPersonConfirmedId = signal<string | null>(null);

  // Form
  showForm = signal(false);
  saving = signal(false);
  form: StockTransactionRequest = this.emptyForm();

  // P-06: type-specific UI state. These collapse back into form fields
  // (referenceId, reason) on submit so the existing API contract is preserved.
  txType = signal<TxType | ''>('');
  adjustmentReasonCode = '';
  adjustmentNotes = '';
  receiptLotNumber = '';
  receiptSupplier = '';
  receiptPoReference = '';
  receiptExpiryDate = '';
  receiptCostPerUnit?: number;
  transferDestinationPharmacyId = '';
  returnReference = '';
  /** QA D964: why a transfer takes a later-dated lot than first-expired-first-out would. */
  fefoReason = '';
  /**
   * QA D932: the fill the return is booked against. The form used to clear
   * the reference for a return, so the server refused every return of
   * dispensed stock ("doit indiquer sa délivrance"), morphine included.
   */
  returnDispenseId = '';
  returnTransferId = '';
  /**
   * QA D3415 (r70): the state of the returned units, said every time. Only « intact » goes back on
   * sale; a controlled drug that comes back is quarantined whatever its state.
   */
  returnCondition: ReturnedStockCondition | null = null;
  /**
   * A dispensed medicine never goes back on sale. The one exception: a pharmacist signs off that
   * an inpatient order's dose never left the establishment (the server checks both).
   */
  returnClosedCircuit = false;
  readonly returnedStockConditions = RETURNED_STOCK_CONDITIONS;
  readonly returnableDispenses = signal<ReturnableDispense[]>([]);
  readonly returnableTransfers = signal<ReturnableTransfer[]>([]);
  readonly returnableFailed = signal(false);
  readonly returnableLoading = signal(false);
  private returnableSeq = 0;

  /** Convenience getters for the template's `@if` blocks. */
  readonly isReceipt = computed(() => this.txType() === 'RECEIPT');
  readonly isAdjustment = computed(() => this.txType() === 'ADJUSTMENT');
  readonly isTransfer = computed(() => this.txType() === 'TRANSFER');
  readonly isReturn = computed(() => this.txType() === 'RETURN');
  readonly isDispense = computed(() => this.txType() === 'DISPENSE');

  ngOnInit(): void {
    this.loadPharmacies();
  }

  loadPharmacies(): void {
    this.pharmaciesLoading.set(true);
    // QA D1347: every pharmacy (all pages), not the first 100.
    allRows((page, size) => this.svc.listStores(page, size)).subscribe({
      next: (list) => {
        this.pharmacies.set(list);
        this.pharmaciesLoaded.set(true);
        this.pharmaciesLoadFailed.set(false);
        this.pharmaciesLoading.set(false);
        if (list.length > 0) {
          this.selectedPharmacyId = list[0].id;
          this.onPharmacyChange();
        } else {
          // The directory answered and holds no pharmacy: no movement is the truth.
          this.txAnswered.set(true);
        }
      },
      error: () => {
        this.pharmaciesLoadFailed.set(true);
        this.pharmaciesLoading.set(false);
      },
    });
  }

  onPharmacyChange(): void {
    if (!this.selectedPharmacyId) return;
    this.loadInventoryItems();
    this.loadTransactions();
    this.loadQuarantine();
  }

  // ── QA D3415 (r70): the quarantine and its witnessed destruction ──
  readonly quarantine = signal<QuarantineLine[]>([]);
  readonly quarantineFailed = signal(false);
  /** The quarantined line being destroyed, and the destruction form. */
  readonly destroying = signal<QuarantineLine | null>(null);
  readonly destroySaving = signal(false);
  destroyQuantity: number | null = null;
  destroyReason = '';
  destroyWitness: string | undefined = undefined;

  loadQuarantine(): void {
    const pharmacyId = this.selectedPharmacyId;
    if (!pharmacyId) return;
    this.quarantineFailed.set(false);
    this.svc.listQuarantine(pharmacyId).subscribe({
      next: (res) => {
        if (pharmacyId !== this.selectedPharmacyId) return;
        this.quarantine.set(res?.data ?? []);
      },
      error: () => {
        if (pharmacyId !== this.selectedPharmacyId) return;
        this.quarantine.set([]);
        this.quarantineFailed.set(true);
      },
    });
  }

  openDestroy(line: QuarantineLine): void {
    if (this.readsOnly()) return;
    this.destroying.set(line);
    this.destroyQuantity = null;
    this.destroyReason = '';
    this.destroyWitness = undefined;
    if (line.controlled) this.loadWitnessCandidates();
  }

  confirmDestroy(): void {
    if (this.readsOnly()) return;
    const line = this.destroying();
    if (!line) return;
    const root = this.host.nativeElement;
    const ids = ['destroyQty', 'destroyReason', 'destroyWitness'];
    const qty = Number(this.destroyQuantity);
    const missing = [
      ...(Number.isFinite(qty) && qty > 0 && qty <= line.heldQuantity ? [] : ['destroyQty']),
      ...(this.destroyReason.trim() ? [] : ['destroyReason']),
      ...(line.controlled && !this.destroyWitness ? ['destroyWitness'] : []),
    ];
    const invalid = this.translate.instant('PHARMACY.QUARANTINE.DESTROY_INVALID', {
      max: line.heldQuantity,
    });
    // A quantity the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused as such, and the blank reason and witness
    // are refused on the same press (PR #1714 review).
    const refusals = withUnreadableNumbers(
      root,
      ids,
      missing.map((id) => ({ id, message: invalid })),
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    if (refusals.length > 0) {
      refuseFields(root, refusals, ids);
      this.toast.error(joinReasons([...new Set(refusals.map((r) => r.message))]) ?? '');
      return;
    }
    refuseFields(root, [], ids, '');
    this.destroySaving.set(true);
    this.svc
      .destroyQuarantined({
        inventoryItemId: line.inventoryItemId,
        stockLotId: line.stockLotId,
        quantity: qty,
        reason: this.destroyReason.trim(),
        witnessedBy: line.controlled ? this.destroyWitness : undefined,
      })
      .subscribe({
        next: () => {
          this.destroySaving.set(false);
          this.destroying.set(null);
          this.toast.success(this.translate.instant('PHARMACY.QUARANTINE.DESTROYED'));
          this.loadQuarantine();
          this.loadTransactions();
        },
        error: (err) => {
          this.destroySaving.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY.QUARANTINE.DESTROY_FAILED'),
          );
        },
      });
  }

  private loadInventoryItems(): void {
    // QA D1347: every inventory item of the pharmacy (all pages), not the first 200.
    allRows((page, size) =>
      this.svc
        .listInventoryByPharmacy(this.selectedPharmacyId, page, size)
        .pipe(map((r) => r?.data)),
    ).subscribe({
      next: (items) => {
        this.inventoryItems.set(items);
      },
    });
  }

  loadTransactions(): void {
    const request = ++this.txRequest;
    this.txLoading.set(true);
    const pharmacyId = this.selectedPharmacyId;
    const type = this.filterType;
    const view = `${pharmacyId}|${type}`;
    // QA D1347: every transaction (all pages), not the server's first 20.
    allRows((page, size) =>
      (type
        ? this.svc.listTransactionsByType(pharmacyId, type, page, size)
        : this.svc.listTransactionsByPharmacy(pharmacyId, page, size)
      ).pipe(map((r) => r?.data)),
    ).subscribe({
      next: (transactions) => {
        if (request !== this.txRequest) return;
        this.transactions.set(transactions);
        this.txView = view;
        this.txAnswered.set(true);
        this.txLoadFailed.set(false);
        this.txLoading.set(false);
      },
      error: () => {
        if (request !== this.txRequest) return;
        // Movements of another pharmacy or type are not this ledger's.
        if (view !== this.txView) this.transactions.set([]);
        this.txLoadFailed.set(true);
        this.toast.error(this.translate.instant('PHARMACY.TX_LOAD_FAILED'));
        this.txLoading.set(false);
      },
    });
  }

  /**
   * Loader guards (follow-up to #1674): another movement type is never read while a ledger date
   * shows a day the field refuses; the date says why and takes the focus. Review of #1687: the
   * choice is refused, not half taken. The select goes back to the type the rows on screen are
   * for, so the ledger never shows one type's rows under another's name.
   */
  onFilterChange(type: string = this.filterType): void {
    const bar = this.host.nativeElement.querySelector('[data-testid="ledger-filters"]');
    if (refuseInvalidDates(bar)) {
      const select = bar?.querySelector<HTMLSelectElement>('#txFilterType');
      if (select) select.value = this.filterType;
      return;
    }
    this.filterType = type;
    this.loadTransactions();
  }

  /**
   * QA D4184 (r81): the medicine a movement is about, from the server; a movement read from an
   * older server falls back to the page's own list of the store's items. Lot numbers repeat
   * across medicines, so a row without it could not be attributed.
   */
  productOf(tx: StockTransactionResponse): string {
    if (tx.medicationName) return tx.medicationName;
    const item = this.inventoryItems().find((i) => i.id === tx.inventoryItemId);
    return item ? this.getItemName(item) : this.translate.instant('PHARMACY.UNKNOWN_ITEM');
  }

  /** The unit the movement was recorded in; none for the movements older than the unit snapshot. */
  unitOf(tx: StockTransactionResponse): string | null {
    return tx.unit && tx.unit !== 'UNIT' ? tx.unit : null;
  }

  /** « −20 comprimés »: the signed quantity with its unit, the unit in the plural when counted so. */
  quantityLabel(tx: StockTransactionResponse): string {
    // QA R97-35: a pack conversion moves nothing; it reads "100 plaquettes → 1 000 comprimés", never
    // an adjustment of +900.
    if (tx.transactionType === 'CONVERSION' && tx.conversionPacks != null && tx.conversionPerPack) {
      return this.translate.instant('R97.STOCK.CONVERSION_QUANTITY', {
        packs: countUnit(tx.conversionPacks, tx.conversionPackUnit ?? null),
        units: countUnit(
          Number(tx.conversionPacks) * tx.conversionPerPack,
          tx.conversionUnit ?? null,
        ),
      });
    }
    const signed = this.signedQuantity(tx);
    return `${signed[0]}${countUnit(signed.slice(1), this.unitOf(tx))}`;
  }

  /** The movements the filters keep: the medicine or lot typed, and the days chosen (the reader's days). */
  visibleTransactions(): StockTransactionResponse[] {
    const query = this.filterMedicine.trim();
    return this.transactions().filter((tx) => {
      if (
        query &&
        !textMatches(this.productOf(tx), query) &&
        !textMatches(tx.stockLotNumber ?? tx.lotNumber, query)
      ) {
        return false;
      }
      if (!this.filterFrom && !this.filterTo) return true;
      const day = localDay(serverInstant(tx.createdAt));
      return (
        (!this.filterFrom || day >= this.filterFrom) && (!this.filterTo || day <= this.filterTo)
      );
    });
  }

  hasLedgerFilter(): boolean {
    return !!(this.filterType || this.filterMedicine.trim() || this.filterFrom || this.filterTo);
  }

  clearLedgerFilters(): void {
    const reload = !!this.filterType;
    this.filterType = '';
    this.filterMedicine = '';
    this.filterFrom = '';
    this.filterTo = '';
    if (reload) this.loadTransactions();
  }

  openForm(): void {
    if (this.readsOnly()) return;
    this.resetTypedForm();
    this.form = this.emptyForm();
    this.itemLots.set([]);
    this.showForm.set(true);
    this.loadWitnessCandidates();
    this.loadSecondPersons();
    this.secondPersonConfirmedId.set(null);
  }

  /** The second person picked has confirmed for this adjustment, and the confirmation still stands. */
  secondPersonHasConfirmed(): boolean {
    const confirmed = this.secondPersonConfirmedId();
    return !!confirmed && confirmed === this.form.witnessedBy;
  }

  onSecondPersonConfirmed(confirmation: { witnessedBy?: string } | null): void {
    this.secondPersonConfirmedId.set(confirmation?.witnessedBy ?? this.form.witnessedBy ?? null);
  }

  /** QA R117-D-13: who may confirm an adjustment; a failed read is not « nobody else works here ». */
  loadSecondPersons(): void {
    this.secondPersonLoading.set(true);
    this.svc.listAdjustmentSecondPersons().subscribe({
      next: (res) => {
        this.secondPersonCandidates.set(res?.data ?? []);
        this.secondPersonLoadFailed.set(false);
        this.secondPersonLoading.set(false);
      },
      error: () => {
        this.secondPersonCandidates.set([]);
        this.secondPersonLoadFailed.set(true);
        this.secondPersonLoading.set(false);
      },
    });
  }

  /** The second person's own confirmation, in the body of the pharmacy service's one call for it. */
  protected readonly confirmSecondPerson = (secondPersonId: string, secret: string) =>
    this.svc
      .confirmAdjustmentSecondPerson(secondPersonId, secret)
      .pipe(map((res) => res?.data ?? null));

  /** QA R117-D-13: a manual adjustment of a drug that is not controlled (a controlled one has its witness). */
  adjustsUncontrolledStock(): boolean {
    const item = this.selectedItem();
    return this.isAdjustment() && !!item && !item.controlled;
  }

  /**
   * QA R117-D-13: such an adjustment is confirmed by a second person, as a count's variance is, unless nobody
   * else holds a stock role at this hospital. While the colleagues cannot be read, one is still asked for: the
   * server decides.
   */
  needsSecondPerson(): boolean {
    return (
      this.adjustsUncontrolledStock() &&
      (this.secondPersonCandidates().length > 0 || this.secondPersonLoadFailed())
    );
  }

  loadWitnessCandidates(): void {
    this.witnessLoading.set(true);
    this.svc.listWitnessCandidates().subscribe({
      next: (res) => {
        this.witnessCandidates.set(res?.data ?? []);
        this.witnessLoadFailed.set(false);
        this.witnessLoading.set(false);
      },
      error: () => {
        this.witnessCandidates.set([]);
        this.witnessLoadFailed.set(true);
        this.witnessLoading.set(false);
      },
    });
  }

  /** QA D157: the item chosen in the form. */
  selectedItem(): InventoryItemResponse | undefined {
    return this.inventoryItems().find((i) => i.id === this.form.inventoryItemId);
  }

  /** QA D157/D655: every movement of a controlled substance, a receipt included, is witnessed. */
  needsWitness(): boolean {
    return !!this.txType() && !!this.selectedItem()?.controlled;
  }

  /**
   * QA D143: a quantity is positive, except an adjustment, which is signed
   * (a negative one writes stock off) but never zero.
   */
  quantityValid(): boolean {
    const q = Number(this.form.quantity);
    if (!Number.isFinite(q) || q === 0) return false;
    return this.isAdjustment() || q > 0;
  }

  closeForm(): void {
    this.showForm.set(false);
  }

  /** Reset all type-specific scratch fields when type changes or form opens. */
  private resetTypedForm(): void {
    this.adjustmentReasonCode = '';
    this.adjustmentNotes = '';
    this.receiptLotNumber = '';
    this.receiptSupplier = '';
    this.receiptPoReference = '';
    this.receiptExpiryDate = '';
    this.receiptCostPerUnit = undefined;
    this.transferDestinationPharmacyId = '';
    this.returnReference = '';
    this.fefoReason = '';
    this.returnDispenseId = '';
    this.returnTransferId = '';
    this.returnCondition = null;
    this.returnClosedCircuit = false;
    this.returnableDispenses.set([]);
    this.returnableTransfers.set([]);
    this.returnableFailed.set(false);
  }

  onItemChange(itemId: string): void {
    ++this.returnableSeq;
    const wasControlled = !!this.selectedItem()?.controlled;
    this.form.inventoryItemId = itemId;
    // QA R117-D-13: the witness of a controlled drug is not the second person of another item's adjustment.
    if (wasControlled !== !!this.selectedItem()?.controlled) {
      this.form.witnessedBy = undefined;
    }
    this.form.stockLotId = undefined;
    this.itemLots.set([]);
    // QA D932: another item's fills are not this return's; choose again.
    this.returnDispenseId = '';
    this.returnClosedCircuit = false;
    this.returnTransferId = '';
    this.returnableDispenses.set([]);
    this.returnableTransfers.set([]);
    this.returnableFailed.set(false);
    if (!itemId) return;
    // QA D1347: every lot of the item (all pages), not the first 100.
    allRows((page, size) =>
      this.svc.listLotsByInventoryItem(itemId, page, size).pipe(map((r) => r?.data)),
    ).subscribe({
      next: (lots) => {
        this.itemLots.set(lots);
        this.preselectTransferLot();
        this.loadReturnableDispenses();
      },
      error: () => this.itemLots.set([]),
    });
  }

  /** QA D3409: choosing a fill first takes its lot, so the stock goes back where it came from. */
  onReturnDispenseChange(): void {
    // A sign-off is given for one fill: another fill asks for it again.
    this.returnClosedCircuit = false;
    if (this.returnDispenseId) this.returnTransferId = '';
    const fill = this.selectedReturnDispense();
    if (fill?.stockLotId && this.form.stockLotId !== fill.stockLotId) {
      this.form.stockLotId = fill.stockLotId;
    }
  }

  onReturnTransferChange(): void {
    if (this.returnTransferId) {
      this.returnDispenseId = '';
      this.returnClosedCircuit = false;
    }
    const transfer = this.selectedReturnTransfer();
    if (transfer?.stockLotId) this.form.stockLotId = transfer.stockLotId;
  }

  selectedReturnTransfer(): ReturnableTransfer | undefined {
    return this.returnableTransfers().find(
      (transfer) => transfer.transferId === this.returnTransferId,
    );
  }

  /**
   * QA D3415: units that come back go to quarantine: not intact, a controlled drug, or (owner
   * decision 2026-12-05) anything that was dispensed, unless a pharmacist signs the closed circuit.
   */
  returnGoesToQuarantine(): boolean {
    return (
      !!this.selectedItem()?.controlled ||
      (!!this.returnCondition && this.returnCondition !== 'INTACT') ||
      this.dispensedReturnQuarantined()
    );
  }

  /** The return names a fill and carries no closed-circuit sign-off: quarantined whatever its state. */
  dispensedReturnQuarantined(): boolean {
    return !!this.returnDispenseId && !(this.closedCircuitOffered() && this.returnClosedCircuit);
  }

  /** The sign-off is offered to a pharmacist, for an inpatient order's fill of a drug that is not controlled. */
  closedCircuitOffered(): boolean {
    return (
      !!this.selectedReturnDispense()?.closedCircuitEligible &&
      !this.selectedItem()?.controlled &&
      this.auth.hasAnyRole(['ROLE_PHARMACIST'])
    );
  }

  /** The line under the state of the returned units: where they go. */
  returnFateKey(): string {
    if (!this.returnGoesToQuarantine()) return 'PHARMACY.STOCK_CONDITION_BACK_ON_SALE';
    if (this.selectedItem()?.controlled) return 'PHARMACY.STOCK_CONDITION_CONTROLLED_QUARANTINED';
    return this.dispensedReturnQuarantined()
      ? 'PHARMACY.STOCK_CONDITION_DISPENSED_QUARANTINED'
      : 'PHARMACY.STOCK_CONDITION_QUARANTINED';
  }

  /** QA D932: a new lot names other fills; the return's dispense is chosen again. */
  onLotChange(): void {
    this.returnDispenseId = '';
    this.returnClosedCircuit = false;
    this.returnTransferId = '';
    this.loadReturnableDispenses();
  }

  /**
   * QA D932: the fills of the chosen item (and lot, when it is kept in lots)
   * that a return can be booked against. A late answer for another item or
   * lot is dropped.
   */
  loadReturnableDispenses(): void {
    const seq = ++this.returnableSeq;
    this.returnableDispenses.set([]);
    this.returnableTransfers.set([]);
    this.returnableFailed.set(false);
    const itemId = this.form.inventoryItemId;
    const lotId = this.form.stockLotId;
    // QA D3409 (r70): the item's fills are listed before a lot is chosen; choosing one takes its lot.
    if (!this.isReturn() || !itemId) {
      this.returnableLoading.set(false);
      return;
    }
    this.returnableLoading.set(true);
    combineLatest({
      dispenses: this.canReturnFill()
        ? this.svc.listReturnableDispenses(itemId, lotId || undefined)
        : of(null),
      transfers: this.svc.listReturnableTransfers(itemId, lotId || undefined),
    }).subscribe({
      next: (res) => {
        if (seq !== this.returnableSeq) return;
        this.returnableDispenses.set(res.dispenses?.data ?? []);
        this.returnableTransfers.set(res.transfers?.data ?? []);
        this.returnableLoading.set(false);
      },
      error: () => {
        if (seq !== this.returnableSeq) return;
        this.returnableFailed.set(true);
        this.returnableLoading.set(false);
      },
    });
  }

  /**
   * QA D992 class: the ledger reference of the chosen fill, as a person reads
   * it on the shelf and in the ledger: its lot and the minute it was given
   * ("lot R16-MOR-01 2026-10-27 09:00"). Empty when no fill is chosen.
   */
  private returnFillReference(): string {
    const fill = this.selectedReturnDispense();
    if (!fill) return '';
    // QA D1051: stored as data (lot, then the ISO minute); the ledger and the
    // register put the words and the date in the reader's language.
    const when = fill.dispensedAt ? fill.dispensedAt.substring(0, 16) : '';
    const ref = [fill.lotNumber ?? '', when].filter(Boolean).join(' ');
    return ref || (fill.medicationName ?? '');
  }

  /** QA D932: the fill the return is booked against, if one is chosen. */
  selectedReturnDispense(): ReturnableDispense | undefined {
    return this.returnableDispenses().find((d) => d.dispenseId === this.returnDispenseId);
  }

  /** QA D964: the item's lots a movement can take stock from (stock left, not expired), shortest-dated first. */
  private usableLots(): StockLotResponse[] {
    const today = this.today();
    return this.itemLots()
      .filter((lot) => lot.remainingQuantity > 0 && !!lot.expiryDate && lot.expiryDate > today)
      .sort((a, b) => a.expiryDate.localeCompare(b.expiryDate));
  }

  /**
   * QA D964 / D1029: a transfer sends first expired, first out. The
   * shortest-dated usable lot is pre-selected, whatever the quantity; a
   * write-off or a return names its own lot on purpose.
   */
  private preselectTransferLot(): void {
    if (!this.isTransfer() || this.form.stockLotId) return;
    const lot = fefoFirstLot(this.usableLots());
    if (lot) this.form.stockLotId = lot.id;
  }

  /**
   * QA D964 / D1029: a shorter-dated lot that still holds stock (the server's
   * FefoLotPolicy rule); while it exists the transfer needs a reason.
   */
  earlierTransferLot(): StockLotResponse | undefined {
    if (!this.isTransfer() || !this.form.stockLotId) return undefined;
    const chosen = this.itemLots().find((l) => l.id === this.form.stockLotId);
    return earlierLotWithStock(this.usableLots(), chosen);
  }

  /** ISO date (YYYY-MM-DD) of today in the browser's calendar. */
  private today(): string {
    const d = new Date();
    const mm = String(d.getMonth() + 1).padStart(2, '0');
    const dd = String(d.getDate()).padStart(2, '0');
    return `${d.getFullYear()}-${mm}-${dd}`;
  }

  onTypeChange(t: TxType | ''): void {
    this.txType.set(t);
    this.form.transactionType = t;
    this.resetTypedForm();
    this.preselectTransferLot();
    this.loadReturnableDispenses();
  }

  /** Pharmacies available as transfer destinations (excludes the source). */
  transferDestinationOptions(): PharmacyResponse[] {
    const source = this.pharmacies().find((p) => p.id === this.selectedPharmacyId);
    if (!source) return [];
    return this.pharmacies().filter(
      (p) => p.id !== source.id && p.hospitalId === source.hospitalId && p.active,
    );
  }

  /**
   * Validate type-specific required fields, then collapse them into the
   * existing StockTransactionRequest shape (`referenceId` / `reason`) before
   * sending to the backend.
   */
  submitForm(): void {
    if (this.readsOnly()) return;
    // QA D1306 (round 28): every refusal marks its field, not only a toast.
    const root = this.host.nativeElement;
    const blank = blankFields({ txType: this.txType(), txItem: this.form.inventoryItemId }, [
      'txType',
      'txItem',
    ]);
    if (blank.length > 0) {
      // QA D1358: name the blank fields, not a fixed list.
      const message =
        missingRequiredMessage(this.translate, [
          { labelKey: 'PHARMACY.TRANSACTION_TYPE', value: this.txType() },
          { labelKey: 'PHARMACY.INVENTORY_ITEM', value: this.form.inventoryItemId },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED');
      refuseFields(root, blank, TX_FIELD_IDS, this.translate.instant('COMMON.FIELD_REQUIRED'));
      this.toast.error(message);
      return;
    }
    if (!this.quantityValid()) {
      const message = this.translate.instant(
        this.isAdjustment()
          ? 'PHARMACY.ADJUSTMENT_QUANTITY_NONZERO'
          : 'PHARMACY.TX_QUANTITY_POSITIVE',
      );
      refuseFields(root, ['txQty'], TX_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }

    const validationErrorKey = this.validateTyped();
    if (validationErrorKey) {
      const message = this.translate.instant(validationErrorKey);
      // QA D1243: the write-off refusal is on the quantity, as the server's
      // `stockTransaction.writeOff.mustRemove` is on `quantity`. Each typed
      // refusal marks the field it is about.
      const fieldId = TYPED_REFUSAL_FIELD[validationErrorKey];
      refuseFields(root, fieldId ? [fieldId] : [], TX_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], TX_FIELD_IDS, '');

    this.applyTypedFieldsToForm();

    this.saving.set(true);
    // D108: a goods receipt creates the lot (with its expiry) and counts it,
    // instead of raising the item total against a lot number nobody holds.
    const request$: Observable<unknown> = this.isReceipt()
      ? this.svc.receiveStock({
          inventoryItemId: this.form.inventoryItemId,
          lotNumber: this.receiptLotNumber.trim(),
          expiryDate: this.receiptExpiryDate,
          initialQuantity: this.form.quantity,
          supplier: this.receiptSupplier.trim() || undefined,
          unitCost: this.receiptCostPerUnit ?? undefined,
          receivedDate: this.today(),
          notes: this.receiptPoReference.trim() || undefined,
          witnessedBy: this.form.witnessedBy,
        })
      : this.svc.recordTransaction(this.form);
    const returnedRef =
      this.isReturn() && !this.returnTransferId ? this.form.referenceId : undefined;
    request$.subscribe({
      next: (res) => {
        this.toast.success(this.translate.instant('PHARMACY.TX_RECORDED'));
        // QA D2676 (r65): a return of a sale or a fill offers its refund (two-person rule).
        const txId = (res as { data?: { id?: string } } | null)?.data?.id;
        this.refundPrompt.set(returnedRef && txId ? { returnTransactionId: txId } : null);
        this.refundReason = '';
        this.refundReasonCode = '';
        if (this.refundPrompt()) this.loadRefundReasons();
        this.loadRefundProposed();
        // The save spent the second person's confirmation: the next adjustment asks for it again.
        this.secondPersonConfirmedId.set(null);
        this.closeForm();
        this.saving.set(false);
        this.loadTransactions();
        this.loadInventoryItems();
        this.loadQuarantine();
      },
      error: (err) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.TX_RECORD_FAILED'));
        this.saving.set(false);
      },
    });
  }

  /** QA D2676: the return just recorded, whose refund the pharmacist may ask for. */
  readonly refundPrompt = signal<{ returnTransactionId: string } | null>(null);
  readonly refundSaving = signal(false);
  refundReason = '';
  refundReasonCode: MedicineRefundReason | '' = '';
  /** The reasons this hospital refunds a medicine for; the server refuses any other. */
  readonly refundReasons = signal<MedicineRefundReason[]>(DEFAULT_MEDICINE_REFUND_REASONS);
  private readonly money = inject(PharmacyMoneyService);
  private readonly billingPolicy = inject(BillingDeferralService);

  /** QA r117: the amount the request will be made for, read from the server; null while unknown. */
  readonly refundProposed = signal<number | null>(null);

  /** Reads what the refund of the return just recorded would be; the panel says nothing when it cannot be read. */
  private loadRefundProposed(): void {
    this.refundProposed.set(null);
    const prompt = this.refundPrompt();
    if (!prompt || !this.capabilities.canWrite('moneyWrite')) return;
    this.money.proposedRefund(prompt.returnTransactionId).subscribe({
      next: (res) => {
        if (this.refundPrompt()?.returnTransactionId !== prompt.returnTransactionId) return;
        this.refundProposed.set(typeof res?.data === 'number' ? res.data : null);
      },
      error: () => this.refundProposed.set(null),
    });
  }

  /** The hospital's own list; the defaults when it cannot be read (the server still decides). */
  private loadRefundReasons(): void {
    this.billingPolicy.policy().subscribe({
      next: (res) => {
        const listed = res?.data?.medicineRefundReasons;
        this.refundReasons.set(listed?.length ? listed : DEFAULT_MEDICINE_REFUND_REASONS);
      },
      error: () => this.refundReasons.set(DEFAULT_MEDICINE_REFUND_REASONS),
    });
  }

  /** Asks for the refund: a listed reason, then a pharmacist or an administrator approves it. */
  requestRefund(): void {
    if (!this.capabilities.canWrite('moneyWrite')) return;
    const prompt = this.refundPrompt();
    const reason = this.refundReason.trim();
    const reasonCode = this.refundReasonCode;
    if (!prompt) return;
    const refused: { id: string; message: string }[] = [];
    if (!reasonCode) {
      refused.push({
        id: 'refundReasonCode',
        message: this.translate.instant('PHARMACY_MONEY.REFUND.REASON_CODE_REQUIRED'),
      });
    }
    if (!reason) {
      refused.push({
        id: 'refundReason',
        message: this.translate.instant('PHARMACY_MONEY.REFUND.REASON_REQUIRED'),
      });
    }
    refuseFields(this.host.nativeElement, refused, ['refundReasonCode', 'refundReason']);
    if (!reasonCode || refused.length > 0) {
      // Both blank fields are named in one message, and each is marked with its own.
      this.toast.error(
        missingRequiredMessage(this.translate, [
          { labelKey: 'PHARMACY_MONEY.REFUND.REASON_CODE_LABEL', value: reasonCode },
          { labelKey: 'PHARMACY_MONEY.REFUND.REASON', value: reason },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED'),
      );
      return;
    }
    this.refundSaving.set(true);
    this.money
      .requestRefund({ returnTransactionId: prompt.returnTransactionId, reasonCode, reason })
      .subscribe({
        next: (res) => {
          this.refundSaving.set(false);
          this.refundPrompt.set(null);
          this.toast.success(
            this.translate.instant('PHARMACY_MONEY.REFUND.REQUESTED', {
              amount: res?.data?.amount ?? 0,
            }),
          );
        },
        error: (err) => {
          this.refundSaving.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY_MONEY.REFUND.FAILED'),
          );
        },
      });
  }

  /** QA D1243: the chosen adjustment reason only removes stock (damage, expiry). */

  writeOffReason(): boolean {
    return this.isAdjustment() && WRITE_OFF_REASON_CODES.has(this.adjustmentReasonCode ?? '');
  }

  /** Returns the i18n key of an error if a required type-specific field is missing. */
  private validateTyped(): string | null {
    if (this.isAdjustment()) {
      if (!this.adjustmentReasonCode) return 'PHARMACY.ADJUSTMENT_REASON_REQUIRED';
      if (!this.adjustmentNotes?.trim()) return 'PHARMACY.ADJUSTMENT_NOTES_REQUIRED';
      if (this.writeOffReason() && Number(this.form.quantity) > 0) {
        return WRITE_OFF_KEY;
      }
    }
    if (this.isTransfer() && !this.transferDestinationPharmacyId) {
      return 'PHARMACY.TRANSFER_DESTINATION_REQUIRED';
    }
    if (this.earlierTransferLot() && !this.fefoReason.trim()) {
      return 'PHARMACY.FEFO_REASON_REQUIRED';
    }
    // QA D932: a return of dispensed stock names its dispense; without one it
    // can only give back a transfer, identified by its reference.
    if (this.isReturn() && this.returnableFailed()) return 'PHARMACY.RETURN_SOURCES_FAILED';
    if (
      this.isReturn() &&
      !this.returnDispenseId &&
      !this.returnTransferId &&
      this.returnableTransfers().length > 0
    ) {
      return 'PHARMACY.RETURN_SOURCE_REQUIRED';
    }
    if (
      this.isReturn() &&
      !this.returnDispenseId &&
      !this.returnTransferId &&
      !this.returnReference?.trim()
    ) {
      return this.returnableDispenses().length > 0
        ? 'PHARMACY.RETURN_DISPENSE_REQUIRED'
        : 'PHARMACY.RETURN_REFERENCE_REQUIRED';
    }
    if (this.isReturn() && !this.returnCondition) {
      return 'PHARMACY.RETURN_CONDITION_REQUIRED';
    }
    const transfer = this.isReturn() ? this.selectedReturnTransfer() : undefined;
    if (transfer && Number(this.form.quantity) > transfer.returnableQuantity)
      return 'PHARMACY.RETURN_EXCEEDS_TRANSFER';
    const returnDispense = this.isReturn() ? this.selectedReturnDispense() : undefined;
    if (returnDispense && Number(this.form.quantity) > returnDispense.returnableQuantity) {
      return 'PHARMACY.RETURN_EXCEEDS_DISPENSE';
    }
    if (this.isReceipt() && !this.receiptLotNumber?.trim()) {
      return 'PHARMACY.RECEIPT_LOT_REQUIRED';
    }
    if (this.isReceipt() && !this.receiptExpiryDate) {
      return 'PHARMACY.RECEIPT_EXPIRY_REQUIRED';
    }
    if (this.isReceipt() && this.receiptExpiryDate <= this.today()) {
      return 'PHARMACY.RECEIPT_LOT_EXPIRED';
    }
    if (!this.isReceipt() && this.itemLots().length > 0 && !this.form.stockLotId) {
      return 'PHARMACY.LOT_REQUIRED_FOR_MOVEMENT';
    }
    if (this.needsWitness() && !this.form.witnessedBy) {
      return 'PHARMACY.WITNESS_REQUIRED';
    }
    if (this.needsSecondPerson() && !this.form.witnessedBy) {
      return 'PHARMACY.SECOND_PERSON_REQUIRED';
    }
    // Review of #1926: picked is not confirmed. Nothing is sent until the second person has typed their own
    // password or code for this adjustment.
    if (this.needsSecondPerson() && !this.secondPersonHasConfirmed()) {
      return 'PHARMACY.SECOND_PERSON_CONFIRM_REQUIRED';
    }
    return null;
  }

  /**
   * Apply type-specific fields to the request. As of FU-2, RECEIPT fields are
   * first-class on the backend (`lotNumber`, `supplier`, `poReference`,
   * `expiryDate`, `unitCost`). `referenceId` is a UUID-typed field on the
   * backend and is therefore only set when we genuinely have a UUID
   * (TRANSFER → destination pharmacy ID); never a free-text token.
   */
  private applyTypedFieldsToForm(): void {
    // Reset cross-type leakage
    this.form.lotNumber = undefined;
    this.form.supplier = undefined;
    this.form.poReference = undefined;
    this.form.expiryDate = undefined;
    this.form.unitCost = undefined;
    this.form.referenceId = undefined;
    this.form.fefoOverrideReason =
      this.earlierTransferLot() || (this.isReturn() && this.returnTransferId)
        ? this.fefoReason.trim() || undefined
        : undefined;
    if (!this.needsWitness() && !this.needsSecondPerson()) {
      this.form.witnessedBy = undefined;
    }

    if (this.isReceipt()) {
      this.form.lotNumber = this.receiptLotNumber.trim();
      this.form.supplier = this.receiptSupplier.trim() || undefined;
      this.form.poReference = this.receiptPoReference.trim() || undefined;
      this.form.expiryDate = this.receiptExpiryDate || undefined;
      this.form.unitCost = this.receiptCostPerUnit ?? undefined;
      this.form.reason = 'RECEIPT';
    } else if (this.isAdjustment()) {
      // Reason code lives in `reason` since it's a free-text value, not a UUID.
      this.form.reason = `${this.adjustmentReasonCode}: ${this.adjustmentNotes.trim()}`;
    } else if (this.isTransfer()) {
      // Destination pharmacy IS a UUID, so the existing referenceId column fits.
      this.form.referenceId = this.transferDestinationPharmacyId;
      this.form.reason = `TRANSFER to ${this.transferDestinationName()}`;
    } else if (this.isReturn()) {
      // QA D932: the dispense IS a UUID; the server books the return against
      // it and caps it at what that fill delivered and did not get back. The
      // ledger reason carries the typed reference, else the fill's lot and
      // time (never the patient's name, never a slice of the id: QA D992).
      this.form.referenceId = this.returnDispenseId || this.returnTransferId || undefined;
      const transfer = this.selectedReturnTransfer();
      const ref =
        this.returnReference.trim() ||
        (transfer ? transfer.destinationName : this.returnFillReference());
      this.form.reason = `RETURN ref ${ref}`;
      this.form.stockCondition = this.returnCondition ?? undefined;
      this.form.closedCircuit =
        !!this.returnDispenseId && this.closedCircuitOffered() && this.returnClosedCircuit
          ? true
          : undefined;
    } else {
      this.form.stockCondition = undefined;
      this.form.closedCircuit = undefined;
    }
  }

  private transferDestinationName(): string {
    const dest = this.pharmacies().find((p) => p.id === this.transferDestinationPharmacyId);
    return dest?.name ?? this.transferDestinationPharmacyId;
  }

  getItemName(item: InventoryItemResponse): string {
    return (
      item.medicationName ?? item.medicationCode ?? this.translate.instant('PHARMACY.UNKNOWN_ITEM')
    );
  }

  /**
   * QA D158: the sign a ledger row reads with. Receipts and returns add,
   * an adjustment carries its own sign, everything else takes stock off.
   * The old list named types that do not exist (RECEIVE, ADJUSTMENT_IN…),
   * so every receipt read as negative.
   */
  /**
   * QA D227: the ledger's reason, in the reader's language. The stored text
   * is composed in English by the server ("Stock receipt: lot X",
   * "Dispense for prescription <uuid>") or by this form ("CYCLE_COUNT_VARIANCE:
   * notes", "RETURN ref X"); the known shapes are shown translated, with no
   * raw code or id, and anything else as typed.
   */
  reasonLabel(tx: StockTransactionResponse): string {
    const reason = (tx.reason ?? '').trim();
    // QA R97-35: a conversion says what it converted, then the reason the person gave.
    if (tx.transactionType === 'CONVERSION' && tx.conversionPerPack) {
      return this.translate.instant('R97.STOCK.CONVERSION_REASON', {
        pack: countUnit(1, tx.conversionPackUnit ?? null),
        content: countUnit(tx.conversionPerPack, tx.conversionUnit ?? null),
        reason: reason || '—',
      });
    }
    if (!reason) return '—';
    const t = (key: string, params?: Record<string, string>) =>
      this.translate.instant(`PHARMACY.${key}`, params);
    // A return a pharmacist signed back onto the shelf (StockQuarantine.CLOSED_CIRCUIT_SIGN_OFF).
    const signOff =
      /^([\s\S]*?)(?: \| )?Closed circuit: never left the establishment, pharmacist sign-off$/.exec(
        reason,
      );
    if (signOff) {
      const closed = t('LEDGER_REASON_CLOSED_CIRCUIT');
      const before = signOff[1].trim();
      return before ? `${this.reasonLabel({ ...tx, reason: before })} · ${closed}` : closed;
    }
    let m = /^Stock receipt: lot (.+)$/i.exec(reason);
    if (m) return t('LEDGER_REASON_RECEIPT_LOT', { lot: m[1] });
    if (/^RECEIPT$/i.test(reason)) return t('LEDGER_REASON_RECEIPT');
    if (/^Dispense for prescription\b/i.test(reason)) return t('LEDGER_REASON_DISPENSE');
    // QA R97-28: the discarded remainder of a controlled dose (ControlledAdministrationWaste.REASON_PREFIX).
    m =
      /^Administration waste for prescription [0-9a-f-]{36}: drawn ([0-9.]+), given ([0-9.]+)$/i.exec(
        reason,
      );
    if (m) return t('LEDGER_REASON_ADMINISTRATION_WASTE', { drawn: m[1], given: m[2] });
    // QA D2681 (r82): a nurse's draw from a ward store (WardStockService.REASON_PREFIX).
    m = /^Ward draw: (.*)$/s.exec(reason);
    if (m) {
      return this.translate.instant('R82_PHARMACY_LANE.LEDGER_REASON_WARD_DRAW', { reason: m[1] });
    }
    // QA D1000: the two reversal shapes the server writes (DispenseServiceImpl,
    // PreparedFillVoider), pinned by PharmacyUserFacingTextGuardTest.
    if (/^Dispense cancelled\b/i.test(reason)) return t('LEDGER_REASON_DISPENSE_CANCELLED');
    // QA D3403 / D3415 (r70): a cancelled fill not put back on sale, the quarantine, the destruction.
    if (/^Prepared fill cancelled, not for sale\b/i.test(reason)) {
      return t('LEDGER_REASON_PREPARED_NOT_FOR_SALE');
    }
    m = /^Quarantined: ([A-Z_]+)$/.exec(reason);
    if (m) {
      const condition = (RETURNED_STOCK_CONDITIONS as readonly string[]).includes(m[1])
        ? t(`STOCK_CONDITION.${m[1]}`)
        : m[1];
      return t('LEDGER_REASON_QUARANTINED', { condition });
    }
    if (/^Missing from a cancelled fill\b/.test(reason)) return t('LEDGER_REASON_MISSING');
    m = /^Destroyed: ([\s\S]+)$/.exec(reason);
    if (m) return t('LEDGER_REASON_DESTROYED', { reason: m[1] });
    if (/^Prepared fill cancelled\b/i.test(reason)) return t('LEDGER_REASON_PREPARED_CANCELLED');
    m = /^RETURN ref (.+)$/i.exec(reason);
    if (m) return this.returnReasonLabel(m[1]);
    // QA D964: the server appends " | FEFO: <reason>" when a transfer skipped
    // a shorter-dated lot (StockTransactionServiceImpl.FEFO_LEDGER_SEPARATOR).
    m = /^TRANSFER to (.+?)(?: \| FEFO: ([\s\S]+))?$/i.exec(reason);
    if (m) {
      const label = t('LEDGER_REASON_TRANSFER', { dest: m[1] });
      return m[2] ? `${label} · ${t('LEDGER_REASON_FEFO', { reason: m[2] })}` : label;
    }
    m = /^([A-Z_]+)(?::\s*([\s\S]*))?$/.exec(reason);
    // QA D337: the API also takes the common spellings DAMAGED and EXPIRED
    // (scripts and older clients); they read as the form's own codes.
    const code = m ? (LEGACY_REASON_CODES[m[1]] ?? m[1]) : '';
    if (m && (ADJUSTMENT_REASON_CODES as readonly string[]).includes(code)) {
      const label = t(`ADJ_REASON_${code}`);
      // QA D1051: the colon is the reader's ("Dommage : x", "Damage: x").
      return m[2] ? `${label}${this.translate.instant('COMMON.COLON')} ${m[2]}` : label;
    }
    return reason;
  }

  /**
   * QA D1051: a return booked against a fill stores its lot and the minute
   * it was given as data ("LOT-A-01b 2026-10-28T23:58", older rows "lot
   * LOT-A-01b 2026-10-28 23:58"). The words and the date are the reader's:
   * "Retour, réf. lot LOT-A-01b du 28 oct. 2026, 23:58" - never a raw ISO
   * timestamp or the English word "lot" on a French or Spanish screen.
   * Anything else (a reference the pharmacist typed) is shown as typed.
   */
  private returnReasonLabel(ref: string): string {
    const fill = RETURN_FILL_REF.exec(ref.trim());
    if (!fill) return this.translate.instant('PHARMACY.LEDGER_REASON_RETURN', { ref });
    const [, lot, stamp] = fill;
    // The server's times are zone-less UTC wall times (QA D731): read as UTC
    // by serverInstant, shown in the hospital's zone (r96), as the dateTime pipe does.
    // QA D4195 (r82): the pharmacy screens' one format, "28 oct. 2026, 23:58" (the dateTime pipe's).
    const at = serverInstant(stamp.replace(' ', 'T'));
    const date = `${new Intl.DateTimeFormat(currentLocale(), inHospitalZone({ dateStyle: 'medium' })).format(at)}, ${new Intl.DateTimeFormat(currentLocale(), inHospitalZone({ timeStyle: 'short' })).format(at)}`;
    return lot
      ? this.translate.instant('PHARMACY.LEDGER_REASON_RETURN_FILL', { lot, date })
      : this.translate.instant('PHARMACY.LEDGER_REASON_RETURN_FILL_DATE', { date });
  }

  signedQuantity(tx: StockTransactionResponse): string {
    const q = Number(tx.quantity);
    const magnitude = Math.abs(q);
    if (tx.transactionType === 'ADJUSTMENT') return (q < 0 ? '-' : '+') + magnitude;
    // QA R97-35: a conversion adds to the count (the ledger's sign), also when its terms cannot be read.
    if (['RECEIPT', 'RETURN', 'CONVERSION'].includes(tx.transactionType)) return '+' + magnitude;
    return '-' + magnitude;
  }

  getTypeClass(type: string): string {
    if (['RECEIPT', 'RETURN'].includes(type)) return 'tx-in';
    if (['QUARANTINE', 'DESTRUCTION'].includes(type)) return 'tx-quarantine';
    if (['ADJUSTMENT', 'CONVERSION'].includes(type)) return 'tx-neutral';
    return 'tx-out';
  }

  private emptyForm(): StockTransactionRequest {
    return {
      inventoryItemId: '',
      transactionType: '',
      quantity: 0,
      reason: '',
      referenceId: '',
    };
  }
}
