import {
  ApplicationRef,
  Directive,
  ElementRef,
  OnDestroy,
  forwardRef,
  inject,
  input,
} from '@angular/core';
import {
  AbstractControl,
  ControlValueAccessor,
  NG_VALIDATORS,
  NG_VALUE_ACCESSOR,
  ValidationErrors,
  Validator,
} from '@angular/forms';
import { TranslateService } from '@ngx-translate/core';

import { LocalDayService } from '../local-day.service';
import { holdDateSubmitGuard } from './date-submit-guard';
import { dateFieldProblem, parseTypedDate, rangeBound, showDate } from './date-text';
import { DATE_PAIR_CHANGE, tellPairOfWrite } from './date-time-pair';

export { dateFieldProblem, parseTypedDate, showDate };

let nextId = 0;

/** The id of the field's own message; apart from `invalidMessageId`, which `refuseFields` owns (a submit's refusal). */
function dateMessageId(fieldId: string): string {
  return `${fieldId}-date-msg`;
}

/**
 * QA DT1 (r100): `<input type="date">` shows `mm/dd/yyyy` to a French page on an English-language
 * browser, so « 12/01/2026 » is 1 December or 12 January depending on who reads it. A date field
 * of the portal is this text field instead, always day first (`jj/mm/aaaa`), with the SAME model
 * value as the native input gave: a `yyyy-MM-dd` string, `''` when empty or incomplete.
 *
 * ```html
 * <input id="x" appDateField [(ngModel)]="form.invoiceDate" [min]="form.start" required />
 * ```
 *
 * `[min]` / `[max]` (also `[attr.min]` / `[attr.max]`) bound the day as before, as a validator
 * (`date`, `min`, `max` errors on the control) and, once the field is left, a message right under
 * it. `scripts/lib/date-field.test.mjs` fails the build when a template still has a native date
 * input, or uses this directive without importing it.
 *
 * `[emptyDefault]` is for a field that always holds a day (a day picker that reloads a report):
 * emptied, it stays empty while the reader is in it (so a new day can be typed) and emits nothing;
 * left empty, it takes that day back and emits it once. The day taken back always passes the
 * field's own `min`/`max`: when the default does not, the field goes back to the day it held.
 *
 * r101 follow-up: a default or a bound that is « today » must be today's, not the day the page was
 * opened on. The field itself nudges the shared day clock (`LocalDayService`) when it is focused or
 * edited, so a page bound to that clock has refreshed its defaults and limits before the field is
 * left; the clock also moves on its own past midnight.
 */
@Directive({
  selector: 'input[appDateField]',
  standalone: true,
  providers: [
    { provide: NG_VALUE_ACCESSOR, useExisting: forwardRef(() => DateFieldDirective), multi: true },
    { provide: NG_VALIDATORS, useExisting: forwardRef(() => DateFieldDirective), multi: true },
  ],
  host: {
    type: 'text',
    inputmode: 'numeric',
    autocomplete: 'off',
    'data-date-field': '',
    '[attr.placeholder]': 'placeholder()',
    '(focus)': 'onFocus()',
    '(input)': 'onInput($event)',
    '(blur)': 'onBlur()',
  },
})
export class DateFieldDirective implements ControlValueAccessor, Validator, OnDestroy {
  private readonly host = inject<ElementRef<HTMLInputElement>>(ElementRef);
  private readonly translate = inject(TranslateService);
  private readonly clock = inject(LocalDayService);
  private readonly appRef = inject(ApplicationRef);
  private onChange: (value: string) => void = () => undefined;
  private onTouched: () => void = () => undefined;
  private touched = false;
  private edited = false;
  private marked = false;
  private lastEmitted: string | null = null;
  /**
   * The last real day the model held (written, emitted, or taken back when left empty): what an
   * emptied field can go back to. Empty once the model is written with no day.
   */
  private lastDay = '';
  private lastText = '';
  private onValidatorChange: () => void = () => undefined;

  /**
   * QA R101-05: the day (`yyyy-MM-dd`) a field that is never empty goes back to when it is LEFT
   * empty. While the reader is still in the emptied field nothing is written back and nothing is
   * emitted: the model keeps its day, so the page does not reload for a day nobody chose.
   */
  readonly emptyDefault = input<string | null | undefined>(null);

  protected placeholder(): string {
    return this.translate.instant('DATE_FIELD.PLACEHOLDER');
  }

  writeValue(value: unknown): void {
    this.lastEmitted = null;
    const written = typeof value === 'string' && parseTypedDate(value.slice(0, 10));
    // r101 follow-up: a day the model no longer holds is not one the field can go back to.
    this.lastDay = written ? (value as string).slice(0, 10) : '';
    this.edited = false;
    this.host.nativeElement.removeAttribute('data-date-edited');
    this.host.nativeElement.value = typeof value === 'string' ? showDate(value) : '';
    this.lastText = this.host.nativeElement.value;
    if (this.touched) this.render();
    tellPairOfWrite(this.host.nativeElement);
  }

  registerOnChange(fn: (value: string) => void): void {
    this.onChange = fn;
  }

  registerOnTouched(fn: () => void): void {
    this.onTouched = fn;
  }

  setDisabledState(disabled: boolean): void {
    this.host.nativeElement.disabled = disabled;
  }

  registerOnValidatorChange(fn: () => void): void {
    this.onValidatorChange = fn;
  }

  validate(_control: AbstractControl): ValidationErrors | null {
    return this.problem();
  }

  /** The clock is read before anything is typed or taken back: a bound or default that is « today » is today's. */
  protected onFocus(): void {
    this.clock.refresh();
  }

  protected onInput(event?: Event): void {
    this.clock.refresh();
    this.edited = true;
    this.host.nativeElement.setAttribute('data-date-edited', '');
    this.autoFormat(event);
    const text = this.host.nativeElement.value.trim();
    // The draft text is the field's own; the model only ever gets a real day or an explicit clear.
    // While the text is incomplete or impossible nothing is emitted (the model keeps its last
    // value, so a handler never sees a half-typed date as "no date") and the validator marks it.
    const iso = text === '' ? '' : parseTypedDate(text);
    if (iso === '' && this.emptyDefault()) {
      // Emptied on the way to another day: no clear is emitted, the default comes back on blur.
      // A refused draft that was just emptied is no longer a problem: the control is told.
      this.onValidatorChange();
    } else if (iso !== null && iso !== this.lastEmitted) {
      this.lastEmitted = iso;
      if (iso !== '') this.lastDay = iso;
      this.onChange(iso);
    } else if (iso === null) {
      this.onValidatorChange();
    }
    this.lastText = this.host.nativeElement.value;
    if (this.touched || this.overflows(text)) this.render();
  }

  /** More digits or longer groups than a day holds: say so at once, not only on leaving the field. */
  private overflows(text: string): boolean {
    const groups = text.split(/[/.\-\s]+/);
    return (
      text.replace(/\D/g, '').length > 8 ||
      (groups.length > 1 && groups[0].length > 2) ||
      (groups[1]?.length ?? 0) > 2 ||
      (groups[2]?.length ?? 0) > 4
    );
  }

  /**
   * Digit-only keypads have no "/", so the field inserts the separators itself: 14122026 reads
   * 14/12/2026. A reader who types or pastes separators keeps exactly what they typed.
   */
  private autoFormat(event?: Event): void {
    const input = this.host.nativeElement;
    let raw = input.value;
    const prev = this.lastText;
    const inputType = (event as InputEvent | undefined)?.inputType ?? '';
    let caret = input.selectionStart ?? raw.length;
    const deleting =
      inputType.startsWith('delete') || (inputType === '' && raw.length < prev.length);
    const digitsOf = (text: string): string => text.replace(/\D/g, '');
    // A separator typed next to one that is already there (the one just inserted for the reader,
    // or a second one) is consumed: the text never carries two in a row.
    if (!deleting && /[/.\-\s]{2}/.test(raw)) {
      const runs = /[/.\-\s]{2,}/g;
      const collapsed = raw.replace(runs, (run) => run[0]);
      caret = raw.slice(0, caret).replace(runs, (run) => run[0]).length;
      input.value = collapsed;
      input.setSelectionRange(caret, caret);
      raw = collapsed;
    }
    const prevCanonical =
      prev === dateDigitsText(digitsOf(prev), true) ||
      prev === dateDigitsText(digitsOf(prev), false);
    let digits = digitsOf(raw);
    let kept = digitsOf(raw.slice(0, caret)).length;
    let reformat = false;
    if (/^\d*$/.test(raw)) {
      reformat = true;
    } else if (prevCanonical && /^[\d/]*$/.test(raw)) {
      if (deleting) {
        reformat = true;
        // Backspace over an inserted "/" removes the digit before it, otherwise nothing would change.
        if (raw.length === prev.length - 1 && prev[caret] === '/' && kept > 0) {
          digits = digitsOf(raw.slice(0, caret - 1) + raw.slice(caret));
          kept -= 1;
        }
      } else {
        // One new digit is a keystroke; a longer run is a paste and is read as typed.
        reformat = digits.length === digitsOf(prev).length + 1;
      }
    }
    // Never drop or reinterpret a digit: more than a date holds is left exactly as typed (and
    // so invalid), not cut down to a plausible-looking day.
    if (!reformat || digits.length > 8) return;
    kept = Math.min(kept, digits.length);
    const text = dateDigitsText(digits, deleting);
    if (text === raw) return;
    input.value = text;
    let position = 0;
    for (let seen = 0; position < text.length && seen < kept; position++) {
      if (/\d/.test(text[position])) seen++;
    }
    if (!deleting && text[position] === '/') position++;
    input.setSelectionRange(position, position);
  }

  protected onBlur(): void {
    this.touched = true;
    const input = this.host.nativeElement;
    // The day moved while the reader was in the field (emptied before midnight, left after it):
    // the page re-renders its default and bounds NOW, before the day is taken back, so the day
    // is today's and a click that follows this blur (a Journal) already reads it.
    if (this.clock.refresh() && this.emptyDefault() && input.value.trim() === '') {
      this.appRef.tick();
    }
    this.leave();
  }

  /** What leaving the field does: an emptied `[emptyDefault]` field takes a day back; the text is tidied; the message is drawn. */
  private leave(): void {
    const input = this.host.nativeElement;
    const fallback = this.emptyDefault() ? this.dayToRestore(this.emptyDefault() as string) : '';
    if (fallback && input.value.trim() === '') {
      input.value = showDate(fallback);
      this.lastText = input.value;
      this.edited = false;
      input.removeAttribute('data-date-edited');
      this.lastEmitted = fallback;
      // r101 follow-up: the day taken back is now the field's day; a later restore under other
      // bounds goes back to it, never to the day held before the first one.
      this.lastDay = fallback;
      this.onChange(fallback);
    }
    const iso = parseTypedDate(input.value);
    if (iso) input.value = showDate(iso);
    this.onTouched();
    this.render();
  }

  /**
   * The day an emptied `[emptyDefault]` field takes back: never one its own `min`/`max` refuse
   * (in a from/to pair the default start can fall after the chosen end, a reversed period). The
   * default when the bounds allow it, else the day the field held before it was emptied, else the
   * default brought to the nearest bound.
   */
  private dayToRestore(fallback: string): string {
    const bound = (name: 'min' | 'max'): string => {
      const value = this.host.nativeElement.getAttribute(name) ?? '';
      return /^\d{4}-\d{2}-\d{2}$/.test(value) ? value : '';
    };
    const min = bound('min');
    const max = bound('max');
    const allowed = (day: string): boolean => (!min || day >= min) && (!max || day <= max);
    if (allowed(fallback)) return fallback;
    if (this.lastDay && allowed(this.lastDay)) return this.lastDay;
    if (max && fallback > max) return max;
    return min || fallback;
  }

  private readonly releaseGuard = holdDateSubmitGuard();

  /** Review of #1674: the other half of a pair changed, so this half's « missing » message may come or go. */
  private readonly onPairChange = (): void => {
    if (this.touched) this.render();
  };

  /**
   * A native (change) handler (a filter that reloads on blur) must not run for a draft the field
   * refuses: it would reload for the last valid value. Captured at the field itself, ahead of the
   * template's own listeners.
   */
  private readonly onNativeChange = (event: Event): void => {
    if (this.problem()) event.stopImmediatePropagation();
  };

  constructor() {
    this.host.nativeElement.addEventListener(DATE_PAIR_CHANGE, this.onPairChange);
    this.host.nativeElement.addEventListener('change', this.onNativeChange, true);
  }

  ngOnDestroy(): void {
    this.releaseGuard();
    this.message()?.remove();
    // Follow-up to #1674 (day change): the listeners go with the field, not with its element (an
    // element can outlive the directive: a field re-rendered in place, a node kept by a test).
    this.host.nativeElement.removeEventListener(DATE_PAIR_CHANGE, this.onPairChange);
    this.host.nativeElement.removeEventListener('change', this.onNativeChange, true);
  }

  private problem(): ValidationErrors | null {
    // A bound applies to what the reader typed, not to a stored day written into the field.
    return dateFieldProblem(
      this.host.nativeElement,
      this.edited || rangeBound(this.host.nativeElement),
    );
  }

  private fieldId(): string {
    const input = this.host.nativeElement;
    if (!input.id) input.id = `date-field-${++nextId}`;
    return input.id;
  }

  private message(): HTMLElement | null {
    const input = this.host.nativeElement;
    const next = input.nextElementSibling;
    return next instanceof HTMLElement && next.id === dateMessageId(this.fieldId()) ? next : null;
  }

  private render(): void {
    const input = this.host.nativeElement;
    const msgId = dateMessageId(this.fieldId());
    const described = (input.getAttribute('aria-describedby') ?? '')
      .split(/\s+/)
      .filter((t) => t !== '' && t !== msgId);
    const error = this.problem();
    let msg = this.message();
    if (!error) {
      msg?.remove();
      if (this.marked) input.removeAttribute('aria-invalid');
      this.marked = false;
    } else {
      if (!msg) {
        msg = document.createElement('small');
        msg.id = msgId;
        msg.className = 'invalid-field-msg';
        msg.setAttribute('role', 'alert');
        input.insertAdjacentElement('afterend', msg);
      }
      const key = error['missing']
        ? 'MISSING'
        : error['date']
          ? 'INVALID'
          : error['min']
            ? 'TOO_EARLY'
            : 'TOO_LATE';
      const bound = input.getAttribute(error['min'] ? 'min' : 'max');
      msg.textContent = this.translate.instant(`DATE_FIELD.${key}`, { date: showDate(bound) });
      input.setAttribute('aria-invalid', 'true');
      this.marked = true;
      described.push(msgId);
    }
    if (described.length > 0) input.setAttribute('aria-describedby', described.join(' '));
    else input.removeAttribute('aria-describedby');
  }
}

/** `14122026` shown as `14/12/2026`; at the end of a deletion no dangling separator is kept. */
function dateDigitsText(digits: string, trimEnd: boolean): string {
  const day = digits.slice(0, 2);
  const month = digits.slice(2, 4);
  const year = digits.slice(4, 8);
  let text = day;
  if (digits.length >= 2) text += '/';
  text += month;
  if (digits.length >= 4) text += '/';
  text += year;
  return trimEnd ? text.replace(/\/$/, '') : text;
}
