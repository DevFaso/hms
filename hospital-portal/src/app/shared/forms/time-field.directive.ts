import {
  Directive,
  ElementRef,
  OnDestroy,
  booleanAttribute,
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

import { holdDateSubmitGuard } from './date-submit-guard';
import { parseTypedTime, showTime, timeFieldProblem } from './time-text';
import { DATE_PAIR_CHANGE, tellPairOfWrite } from './date-time-pair';

export { parseTypedTime, showTime, timeFieldProblem };

let nextId = 0;

/**
 * QA R101-06: `<input type="time">` shows « 07:30 PM » to a French page on an English-language
 * browser. A time field of the portal is this 24-hour text field instead (`HH:mm`, hospital-local
 * as before), with the SAME model value as the native input gave: `HH:mm`, `''` when empty or
 * incomplete; `HH:mm:ss` for a field that takes seconds (`[seconds]`, the native `step="1"`).
 *
 * ```html
 * <input id="start" appTimeField [(ngModel)]="form.startTime" required />
 * ```
 *
 * Digits are enough: `0930` reads `09:30`, the separator is inserted while typing. `9h30` and
 * `9:30` are read too. Anything that is not a time of day, or lies outside `[min]` / `[max]`
 * (`HH:mm`), is refused: the control is invalid (`time`, `min`, `max`), the field says why once
 * left, and the submit guard holds every committing button of the form (never Cancel / Close).
 * `scripts/lib/time-field.test.mjs` fails the build on a native time or datetime-local input.
 */
@Directive({
  selector: 'input[appTimeField]',
  standalone: true,
  providers: [
    { provide: NG_VALUE_ACCESSOR, useExisting: forwardRef(() => TimeFieldDirective), multi: true },
    { provide: NG_VALIDATORS, useExisting: forwardRef(() => TimeFieldDirective), multi: true },
  ],
  host: {
    type: 'text',
    inputmode: 'numeric',
    autocomplete: 'off',
    'data-time-field': '',
    '[attr.data-time-seconds]': 'seconds() ? "" : null',
    '[attr.placeholder]': 'placeholder()',
    '(input)': 'onInput($event)',
    '(blur)': 'onBlur()',
  },
})
export class TimeFieldDirective implements ControlValueAccessor, Validator, OnDestroy {
  private readonly host = inject<ElementRef<HTMLInputElement>>(ElementRef);
  private readonly translate = inject(TranslateService);
  private onChange: (value: string) => void = () => undefined;
  private onTouched: () => void = () => undefined;
  private onValidatorChange: () => void = () => undefined;
  private touched = false;
  private marked = false;
  private lastEmitted: string | null = null;
  private lastText = '';

  /** The field takes seconds too (`HH:mm:ss`), as a native `step="1"` input did. */
  readonly seconds = input(false, { transform: booleanAttribute });

  protected placeholder(): string {
    return this.translate.instant(
      this.seconds() ? 'TIME_FIELD.PLACEHOLDER_SECONDS' : 'TIME_FIELD.PLACEHOLDER',
    );
  }

  writeValue(value: unknown): void {
    this.lastEmitted = null;
    // A stored time with whole-minute seconds (`17:30:00`, as the API sends a start time) reads
    // `17:30` in a minute field; the model keeps what it holds until the reader types a time.
    const shown = typeof value === 'string' ? showTime(value) : '';
    this.host.nativeElement.value =
      !this.seconds() && /^\d{2}:\d{2}:00$/.test(shown) ? shown.slice(0, 5) : shown;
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
    return timeFieldProblem(this.host.nativeElement);
  }

  protected onInput(event?: Event): void {
    this.autoFormat(event);
    const text = this.host.nativeElement.value.trim();
    // The draft text is the field's own; the model only ever gets a real time or an explicit
    // clear: a half-typed `09:3` never reaches a handler as « no time ».
    const iso = text === '' ? '' : parseTypedTime(text, this.seconds());
    if (iso !== null && iso !== this.lastEmitted) {
      this.lastEmitted = iso;
      this.onChange(iso);
    } else if (iso === null) {
      this.onValidatorChange();
    }
    this.lastText = this.host.nativeElement.value;
    if (this.touched) this.render();
  }

  /** `0930` typed digit by digit reads `09:30`: the separator is inserted after the hour (and the minute, with seconds). */
  private autoFormat(event?: Event): void {
    const input = this.host.nativeElement;
    const raw = input.value;
    const inputType = (event as InputEvent | undefined)?.inputType ?? '';
    // Follow-up to #1674: a pasted (or dropped) time is read whole and shown as the field writes
    // it, hh:mm or hh:mm:ss; « 09:30 » pasted into a field with seconds stays a valid 09:30.
    if (inputType === 'insertFromPaste' || inputType === 'insertFromDrop') {
      const iso = parseTypedTime(raw, this.seconds());
      if (iso && iso !== raw) {
        input.value = iso;
        input.setSelectionRange(iso.length, iso.length);
      }
      return;
    }
    const deleting =
      inputType.startsWith('delete') || (inputType === '' && raw.length < this.lastText.length);
    // Digits alone, or digits in the field's own layout (`09:3`, `09:30:1`): the separators are
    // placed for the reader. `9:30` or `9h30`, typed with its own separator, is left as typed.
    if (deleting || !/^(?:\d+|\d{2}:[\d:]*)$/.test(raw)) return;
    const digits = raw.replace(/\D/g, '');
    const most = this.seconds() ? 6 : 4;
    if (digits.length < 2 || digits.length > most) return;
    let text = digits.slice(0, 2) + ':' + digits.slice(2, 4);
    if (this.seconds() && digits.length > 4) text += ':' + digits.slice(4);
    // Two digits typed: the separator follows them, so the next digit starts the minutes. The
    // seconds' separator comes with the first seconds digit: « 09:30 » is a whole time as it is.
    if (digits.length === 2) text = digits + ':';
    if (text === raw) return;
    input.value = text;
    input.setSelectionRange(text.length, text.length);
  }

  protected onBlur(): void {
    this.touched = true;
    const input = this.host.nativeElement;
    const iso = parseTypedTime(input.value, this.seconds());
    if (iso) {
      input.value = iso;
      this.lastText = iso;
      if (iso !== this.lastEmitted) {
        this.lastEmitted = iso;
        this.onChange(iso);
      }
    }
    this.onTouched();
    this.render();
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
    if (timeFieldProblem(this.host.nativeElement)) event.stopImmediatePropagation();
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

  private fieldId(): string {
    const input = this.host.nativeElement;
    if (!input.id) input.id = `time-field-${++nextId}`;
    return input.id;
  }

  private messageId(): string {
    return `${this.fieldId()}-time-msg`;
  }

  private message(): HTMLElement | null {
    const next = this.host.nativeElement.nextElementSibling;
    return next instanceof HTMLElement && next.id === this.messageId() ? next : null;
  }

  private render(): void {
    const input = this.host.nativeElement;
    const msgId = this.messageId();
    const described = (input.getAttribute('aria-describedby') ?? '')
      .split(/\s+/)
      .filter((t) => t !== '' && t !== msgId);
    const error = timeFieldProblem(input);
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
        : error['time']
          ? 'INVALID'
          : error['min']
            ? 'TOO_EARLY'
            : 'TOO_LATE';
      const bound = input.getAttribute(error['min'] ? 'min' : 'max') ?? '';
      msg.textContent = this.translate.instant(`TIME_FIELD.${key}`, { time: showTime(bound) });
      input.setAttribute('aria-invalid', 'true');
      this.marked = true;
      described.push(msgId);
    }
    if (described.length > 0) input.setAttribute('aria-describedby', described.join(' '));
    else input.removeAttribute('aria-describedby');
  }
}
