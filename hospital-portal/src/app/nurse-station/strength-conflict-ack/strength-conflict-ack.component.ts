import { ChangeDetectionStrategy, Component, input, output, signal } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';

/** What the nurse states to give a dose whose order name and catalogue item state two strengths. */
export interface StrengthConflictAnswer {
  strengthGiven: string;
  reason: string;
}

/** The server's minimum for a clinical reason (ClinicalOverrideReason): ten characters that are not spaces. */
const REASON_MINIMUM = 10;

/** The dose's row, as far as the strength conflict reads it (the MAR task, or the bedside check's answer). */
export interface StrengthConflictSubject {
  strengthConflict?: boolean;
  controlledSubstance?: boolean;
}

/**
 * Why a GIVEN dose of this order is not sent, as a `SUBMIT_GUARD` key; null when nothing holds it.
 * The server refuses the same dose the same way (`nurse.mar.strengthConflict.*`).
 */
export function strengthConflictGap(
  subject: StrengthConflictSubject | null | undefined,
  answer: StrengthConflictAnswer | null,
): 'STRENGTH_CONTROLLED' | 'STRENGTH_GIVEN' | 'STRENGTH_REASON' | null {
  if (!subject?.strengthConflict) return null;
  if (subject.controlledSubstance) return 'STRENGTH_CONTROLLED';
  if (!answer?.strengthGiven.trim()) return 'STRENGTH_GIVEN';
  if ((answer.reason.match(/\S/gu) ?? []).length < REASON_MINIMUM) return 'STRENGTH_REASON';
  return null;
}

/** The request fields of the answer; none when the order has no conflict. */
export function strengthConflictFields(
  subject: StrengthConflictSubject | null | undefined,
  answer: StrengthConflictAnswer | null,
): { strengthGiven?: string; strengthConflictReason?: string } {
  if (!subject?.strengthConflict || !answer) return {};
  return {
    strengthGiven: answer.strengthGiven.trim(),
    strengthConflictReason: answer.reason.trim(),
  };
}

/**
 * Owner decision 2026-12-24: the order's name states one strength, its catalogue item another. The one
 * warning the station MAR and the eMAR both show before a dose is given: both strengths, who to contact,
 * and what the nurse states to record the dose as given all the same (the strength actually given and a
 * reason). A controlled medicine is not given on it: only the warning is shown, and the dose can be held.
 */
@Component({
  selector: 'app-strength-conflict-ack',
  standalone: true,
  imports: [FormControlStyleDirective, TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="strength-conflict" role="alert" data-testid="strength-conflict-warning">
      <strong class="strength-conflict__title">{{
        'NURSE.STRENGTH_CONFLICT.TITLE' | translate
      }}</strong>
      <p class="strength-conflict__body">
        {{
          'NURSE.STRENGTH_CONFLICT.BODY'
            | translate: { named: strengthInName(), item: strengthOfCatalogItem() }
        }}
      </p>
      @if (controlled()) {
        <p class="strength-conflict__body" data-testid="strength-conflict-controlled">
          {{ 'NURSE.STRENGTH_CONFLICT.CONTROLLED' | translate }}
        </p>
      } @else {
        <p class="strength-conflict__body">{{ 'NURSE.STRENGTH_CONFLICT.TO_GIVE' | translate }}</p>
        <label [for]="inputId() + '-given'">
          {{ 'NURSE.STRENGTH_CONFLICT.GIVEN_LABEL' | translate }} *
        </label>
        <input
          appFormControl
          type="text"
          maxlength="60"
          required
          aria-required="true"
          autocomplete="off"
          [id]="inputId() + '-given'"
          data-server-field="strengthGiven"
          data-testid="strength-conflict-given"
          [value]="given()"
          (input)="setGiven($any($event.target).value)"
        />
        <label [for]="inputId() + '-reason'">
          {{ 'NURSE.STRENGTH_CONFLICT.REASON_LABEL' | translate }} *
          <small>{{ 'CLINICAL_OVERRIDE.MIN_REASON_HINT' | translate }}</small>
        </label>
        <textarea
          appFormControl
          rows="2"
          maxlength="500"
          required
          aria-required="true"
          [id]="inputId() + '-reason'"
          data-server-field="strengthConflictReason"
          data-testid="strength-conflict-reason"
          [value]="reason()"
          (input)="setReason($any($event.target).value)"
        ></textarea>
      }
    </div>
  `,
  styles: [
    `
      .strength-conflict {
        display: flex;
        flex-direction: column;
        gap: 0.25rem;
        margin: 0.75rem 0;
        padding: 0.75rem;
        border: 1px solid var(--danger, #b42318);
        border-left-width: 4px;
        border-radius: 6px;
        background: var(--danger-surface, #fef3f2);
        color: var(--text-primary, #1f2933);
        overflow-wrap: anywhere;
      }
      .strength-conflict__title {
        color: var(--danger, #b42318);
      }
      .strength-conflict__body {
        margin: 0;
      }
      .strength-conflict input,
      .strength-conflict textarea {
        min-width: 0;
        width: 100%;
        box-sizing: border-box;
      }
    `,
  ],
})
export class StrengthConflictAckComponent {
  /** The base of the two fields' ids (`…-given`, `…-reason`). */
  readonly inputId = input.required<string>();
  readonly strengthInName = input<string | null | undefined>(null);
  readonly strengthOfCatalogItem = input<string | null | undefined>(null);
  /** A controlled medicine: the warning alone, no way to give the dose on a reason. */
  readonly controlled = input(false);
  /** What the nurse has typed so far, on every keystroke. */
  readonly answerChange = output<StrengthConflictAnswer>();

  protected readonly given = signal('');
  protected readonly reason = signal('');

  protected setGiven(value: string): void {
    this.given.set(value);
    this.emit();
  }

  protected setReason(value: string): void {
    this.reason.set(value);
    this.emit();
  }

  private emit(): void {
    this.answerChange.emit({ strengthGiven: this.given(), reason: this.reason() });
  }
}
