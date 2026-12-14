import { Directive, ElementRef, OnDestroy, forwardRef, inject } from '@angular/core';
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
import { dateFieldProblem, parseTypedDate, showDate } from './date-text';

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
    maxlength: '10',
    'data-date-field': '',
    '[attr.placeholder]': 'placeholder()',
    '(input)': 'onInput()',
    '(blur)': 'onBlur()',
  },
})
export class DateFieldDirective implements ControlValueAccessor, Validator, OnDestroy {
  private readonly host = inject<ElementRef<HTMLInputElement>>(ElementRef);
  private readonly translate = inject(TranslateService);
  private onChange: (value: string) => void = () => undefined;
  private onTouched: () => void = () => undefined;
  private touched = false;
  private edited = false;
  private marked = false;
  private lastEmitted: string | null = null;
  private onValidatorChange: () => void = () => undefined;

  protected placeholder(): string {
    return this.translate.instant('DATE_FIELD.PLACEHOLDER');
  }

  writeValue(value: unknown): void {
    this.lastEmitted = null;
    this.edited = false;
    this.host.nativeElement.removeAttribute('data-date-edited');
    this.host.nativeElement.value = typeof value === 'string' ? showDate(value) : '';
    if (this.touched) this.render();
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

  protected onInput(): void {
    this.edited = true;
    this.host.nativeElement.setAttribute('data-date-edited', '');
    const text = this.host.nativeElement.value.trim();
    // The draft text is the field's own; the model only ever gets a real day or an explicit clear.
    // While the text is incomplete or impossible nothing is emitted (the model keeps its last
    // value, so a handler never sees a half-typed date as "no date") and the validator marks it.
    const iso = text === '' ? '' : parseTypedDate(text);
    if (iso !== null && iso !== this.lastEmitted) {
      this.lastEmitted = iso;
      this.onChange(iso);
    } else if (iso === null) {
      this.onValidatorChange();
    }
    if (this.touched) this.render();
  }

  protected onBlur(): void {
    this.touched = true;
    const input = this.host.nativeElement;
    const iso = parseTypedDate(input.value);
    if (iso) input.value = showDate(iso);
    this.onTouched();
    this.render();
  }

  private readonly releaseGuard = holdDateSubmitGuard();

  ngOnDestroy(): void {
    this.releaseGuard();
    this.message()?.remove();
  }

  private problem(): ValidationErrors | null {
    // A bound applies to what the reader typed, not to a stored day written into the field.
    return dateFieldProblem(this.host.nativeElement, this.edited);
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
      const key = error['date'] ? 'INVALID' : error['min'] ? 'TOO_EARLY' : 'TOO_LATE';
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
