import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';

import { WitnessConfirmComponent } from '../../pharmacy/witness-confirm/witness-confirm.component';
import {
  AdministrationWitnessCandidate,
  AdministrationWitnessConfirmation,
  NurseTaskService,
} from '../../services/nurse-task.service';
import { serverDateOrInstant } from '../../shared/date-utils';

/** QA R97-28: what was drawn for a controlled dose and what of it was discarded, as the nurse typed them. */
export interface ControlledDoseWaste {
  quantityDrawn: number | null;
  wasteQuantity: number | null;
  /**
   * A field holds something that is not a number ("1e"): the browser hands back an empty value for it,
   * so it is told apart here from a field left empty. The dose is not sent while it is true.
   */
  invalid: boolean;
}

/**
 * QA D922 (decision 2026-10-28): the second clinician of the same hospital
 * who witnesses a controlled drug being given. The one picker the station MAR
 * and the eMAR both use; the server lists the active nurses, midwives and
 * doctors of the active hospital, the caller excluded, and refuses anyone
 * else in the reader's language. `scripts/lib/clinical-workflow-a11y.test.mjs`
 * fails when a component records a dose without it.
 *
 * <p>QA R97-28: being picked is not witnessing. Under the list the witness confirms
 * THEMSELVES (their own password, or the code of their authenticator), as the
 * pharmacy's witness does, and the nurse states the quantity drawn and the
 * quantity discarded (half an ampoule given, the other half discarded). Both
 * live here so the station MAR and the eMAR cannot differ; the server refuses a
 * dose whose witness has not confirmed. `scripts/witness-confirm.test.mjs` keeps it so.
 */
@Component({
  selector: 'app-witness-picker',
  standalone: true,
  imports: [FormControlStyleDirective, TranslateModule, WitnessConfirmComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="witness-picker" data-testid="witness-picker">
      <label [for]="inputId()">{{ 'NURSE.WITNESS.LABEL' | translate }} *</label>
      <select
        appFormControl
        [id]="inputId()"
        data-testid="witness-select"
        [value]="selected() ?? ''"
        (change)="pick($any($event.target).value)"
        [attr.aria-describedby]="inputId() + '-hint'"
      >
        <option value="">{{ 'NURSE.WITNESS.CHOOSE' | translate }}</option>
        @for (c of candidates(); track c.userId) {
          <option [value]="c.userId">{{ c.displayName }}</option>
        }
      </select>
      <p class="witness-hint" [id]="inputId() + '-hint'">
        @if (loadFailed()) {
          {{ 'NURSE.WITNESS.LOAD_FAILED' | translate }}
        } @else if (loaded() && candidates().length === 0) {
          {{ 'NURSE.WITNESS.NONE' | translate }}
        } @else {
          {{ 'NURSE.WITNESS.HINT' | translate }}
        }
      </p>
      <app-witness-confirm
        [witnessId]="selected()"
        [candidates]="candidates()"
        [fieldId]="inputId() + '-secret'"
        [confirmWith]="confirmAtBedside"
        [bedside]="true"
        (confirmed)="onConfirmed($event)"
        (expired)="onExpired()"
      />
      <div class="witness-waste" data-testid="witness-waste">
        <label [for]="inputId() + '-drawn'">{{ 'NURSE.WITNESS.DRAWN_LABEL' | translate }}</label>
        <input
          appFormControl
          type="number"
          inputmode="decimal"
          min="0"
          step="0.01"
          [id]="inputId() + '-drawn'"
          data-server-field="quantityDrawn"
          data-testid="witness-drawn"
          [attr.aria-describedby]="inputId() + '-waste-hint'"
          [attr.aria-invalid]="drawnInvalid() ? 'true' : null"
          (input)="setDrawn($any($event.target))"
        />
        <label [for]="inputId() + '-waste'">{{ 'NURSE.WITNESS.WASTE_LABEL' | translate }}</label>
        <input
          appFormControl
          type="number"
          inputmode="decimal"
          min="0"
          step="0.01"
          [id]="inputId() + '-waste'"
          data-server-field="wasteQuantity"
          data-testid="witness-waste-quantity"
          [attr.aria-describedby]="inputId() + '-waste-hint'"
          [attr.aria-invalid]="wasteInvalid() ? 'true' : null"
          (input)="setWaste($any($event.target))"
        />
        <p class="witness-hint" [id]="inputId() + '-waste-hint'">
          {{ 'NURSE.WITNESS.WASTE_HINT' | translate }}
        </p>
        @if (drawnInvalid() || wasteInvalid()) {
          <p class="witness-hint witness-error" role="alert" data-testid="witness-quantity-invalid">
            {{ 'NURSE.WITNESS.QUANTITY_INVALID' | translate }}
          </p>
        }
      </div>
    </div>
  `,
  styles: [
    `
      .witness-picker {
        display: flex;
        flex-direction: column;
        gap: 0.25rem;
        margin: 0.75rem 0;
      }
      .witness-waste {
        display: grid;
        grid-template-columns: minmax(0, 1fr) minmax(0, 8rem);
        gap: 0.25rem 0.5rem;
        align-items: center;
        margin-top: 0.5rem;
      }
      .witness-waste input {
        min-width: 0;
      }
      .witness-waste .witness-hint {
        grid-column: 1 / -1;
      }
      .witness-error {
        color: var(--danger, #b42318);
      }
      .witness-hint {
        font-size: 0.85rem;
        color: var(--text-secondary, #555);
        margin: 0;
      }
    `,
  ],
})
export class WitnessPickerComponent implements OnInit {
  readonly inputId = input('witness-select');
  readonly witnessChange = output<string | null>();
  /** QA R97-28: whether the witness now picked has confirmed, and the confirmation still stands. */
  readonly confirmedChange = output<boolean>();
  /** QA R97-28: the quantity drawn and the quantity discarded, as typed (null when left empty). */
  readonly wasteChange = output<ControlledDoseWaste>();

  private confirmation: AdministrationWitnessConfirmation | null = null;
  private waste: ControlledDoseWaste = { quantityDrawn: null, wasteQuantity: null, invalid: false };
  /** What is typed in a quantity field is not a number (the browser reports it; the value itself is empty). */
  protected readonly drawnInvalid = signal(false);
  protected readonly wasteInvalid = signal(false);

  protected readonly candidates = signal<AdministrationWitnessCandidate[]>([]);
  protected readonly selected = signal<string | null>(null);
  protected readonly loaded = signal(false);
  protected readonly loadFailed = signal(false);

  private readonly nurseTaskService = inject(NurseTaskService);
  private readonly destroyRef = inject(DestroyRef);

  ngOnInit(): void {
    this.nurseTaskService
      .getAdministrationWitnessCandidates()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (list) => {
          this.candidates.set(list ?? []);
          this.loaded.set(true);
        },
        error: () => this.loadFailed.set(true),
      });
  }

  /** The bedside confirmation: the witness's own secret, in the body of the nurse service's one call. */
  protected readonly confirmAtBedside = (witnessId: string, secret: string) =>
    this.nurseTaskService.confirmAdministrationWitness(witnessId, secret);

  protected pick(value: string): void {
    const id = value || null;
    this.selected.set(id);
    this.witnessChange.emit(id);
    // Another witness confirms afresh; the same one keeps a confirmation that still stands.
    this.confirmedChange.emit(this.standsFor(id));
  }

  protected onConfirmed(confirmation: AdministrationWitnessConfirmation): void {
    this.confirmation = confirmation;
    this.confirmedChange.emit(this.standsFor(this.selected()));
  }

  protected onExpired(): void {
    this.confirmation = null;
    this.confirmedChange.emit(false);
  }

  protected setDrawn(field: HTMLInputElement): void {
    this.drawnInvalid.set(notANumber(field));
    this.emitWaste({ quantityDrawn: quantityOf(field.value) });
  }

  protected setWaste(field: HTMLInputElement): void {
    this.wasteInvalid.set(notANumber(field));
    this.emitWaste({ wasteQuantity: quantityOf(field.value) });
  }

  private emitWaste(typed: Partial<ControlledDoseWaste>): void {
    this.waste = {
      ...this.waste,
      ...typed,
      invalid: this.drawnInvalid() || this.wasteInvalid(),
    };
    this.wasteChange.emit(this.waste);
  }

  private standsFor(witnessId: string | null): boolean {
    const confirmation = this.confirmation;
    return (
      !!witnessId &&
      !!confirmation &&
      confirmation.witnessedBy === witnessId &&
      serverDateOrInstant(confirmation.expiresAt).getTime() > Date.now()
    );
  }
}

/**
 * Whether a number field holds text the browser cannot read as a number ("1e", "1,5,2"). Its value is then
 * the empty string, the same as a field left empty: only `validity.badInput` tells the two apart.
 */
function notANumber(field: HTMLInputElement): boolean {
  return !!field.validity?.badInput;
}

/** A typed quantity, or null when the field is empty or not a number. */
function quantityOf(value: string): number | null {
  if (value === null || value === undefined || String(value).trim() === '') return null;
  const n = Number(value);
  return Number.isFinite(n) ? n : null;
}

/**
 * QA R97-28: what the dose's request carries of the quantities typed. Nothing typed sends nothing; a
 * quantity discarded alone is still sent, so the server names the missing quantity drawn. A field that
 * holds something that is not a number is never read as "nothing typed": both dose dialogs refuse to
 * send while `invalid` is true ({@link wasteBlocksDose}).
 */
export function wasteFields(waste: ControlledDoseWaste | null): {
  quantityDrawn?: number;
  wasteQuantity?: number;
} {
  if (!waste) return {};
  return {
    ...(waste.quantityDrawn !== null ? { quantityDrawn: waste.quantityDrawn } : {}),
    ...(waste.wasteQuantity !== null ? { wasteQuantity: waste.wasteQuantity } : {}),
  };
}

/** Whether what is typed in the quantity fields stops the dose being sent: a field that is not a number. */
export function wasteBlocksDose(waste: ControlledDoseWaste | null): boolean {
  return !!waste?.invalid || wasteExceedsDrawn(waste);
}

/** QA r99: more discarded than drawn; the server refuses it, so the button says so first. */
export function wasteExceedsDrawn(waste: ControlledDoseWaste | null): boolean {
  return (
    !!waste &&
    waste.quantityDrawn !== null &&
    waste.wasteQuantity !== null &&
    waste.wasteQuantity > waste.quantityDrawn
  );
}
