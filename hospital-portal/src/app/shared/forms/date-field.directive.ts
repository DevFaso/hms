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

let nextId = 0;

/** The id of the field's own message; apart from `invalidMessageId`, which `refuseFields` owns (a submit's refusal). */
function dateMessageId(fieldId: string): string {
  return `${fieldId}-date-msg`;
}

/**
 * Parse what a reader typed into a calendar day, as `yyyy-MM-dd`. Day first, as the French page
 * reads it (`14/12/2026`, `1/2/2026`, `14-12-2026`, `14.12.2026`); an ISO `2026-12-14` is accepted
 * too (a paste). Returns null for anything that is not a real day (`31/02/2026`, `14/12`).
 */
export function parseTypedDate(text: string): string | null {
  const value = text.trim();
  let day: number;
  let month: number;
  let year: number;
  const iso = /^(\d{4})-(\d{1,2})-(\d{1,2})$/.exec(value);
  const dmy = /^(\d{1,2})[/.\-\s](\d{1,2})[/.\-\s](\d{4})$/.exec(value);
  if (iso) [year, month, day] = [Number(iso[1]), Number(iso[2]), Number(iso[3])];
  else if (dmy) [day, month, year] = [Number(dmy[1]), Number(dmy[2]), Number(dmy[3])];
  else return null;
  const leap = (year % 4 === 0 && year % 100 !== 0) || year % 400 === 0;
  const daysInMonth = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1];
  if (!daysInMonth || day < 1 || day > daysInMonth) return null;
  return `${String(year).padStart(4, '0')}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

/** `2026-12-14` as the reader types and reads it: `14/12/2026`. Anything else is returned as is. */
export function showDate(iso: string | null | undefined): string {
  const match = /^(\d{4})-(\d{2})-(\d{2})/.exec(iso ?? '');
  return match ? `${match[3]}/${match[2]}/${match[1]}` : (iso ?? '');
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
  private marked = false;
  private lastEmitted: string | null = null;
  private onValidatorChange: () => void = () => undefined;

  protected placeholder(): string {
    return this.translate.instant('DATE_FIELD.PLACEHOLDER');
  }

  writeValue(value: unknown): void {
    this.lastEmitted = null;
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

  ngOnDestroy(): void {
    this.message()?.remove();
  }

  /** Why the field's day is refused: not a day (`date`), before `min`, after `max`; else null. */
  private problem(): ValidationErrors | null {
    const input = this.host.nativeElement;
    const typed = input.value.trim();
    if (typed === '') return null;
    const iso = parseTypedDate(typed);
    if (!iso) return { date: true };
    const min = input.getAttribute('min');
    const max = input.getAttribute('max');
    if (min && /^\d{4}-\d{2}-\d{2}$/.test(min) && iso < min) return { min: { min, actual: iso } };
    if (max && /^\d{4}-\d{2}-\d{2}$/.test(max) && iso > max) return { max: { max, actual: iso } };
    return null;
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
