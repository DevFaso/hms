import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../../core/toast.service';
import {
  WardDrawResult,
  WardStockItem,
  WardStockService,
  WardStore,
} from '../../services/ward-stock.service';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { CountUnitPipe } from '../../shared/pipes/count-unit.pipe';
import { CatalogFormPipe } from '../../pharmacy/catalog-label';
import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';

function folded(text: string): string {
  return text.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase();
}

/**
 * QA D2681 (r65 to r82): the ward store. The pharmacy issued stock to a second store, but no ward
 * screen used it and a nurse was refused its shelf (403). The nurse picks one of the hospital's
 * ward stores (« Pharmacie d'hospitalisation »), reads what is on its shelf, and records what the
 * ward takes off it with a reason; the server takes the units from the shortest-dated lots first.
 * A controlled medicine is shown but never taken here: it is witnessed at the pharmacy.
 */
@Component({
  selector: 'app-ward-stock',
  standalone: true,
  imports: [
    NumberEntryDirective,
    FormsModule,
    TranslateModule,
    CountUnitPipe,
    CatalogFormPipe,
    FormControlStyleDirective,
    SubmitGuardDirective,
  ],
  templateUrl: './ward-stock.html',
  styleUrl: './ward-stock.scss',
  changeDetection: ChangeDetectionStrategy.Eager,
})
export class WardStockComponent implements OnInit {
  private readonly api = inject(WardStockService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly stores = signal<WardStore[]>([]);
  readonly storesLoaded = signal(false);
  readonly storesFailed = signal(false);
  readonly storeId = signal('');
  readonly items = signal<WardStockItem[]>([]);
  readonly itemsLoading = signal(false);
  readonly itemsFailed = signal(false);
  readonly search = signal('');
  readonly shown = computed(() => {
    const term = folded(this.search().trim());
    return this.items().filter(
      (i) => !term || folded(`${i.medicationName ?? ''} ${i.strength ?? ''}`).includes(term),
    );
  });

  /** The medicine being drawn: the inline form is open on its row. */
  readonly drawing = signal<WardStockItem | null>(null);
  drawQuantity: number | null = null;
  drawReason = '';
  readonly drawError = signal<string | null>(null);
  readonly saving = signal(false);
  readonly lastDraw = signal<WardDrawResult | null>(null);

  ngOnInit(): void {
    this.loadStores();
  }

  loadStores(): void {
    this.storesFailed.set(false);
    this.api.stores().subscribe({
      next: (stores) => {
        this.stores.set(stores ?? []);
        this.storesLoaded.set(true);
        if (stores?.length) this.pickStore(stores[0].id);
      },
      error: () => {
        this.storesFailed.set(true);
        this.storesLoaded.set(true);
      },
    });
  }

  pickStore(id: string): void {
    this.storeId.set(id);
    this.drawing.set(null);
    this.lastDraw.set(null);
    this.loadItems();
  }

  loadItems(): void {
    const id = this.storeId();
    if (!id) return;
    this.itemsLoading.set(true);
    this.itemsFailed.set(false);
    this.api.items(id).subscribe({
      next: (items) => {
        if (id !== this.storeId()) return;
        this.items.set(items ?? []);
        this.itemsLoading.set(false);
      },
      error: () => {
        if (id !== this.storeId()) return;
        this.items.set([]);
        this.itemsFailed.set(true);
        this.itemsLoading.set(false);
      },
    });
  }

  openDraw(item: WardStockItem): void {
    this.drawing.set(item);
    this.drawQuantity = null;
    this.drawReason = '';
    this.drawError.set(null);
  }

  closeDraw(): void {
    this.drawing.set(null);
    this.drawError.set(null);
  }

  /** The draw form's fields, by the request property a refusal names. */
  private static readonly FIELD_IDS: Readonly<Record<string, string>> = {
    quantity: 'drawQuantity',
    reason: 'drawReason',
    inventoryItemId: 'drawQuantity',
  };
  private static readonly ALL_FIELDS = ['drawQuantity', 'drawReason'];

  /** Whole units above 0 and a reason, checked before anything is sent; each refused field is marked. */
  private localRefusals(): { id: string; message: string }[] {
    const out: { id: string; message: string }[] = [];
    const q = this.drawQuantity;
    if (q === null || q === undefined || !Number.isInteger(Number(q)) || Number(q) <= 0) {
      out.push({
        id: 'drawQuantity',
        message: this.translate.instant('WARD_STOCK.QUANTITY_INVALID'),
      });
    }
    if (!this.drawReason.trim()) {
      out.push({ id: 'drawReason', message: this.translate.instant('WARD_STOCK.REASON_REQUIRED') });
    }
    return out;
  }

  submitDraw(): void {
    const item = this.drawing();
    if (!item || this.saving()) return;
    const refused = this.localRefusals();
    refuseFields(this.host.nativeElement, refused, WardStockComponent.ALL_FIELDS);
    if (refused.length > 0) return;
    this.saving.set(true);
    this.drawError.set(null);
    this.api
      .draw(this.storeId(), {
        inventoryItemId: item.inventoryItemId,
        quantity: Number(this.drawQuantity),
        reason: this.drawReason.trim(),
      })
      .subscribe({
        next: (result) => {
          this.saving.set(false);
          this.drawing.set(null);
          this.lastDraw.set(result);
          this.toast.success(this.translate.instant('WARD_STOCK.DRAWN_TOAST'));
          this.loadItems();
        },
        error: (err: unknown) => {
          this.saving.set(false);
          // A refusal that names a field (« quantity », « reason ») marks it; any other is said on the form.
          const fields = refusedFieldReasons(err, WardStockComponent.FIELD_IDS);
          if (fields.length > 0) {
            refuseFields(
              this.host.nativeElement,
              fields.map(([id, message]) => ({ id, message })),
              WardStockComponent.ALL_FIELDS,
            );
            return;
          }
          this.drawError.set(
            refusalReason(err) ?? this.translate.instant('WARD_STOCK.DRAW_FAILED'),
          );
        },
      });
  }
}
