import { MedicationLabelPipe } from './catalog-label';
import { FiscalNoticeComponent } from '../shared/fiscal-notice/fiscal-notice.component';
import { HospitalOfPipe } from '../shared/hospital-names/hospital-of.pipe';
import { map } from 'rxjs';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { AuthService } from '../auth/auth.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import {
  InventoryItemResponse,
  PharmacyResponse,
  PharmacyService,
  StockLotResponse,
} from '../services/pharmacy.service';
import {
  CounterSaleLineRequest,
  CounterSaleMethod,
  CounterSaleRequest,
  CounterSaleResponse,
  PharmacySaleService,
} from '../services/pharmacy-sale.service';
import { allRows } from '../shared/all-pages';
import { localDateString, isServerTimeToday } from '../shared/date-utils';
import { FieldRefusal, refuseFields } from '../shared/forms/invalid-fields';
import { withUnreadableNumbers } from '../shared/forms/number-entry';
import {
  MOBILE_MONEY_OPERATORS,
  MobileMoneyOperator,
  containsCardNumber,
  mobileMoneyOperatorLabelKey,
} from '../shared/mobile-money-operator';
import {
  PAYMENT_OUTCOME_UNKNOWN_KEY,
  newPaymentRequestKey,
  paymentOutcomeUnknown,
  retryPaymentWithSameKey,
} from '../shared/payment-request-key';
import { CfaPipe } from '../shared/pipes/cfa.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { CountUnitPipe } from '../shared/pipes/count-unit.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { refusalReason } from '../shared/refusal-reason';
import { earlierLotWithStock, fefoFirstLot } from './fefo-lots';
import { textMatches } from '../shared/person-search';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { HospitalDayService } from '../shared/hospital-day.service';

/** How many matching items the picker lists at once (the search narrows the rest). */
const PICKER_LIMIT = 12;
/** The first page of the pharmacy's sales, newest first: today's are on it. */
const TODAY_PAGE_SIZE = 50;
const TODAY_SORT = ['saleDate,desc', 'createdAt,desc'] as const;

/** The till methods a counter sale takes (QA D1611: never INSURANCE). */
export const COUNTER_SALE_METHODS: readonly { value: CounterSaleMethod; labelKey: string }[] = [
  { value: 'CASH', labelKey: 'PORTAL.ENUM.PAYMENT_METHOD.CASH' },
  { value: 'MOBILE_MONEY', labelKey: 'PORTAL.ENUM.PAYMENT_METHOD.MOBILE_MONEY' },
];

/** The sale-level fields the form may refuse. */
const SALE_FIELD_IDS = [
  'salePharmacy',
  'saleItemSearch',
  'saleMethod',
  'saleOperator',
  'saleRef',
  'saleNotes',
  'salePaperPrescriber',
  'salePaperDate',
  'salePaperReference',
];

/** The server's sale-level keys, and the control each one names. */
const SALE_FIELD_BY_KEY: Readonly<Record<string, string>> = {
  pharmacyId: 'salePharmacy',
  hospitalId: 'salePharmacy',
  lines: 'saleItemSearch',
  paymentMethod: 'saleMethod',
  mobileMoneyOperator: 'saleOperator',
  referenceNumber: 'saleRef',
  notes: 'saleNotes',
  paperPrescriberName: 'salePaperPrescriber',
  paperPrescriptionDate: 'salePaperDate',
  paperPrescriberReference: 'salePaperReference',
};

/**
 * What is written, trimmed; empty when it holds no letter and no digit. A name made only of spaces or of
 * characters nobody sees (a zero-width space pasted from a document) is no name, as the server reads it.
 */
function drawnText(value: string): string {
  // Unicode calls a few blank characters letters (the Hangul fillers); the blank Braille pattern draws nothing.
  return value.replace(/[\p{Default_Ignorable_Code_Point}\u2800]/gu, '').trim();
}

function visibleText(value: string): string {
  const text = value.trim();
  const drawn = drawnText(text);
  return /[\p{L}\p{N}]/u.test(drawn) ? text : '';
}

/** One basket line, as the pharmacist edits it. */
export interface BasketLine {
  /** Stable for the line's lifetime: its control ids are built from it. */
  key: number;
  item: InventoryItemResponse;
  stockLotId: string;
  quantity: number | null;
  /** QA D2674: the quantity counts whole packs (only for an item with `unitsPerPack`). */
  inPacks: boolean;
  fefoOverrideReason: string;
}

type LotsState = 'loading' | 'failed' | 'ready';

/**
 * QA D2309: the pharmacy's counter sale (OTC, walk-in, no prescription).
 *
 * The pharmacist builds a basket from the pharmacy's sellable stock (active,
 * not controlled, in stock; QA r117: a prescription-only medicine is marked
 * « sur ordonnance » and the sale then states the paper prescription it is
 * sold against), each line from its first-expired lot (QA D964:
 * a later lot needs a reason), and takes cash or mobile money. The server
 * prices every line from the list price (QA D2671), so no price is sent: the
 * total shown is a preview. One request key per open sale (QA D2430): a press
 * whose answer was lost is retried with the same key and never recorded twice.
 */
@Component({
  selector: 'app-counter-sale',
  standalone: true,
  imports: [
    DateFieldDirective,
    NumberEntryDirective,
    MedicationLabelPipe,
    HospitalOfPipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    CfaPipe,
    ServerTimePipe,
    CountUnitPipe,
    DateTimePipe,
    FiscalNoticeComponent,
  ],
  templateUrl: './counter-sale.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './counter-sale.scss',
})
export class CounterSaleComponent implements OnInit {
  private readonly pharmacySvc = inject(PharmacyService);
  private readonly saleSvc = inject(PharmacySaleService);
  private readonly auth = inject(AuthService);
  private readonly capabilities = inject(ActingCapabilitiesService);
  private readonly roleContext = inject(RoleContextService);
  /**
   * R1754-03: selling a medicine takes the pharmacist's role (POST /pharmacy-sales). An
   * administrator reads the day's sales and is not offered the sale.
   */
  readonly canSell = () => this.capabilities.canWrite('dispensingWrite') && !this.readsOnly();
  /** R116-RT1-L2: the page says « consultation seule » to a role that never sells. */
  readonly readsOnly = () => !this.roleContext.hasAnyActiveRole(['ROLE_PHARMACIST']);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly methods = COUNTER_SALE_METHODS;
  readonly mobileMoneyOperators = MOBILE_MONEY_OPERATORS;
  readonly operatorLabelKey = mobileMoneyOperatorLabelKey;

  pharmacies = signal<PharmacyResponse[]>([]);
  pharmaciesLoaded = signal(false);
  pharmacyFailed = signal(false);
  selectedPharmacyId = '';

  inventoryItems = signal<InventoryItemResponse[]>([]);
  itemsLoading = signal(false);
  itemsFailed = signal(false);
  searchTerm = signal('');

  /** Every lot of each basket item (also the empty and expired ones: they say the item is kept in lots). */
  private readonly lotsByItem = signal<Record<string, StockLotResponse[]>>({});
  private readonly lotsState = signal<Record<string, LotsState>>({});

  lines = signal<BasketLine[]>([]);
  private nextLineKey = 1;

  paymentMethod: CounterSaleMethod = 'CASH';
  mobileMoneyOperator: MobileMoneyOperator | null = null;
  referenceNumber = '';
  notes = '';
  /**
   * QA r117: the paper prescription the sale is made against (one per sale). Asked as soon as the basket
   * holds a prescription-only medicine, offered when it holds an unclassified one.
   */
  paperPrescriberName = '';
  paperPrescriptionDate = '';
  paperPrescriberReference = '';
  /**
   * The server asked for the paper prescription of a medicine this page still lists as freely sold (its
   * class changed since the list was read): the fields are shown and required until the list is re-read.
   */
  private readonly paperPrescriptionAsked = signal(false);
  private readonly hospitalDay = inject(HospitalDayService);
  /**
   * The latest date a paper prescription can carry: today on the hospital's calendar, as the server judges
   * it (never the reader's own day), read at each check (it follows the hospital's midnight).
   */
  get today(): string {
    return this.hospitalDay.today();
  }

  saving = signal(false);
  /** The server's reason for the last refusal, shown by the submit button. */
  serverError = signal<string | null>(null);
  /**
   * Review of #1285 (Rex P1): a sale whose answer never came may have been recorded. Until it is
   * settled the basket is frozen and « Encaisser » resends exactly this request with its key, so
   * a changed basket can never be answered by the first sale. « Nouvelle vente » abandons it.
   */
  readonly unsettledRequest = signal<CounterSaleRequest | null>(null);
  receipt = signal<CounterSaleResponse | null>(null);
  /**
   * QA D4186 (r81): the receipt on screen is a sale of the day list opened again (a « Duplicata »), not the
   * sale just recorded. Its lines are the sale's own: the prices charged then, never today's list price.
   */
  readonly receiptDuplicate = signal(false);
  /** QA D2430: one key per open sale form, resent on every press until « Nouvelle vente ». */
  clientRequestId: string | undefined = newPaymentRequestKey();

  todaySales = signal<CounterSaleResponse[]>([]);
  todayLoading = signal(false);
  todayFailed = signal(false);
  /** QA D1347: every row of the first page is today's and the server has more pages. */
  todayMore = signal(false);

  private scopeVersion = 0;

  /** Active, not controlled (QA D2309: the server refuses them at the counter), with stock. */
  readonly sellableItems = computed(() =>
    this.inventoryItems()
      .filter(
        (i) =>
          i.active !== false && !i.controlled && (i.sellableQuantity ?? i.quantityOnHand ?? 0) > 0,
      )
      .sort((a, b) => this.itemName(a).localeCompare(this.itemName(b))),
  );

  /** QA r117: the basket holds a medicine sold only against a prescription: the sale must state it. */
  readonly paperPrescriptionRequired = computed(
    () => this.paperPrescriptionAsked() || this.lines().some((l) => this.prescriptionOnly(l.item)),
  );

  /** QA r117: the prescription fields are shown: required, or offered for an unclassified medicine. */
  readonly paperPrescriptionOffered = computed(
    () => this.paperPrescriptionRequired() || this.lines().some((l) => this.unclassified(l.item)),
  );

  readonly matchingItems = computed(() => {
    const query = this.searchTerm().trim();
    return this.sellableItems().filter(
      (i) => !query || [i.medicationName, i.medicationCode].some((v) => textMatches(v, query)),
    );
  });

  readonly pickerItems = computed(() => this.matchingItems().slice(0, PICKER_LIMIT));

  ngOnInit(): void {
    this.loadPharmacies();
  }

  loadPharmacies(): void {
    this.pharmacyFailed.set(false);
    allRows((page, size) => this.pharmacySvc.listStores(page, size)).subscribe({
      next: (list) => {
        this.pharmacies.set(list);
        this.pharmaciesLoaded.set(true);
        if (list.length > 0) {
          this.selectedPharmacyId = list[0].id;
          this.onPharmacyChange();
        }
      },
      error: () => this.pharmacyFailed.set(true),
    });
  }

  onPharmacyChange(): void {
    // Review of #1285 (Rex): a sale whose answer was lost belongs to its pharmacy until it is settled or
    // abandoned (« Nouvelle vente »); the selector is locked, and a change that slips through is undone.
    const unsettled = this.unsettledRequest();
    if (unsettled && this.selectedPharmacyId !== unsettled.pharmacyId) {
      this.selectedPharmacyId = unsettled.pharmacyId;
      return;
    }
    this.scopeVersion++;
    this.inventoryItems.set([]);
    this.lines.set([]);
    this.clearPaperPrescription();
    this.lotsByItem.set({});
    this.lotsState.set({});
    this.searchTerm.set('');
    this.serverError.set(null);
    this.todaySales.set([]);
    if (!this.selectedPharmacyId) return;
    this.loadItems();
    this.loadTodaySales();
  }

  loadItems(): void {
    const scope = this.scopeVersion;
    const pharmacyId = this.selectedPharmacyId;
    this.itemsLoading.set(true);
    this.itemsFailed.set(false);
    allRows((page, size) =>
      this.pharmacySvc.listInventoryByPharmacy(pharmacyId, page, size).pipe(map((r) => r?.data)),
    ).subscribe({
      next: (items) => {
        if (scope !== this.scopeVersion) return;
        this.inventoryItems.set(items);
        this.itemsLoading.set(false);
        this.refreshBasketItems(items);
      },
      error: () => {
        if (scope !== this.scopeVersion) return;
        this.itemsFailed.set(true);
        this.itemsLoading.set(false);
      },
    });
  }

  loadTodaySales(): void {
    const scope = this.scopeVersion;
    this.todayLoading.set(true);
    this.todayFailed.set(false);
    this.todayMore.set(false);
    this.saleSvc.listByPharmacy(this.selectedPharmacyId, 0, TODAY_PAGE_SIZE, TODAY_SORT).subscribe({
      next: (page) => {
        if (scope !== this.scopeVersion) return;
        const rows = page?.content ?? [];
        const today = rows.filter((s) => isServerTimeToday(s.saleDate));
        this.todaySales.set(today);
        // Newest first: the next page can hold more of today's sales only when this one is all today's.
        this.todayMore.set(
          today.length > 0 && today.length === rows.length && (page?.totalPages ?? 0) > 1,
        );
        this.todayLoading.set(false);
      },
      error: () => {
        if (scope !== this.scopeVersion) return;
        this.todayFailed.set(true);
        this.todayLoading.set(false);
      },
    });
  }

  // ── Items and lots ──

  itemName(item: InventoryItemResponse): string {
    return (
      item.medicationName ?? item.medicationCode ?? this.translate.instant('PHARMACY.UNKNOWN_ITEM')
    );
  }

  /** QA r117: sold at the counter only against a paper prescription recorded on the sale. */
  prescriptionOnly(item: InventoryItemResponse): boolean {
    return item.dispensingClass === 'PRESCRIPTION_ONLY';
  }

  /** QA r117: nobody classified it yet (also an answer that predates the field). */
  unclassified(item: InventoryItemResponse): boolean {
    return !item.dispensingClass || item.dispensingClass === 'UNCLASSIFIED';
  }

  hasPrice(item: InventoryItemResponse): boolean {
    return item.unitPrice !== null && item.unitPrice !== undefined;
  }

  /** Enter in the search adds the first match instead of submitting the sale. */
  onSearchEnter(event: Event): void {
    event.preventDefault();
    const first = this.pickerItems().find((i) => this.hasPrice(i));
    if (first) this.addItem(first);
  }

  addItem(item: InventoryItemResponse): void {
    if (!this.hasPrice(item) || this.unsettledRequest()) return;
    const line: BasketLine = {
      key: this.nextLineKey++,
      item,
      stockLotId: '',
      quantity: 1,
      inPacks: false,
      fefoOverrideReason: '',
    };
    this.lines.update((list) => [...list, line]);
    this.serverError.set(null);
    if (this.lotsState()[item.id]) this.preselectLot(line);
    else this.loadLots(item.id);
  }

  removeLine(line: BasketLine): void {
    if (this.unsettledRequest()) return;
    this.lines.update((list) => list.filter((l) => l.key !== line.key));
    if (this.paperPrescriptionAsked()) {
      // The server asked about the basket as it was sent. It no longer is: the fields are required only
      // for what the basket holds now, and the classes are read again so its lines say so.
      this.paperPrescriptionAsked.set(false);
      this.loadItems();
    }
    // A prescription belongs to the basket it was shown for: once no line asks for it, it is forgotten,
    // so that it never follows the next customer's basket.
    if (this.lines().length === 0) this.clearPaperPrescription();
    else if (!this.paperPrescriptionOffered()) this.forgetPaperPrescriptionFields();
  }

  /** The paper prescription of this basket, forgotten: its fields and the server's request for it. */
  private clearPaperPrescription(): void {
    this.paperPrescriptionAsked.set(false);
    this.forgetPaperPrescriptionFields();
  }

  private forgetPaperPrescriptionFields(): void {
    this.paperPrescriberName = '';
    this.paperPrescriptionDate = '';
    this.paperPrescriberReference = '';
  }

  /** The basket's lines follow the re-read list, so a class changed meanwhile shows on them. */
  private refreshBasketItems(items: InventoryItemResponse[]): void {
    if (this.receipt()) return;
    const fresh = new Map(items.map((i) => [i.id, i]));
    // In place, as the form edits a line: its controls and pending lot reads keep the same object.
    for (const line of this.lines()) line.item = fresh.get(line.item.id) ?? line.item;
    this.lines.update((list) => [...list]);
    this.paperPrescriptionAsked.set(false);
  }

  loadLots(itemId: string): void {
    const scope = this.scopeVersion;
    this.lotsState.update((s) => ({ ...s, [itemId]: 'loading' }));
    allRows((page, size) =>
      this.pharmacySvc.listLotsByInventoryItem(itemId, page, size).pipe(map((r) => r?.data)),
    ).subscribe({
      next: (lots) => {
        if (scope !== this.scopeVersion) return;
        this.lotsByItem.update((m) => ({ ...m, [itemId]: lots }));
        this.lotsState.update((s) => ({ ...s, [itemId]: 'ready' }));
        for (const line of this.lines()) {
          if (line.item.id === itemId && !line.stockLotId) this.preselectLot(line);
        }
      },
      error: () => {
        if (scope !== this.scopeVersion) return;
        this.lotsState.update((s) => ({ ...s, [itemId]: 'failed' }));
      },
    });
  }

  lotsLoading(line: BasketLine): boolean {
    return this.lotsState()[line.item.id] === 'loading';
  }

  lotsFailed(line: BasketLine): boolean {
    return this.lotsState()[line.item.id] === 'failed';
  }

  /** QA D2670: an item with any lot is sold from a lot (the server's rule). */
  keptInLots(line: BasketLine): boolean {
    return (this.lotsByItem()[line.item.id]?.length ?? 0) > 0;
  }

  /**
   * The lots this line may take, shortest-dated first: stock left, not expired
   * (QA D710: expired ON its expiry date), minus what the lines above it
   * already take from the same lot (the server counts them the same way).
   */
  lineLots(line: BasketLine): StockLotResponse[] {
    const today = localDateString();
    const taken = new Map<string, number>();
    for (const other of this.lines()) {
      if (other.key === line.key) break;
      if (other.item.id === line.item.id && other.stockLotId) {
        taken.set(other.stockLotId, (taken.get(other.stockLotId) ?? 0) + this.lineUnits(other));
      }
    }
    return (this.lotsByItem()[line.item.id] ?? [])
      .filter((lot) => !!lot.expiryDate && lot.expiryDate > today)
      .map((lot) => ({
        ...lot,
        remainingQuantity: lot.remainingQuantity - (taken.get(lot.id) ?? 0),
      }))
      .filter((lot) => lot.remainingQuantity > 0)
      .sort((a, b) => a.expiryDate.localeCompare(b.expiryDate));
  }

  chosenLot(line: BasketLine): StockLotResponse | undefined {
    return this.lineLots(line).find((lot) => lot.id === line.stockLotId);
  }

  private preselectLot(line: BasketLine): void {
    line.stockLotId = fefoFirstLot(this.lineLots(line))?.id ?? '';
    this.lines.update((list) => [...list]);
  }

  /** QA D964: a shorter-dated lot still holds stock, so taking this one needs a reason. */
  earlierLot(line: BasketLine): StockLotResponse | undefined {
    return earlierLotWithStock(this.lineLots(line), this.chosenLot(line));
  }

  onLotChange(line: BasketLine): void {
    if (!this.earlierLot(line)) line.fefoOverrideReason = '';
  }

  /** QA D2674: only an item counted in units with a pack size can be sold by the pack. */
  packable(item: InventoryItemResponse): boolean {
    return (item.unitsPerPack ?? 0) > 1;
  }

  lineUnits(line: BasketLine): number {
    const qty = line.quantity ?? 0;
    return line.inPacks && this.packable(line.item) ? qty * (line.item.unitsPerPack ?? 1) : qty;
  }

  /** Preview only: the server prices the sale from the same list price. */
  lineTotal(line: BasketLine): number {
    return this.lineUnits(line) * (line.item.unitPrice ?? 0);
  }

  total(): number {
    return this.lines().reduce((sum, l) => sum + this.lineTotal(l), 0);
  }

  /** The chosen lot holds less than the line asks: a second line takes the rest from the next lot. */
  lotShort(line: BasketLine): StockLotResponse | undefined {
    const lot = this.chosenLot(line);
    return lot && this.lineUnits(line) > lot.remainingQuantity ? lot : undefined;
  }

  lineQtyId(line: BasketLine): string {
    return `saleQty-${line.key}`;
  }

  lineLotId(line: BasketLine): string {
    return `saleLot-${line.key}`;
  }

  lineFefoId(line: BasketLine): string {
    return `saleFefo-${line.key}`;
  }

  private allFieldIds(): string[] {
    return [
      ...SALE_FIELD_IDS,
      ...this.lines().flatMap((l) => [this.lineQtyId(l), this.lineLotId(l), this.lineFefoId(l)]),
    ];
  }

  // ── Submit ──

  submit(): void {
    if (!this.canSell()) return;
    if (this.saving()) return;
    this.serverError.set(null);
    const unsettled = this.unsettledRequest();
    if (unsettled) {
      this.send(unsettled);
      return;
    }
    const refusals = this.clientRefusals();
    const root = this.host.nativeElement;
    if (refusals.length > 0) {
      refuseFields(root, refusals, this.allFieldIds());
      this.toast.error(refusals.map((r) => r.message).join(' '));
      return;
    }
    refuseFields(root, [], this.allFieldIds());

    // The form is shown only once a pharmacy is selected; the server checks the
    // pharmacy and the active hospital itself (pharmacy.sale.hospitalMismatch).
    const pharmacy = this.pharmacies().find((p) => p.id === this.selectedPharmacyId);
    if (!pharmacy) return;
    const hospitalId = this.auth.getHospitalId() ?? pharmacy.hospitalId;

    const mobileMoney = this.paymentMethod === 'MOBILE_MONEY';
    const req: CounterSaleRequest = {
      pharmacyId: pharmacy.id,
      hospitalId,
      paymentMethod: this.paymentMethod,
      currency: 'XOF',
      ...(mobileMoney && this.mobileMoneyOperator
        ? { mobileMoneyOperator: this.mobileMoneyOperator }
        : {}),
      ...(mobileMoney && this.referenceNumber.trim()
        ? { referenceNumber: this.referenceNumber.trim() }
        : {}),
      ...(this.notes.trim() ? { notes: this.notes.trim() } : {}),
      ...(this.clientRequestId ? { clientRequestId: this.clientRequestId } : {}),
      ...this.paperPrescriptionRequest(),
      lines: this.lines().map((line) => this.lineRequest(line)),
    };
    this.send(req);
  }

  /** Sends one sale request; an unknown outcome freezes it for an exact retry. */
  private send(req: CounterSaleRequest): void {
    this.saving.set(true);
    this.saleSvc
      .createSale(req)
      .pipe(retryPaymentWithSameKey(req.clientRequestId))
      .subscribe({
        next: (sale) => {
          this.saving.set(false);
          this.unsettledRequest.set(null);
          this.receiptDuplicate.set(false);
          this.receipt.set(sale);
          this.toast.success(this.translate.instant('PHARMACY_SALE.SAVED'));
          // Recorded: the prescription stays on the receipt, not in the form of the next sale.
          this.clearPaperPrescription();
          this.lotsByItem.set({});
          this.lotsState.set({});
          this.loadItems();
          this.loadTodaySales();
        },
        error: (err) => {
          this.saving.set(false);
          if (paymentOutcomeUnknown(err)) {
            // QA D2430: no answer is not a failure; the same key records nothing twice.
            const message = this.translate.instant(PAYMENT_OUTCOME_UNKNOWN_KEY);
            this.unsettledRequest.set(req);
            this.serverError.set(message);
            this.toast.warning(message);
          } else {
            // A refusal is an answer: nothing was recorded, the basket may be changed again.
            this.unsettledRequest.set(null);
            const message = refusalReason(err) ?? this.translate.instant('PHARMACY_SALE.FAILED');
            this.serverError.set(message);
            this.toast.error(message);
            if (this.asksUnshownPaperPrescription(err)) {
              // The class changed since the list was read: show the fields, re-read the classes, then
              // mark the field once it is on screen.
              this.paperPrescriptionAsked.set(true);
              this.loadItems();
              setTimeout(() => this.markServerRefusal(err));
            } else {
              this.markServerRefusal(err);
            }
          }
        },
      });
  }

  /** The server refused on a paper-prescription field this page was not showing. */
  private asksUnshownPaperPrescription(err: unknown): boolean {
    if (this.paperPrescriptionOffered()) return false;
    const fieldErrors = (err as { error?: { fieldErrors?: unknown } } | null)?.error?.fieldErrors;
    if (!fieldErrors || typeof fieldErrors !== 'object') return false;
    return 'paperPrescriberName' in fieldErrors || 'paperPrescriptionDate' in fieldErrors;
  }

  /** QA r117: the paper prescription as sent; nothing when its fields are not shown or left empty. */
  private paperPrescriptionRequest(): Partial<CounterSaleRequest> {
    if (!this.paperPrescriptionOffered()) return {};
    const name = visibleText(this.paperPrescriberName);
    const reference = visibleText(this.paperPrescriberReference);
    return {
      ...(name ? { paperPrescriberName: name } : {}),
      ...(this.paperPrescriptionDate ? { paperPrescriptionDate: this.paperPrescriptionDate } : {}),
      ...(reference ? { paperPrescriberReference: reference } : {}),
    };
  }

  /** QA r117: what the server refuses about the paper prescription, said before anything is sent. */
  private paperPrescriptionRefusals(t: (key: string) => string): FieldRefusal[] {
    if (!this.paperPrescriptionOffered()) return [];
    const refusals: FieldRefusal[] = [];
    const name = visibleText(this.paperPrescriberName);
    const date = this.paperPrescriptionDate;
    const reference = drawnText(this.paperPrescriberReference);
    if (reference && !visibleText(reference)) {
      refusals.push({
        id: 'salePaperReference',
        message: t('PHARMACY_SALE.PAPER_RX.REFERENCE_INVALID'),
      });
    }
    const stated = !!name || !!date || !!visibleText(reference);
    if (!this.paperPrescriptionRequired() && !stated) return refusals;
    if (!name) {
      refusals.push({
        id: 'salePaperPrescriber',
        message: t('PHARMACY_SALE.PAPER_RX.PRESCRIBER_REQUIRED'),
      });
    }
    if (!date) {
      refusals.push({ id: 'salePaperDate', message: t('PHARMACY_SALE.PAPER_RX.DATE_REQUIRED') });
    } else if (date > this.today) {
      refusals.push({ id: 'salePaperDate', message: t('PHARMACY_SALE.PAPER_RX.DATE_FUTURE') });
    }
    if (containsCardNumber(this.paperPrescriberName)) {
      refusals.push({ id: 'salePaperPrescriber', message: t('MOBILE_MONEY.CARD_NUMBER_REFUSED') });
    }
    if (containsCardNumber(this.paperPrescriberReference)) {
      refusals.push({ id: 'salePaperReference', message: t('MOBILE_MONEY.CARD_NUMBER_REFUSED') });
    }
    return refusals;
  }

  private lineRequest(line: BasketLine): CounterSaleLineRequest {
    const reason = this.earlierLot(line) ? line.fefoOverrideReason.trim() : '';
    return {
      medicationCatalogItemId: line.item.medicationCatalogItemId,
      ...(line.stockLotId ? { stockLotId: line.stockLotId } : {}),
      quantity: line.quantity ?? 0,
      ...(line.inPacks && this.packable(line.item) ? { inPacks: true } : {}),
      ...(reason ? { fefoOverrideReason: reason } : {}),
    };
  }

  /** Every field the form refuses before anything is sent, each with its own reason. */
  private clientRefusals(): FieldRefusal[] {
    const t = (key: string, params?: object) => this.translate.instant(key, params);
    const refusals: FieldRefusal[] = [];
    if (this.lines().length === 0) {
      refusals.push({ id: 'saleItemSearch', message: t('PHARMACY_SALE.BASKET_REQUIRED') });
    }
    for (const line of this.lines()) {
      const qty = line.quantity;
      if (qty === null || qty === undefined || !(qty > 0)) {
        refusals.push({ id: this.lineQtyId(line), message: t('PHARMACY_SALE.QUANTITY_POSITIVE') });
      } else if (line.inPacks && !Number.isInteger(qty)) {
        refusals.push({ id: this.lineQtyId(line), message: t('PHARMACY_SALE.PACKS_WHOLE') });
      }
      if (this.lotsLoading(line)) {
        refusals.push({ id: this.lineLotId(line), message: t('PHARMACY_SALE.LOTS_LOADING') });
      } else if (this.lotsFailed(line)) {
        refusals.push({ id: this.lineLotId(line), message: t('PHARMACY_SALE.LOTS_FAILED') });
      } else if (this.keptInLots(line) && !this.chosenLot(line)) {
        refusals.push({
          id: this.lineLotId(line),
          message: t(
            this.lineLots(line).length === 0
              ? 'PHARMACY_SALE.NO_USABLE_LOT'
              : 'PHARMACY_SALE.LOT_REQUIRED',
          ),
        });
      } else if (this.earlierLot(line) && !line.fefoOverrideReason.trim()) {
        refusals.push({
          id: this.lineFefoId(line),
          message: t('PHARMACY_SALE.FEFO_REASON_REQUIRED'),
        });
      }
    }
    const mobileMoney = this.paymentMethod === 'MOBILE_MONEY';
    if (mobileMoney && !this.mobileMoneyOperator) {
      refusals.push({ id: 'saleOperator', message: t('MOBILE_MONEY.OPERATOR_REQUIRED') });
    }
    if (mobileMoney && !this.referenceNumber.trim()) {
      refusals.push({ id: 'saleRef', message: t('PHARMACY_SALE.REFERENCE_REQUIRED') });
    } else if (mobileMoney && containsCardNumber(this.referenceNumber)) {
      // Owner decision D-15: never a card number (the server refuses it too).
      refusals.push({ id: 'saleRef', message: t('MOBILE_MONEY.CARD_NUMBER_REFUSED') });
    }
    if (containsCardNumber(this.notes)) {
      refusals.push({ id: 'saleNotes', message: t('MOBILE_MONEY.CARD_NUMBER_REFUSED') });
    }
    refusals.push(...this.paperPrescriptionRefusals(t));
    // An unreadable quantity ("2,5" in a Firefox or Safari field) reads as
    // empty: it is refused as such, not as a quantity left out.
    return withUnreadableNumbers(
      this.host.nativeElement,
      this.allFieldIds(),
      refusals,
      t('COMMON.NUMBER_INVALID'),
    );
  }

  /**
   * Marks the fields the server named. A line's field is named with its index
   * by bean validation (`lines[1].quantity`); a business refusal names the
   * bare field (`stockLotId`), which points at a line only when there is one.
   */
  private markServerRefusal(err: unknown): void {
    const body = (err as { error?: unknown } | null)?.error as
      { fieldErrors?: unknown } | null | undefined;
    const fieldErrors = body?.fieldErrors;
    if (!fieldErrors || typeof fieldErrors !== 'object') return;
    const lines = this.lines();
    const refusals: FieldRefusal[] = [];
    for (const [key, text] of Object.entries(fieldErrors as Record<string, unknown>)) {
      if (typeof text !== 'string' || !text.trim()) continue;
      const saleField = SALE_FIELD_BY_KEY[key];
      if (saleField) {
        refusals.push({ id: saleField, message: text });
        continue;
      }
      const indexed = /^lines\[(\d+)\]\.(\w+)$/.exec(key);
      let line: BasketLine | undefined;
      if (indexed) line = lines[Number(indexed[1])];
      else if (lines.length === 1) line = lines[0];
      if (!line) continue;
      refusals.push({ id: this.lineFieldId(line, indexed ? indexed[2] : key), message: text });
    }
    if (refusals.length > 0) refuseFields(this.host.nativeElement, refusals, this.allFieldIds());
  }

  /** The control of `line` a server line key names (the quantity for the item and price keys). */
  private lineFieldId(line: BasketLine, field: string): string {
    if (field === 'stockLotId') return this.lineLotId(line);
    if (field === 'fefoOverrideReason') {
      return this.earlierLot(line) ? this.lineFefoId(line) : this.lineLotId(line);
    }
    return this.lineQtyId(line);
  }

  /**
   * QA D4186 (r81): a sale of the day list opened again as its receipt, to read or reprint it. The basket
   * being built is kept: closing the duplicate comes back to it.
   */
  reopenSale(sale: CounterSaleResponse): void {
    this.receiptDuplicate.set(true);
    this.receipt.set(sale);
  }

  /** Closes a reopened receipt without touching the basket. */
  closeReceipt(): void {
    this.receipt.set(null);
    this.receiptDuplicate.set(false);
  }

  /** QA D4186: the receipt on screen, on paper. */
  printReceipt(): void {
    window.print();
  }

  /** « Nouvelle vente »: an empty basket and a new request key. */
  newSale(): void {
    this.receipt.set(null);
    this.receiptDuplicate.set(false);
    this.lines.set([]);
    this.paymentMethod = 'CASH';
    this.mobileMoneyOperator = null;
    this.referenceNumber = '';
    this.notes = '';
    this.clearPaperPrescription();
    this.searchTerm.set('');
    this.serverError.set(null);
    this.unsettledRequest.set(null);
    this.clientRequestId = newPaymentRequestKey();
  }

  methodLabelKey(method: string | null | undefined): string {
    return (
      this.methods.find((m) => m.value === method)?.labelKey ?? 'PORTAL.ENUM.PAYMENT_METHOD.OTHER'
    );
  }

  saleItems(sale: CounterSaleResponse): string {
    return (sale.lines ?? [])
      .map((l) => l.medicationName ?? this.translate.instant('PHARMACY.UNKNOWN_ITEM'))
      .join(', ');
  }
}
