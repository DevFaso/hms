import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';

/** What the nurse states to give a dose whose order name and catalogue item state two strengths. */
export interface StrengthConflictAnswer {
  strengthGiven: string;
  reason: string;
  /**
   * The two strengths the block showed when the nurse began to answer. Her answer is to that pair:
   * it is what the block keeps showing while she fills it in, and what is sent back with the dose.
   */
  shown?: StrengthConflictShown;
}

/** The two strengths of a conflict, as the reader reads them and as they are written for no reader. */
export interface StrengthConflictShown {
  strengthInName: string | null;
  strengthOfCatalogItem: string | null;
  strengthInNameToken: string;
  strengthOfCatalogItemToken: string;
}

/** The server's minimum for a clinical reason (ClinicalOverrideReason): ten characters that are not spaces. */
const REASON_MINIMUM = 10;

const NUMBER = String.raw`\d{1,7}(?:[.,]\d{1,6})?`;
const UNIT = String.raw`(?:mg|g|mcg|µg|μg|ug|ui|iu|meq|mmol|%)(?!\p{L})`;
/**
 * One strength from the first character to the last, as the server reads one: its amounts and their
 * unit ("500 mg", "500/125 mg", "500 mg + 125 mg"), then at most what a concentration is per
 * ("120 mg/5 ml"). A word beside it, a second strength or a measure that is not one of these
 * ("5 mg/drop") is refused, as the server refuses it: nothing is dropped and the rest kept.
 */
const ONE_STRENGTH = new RegExp(
  String.raw`^${NUMBER}(?:\s{0,3}/\s{0,3}${NUMBER}){0,4}\s{0,3}${UNIT}` +
    String.raw`(?:\s{0,3}[/+]\s{0,3}${NUMBER}\s{0,3}${UNIT}){0,4}` +
    String.raw`(?:\s{0,3}/\s{0,3}(?:${NUMBER})?\s{0,3}(?:ml|l|g|dose|h)(?!\p{L}))?$`,
  'iu',
);
/** A whole thousand written with a space before its unit: "1 000 mg", "100 000 UI". */
const SPACED_THOUSANDS = new RegExp(
  String.raw`(?<![\d.,])([1-9]\d{0,2}) (000)(?: (000))?(?=\s{0,3}${UNIT})`,
  'giu',
);

const PER_AT_THE_END = new RegExp(
  String.raw`\s{0,3}/\s{0,3}(?:${NUMBER})?\s{0,3}(?:ml|l|dose|h)$|\s{0,3}/\s{0,3}g$`,
  'iu',
);
const A_UNIT = new RegExp(UNIT, 'giu');
/** An amount written with its own unit, and the "/" before it when there is one. */
const WITH_ITS_OWN_UNIT = new RegExp(
  String.raw`(/)?\s{0,3}${NUMBER}\s{0,3}(mg|g|mcg|µg|μg|ug|ui|iu|meq|mmol|%)(?!\p{L})`,
  'giu',
);
/** Milligrams in one of each mass unit; any other unit counts as one. */
function milligramsIn(unit: string): number {
  const written = unit.toLowerCase();
  if (written === 'g') return 1000;
  return written === 'mg' || kindOfUnit(written) !== 'mass' ? 1 : 0.001;
}
/**
 * Whether an amount after a "/" is written in a larger mass unit than the one before it
 * ("5 mg/1 g"): a concentration or two ingredients, so the server asks for it to be stated again.
 */
function statesAnAmountPerALargerMass(plain: string): boolean {
  let before: number | null = null;
  for (const written of plain.matchAll(WITH_ITS_OWN_UNIT)) {
    const milligrams = milligramsIn(written[2]);
    if (written[1] && before !== null && milligrams > before) return true;
    before = milligrams;
  }
  return false;
}
/** Units that are one measure written two ways count as one: every mass, and UI with IU. */
function kindOfUnit(unit: string): string {
  const written = unit.toLowerCase();
  if (written === 'ui' || written === 'iu') return 'ui';
  if (written === 'meq' || written === 'mmol' || written === '%') return written;
  return 'mass';
}

/** Whether the text is one strength and nothing else, with no amount of zero. */
export function isOneStrength(text: string | null | undefined): boolean {
  const plain = (text ?? '')
    .normalize('NFKC')
    .replace(/[\u200B-\u200D\u2060\uFEFF]/gu, '')
    .replace(/[\s\p{Z}]+/gu, ' ')
    .trim()
    .replace(SPACED_THOUSANDS, (_all, first: string, second: string, third?: string) => {
      return first + second + (third ?? '');
    });
  if (!ONE_STRENGTH.test(plain) || statesAnAmountPerALargerMass(plain)) return false;
  // As the server: a number that reads two ways ("1.000", "2,500") and amounts in two units
  // ("500 mg/400 UI") are not understood, so they are not taken.
  if (/[1-9]\d{0,2}[.,]\d{3}/u.test(plain)) return false;
  const amounts = plain.replace(PER_AT_THE_END, '');
  const units = new Set((amounts.match(A_UNIT) ?? []).map(kindOfUnit));
  if (units.size !== 1) return false;
  const numbers = plain.match(/\d+(?:[.,]\d+)?/gu) ?? [];
  return !numbers.some((written) => Number(written.replace(',', '.')) === 0);
}

/** The request fields the server names when it refuses a GIVEN dose for the strength conflict. */
const REFUSED_FIELDS = ['strengthConflictReason', 'strengthGiven'];
/** The request field the server names when the order no longer states the pair the nurse was shown. */
const CHANGED_FIELDS = ['strengthSeenInName'];

/** The server's reason when `err` is a 400 on one of `fields`, else null. */
function refusalOn(err: unknown, fields: string[]): string | null {
  if ((err as { status?: unknown } | null)?.status !== 400) return null;
  const body = (err as { error?: unknown }).error as
    | { field?: unknown; fieldErrors?: Record<string, unknown> | null; message?: unknown }
    | null
    | undefined;
  if (!body || typeof body !== 'object') return null;
  for (const field of fields) {
    const onField = body.fieldErrors?.[field];
    if (typeof onField === 'string' && onField.trim()) return onField.trim();
    if (body.field === field && typeof body.message === 'string' && body.message.trim()) {
      return body.message.trim();
    }
  }
  return null;
}

/**
 * The server's reason when it refused a GIVEN dose because the order changed since the nurse read
 * it: it states another pair of strengths now, or none. Nothing was recorded. The screen drops the
 * answer, reads the order again and shows these words; the nurse reads the order and confirms again.
 */
export function strengthChangedRefusal(err: unknown): string | null {
  return refusalOn(err, CHANGED_FIELDS);
}

/**
 * The server's reason when `err` is its refusal of a GIVEN dose for a strength conflict, else null.
 * A conflict that appeared after the list was read (the order or its item was changed) is first
 * seen here: the screen then shows the two fields with this message, not a toast alone.
 */
export function strengthConflictRefusal(err: unknown): string | null {
  return refusalOn(err, REFUSED_FIELDS);
}

/** The dose's row, as far as the strength conflict reads it (the MAR task, or the bedside check's answer). */
export interface StrengthConflictSubject {
  strengthConflict?: boolean;
  controlledSubstance?: boolean;
  strengthInName?: string | null;
  strengthOfCatalogItem?: string | null;
  strengthInNameToken?: string | null;
  strengthOfCatalogItemToken?: string | null;
}

/** The pair a row shows, when it says which one it is; null for a row that does not. */
export function strengthConflictShownBy(
  subject: StrengthConflictSubject | null | undefined,
): StrengthConflictShown | null {
  const named = subject?.strengthInNameToken;
  const item = subject?.strengthOfCatalogItemToken;
  if (!subject?.strengthConflict || !named || !item) return null;
  return {
    strengthInName: subject.strengthInName ?? null,
    strengthOfCatalogItem: subject.strengthOfCatalogItem ?? null,
    strengthInNameToken: named,
    strengthOfCatalogItemToken: item,
  };
}

/**
 * The pair an answer the nurse has begun is held to: the one she was shown when she began. While
 * anything is typed, the block keeps showing that pair, whatever a list read again says since; the
 * server then says whether the order still states it. Null when nothing is typed.
 */
export function strengthConflictHeld(
  answer: StrengthConflictAnswer | null | undefined,
): StrengthConflictShown | null {
  if (!answer?.shown) return null;
  return answer.strengthGiven.trim() || answer.reason.trim() ? answer.shown : null;
}

/**
 * Why a GIVEN dose of this order is not sent, as a `SUBMIT_GUARD` key; null when nothing holds it.
 * The server refuses the same dose the same way (`nurse.mar.strengthConflict.*`).
 */
export function strengthConflictGap(
  subject: StrengthConflictSubject | null | undefined,
  answer: StrengthConflictAnswer | null,
): 'STRENGTH_PAIR' | 'STRENGTH_GIVEN' | 'STRENGTH_REASON' | null {
  if (!subject?.strengthConflict) return null;
  // The answer is to a pair the nurse was shown when she began it. Without one there is nothing to
  // answer yet (the order is being read again), and an answer that has none is never given one after.
  const typed = !!answer && (answer.strengthGiven.trim() !== '' || answer.reason.trim() !== '');
  if (typed ? !strengthConflictHeld(answer) : !strengthConflictShownBy(subject)) {
    return 'STRENGTH_PAIR';
  }
  if (!answer || !isOneStrength(answer.strengthGiven)) return 'STRENGTH_GIVEN';
  if ((answer.reason.match(/\S/gu) ?? []).length < REASON_MINIMUM) return 'STRENGTH_REASON';
  return null;
}

/**
 * The request fields of the answer, with the pair the nurse was shown when she began to answer;
 * none when the order has no conflict. The pair is the answer's own and no other: one read since is
 * never attached to an answer already typed.
 */
export function strengthConflictFields(
  subject: StrengthConflictSubject | null | undefined,
  answer: StrengthConflictAnswer | null,
): {
  strengthGiven?: string;
  strengthConflictReason?: string;
  strengthSeenInName?: string;
  strengthSeenOfCatalogItem?: string;
} {
  if (!subject?.strengthConflict || !answer) return {};
  const shown = strengthConflictHeld(answer);
  return {
    strengthGiven: answer.strengthGiven.trim(),
    strengthConflictReason: answer.reason.trim(),
    ...(shown
      ? {
          strengthSeenInName: shown.strengthInNameToken,
          strengthSeenOfCatalogItem: shown.strengthOfCatalogItemToken,
        }
      : {}),
  };
}

/**
 * Owner decision 2026-12-24: the order's name states one strength, its catalogue item another. The one
 * warning the station MAR and the eMAR both show before a dose is given: both strengths, who to contact,
 * and what the nurse states to record the dose as given all the same (the strength actually given and a
 * reason). A controlled medicine is asked the same under a stronger warning; the pharmacist's verification
 * it needs is the server's to refuse, with its own message.
 *
 * The block keeps nothing of its own: it shows the answer its parent holds, so a block made again
 * (a new bedside check, a list read again) never leaves a typed answer that is sent and not shown.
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
      @if (strengthInName() && strengthOfCatalogItem()) {
        <p class="strength-conflict__body">
          {{
            'NURSE.STRENGTH_CONFLICT.BODY'
              | translate: { named: strengthInName(), item: strengthOfCatalogItem() }
          }}
        </p>
      }
      @if (serverMessage(); as refused) {
        <p class="strength-conflict__body" data-testid="strength-conflict-refusal">{{ refused }}</p>
      }
      @if (controlled()) {
        <p class="strength-conflict__body" data-testid="strength-conflict-controlled">
          {{ 'NURSE.STRENGTH_CONFLICT.CONTROLLED' | translate }}
        </p>
      }
      <p class="strength-conflict__body">{{ 'NURSE.STRENGTH_CONFLICT.TO_GIVE' | translate }}</p>
      @if (!pairKnown()) {
        <p class="strength-conflict__body" data-testid="strength-conflict-reading">
          {{ 'NURSE.STRENGTH_CONFLICT.READING' | translate }}
        </p>
      }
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
        [disabled]="!pairKnown()"
        [value]="answer()?.strengthGiven ?? ''"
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
        [disabled]="!pairKnown()"
        [value]="answer()?.reason ?? ''"
        (input)="setReason($any($event.target).value)"
      ></textarea>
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
  /** The same two strengths written for no reader: which pair this block shows. */
  readonly strengthInNameToken = input<string | null | undefined>(null);
  readonly strengthOfCatalogItemToken = input<string | null | undefined>(null);
  /** A controlled medicine: one more line of warning above the two fields. */
  readonly controlled = input(false);
  /** The server's own words when it refused the dose for the conflict (shown as they came). */
  readonly serverMessage = input<string | null | undefined>(null);
  /** What the nurse has typed so far, held by the parent: the two fields show exactly this. */
  readonly answer = input<StrengthConflictAnswer | null>(null);
  /** The answer after each keystroke. */
  readonly answerChange = output<StrengthConflictAnswer>();

  protected setGiven(value: string): void {
    this.emit({ strengthGiven: value, reason: this.answer()?.reason ?? '' });
  }

  protected setReason(value: string): void {
    this.emit({ strengthGiven: this.answer()?.strengthGiven ?? '', reason: value });
  }

  /** The pair this block shows, when it says which one it is. */
  private readonly shownNow = computed(() =>
    strengthConflictShownBy({
      strengthConflict: true,
      strengthInName: this.strengthInName(),
      strengthOfCatalogItem: this.strengthOfCatalogItem(),
      strengthInNameToken: this.strengthInNameToken(),
      strengthOfCatalogItemToken: this.strengthOfCatalogItemToken(),
    }),
  );

  /**
   * Whether there is a pair to answer: the one of the answer already begun, or the one shown now.
   * Until then (the order is being read again) nothing is typed: an answer is never begun before
   * its pair is on the screen.
   */
  protected readonly pairKnown = computed(
    () => !!strengthConflictHeld(this.answer()) || !!this.shownNow(),
  );

  /**
   * The answer with the pair it is to: its own when it is already begun, the one shown now when it
   * begins here. Text typed with no pair is never given one afterwards.
   */
  private emit(answer: StrengthConflictAnswer): void {
    const before = this.answer();
    const begun = !!before && (before.strengthGiven.trim() !== '' || before.reason.trim() !== '');
    const shown = begun ? strengthConflictHeld(before) : this.shownNow();
    this.answerChange.emit(shown ? { ...answer, shown } : answer);
  }
}
