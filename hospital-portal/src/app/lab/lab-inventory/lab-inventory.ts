import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { EXPIRING_SOON_DAYS, isExpiringSoon } from './expiring-soon';
import { CountUnitPipe } from '../../shared/pipes/count-unit.pipe';
import {
  Component,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';

import { RouterModule } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  LabInstrumentService,
  LabInventoryItemResponse,
  LabInventoryItemRequest,
  LabInventoryLot,
} from '../../services/lab-instrument.service';
import { AuthService } from '../../auth/auth.service';
import { ToastService } from '../../core/toast.service';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import { labelledRefusalReason, refusalReason } from '../../shared/refusal-reason';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../../shared/forms/date-submit-guard';
import { injectUnreadableNumberCheck } from '../../shared/forms/number-entry';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';
/**
 * QA D1193 (round 22): a field the server refuses is named with its label, not
 * shown as the bare constraint ("ne doit pas être vide").
 */
const SAVE_FIELD_LABELS: Readonly<Record<string, string>> = {
  name: 'LAB_INVENTORY.NAME',
  itemCode: 'LAB_INVENTORY.ITEM_CODE',
  quantity: 'LAB_INVENTORY.QUANTITY',
  reorderThreshold: 'LAB_INVENTORY.REORDER_THRESHOLD',
};

/** QA D4146: the lot form's fields, named in a refusal. */
const LOT_FIELD_LABELS: Readonly<Record<string, string>> = {
  lotNumber: 'LAB_INVENTORY.LOT_NUMBER',
  quantity: 'LAB_INVENTORY.QUANTITY',
};

@Component({
  selector: 'app-lab-inventory',
  standalone: true,
  imports: [
    NumberEntryDirective,
    DateFieldDirective,
    DateTimePipe,
    FormControlStyleDirective,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CountUnitPipe,
    EnumLabelPipe,
    RouterModule,
    FormsModule,
    TranslateModule,
  ],
  templateUrl: './lab-inventory.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './lab-inventory.scss',
})
export class LabInventoryComponent implements OnInit {
  /** The page's element (absent when the class is built outside a template, as some specs do). */
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });
  /** Refuses a number field holding text the browser cannot read (shared/forms/number-entry.ts). */
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly instrumentService = inject(LabInstrumentService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  /** QA D1229: the in-app confirmation, never the browser's. */
  private readonly confirmService = inject(ConfirmService);

  loading = signal(true);
  error = signal<string | null>(null);
  items = signal<LabInventoryItemResponse[]>([]);
  totalElements = signal(0);
  totalPages = signal(0);
  pageIndex = signal(0);
  activeSearch = signal('');
  searchText = '';

  /** D4154: a lot expiring within this many days is flagged as expiring soon. */
  readonly expiringSoonDays = EXPIRING_SOON_DAYS;

  isExpiringSoon(item: LabInventoryItemResponse): boolean {
    return isExpiringSoon(item.expirationDate, item.expired);
  }

  canManage = computed(() => {
    const roles = this.auth.getRoles();
    return (
      roles.includes('ROLE_SUPER_ADMIN') ||
      roles.includes('ROLE_HOSPITAL_ADMIN') ||
      roles.includes('ROLE_LAB_DIRECTOR') ||
      roles.includes('ROLE_LAB_MANAGER')
    );
  });

  showForm = signal(false);
  editingId = signal<string | null>(null);
  saving = signal(false);

  form: LabInventoryItemRequest = this.emptyForm();

  /** QA D4146 (r81, r82): the lots of the item being edited, and the lot being added. */
  editingLots = signal<LabInventoryLot[]>([]);
  lotBusy = signal(false);
  newLot: LabInventoryLot = this.emptyLot();

  /** The item has lots: its quantity, lot and expiry come from them, edited lot by lot. */
  hasLots(): boolean {
    return this.editingLots().length > 0;
  }

  addLot(): void {
    const id = this.editingId();
    if (!id || this.lotBusy()) return;
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers(['new-lot-qty'])) return;
    this.lotBusy.set(true);
    this.instrumentService.addInventoryLot(id, this.newLot).subscribe({
      next: (item) => this.lotSaved(item, 'LAB_INVENTORY.LOT_ADDED'),
      error: (err) => this.lotFailed(err),
    });
  }

  saveLot(lot: LabInventoryLot): void {
    const id = this.editingId();
    if (!id || !lot.id || this.lotBusy()) return;
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers(['lot-qty-' + lot.id])) return;
    this.lotBusy.set(true);
    this.instrumentService.updateInventoryLot(id, lot.id, lot).subscribe({
      next: (item) => this.lotSaved(item, 'LAB_INVENTORY.LOT_UPDATED'),
      error: (err) => this.lotFailed(err),
    });
  }

  async removeLot(lot: LabInventoryLot): Promise<void> {
    const id = this.editingId();
    if (!id || !lot.id || this.lotBusy()) return;
    if (!(await this.confirmService.ask({ titleKey: 'LAB_INVENTORY.CONFIRM_REMOVE_LOT' }))) return;
    this.lotBusy.set(true);
    this.instrumentService.removeInventoryLot(id, lot.id).subscribe({
      next: (item) => this.lotSaved(item, 'LAB_INVENTORY.LOT_REMOVED'),
      error: (err) => this.lotFailed(err),
    });
  }

  private lotSaved(item: LabInventoryItemResponse, key: string): void {
    this.lotBusy.set(false);
    this.toast.success(this.translate.instant(key));
    this.editingLots.set((item.lots ?? []).map((lot) => ({ ...lot })));
    this.form = { ...this.form, quantity: item.quantity };
    this.newLot = this.emptyLot();
    this.reloadItemsAfterChange();
  }

  private lotFailed(err: unknown): void {
    this.lotBusy.set(false);
    this.toast.error(
      labelledRefusalReason(err, this.translate, LOT_FIELD_LABELS) ??
        this.translate.instant('LAB_INVENTORY.SAVE_ERROR'),
    );
  }

  private emptyLot(): LabInventoryLot {
    return { lotNumber: '', expirationDate: null, quantity: 0 };
  }

  ngOnInit(): void {
    this.loadItems();
  }

  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  loadItems(): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.reloadItemsAfterChange();
  }

  reloadItemsAfterChange(): void {
    const hospitalId = this.auth.getHospitalId();
    if (!hospitalId) {
      this.error.set(this.translate.instant('LAB_INVENTORY.NO_HOSPITAL'));
      this.loading.set(false);
      return;
    }

    this.loading.set(true);
    this.error.set(null);

    this.instrumentService
      .getInventoryItems(hospitalId, this.pageIndex(), 20, this.activeSearch())
      .subscribe({
        next: (page) => {
          this.items.set(page.content ?? []);
          this.totalElements.set(page.totalElements ?? 0);
          this.totalPages.set(page.totalPages ?? 0);
          this.loading.set(false);
        },
        error: (err) => {
          console.error('Failed to load inventory', err);
          this.error.set(this.translate.instant('LAB_INVENTORY.LOAD_ERROR'));
          this.loading.set(false);
        },
      });
  }

  search(): void {
    if (this.loading()) return;
    // Review of #1674: refused before the applied search and the page move.
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.activeSearch.set(this.searchText.trim());
    this.pageIndex.set(0);
    this.loadItems();
  }

  goToPage(page: number): void {
    if (this.loading() || page < 0 || page >= this.totalPages()) return;
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.pageIndex.set(page);
    this.loadItems();
  }

  openCreate(): void {
    this.form = this.emptyForm();
    this.editingId.set(null);
    this.showForm.set(true);
  }

  openEdit(item: LabInventoryItemResponse): void {
    this.form = {
      name: item.name,
      itemCode: item.itemCode,
      category: item.category,
      quantity: item.quantity,
      unit: item.unit,
      reorderThreshold: item.reorderThreshold,
      supplier: item.supplier,
      lotNumber: item.lotNumber,
      expirationDate: item.expirationDate,
      notes: item.notes,
    };
    this.editingId.set(item.id);
    this.editingLots.set((item.lots ?? []).map((lot) => ({ ...lot })));
    this.newLot = this.emptyLot();
    this.showForm.set(true);
  }

  cancelForm(): void {
    this.showForm.set(false);
    this.editingId.set(null);
    this.editingLots.set([]);
    this.form = this.emptyForm();
  }

  save(): void {
    const hospitalId = this.auth.getHospitalId();
    if (!hospitalId) return;
    this.saving.set(true);

    const id = this.editingId();
    const op = id
      ? this.instrumentService.updateInventoryItem(id, this.form)
      : this.instrumentService.createInventoryItem(hospitalId, this.form);

    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(id ? 'LAB_INVENTORY.UPDATED' : 'LAB_INVENTORY.CREATED'),
        );
        this.cancelForm();
        this.reloadItemsAfterChange();
        this.saving.set(false);
      },
      error: (err) => {
        console.error('Save inventory item failed', err);
        this.toast.error(
          labelledRefusalReason(err, this.translate, SAVE_FIELD_LABELS) ??
            this.translate.instant('LAB_INVENTORY.SAVE_ERROR'),
        );
        this.saving.set(false);
      },
    });
  }

  async deactivate(item: LabInventoryItemResponse): Promise<void> {
    if (!(await this.confirmService.ask({ titleKey: 'LAB_INVENTORY.CONFIRM_DEACTIVATE' }))) return;

    this.instrumentService.deactivateInventoryItem(item.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('LAB_INVENTORY.DEACTIVATED'));
        this.reloadItemsAfterChange();
      },
      error: (err) => {
        console.error('Deactivate inventory item failed', err);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('LAB_INVENTORY.DEACTIVATE_ERROR'),
        );
      },
    });
  }

  private emptyForm(): LabInventoryItemRequest {
    return {
      name: '',
      itemCode: '',
      quantity: 0,
      reorderThreshold: 0,
    };
  }
}
