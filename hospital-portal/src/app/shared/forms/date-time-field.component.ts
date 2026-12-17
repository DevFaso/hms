import {
  ChangeDetectionStrategy,
  Component,
  HostAttributeToken,
  ElementRef,
  booleanAttribute,
  computed,
  forwardRef,
  inject,
  input,
  signal,
} from '@angular/core';
import {
  AbstractControl,
  ControlValueAccessor,
  FormsModule,
  NG_VALIDATORS,
  NG_VALUE_ACCESSOR,
  ValidationErrors,
  Validator,
} from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';

import { DateFieldDirective } from './date-field.directive';
import { FormControlStyleDirective } from './form-control-style.directive';
import { TimeFieldDirective } from './time-field.directive';
import { DATE_PAIR_CHANGE } from './date-time-pair';

let nextId = 0;

/** `yyyy-MM-ddTHH:mm[:ss]` split into its two fields; both empty for anything else. */
function split(value: unknown): { day: string; time: string } {
  const m =
    typeof value === 'string' ? /^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}(?::\d{2})?)/.exec(value) : null;
  return m ? { day: m[1], time: m[2] } : { day: '', time: '' };
}

/**
 * QA R101-06: `<input type="datetime-local">` shows « 12/01/2026, 07:30 PM » to a French page on
 * an English-language browser. A date-and-time of the portal is this pair instead: the date field
 * (`jj/mm/aaaa`) and the 24-hour time field (`HH:mm`), with the SAME model value as the native
 * input gave: `yyyy-MM-ddTHH:mm` (hospital-local, converted by the forms exactly as before), `''`
 * while either half is empty or incomplete.
 *
 * ```html
 * <app-date-time-field id="dl-time" [(ngModel)]="deliveryForm.birthDateTime" required />
 * ```
 *
 * `id`, `data-server-field`, `title` and `required` go to the date field (a `<label for>` and a
 * server field error reach it); the time field is named « Heure (hh:mm) ». `[min]` / `[max]`
 * (`yyyy-MM-ddTHH:mm`) bound the day on the date field and, on that day, the time on the time
 * field; the control is invalid (`min` / `max`) past them, and `dateTime` while one half is
 * missing. A refused draft in either field holds the form's committing buttons (the submit guard).
 */
@Component({
  selector: 'app-date-time-field',
  standalone: true,
  imports: [
    FormsModule,
    TranslateModule,
    DateFieldDirective,
    TimeFieldDirective,
    FormControlStyleDirective,
  ],
  providers: [
    {
      provide: NG_VALUE_ACCESSOR,
      useExisting: forwardRef(() => DateTimeFieldComponent),
      multi: true,
    },
    { provide: NG_VALIDATORS, useExisting: forwardRef(() => DateTimeFieldComponent), multi: true },
  ],
  // Signals only.
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    class: 'date-time-field',
    'data-date-time-field': '',
    '[attr.id]': 'null',
    '[attr.data-server-field]': 'null',
    '[attr.title]': 'null',
    '[attr.required]': 'null',
  },
  template: `
    <input
      appFormControl
      appDateField
      class="date-time-field__date"
      [id]="dateId()"
      [attr.name]="dateId() + '-date'"
      [attr.data-server-field]="serverField"
      [attr.title]="title() || null"
      [attr.aria-label]="title() || null"
      [attr.min]="minDay()"
      [attr.max]="maxDay()"
      [required]="required()"
      [readonly]="readonly()"
      [disabled]="disabled()"
      [ngModel]="day()"
      [ngModelOptions]="{ standalone: true }"
      (ngModelChange)="pickDay($event)"
      (blur)="leave()"
    />
    <input
      appFormControl
      appTimeField
      class="date-time-field__time"
      [class.date-time-field__time--seconds]="seconds()"
      [id]="dateId() + '-time'"
      [attr.name]="dateId() + '-time'"
      [seconds]="seconds()"
      [attr.min]="minTime()"
      [attr.max]="maxTime()"
      [attr.aria-label]="(title() ? title() + ' — ' : '') + ('TIME_FIELD.LABEL' | translate)"
      [readonly]="readonly()"
      [disabled]="disabled()"
      [ngModel]="time()"
      [ngModelOptions]="{ standalone: true }"
      (ngModelChange)="pickTime($event)"
      (blur)="leave()"
    />
  `,
  styles: `
    :host {
      display: inline-flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 0.5rem;
      max-width: 100%;
    }
    .date-time-field__date {
      flex: 1 1 9.5rem;
      min-width: 0;
    }
    /* QA R108-04: the time keeps the width its hint (« hh:mm », « hh:mm:ss ») is read in; the pair
       wraps rather than squeezing it. */
    .date-time-field__time {
      flex: 0 0 5.5rem;
      min-width: 0;
    }
    .date-time-field__time--seconds {
      flex-basis: 7rem;
    }
    /* A field's message (the directive's, or a server field error) takes a line of its own below the pair. */
    :host ::ng-deep .invalid-field-msg {
      order: 9;
      flex-basis: 100%;
    }
  `,
})
export class DateTimeFieldComponent implements ControlValueAccessor, Validator {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /**
   * `required` marks the date field alone (the one a label names and an empty-submit refusal
   * marks); a half missing is the pair's own `dateTime` error.
   */
  /** The date field's id (what a `<label for>` and `refuseFields` target). */
  readonly id = input<string>('');
  private readonly ordinal = ++nextId;
  /** The id the date field carries: the one given, else the host's `name`, else one of its own (the time field adds `-time`). */
  protected readonly dateId = computed(
    () =>
      this.id() ||
      this.host.nativeElement.getAttribute('name') ||
      `date-time-field-${this.ordinal}`,
  );
  /** The server's field key (`data-server-field`, static on the tag): a server field error marks the date field. */
  protected readonly serverField = inject(new HostAttributeToken('data-server-field'), {
    optional: true,
  });
  readonly title = input<string>('');
  readonly required = input(false, { transform: booleanAttribute });
  readonly readonly = input(false, { transform: booleanAttribute });
  /** `step="1"` on the native input: the time takes seconds (`HH:mm:ss`). */
  readonly seconds = input(false, { transform: booleanAttribute });
  /** `yyyy-MM-ddTHH:mm`, as the native input took them. */
  readonly min = input<string | null | undefined>(null);
  readonly max = input<string | null | undefined>(null);

  protected readonly day = signal('');
  protected readonly time = signal('');
  protected readonly disabled = signal(false);
  private onChange: (value: string) => void = () => undefined;
  private onTouched: () => void = () => undefined;
  private onValidatorChange: () => void = () => undefined;
  private lastEmitted: string | null = null;

  protected readonly minDay = computed(() => split(this.min()).day || null);
  protected readonly maxDay = computed(() => split(this.max()).day || null);
  /** The time bound applies on the bound's own day only. */
  protected readonly minTime = computed(() => {
    const bound = split(this.min());
    return bound.day && bound.day === this.day() ? bound.time : null;
  });
  protected readonly maxTime = computed(() => {
    const bound = split(this.max());
    return bound.day && bound.day === this.day() ? bound.time : null;
  });

  writeValue(value: unknown): void {
    const parts = split(value);
    this.day.set(parts.day);
    this.time.set(parts.time);
    // What the model holds now: a half typed while the other is empty emits nothing, as the
    // native input (whose value stayed '') emitted nothing.
    this.lastEmitted = this.value();
  }

  registerOnChange(fn: (value: string) => void): void {
    this.onChange = fn;
  }

  registerOnTouched(fn: () => void): void {
    this.onTouched = fn;
  }

  registerOnValidatorChange(fn: () => void): void {
    this.onValidatorChange = fn;
  }

  setDisabledState(disabled: boolean): void {
    this.disabled.set(disabled);
  }

  validate(_control: AbstractControl): ValidationErrors | null {
    const value = this.value();
    if (!value) return this.halfFilled() ? { dateTime: true } : null;
    const min = this.min() ?? '';
    const max = this.max() ?? '';
    if (min && value < min) return { min: { min, actual: value } };
    if (max && value > max) return { max: { max, actual: value } };
    return null;
  }

  /** One half typed, the other empty (what the fields hold now, typed or not). */
  private halfFilled(): boolean {
    const [day, time] = Array.from(this.host.nativeElement.querySelectorAll('input')).map(
      (el) => el.value.trim() !== '',
    );
    return day !== time;
  }

  /** The model value: both halves, or nothing. */
  value(): string {
    return this.day() && this.time() ? `${this.day()}T${this.time()}` : '';
  }

  protected pickDay(day: string): void {
    this.day.set(day || '');
    this.emit();
  }

  protected pickTime(time: string): void {
    this.time.set(time || '');
    this.emit();
  }

  protected leave(): void {
    // Left for good (not for the other half): the control is touched.
    setTimeout(() => {
      if (!this.host.nativeElement.contains(document.activeElement)) this.onTouched();
    });
  }

  private emit(): void {
    // Review of #1674: each half re-reads whether it is the missing half of the pair.
    for (const el of Array.from(this.host.nativeElement.querySelectorAll('input'))) {
      el.dispatchEvent(new Event(DATE_PAIR_CHANGE));
    }
    const value = this.value();
    // A half typed while the other is empty changes no model, but the pair's validity (`dateTime`).
    if (value === this.lastEmitted) {
      this.onValidatorChange();
      return;
    }
    // A half emptied while the other stands: the model is cleared once, as the native input did.
    this.lastEmitted = value;
    this.onChange(value);
  }
}
