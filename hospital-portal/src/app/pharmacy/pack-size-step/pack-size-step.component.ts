import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  inject,
  input,
  linkedSignal,
  output,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../../core/toast.service';
import { PharmacyMoneyService } from '../../services/pharmacy-money.service';
import { StockLotResponse } from '../../services/pharmacy.service';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { CountUnitPipe } from '../../shared/pipes/count-unit.pipe';
import { FieldRefusal, refuseFields } from '../../shared/forms/invalid-fields';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';

const UNITS = 'packStepUnits';
const REASON = 'packStepReason';
/** The boxes the server's field names are shown under (PackSizeRequestDTO); the units are the order's and the lot's. */
const FIELD_IDS = { unitsPerPack: UNITS, unit: UNITS, packUnit: UNITS, reason: REASON };

/**
 * R116-P5-03: a lot counted in packs (« plaquette », « boîte ») against an order written in units. The pharmacist
 * says here how many units one pack holds; the item is then counted in units (the inventory's own conversion,
 * done once per item) and its lots are offered. The server decides which lots need it (`packStanding`).
 */
@Component({
  selector: 'app-pack-size-step',
  imports: [CountUnitPipe, FormsModule, NumberEntryDirective, SubmitGuardDirective, TranslatePipe],
  templateUrl: './pack-size-step.component.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PackSizeStepComponent {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly money = inject(PharmacyMoneyService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  readonly lot = input.required<StockLotResponse>();
  /** The unit the order is written in: what the stock is counted in from now on. */
  readonly orderUnit = input.required<string>();
  /** Whether this reader may set a pack size (a verifier dispenses and does not). */
  readonly canSet = input(false);
  /** The item is counted in units: its lots are to be read again. */
  readonly converted = output<void>();

  /** What the stock's own unit says one pack holds, for the pharmacist to confirm; empty when it does not say. */
  readonly unitsPerPack = linkedSignal<number | null>(() => this.lot().unitsInPack ?? null);
  readonly reason = linkedSignal(() =>
    this.translate.instant('PHARMACY.PACK_STEP.REASON_DEFAULT', { unit: this.orderUnit() }),
  );
  readonly saving = signal(false);
  /**
   * What this step refuses and marks itself. Never `required` in the template: the step sits inside the dispense
   * form, whose own button would then ask for a pack size to dispense any other lot.
   */
  readonly fields = [UNITS, REASON];

  /** The server says when a pack may hold one unit (a box of a single vial); a blister of tablets never does. */
  readonly smallest = () => this.lot().smallestPack ?? 2;

  sizeReads(): boolean {
    const n = Number(this.unitsPerPack());
    return Number.isInteger(n) && n >= this.smallest() && n <= 10000;
  }

  /** Enter in one of these boxes presses this step's own button; it never sends the dispense form around it. */
  onEnter(event: Event, save: HTMLButtonElement): void {
    event.preventDefault();
    save.click();
  }

  save(): void {
    if (this.saving() || !this.canSet()) return;
    const refused: FieldRefusal[] = [];
    if (!this.sizeReads()) {
      const min = this.smallest();
      refused.push({
        id: UNITS,
        message: this.translate.instant('PHARMACY.PACK_STEP.INVALID', { min }),
      });
    }
    if (!this.reason().trim()) {
      refused.push({ id: REASON, message: this.translate.instant('COMMON.FIELD_REQUIRED') });
    }
    refuseFields(this.host.nativeElement, refused, this.fields);
    if (refused.length > 0) return;
    this.saving.set(true);
    this.money
      .setPackSize(this.lot().inventoryItemId, {
        unitsPerPack: Number(this.unitsPerPack()),
        unit: this.orderUnit().trim(),
        packUnit: this.lot().unit?.trim() || undefined,
        reason: this.reason().trim(),
        alreadyInUnits: false,
      })
      .subscribe({
        next: () => {
          this.saving.set(false);
          this.toast.success(this.translate.instant('PHARMACY_MONEY.PACK.SAVED'));
          this.converted.emit();
        },
        error: (err: unknown) => {
          this.saving.set(false);
          // The server's reason goes under the box it is about; a refusal that names neither is said aloud.
          const named = refusedFieldReasons(err, FIELD_IDS).map(([id, message]) => ({
            id,
            message,
          }));
          if (named.length > 0) {
            refuseFields(this.host.nativeElement, named, this.fields);
            return;
          }
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY_MONEY.PACK.FAILED'),
          );
        },
      });
  }
}
