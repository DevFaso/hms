import {
  ChangeDetectionStrategy,
  Component,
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
import { refusalReason } from '../../shared/refusal-reason';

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
  readonly invalid = signal(false);

  /** 1 is a pack that holds a single unit, never offered when the unit itself says it holds several. */
  readonly smallest = () => (this.lot().unitsInPack ? 2 : 1);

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
    const missing = !this.sizeReads() || !this.reason().trim();
    this.invalid.set(missing);
    if (missing) return;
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
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY_MONEY.PACK.FAILED'),
          );
        },
      });
  }
}
