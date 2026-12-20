import { Directive, ElementRef, forwardRef, inject, signal, untracked } from '@angular/core';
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
 *   the same way. That echo, written in the same task as the keystroke, is
 *   not written; a value the page writes later (a reset, another line loaded)
 *   is, even while the reader is still in the field (PR #1728 review).
 * - **A value the page writes is read.** A model write that lands a number
 *   lifts {@link unreadable} and the mark, with no edit of the reader's; one
 *   that empties the field lifts this check's own mark (PR #1728 review).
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
    '(input)': 'sync(true)',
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
    // A number the page wrote answers a Save's "not a number" as an edit does; an emptied field lifts only
    // this check's own mark (a count a Save refused stays refused until the reader edits it).
    keepUnreadableText(this.el, () => this.sync(this.el.value !== ''));
  }

  validate(_control: AbstractControl): ValidationErrors | null {
    return holdsUnreadableNumber(this.el) ? { [NUMBER_INVALID_ERROR]: true } : null;
  }

  /** `answered`: the value changed (an edit, a number the page wrote), so a Save's "not a number" goes too. */
  protected sync(answered = false): void {
    const unreadable = holdsUnreadableNumber(this.el);
    // A page write lands while a template renders (a [value] binding): the
    // signal is not the template's to read there, and its readers refresh after.
    if (unreadable !== untracked(this.unreadable)) untracked(() => this.unreadable.set(unreadable));
    if (!unreadable) clearUnreadableNumber(this.el, answered ? this.message() : '');
  }

  protected leave(): void {
    this.sync();
    if (this.unreadable()) markUnreadableNumber(this.el, this.message());
  }

  private message(): string {
    return this.translate?.instant(NUMBER_KEY) ?? NUMBER_KEY;
  }
}

/** The browser's own timer, outside zone.js: closing the echo window is no task of the page's. */
const nativeSetTimeout: (fn: () => void) => unknown =
  (globalThis as unknown as Record<string, typeof setTimeout | undefined>)[
    '__zone_symbol__setTimeout'
  ] ?? ((fn: () => void) => setTimeout(fn));

/**
 * The echo of a keystroke into `el` is not written over text that is not a
 * number: the value its own `(input)` handler writes back in the same task
 * (the empty value read from the field, or a default it substitutes; the
 * change detection that follows an event runs before the next task). The
 * reader's text stays, and stays refused. Any later write lands as usual,
 * focused or not (a form reset, another line loaded: PR #1728 review), and
 * `written` runs after each write that lands, for the field's state to
 * follow the value the page gave it.
 */
export function keepUnreadableText(el: HTMLInputElement, written?: () => void): void {
  if (!VALUE?.get || !VALUE.set || Object.prototype.hasOwnProperty.call(el, 'value')) return;
  const { get, set } = VALUE;
  let echo = 0;
  el.addEventListener('input', () => {
    if (!holdsUnreadableNumber(el)) return;
    const turn = ++echo;
    nativeSetTimeout(() => {
      if (echo === turn) echo = 0;
    });
  });
  Object.defineProperty(el, 'value', {
    configurable: true,
    enumerable: VALUE.enumerable,
    get(this: HTMLInputElement) {
      return get.call(this);
    },
    set(this: HTMLInputElement, next: unknown) {
      if (echo !== 0 && holdsUnreadableNumber(this) && this.ownerDocument.activeElement === this)
        return;
      set.call(this, next);
      written?.();
    },
  });
}
