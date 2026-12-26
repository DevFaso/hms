import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { PharmacyEyebrowComponent } from '../shared/pharmacy-eyebrow/pharmacy-eyebrow.component';
import { HospitalOfPipe } from '../shared/hospital-names/hospital-of.pipe';
import { map } from 'rxjs';
import { needsSalePrice } from './sale-price';
import { allRows } from '../shared/all-pages';
import { refusalReason } from '../shared/refusal-reason';
import { FocusOnRenderDirective } from '../shared/a11y/focus-on-render.directive';
import {
  Component,
  computed,
  ElementRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { actionRoles } from '../core/action-permissions';
import {
  PharmacyService,
  PharmacyResponse,
  InventoryItemResponse,
  StockLotResponse,
  InventoryItemRequest,
  MedicationCatalogItemResponse,
} from '../services/pharmacy.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { CfaPipe } from '../shared/pipes/cfa.pipe';
import { InlineSubFormDirective } from '../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../shared/a11y/inline-discard-ask.component';
import { serverDateOrInstant } from '../shared/date-utils';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refuseFields } from '../shared/forms/invalid-fields';
import { withUnreadableNumbers } from '../shared/forms/number-entry';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { CountUnitPipe } from '../shared/pipes/count-unit.pipe';
import { PluralKeyPipe } from '../shared/i18n/plural-key';
import { ReasonDialogComponent } from '../shared/reason-dialog/reason-dialog.component';
import { missingRequiredMessage } from '../shared/required-fields';
import { PharmacyMoneyService } from '../services/pharmacy-money.service';

/** The add-item field the form may refuse (QA D1306). */
const CI_FIELD_IDS = ['ciMed'];

import { CatalogFormPipe } from './catalog-label';
import { textMatches } from '../shared/person-search';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
@Component({
  selector: 'app-inventory-dashboard',
  standalone: true,
  imports: [
    NumberEntryDirective,
    DateTimePipe,
    PharmacyEyebrowComponent,
    HospitalOfPipe,
    CatalogFormPipe,
    DashPipe,
    SubmitGuardDirective,
    FocusOnRenderDirective,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    CfaPipe,
    ModalDialogDirective,
    CountUnitPipe,
    PluralKeyPipe,
    RouterLink,
    ReasonDialogComponent,
  ],
  templateUrl: './inventory-dashboard.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './inventory-dashboard.scss',
})
export class InventoryDashboardComponent implements OnInit {
  private readonly svc = inject(PharmacyService);
  /** QA D2674: the pack size that converts stock kept in packs to units. */
  private readonly money = inject(PharmacyMoneyService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  readonly capabilities = inject(ActingCapabilitiesService);
  private readonly translate = inject(TranslateService);
  /**
   * Lane K-W12: a platform administrator reads this page; its writes go through a role held at the
   * hospital (the server gates them with ClinicalActor.actsWithOwnRole), so they are not offered.
   */
  readonly readsOnly = () => !this.capabilities.canWrite('stockWrite');
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  private readonly search = signal('');
  get searchTerm(): string {
    return this.search();
  }
  set searchTerm(value: string) {
    this.search.set(value);
    this.currentPage = 0;
  }
  private scopeVersion = 0;
  private stockVersion = 0;
  private alertsVersion = 0;
  private expiryVersion = 0;
  pharmacyFailed = signal(false);
  stockFailed = signal(false);
  alertsFailed = signal(false);
  expiryFailed = signal(false);
  readonly onlyUnpriced = signal(false);
  readonly needsSalePrice = needsSalePrice;

  readonly unpricedCount = computed(() => this.inventoryItems().filter(needsSalePrice).length);

  private readonly matchingStock = computed(() => {
    const query = this.searchTerm.trim();
    return this.inventoryItems().filter(
      (item) =>
        (!this.onlyUnpriced() || needsSalePrice(item)) &&
        (!query || [item.medicationName, item.medicationCode].some((v) => textMatches(v, query))),
    );
  });

  get totalPages(): number {
    return Math.ceil(this.matchingStock().length / this.pageSize);
  }

  visibleStock(): InventoryItemResponse[] {
    const start = this.currentPage * this.pageSize;
    return this.matchingStock().slice(start, start + this.pageSize);
  }

  toggleUnpriced(): void {
    this.onlyUnpriced.update((value) => !value);
    this.currentPage = 0;
  }

  stockCount(status: string): number {
    return this.inventoryItems().filter((item) => this.getStockStatusClass(item) === status).length;
  }
  activeTab = signal<'stock' | 'alerts' | 'expiry'>('stock');

  /**
   * QA D965: "Trigger alerts" only for the roles the endpoint admits (store
   * manager, hospital admin, super-admin); the pharmacist and the inventory
   * clerk were offered it and got a 403 and the 403 page.
   */
  canTriggerAlerts(): boolean {
    return (
      this.capabilities.canWrite('stockWrite') &&
      this.roleContext.hasAnyActiveRoleExactly(actionRoles('inventoryReorderTrigger'))
    );
  }

  canSetPrice(): boolean {
    return (
      this.capabilities.canWrite('stockWrite') &&
      this.roleContext.hasAnyActiveRoleExactly([
        'ROLE_PHARMACIST',
        'ROLE_STORE_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
      ])
    );
  }

  canSetFreeOfCharge(): boolean {
    return (
      this.capabilities.canWrite('stockWrite') &&
      this.roleContext.hasAnyActiveRoleExactly(['ROLE_STORE_MANAGER', 'ROLE_HOSPITAL_ADMIN'])
    );
  }

  // Pharmacy selection
  pharmacies = signal<PharmacyResponse[]>([]);
  /** True once the pharmacy list answered, so an empty list shows a hint, not a blank select (D59). */
  pharmaciesLoaded = signal(false);
  selectedPharmacyId = '';

  // Stock levels
  inventoryItems = signal<InventoryItemResponse[]>([]);
  /** QA D835: the row whose price box is open; every other row shows its price as text. */
  editingPriceId = signal<string | null>(null);
  /** QA D4181 (r81): the item whose free-of-charge standing is being declared or withdrawn. */
  readonly freeOfChargeFor = signal<InventoryItemResponse | null>(null);
  readonly freeOfChargeBusy = signal(false);
  /** QA D2674 (r65): the item whose pack size is being set, and the form's fields. */
  readonly packItem = signal<InventoryItemResponse | null>(null);
  readonly packSaving = signal(false);
  packUnitsPerPack: number | null = null;
  packUnit = '';
  packTargetUnit = '';
  packReason = '';
  /**
   * QA D3400 (r70): what the item's current stock is counted in. No default: setting a pack on an
   * item already counted in tablets multiplied its threshold and order quantity by the pack size.
   */
  packCountedIn: 'UNITS' | 'PACKS' | null = null;
  stockLoading = signal(false);
  currentPage = 0;
  pageSize = 20;

  // Reorder alerts
  alertItems = signal<InventoryItemResponse[]>([]);
  alertsLoading = signal(false);

  // Expiring lots
  expiringLots = signal<StockLotResponse[]>([]);
  expiryLoading = signal(false);
  daysAhead = 90;

  // Create inventory item modal
  showCreateModal = signal(false);
  saving = signal(false);
  medications = signal<MedicationCatalogItemResponse[]>([]);
  createForm: InventoryItemRequest = this.emptyForm();

  ngOnInit(): void {
    this.loadPharmacies();
  }

  loadPharmacies(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    this.pharmacyFailed.set(false);
    // Keep the upstream complete pharmacy selector (QA D1347).
    allRows((page, size) => this.svc.listStores(page, size)).subscribe({
      next: (list) => {
        this.pharmacies.set(list);
        this.pharmaciesLoaded.set(true);
        if (list.length > 0) {
          this.selectedPharmacyId = list[0].id;
          this.loadTabData();
        }
      },
      error: () => this.pharmacyFailed.set(true),
    });
  }

  onPharmacyChange(): void {
    this.scopeVersion++;
    this.inventoryItems.set([]);
    this.alertItems.set([]);
    this.expiringLots.set([]);
    this.editingPriceId.set(null);
    this.searchTerm = '';
    this.onlyUnpriced.set(false);
    this.currentPage = 0;
    this.loadTabData();
  }

  setTab(tab: 'stock' | 'alerts' | 'expiry'): void {
    this.activeTab.set(tab);
    this.loadTabData();
  }

  private loadTabData(): void {
    if (!this.selectedPharmacyId) return;
    const tab = this.activeTab();
    if (tab === 'stock') this.loadStockLevels();
    else if (tab === 'alerts') this.loadReorderAlerts();
    else this.loadExpiringLots();
  }

  loadStockLevels(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const scope = this.scopeVersion;
    const version = ++this.stockVersion;
    this.stockFailed.set(false);
    this.stockLoading.set(true);
    const pharmacyId = this.selectedPharmacyId;
    // Each request reads page zero of the remaining IDs. Keep allRows' own page limit
    // independent of the server's shrinking total and repeated page number.
    let afterId: string | undefined;
    allRows<InventoryItemResponse>((_, size) =>
      this.svc.listInventoryByPharmacy(pharmacyId, 0, size, afterId).pipe(
        map(({ data }) => {
          const nextId = data.content.at(-1)?.id;
          if (afterId && nextId === afterId) throw new Error('Inventory cursor did not advance');
          afterId = nextId;
          return { content: data.content, last: data.totalPages <= 1 };
        }),
      ),
    ).subscribe({
      next: (items) => {
        if (scope !== this.scopeVersion || version !== this.stockVersion) return;
        this.inventoryItems.set(items);
        this.currentPage = Math.min(this.currentPage, Math.max(0, this.totalPages - 1));
        this.stockLoading.set(false);
      },
      error: () => {
        if (scope !== this.scopeVersion || version !== this.stockVersion) return;
        this.stockFailed.set(true);
        this.stockLoading.set(false);
      },
    });
  }

  loadReorderAlerts(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const scope = this.scopeVersion;
    const version = ++this.alertsVersion;
    this.alertsFailed.set(false);
    this.alertsLoading.set(true);
    this.svc.getReorderAlertsByPharmacy(this.selectedPharmacyId).subscribe({
      next: (res) => {
        if (scope !== this.scopeVersion || version !== this.alertsVersion) return;
        this.alertItems.set(res?.data ?? []);
        this.alertsLoading.set(false);
      },
      error: () => {
        if (scope !== this.scopeVersion || version !== this.alertsVersion) return;
        this.alertsFailed.set(true);
        this.alertsLoading.set(false);
      },
    });
  }

  loadExpiringLots(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const scope = this.scopeVersion;
    const version = ++this.expiryVersion;
    this.expiryFailed.set(false);
    this.expiryLoading.set(true);
    this.svc.getExpiringSoon(this.selectedPharmacyId, this.daysAhead).subscribe({
      next: (res) => {
        if (scope !== this.scopeVersion || version !== this.expiryVersion) return;
        this.expiringLots.set(res?.data ?? []);
        this.expiryLoading.set(false);
      },
      error: () => {
        if (scope !== this.scopeVersion || version !== this.expiryVersion) return;
        this.expiryFailed.set(true);
        this.expiryLoading.set(false);
      },
    });
  }

  /** A second click while the first send is on its way sends nothing more. */
  readonly triggeringAlerts = signal(false);

  triggerReorderAlerts(): void {
    if (!this.canTriggerAlerts()) return;
    if (this.triggeringAlerts()) return;
    this.triggeringAlerts.set(true);
    this.svc.triggerReorderAlerts().subscribe({
      next: () => {
        this.triggeringAlerts.set(false);
        this.toast.success(this.translate.instant('PHARMACY.ALERTS_TRIGGERED'));
      },
      error: (err: unknown) => {
        this.triggeringAlerts.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.ALERTS_TRIGGER_FAILED'),
        );
      },
    });
  }

  prevPage(): void {
    if (this.currentPage > 0) {
      this.currentPage--;
    }
  }

  nextPage(): void {
    if (this.currentPage < this.totalPages - 1) {
      this.currentPage++;
    }
  }

  // Create inventory item
  openCreateItem(): void {
    if (this.readsOnly()) return;
    this.createForm = this.emptyForm();
    this.createForm.pharmacyId = this.selectedPharmacyId;
    this.loadMedications();
    this.showCreateModal.set(true);
  }

  private loadMedications(): void {
    // QA D1347: every catalogue medication (all pages), not the first 200.
    allRows((page, size) => this.svc.listMedications(page, size)).subscribe({
      next: (list) => this.medications.set(list),
    });
  }

  closeCreateModal(): void {
    this.showCreateModal.set(false);
  }

  submitCreateForm(): void {
    if (this.readsOnly()) return;
    const root = this.host.nativeElement;
    if (!this.createForm.pharmacyId || !this.createForm.medicationCatalogItemId) {
      // QA D1306 (round 28): the blank medication is marked, not only a toast.
      // QA D1358: name the blank fields, not a fixed list.
      const message =
        missingRequiredMessage(this.translate, [
          { labelKey: 'PHARMACY.SELECT_PHARMACY', value: this.createForm.pharmacyId },
          { labelKey: 'PHARMACY.MEDICATION', value: this.createForm.medicationCatalogItemId },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED');
      const blank = this.createForm.medicationCatalogItemId ? [] : CI_FIELD_IDS;
      refuseFields(root, blank, CI_FIELD_IDS, this.translate.instant('COMMON.FIELD_REQUIRED'));
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], CI_FIELD_IDS, '');
    this.saving.set(true);
    // QA D3407: a price is sent only by those who may set it; an inventory clerk can still create an unpriced item.
    const request = this.canSetPrice()
      ? { ...this.createForm, unit: this.createForm.unit?.trim() || undefined }
      : {
          ...this.createForm,
          unit: this.createForm.unit?.trim() || undefined,
          unitPrice: undefined,
        };
    this.svc.createInventoryItem(request).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY.ITEM_CREATED'));
        this.closeCreateModal();
        this.saving.set(false);
        this.loadStockLevels();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.ITEM_CREATE_FAILED'),
        );
        this.saving.set(false);
      },
    });
  }

  /** QA D2674: opens the pack-size form, the pack's name prefilled with the item's current unit. */
  openPackSize(item: InventoryItemResponse): void {
    if (this.readsOnly()) return;
    this.packItem.set(item);
    this.packUnitsPerPack = null;
    this.packUnit = item.unit && item.unit !== 'UNIT' ? item.unit : '';
    this.packTargetUnit = '';
    this.packReason = '';
    this.packCountedIn = null;
  }

  /** QA D3400: the item's figures after the save, as the server will leave them. */
  packPreview(item: InventoryItemResponse): { qty: number; threshold: number; order: number } {
    const n = Number(this.packUnitsPerPack);
    const factor = this.packCountedIn === 'PACKS' && Number.isInteger(n) && n >= 2 ? n : 1;
    return {
      qty: (item.quantityOnHand ?? 0) * factor,
      threshold: (item.reorderThreshold ?? 0) * factor,
      order: (item.reorderQuantity ?? 0) * factor,
    };
  }

  /**
   * QA D2674 (r65): stock received as « plaquette de 10 comprimés » could not fill a « comprimé »
   * prescription. Once set, the stock is counted in tablets (10 to a plaquette) and shown in both.
   */
  savePackSize(): void {
    if (this.readsOnly()) return;
    const item = this.packItem();
    if (!item) return;
    const n = Number(this.packUnitsPerPack);
    const missing: string[] = [];
    if (!Number.isInteger(n) || n < 2 || n > 10000) missing.push('packUnitsPerPack');
    if (!this.packTargetUnit.trim()) missing.push('packTargetUnit');
    if (!this.packReason.trim()) missing.push('packReason');
    if (!this.packCountedIn) missing.push('packCountedInUnits');
    const message = this.translate.instant(
      missing.length === 1 && missing[0] === 'packCountedInUnits'
        ? 'PHARMACY_MONEY.PACK.COUNTED_IN_REQUIRED'
        : 'PHARMACY_MONEY.PACK.INVALID',
    );
    // QA R110: "1e" units per pack is refused as not a number, in place of the pack's own reason.
    const refusals = withUnreadableNumbers(
      this.host.nativeElement,
      ['packUnitsPerPack'],
      missing.map((id) => ({ id, message })),
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    if (refusals.length > 0) {
      refuseFields(this.host.nativeElement, refusals, [
        ...new Set([...missing, 'packUnitsPerPack']),
      ]);
      this.toast.error(joinMessages(refusals));
      return;
    }
    this.packSaving.set(true);
    this.money
      .setPackSize(item.id, {
        unitsPerPack: n,
        unit: this.packTargetUnit.trim(),
        packUnit: this.packUnit.trim() || undefined,
        reason: this.packReason.trim(),
        alreadyInUnits: this.packCountedIn === 'UNITS',
      })
      .subscribe({
        next: (res) => {
          const saved = res?.data;
          if (saved) {
            this.inventoryItems.update((rows) => rows.map((r) => (r.id === item.id ? saved : r)));
          }
          this.packSaving.set(false);
          this.packItem.set(null);
          this.toast.success(this.translate.instant('PHARMACY_MONEY.PACK.SAVED'));
        },
        error: (err) => {
          this.packSaving.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY_MONEY.PACK.FAILED'),
          );
        },
      });
  }

  /** QA D264: the checkout charges quantity x this price, so the pharmacy sets it here. */

  savePrice(item: InventoryItemResponse, raw: string, reason = ''): void {
    if (!this.canSetPrice()) return;
    const price = Number(raw);
    const priceId = `price-input-${item.id}`;
    // Review of #1380 (F1): 0 is never a selling price; free is documented with a reason.
    // QA D1306 (round 28): the price box is marked, not only a toast. QA R110: "1e"
    // reads as an empty price; it is refused as not a number, and only that.
    const invalid = raw === '' || !Number.isInteger(price) || price < 1;
    const refusals = withUnreadableNumbers(
      this.host.nativeElement,
      [priceId],
      invalid ? [{ id: priceId, message: this.translate.instant('PHARMACY.PRICE_INVALID') }] : [],
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    if (refusals.length > 0) {
      refuseFields(this.host.nativeElement, refusals, [priceId]);
      this.toast.error(refusals[0].message);
      return;
    }
    // Review of #1239: a changed price needs its reason (kept in the price history); the server
    // also requires the store manager or a hospital admin and says so when it refuses.
    const why = reason.trim();
    const changed = Number(item.unitPrice ?? 0) !== price;
    if (changed && !why) {
      const reasonId = `price-reason-${item.id}`;
      const message = this.translate.instant('PHARMACY_MONEY.PRICE.REASON_REQUIRED');
      refuseFields(this.host.nativeElement, [reasonId], [reasonId], message);
      this.toast.error(message);
      return;
    }
    this.svc
      .updateInventoryItem(item.id, {
        pharmacyId: item.pharmacyId,
        medicationCatalogItemId: item.medicationCatalogItemId,
        // No quantityOnHand: the server refuses any value that differs from the live stock,
        // and the row's value is stale after any movement since the page loaded.
        reorderThreshold: item.reorderThreshold,
        reorderQuantity: item.reorderQuantity,
        unit: item.unit,
        unitPrice: price,
        ...(changed ? { priceChangeReason: why } : {}),
        active: item.active,
      })
      .subscribe({
        next: (res) => {
          const saved = res?.data;
          this.inventoryItems.update((rows) =>
            rows.map((r) =>
              r.id === item.id ? { ...r, unitPrice: saved?.unitPrice ?? price } : r,
            ),
          );
          this.currentPage = Math.min(this.currentPage, Math.max(0, this.totalPages - 1));
          this.editingPriceId.set(null);
          this.toast.success(this.translate.instant('PHARMACY.PRICE_SAVED'));
        },
        error: (err) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY.PRICE_SAVE_FAILED'),
          );
        },
      });
  }

  /**
   * QA D4181 (r81): documents the item as handed over at no charge (with its reason), or withdraws that.
   * A fill from an item with neither a price nor this reason is refused by the server, so "free" is said
   * here, by the people who set prices, and kept in the price history.
   */
  saveFreeOfCharge(item: InventoryItemResponse, reason: string): void {
    if (!this.canSetFreeOfCharge()) return;
    const free = !item.freeOfCharge;
    this.freeOfChargeBusy.set(true);
    this.svc
      .updateInventoryItem(item.id, {
        pharmacyId: item.pharmacyId,
        medicationCatalogItemId: item.medicationCatalogItemId,
        reorderThreshold: item.reorderThreshold,
        reorderQuantity: item.reorderQuantity,
        unit: item.unit,
        freeOfCharge: free,
        ...(free ? { freeOfChargeReason: reason } : { priceChangeReason: reason }),
        active: item.active,
      })
      .subscribe({
        next: (res) => {
          const saved = res?.data;
          this.inventoryItems.update((rows) =>
            rows.map((r) =>
              r.id === item.id
                ? {
                    ...r,
                    freeOfCharge: saved?.freeOfCharge ?? free,
                    freeOfChargeReason: saved?.freeOfChargeReason ?? (free ? reason : null),
                  }
                : r,
            ),
          );
          this.currentPage = Math.min(this.currentPage, Math.max(0, this.totalPages - 1));
          this.freeOfChargeBusy.set(false);
          this.freeOfChargeFor.set(null);
          this.toast.success(
            this.translate.instant(
              free ? 'R81_DISPENSING.FREE.DECLARED' : 'R81_DISPENSING.FREE.WITHDRAWN',
            ),
          );
        },
        error: (err) => {
          this.freeOfChargeBusy.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('R81_DISPENSING.FREE.FAILED'),
          );
        },
      });
  }

  getStockStatusClass(item: InventoryItemResponse): string {
    if (item.quantityOnHand <= 0) return 'stock-out';
    if (item.quantityOnHand <= item.reorderThreshold) return 'stock-low';
    return 'stock-ok';
  }

  getStockStatusLabel(item: InventoryItemResponse): string {
    if (item.quantityOnHand <= 0) return this.translate.instant('PHARMACY.OUT_OF_STOCK');
    if (item.quantityOnHand <= item.reorderThreshold)
      return this.translate.instant('PHARMACY.STOCK_LOW');
    return this.translate.instant('PHARMACY.IN_STOCK');
  }

  expiryDaysLabelKey(days: number): string {
    return days === 1 ? 'PHARMACY.DAY_REMAINING_VALUE' : 'PHARMACY.DAYS_REMAINING_VALUE';
  }

  getDaysUntilExpiry(expiryDate: string): number {
    const expiry = serverDateOrInstant(expiryDate); // a LocalDate: that local day
    const today = new Date();
    return Math.ceil((expiry.getTime() - today.getTime()) / (1000 * 60 * 60 * 24));
  }

  private emptyForm(): InventoryItemRequest {
    return {
      pharmacyId: '',
      medicationCatalogItemId: '',
      quantityOnHand: 0,
      reorderThreshold: 10,
      reorderQuantity: 50,
      // QA R117: left to the pharmacist; the raw word « UNIT » stood here, and was saved with the item.
      unit: '',
      active: true,
    };
  }
}

/** The distinct messages of a refusal, in order, as one toast. */
function joinMessages(refusals: readonly { message: string }[]): string {
  return [...new Set(refusals.map((r) => r.message))].join(' ');
}
