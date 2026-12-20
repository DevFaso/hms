import {
  DestroyRef,
  Directive,
  ElementRef,
  afterEveryRender,
  forwardRef,
  inject,
  output,
  signal,
  untracked,
} from '@angular/core';
import { AbstractControl, NG_VALIDATORS, ValidationErrors, Validator } from '@angular/forms';
import { TranslateService } from '@ngx-translate/core';

import {
  clearUnreadableNumber,
  holdsUnreadableNumber,
  markUnreadableNumber,
  removeFieldMessage,
} from './number-entry';

/** The error a number field's control carries while its text is not a number. */
export const NUMBER_INVALID_ERROR = 'numberInvalid';

const NUMBER_KEY = 'COMMON.NUMBER_INVALID';

/**
 * QA R110-01 / R110-02 / R110-04: the one check every `<input type="number">`
 * of the portal goes through (`scripts/lib/number-entry-directive.test.mjs`
 * fails the build for a template whose number field is not bound to it).
 *
 * Text the browser keeps but cannot read as a number ("1e", "37e"; in Firefox
 * and Safari also "37x") reports an empty value with `validity.badInput`
 * (shared/forms/number-entry.ts). That text is an answer, refused as such; it
 * never becomes an empty reading or a default:
 *
 * - **It stays in the field.** A field bound with `[value]="model ?? ''"`
 *   that filled its model from `(input)` read the empty value, set the model
 *   to nothing, and the binding then wrote the empty value back: the nurse's
 *   "37e" was wiped and the vitals saved without the temperature (R110-01).
 *   Such a field fills its model from {@link numberInput} instead, which is
 *   silent while the text is unreadable: the model keeps the last reading the
 *   field gave, the binding has nothing new to write, and no echo reaches the
 *   text. Every value the page writes lands, at any time: nothing here holds a
 *   write back (PR #1728 review: a timed window could not tell the echo from a
 *   reset). `scripts/lib/number-entry-directive.test.mjs` fails the build for
 *   a `[value]`-bound number field that still listens to `(input)` or
 *   `(change)` for its model.
 * - **A value the page writes is read.** After each render, a value the page
 *   wrote since the check last looked (a reset, another line loaded, a
 *   `[value]` binding) is read as such: a number lifts {@link unreadable} and
 *   the mark, with no edit of the reader's; an emptied field lifts this
 *   check's own mark, and a Save's "not a number" too when this field was seen
 *   holding the unreadable text the write replaced (PR #1728 review). A form
 *   control's validators read the field after its value accessor wrote it.
 *   A field removed from the page takes its refusal message with it.
 * - **Its control is invalid.** With `ngModel`, `formControl` or
 *   `formControlName` on the field, the control carries
 *   `{ numberInvalid: true }`: a form's `invalid` holds, whatever its other
 *   validators say of the empty value.
 * - **It says so, once.** Leaving the field marks it with
 *   `COMMON.NUMBER_INVALID` under it (`markUnreadableNumber`, the message
 *   every refused field uses, so a save's own reason for the field replaces
 *   it rather than adding a second one); a number, or an empty field, clears
 *   the mark. {@link unreadable} lets a template or a block reason leave out
 *   its own reason for the field ("greater than zero", "required") while it
 *   holds text that is not a number (R110-04).
 *
 * Saving stays refused by the save itself: the submit guard reads every
 * unreadable field of its form, and a save without one calls
 * `withUnreadableNumbers` / `injectUnreadableNumberCheck`
 * (`scripts/lib/number-entry-submit.test.mjs`).
 */
@Directive({
  // Bound by the field's type, not an attribute: every number field of a component that imports it goes
  // through the check, and none can be left out by forgetting an attribute (number-entry-directive.test.mjs).
  // eslint-disable-next-line @angular-eslint/directive-selector
  selector: 'input[type=number]',
  standalone: true,
  exportAs: 'numberEntry',
  providers: [
    {
      provide: NG_VALIDATORS,
      useExisting: forwardRef(() => NumberEntryDirective),
      multi: true,
    },
  ],
  host: {
    '(input)': 'edited()',
    '(change)': 'leave()',
    '(focusout)': 'leave()',
  },
})
export class NumberEntryDirective implements Validator {
  private readonly el = inject<ElementRef<HTMLInputElement>>(ElementRef).nativeElement;
  private readonly translate = inject(TranslateService, { optional: true });

  /** Whether the field holds text the browser cannot read as a number. */
  readonly unreadable = signal(false);

  /**
   * The field's value after each edit of the reader's that the browser can
   * read (a number, or the field emptied); nothing while its text is not a
   * number. The one way a `[value]`-bound number field fills its model:
   * `(numberInput)="setTemp($event)"`, never `(input)` (the guard above).
   */
  readonly numberInput = output<string>();

  /** The value and readability the check last saw, to tell a write of the page's from no change. */
  private seenValue = '';
  private seenUnreadable = false;

  constructor() {
    // A number the page wrote answers a Save's "not a number" as an edit does, and so does text this field
    // was seen holding unreadable that the page replaced (a reset to nothing while the reader is still in
    // it: PR #1728 review). A field never seen unreadable that is empty (a count redrawn empty by a tab
    // switch) lifts only this check's own mark: a Save refused it, and it stays refused until an edit.
    afterEveryRender(() => {
      const unreadable = holdsUnreadableNumber(this.el);
      if (this.el.value !== this.seenValue || unreadable !== this.seenUnreadable)
        this.sync(this.el.value !== '' || (this.seenUnreadable && !unreadable));
    });
    // The message this field's refusal put beside it lives outside the view that drew the field: it goes
    // when the field goes (PR #1728 review).
    inject(DestroyRef).onDestroy(() => removeFieldMessage(this.el));
  }

  validate(_control: AbstractControl): ValidationErrors | null {
    return holdsUnreadableNumber(this.el) ? { [NUMBER_INVALID_ERROR]: true } : null;
  }

  protected edited(): void {
    this.sync(true);
    if (!this.seenUnreadable) this.numberInput.emit(this.el.value);
  }

  /** `answered`: the value changed (an edit, a number the page wrote), so a Save's "not a number" goes too. */
  protected sync(answered = false): void {
    const unreadable = holdsUnreadableNumber(this.el);
    this.seenValue = this.el.value;
    this.seenUnreadable = unreadable;
    // Also run after a render (a write of the page's): the signal is set outside the template's reading of it,
    // and its readers refresh after.
    if (unreadable !== untracked(this.unreadable)) untracked(() => this.unreadable.set(unreadable));
    if (!unreadable) clearUnreadableNumber(this.el, answered);
  }

  protected leave(): void {
    this.sync();
    if (this.unreadable()) markUnreadableNumber(this.el, this.message());
  }

  private message(): string {
    return this.translate?.instant(NUMBER_KEY) ?? NUMBER_KEY;
  }
}
