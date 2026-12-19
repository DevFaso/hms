import { Directive, ElementRef, forwardRef, inject, signal } from '@angular/core';
import { AbstractControl, NG_VALIDATORS, ValidationErrors, Validator } from '@angular/forms';
import { TranslateService } from '@ngx-translate/core';

import { clearUnreadableNumber, holdsUnreadableNumber, markUnreadableNumber } from './number-entry';

/** The error a number field's control carries while its text is not a number. */
export const NUMBER_INVALID_ERROR = 'numberInvalid';

const NUMBER_KEY = 'COMMON.NUMBER_INVALID';

const VALUE = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value');

/**
 * QA R110-01 / R110-02 / R110-04: the one check every `<input type="number">`
 * of the portal goes through (`scripts/lib/number-entry-directive.test.mjs`
 * fails the build for a template whose number field is not bound to it).
 *
 * Text the browser cannot read as a number ("37x", "1e") reports an empty
 * value with `validity.badInput` (shared/forms/number-entry.ts). That text is
 * an answer, refused as such; it never becomes an empty reading or a default:
 *
 * - **It stays in the field.** A field bound with `[value]="model ?? ''"`
 *   that fills its model from `(input)` read the empty value, set the model to
 *   nothing, and the binding then wrote the empty value back: the nurse's
 *   "37x" was wiped and the vitals saved without the temperature (R110-01). A
 *   handler that turns the empty value into a default wrote the default back
 *   the same way. While the reader is in the field and its text is not a
 *   number, nothing the page writes replaces it.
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
    '(input)': 'sync()',
    '(change)': 'leave()',
    '(focusout)': 'leave()',
  },
})
export class NumberEntryDirective implements Validator {
  private readonly el = inject<ElementRef<HTMLInputElement>>(ElementRef).nativeElement;
  private readonly translate = inject(TranslateService, { optional: true });

  /** Whether the field holds text the browser cannot read as a number. */
  readonly unreadable = signal(false);

  constructor() {
    keepUnreadableText(this.el);
  }

  validate(_control: AbstractControl): ValidationErrors | null {
    return holdsUnreadableNumber(this.el) ? { [NUMBER_INVALID_ERROR]: true } : null;
  }

  protected sync(): void {
    this.unreadable.set(holdsUnreadableNumber(this.el));
    if (!this.unreadable()) clearUnreadableNumber(this.el);
  }

  protected leave(): void {
    this.sync();
    if (this.unreadable()) {
      markUnreadableNumber(this.el, this.translate?.instant(NUMBER_KEY) ?? NUMBER_KEY);
    }
  }
}

/**
 * While the reader is in `el` and its text is not a number, a value the page
 * writes into it (the empty value its own `(input)` echoed back, a default) is
 * not written: the reader's text stays, and stays refused. Away from the
 * field, the page writes as before (a form reset, another line loaded).
 */
export function keepUnreadableText(el: HTMLInputElement): void {
  if (!VALUE?.get || !VALUE.set || Object.prototype.hasOwnProperty.call(el, 'value')) return;
  const { get, set } = VALUE;
  Object.defineProperty(el, 'value', {
    configurable: true,
    enumerable: VALUE.enumerable,
    get(this: HTMLInputElement) {
      return get.call(this);
    },
    set(this: HTMLInputElement, next: unknown) {
      if (holdsUnreadableNumber(this) && this.ownerDocument.activeElement === this) return;
      set.call(this, next);
    },
  });
}
