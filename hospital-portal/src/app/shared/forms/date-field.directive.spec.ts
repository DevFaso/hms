import { Component, ViewChild, inject } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormsModule, NgModel } from '@angular/forms';

import { invalidDateInputs } from './date-submit-guard';
import { DateFieldDirective, parseTypedDate, showDate } from './date-field.directive';
import { LocalDayService } from '../local-day.service';
import { crossMidnight, pinCalendar } from '../../testing/local-day-clock';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

@Component({
  standalone: true,
  imports: [FormsModule, DateFieldDirective],
  template: `<input
    id="d"
    appDateField
    [(ngModel)]="day"
    (ngModelChange)="changes.push($event)"
    [attr.min]="min"
    [attr.max]="max"
    #model="ngModel"
  />`,
})
class HostComponent {
  day = '';
  changes: string[] = [];
  min: string | null = null;
  max: string | null = null;
  @ViewChild('model') model!: NgModel;
}

/** QA DT1 (r100): a date field reads jj/mm/aaaa whatever the browser's language, model stays yyyy-MM-dd. */
describe('DateFieldDirective (QA DT1)', () => {
  let fixture: ComponentFixture<HostComponent>;
  let input: HTMLInputElement;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [HostComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    input = (fixture.nativeElement as HTMLElement).querySelector('input')!;
  });

  async function type(value: string): Promise<void> {
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
  }

  it('day change: takes its listeners off the element when the field goes, the capture change included', () => {
    const directive = fixture.debugElement
      .query((d) => d.nativeElement === input)
      .injector.get(DateFieldDirective) as unknown as Record<string, EventListener>;
    const removed = spyOn(input, 'removeEventListener').and.callThrough();
    fixture.destroy();
    expect(removed).toHaveBeenCalledWith('change', directive['onNativeChange'], true);
    expect(removed.calls.allArgs().some(([, fn]) => fn === directive['onPairChange'])).toBeTrue();
  });

  it('is a day-first text field, never a native date input', () => {
    expect(input.type).toBe('text');
    expect(input.hasAttribute('data-date-field')).toBeTrue();
  });

  it('parses day-first input and refuses impossible days', () => {
    expect(parseTypedDate('14/12/2026')).toBe('2026-12-14');
    expect(parseTypedDate('1/2/2026')).toBe('2026-02-01');
    expect(parseTypedDate('14-12-2026')).toBe('2026-12-14');
    expect(parseTypedDate('2026-12-14')).toBe('2026-12-14');
    expect(parseTypedDate('31/02/2026')).toBeNull();
    expect(parseTypedDate('14/12')).toBeNull();
    expect(showDate('2026-12-14')).toBe('14/12/2026');
    expect(showDate('')).toBe('');
  });

  it('writes the model as yyyy-MM-dd', async () => {
    await type('01/12/2026');
    expect(fixture.componentInstance.day).toBe('2026-12-01');
  });

  it('shows a model value as dd/mm/yyyy', async () => {
    fixture.componentInstance.day = '2026-03-09';
    fixture.detectChanges();
    await fixture.whenStable();
    expect(input.value).toBe('09/03/2026');
  });

  it('typing over a valid date emits nothing until the day is complete, then exactly once', async () => {
    await type('14/12/2026');
    const model = fixture.componentInstance.model;
    const host = fixture.componentInstance;
    host.changes = [];
    for (const draft of ['2', '27', '27/', '27/1', '27/10', '27/10/', '27/10/2', '27/10/202']) {
      await type(draft);
      expect(model.control.value).withContext(draft).toBe('2026-12-14');
      expect(model.errors?.['date']).withContext(draft).toBeTrue();
    }
    expect(host.changes).toEqual([]);
    await type('27/10/2026');
    expect(host.changes).toEqual(['2026-10-27']);
  });

  it('emits an empty value only when the field is explicitly cleared', async () => {
    await type('14/12/2026');
    await type('');
    expect(fixture.componentInstance.day).toBe('');
  });

  it('leaves the model empty while the day is incomplete and flags it once left', async () => {
    await type('01/12');
    expect(fixture.componentInstance.day).toBe('');
    expect(fixture.componentInstance.model.errors?.['date']).toBeTrue();
    input.dispatchEvent(new Event('blur'));
    expect(input.getAttribute('aria-invalid')).toBe('true');
    expect(fixture.nativeElement.querySelector('.invalid-field-msg')).not.toBeNull();
    await type('01/12/2026');
    expect(input.getAttribute('aria-invalid')).toBeNull();
  });

  it('applies min and max as validators', async () => {
    fixture.componentInstance.min = '2026-12-10';
    fixture.componentInstance.max = '2026-12-20';
    fixture.detectChanges();
    await type('05/12/2026');
    expect(fixture.componentInstance.model.errors?.['min']).toBeDefined();
    await type('25/12/2026');
    expect(fixture.componentInstance.model.errors?.['max']).toBeDefined();
    await type('15/12/2026');
    expect(fixture.componentInstance.model.errors).toBeNull();
  });

  /** One real keystroke at the caret: edit the text, move the caret, fire a typed `input` event. */
  async function key(char: string): Promise<void> {
    const at = input.selectionStart ?? input.value.length;
    const end = input.selectionEnd ?? at;
    if (char === 'Backspace') {
      const from = at === end ? Math.max(0, at - 1) : at;
      input.value = input.value.slice(0, from) + input.value.slice(end);
      input.setSelectionRange(from, from);
    } else {
      input.value = input.value.slice(0, at) + char + input.value.slice(end);
      input.setSelectionRange(at + 1, at + 1);
    }
    input.dispatchEvent(
      new InputEvent('input', {
        inputType: char === 'Backspace' ? 'deleteContentBackward' : 'insertText',
      }),
    );
    fixture.detectChanges();
    await fixture.whenStable();
  }

  it('a digit-only keypad completes a date: separators are inserted, one model emit', async () => {
    input.focus();
    const seen: string[] = [];
    for (const digit of '14122026') {
      await key(digit);
      seen.push(input.value);
    }
    expect(seen).toEqual([
      '1',
      '14/',
      '14/1',
      '14/12/',
      '14/12/2',
      '14/12/20',
      '14/12/202',
      '14/12/2026',
    ]);
    expect(fixture.componentInstance.changes).toEqual(['2026-12-14']);
    expect(fixture.componentInstance.day).toBe('2026-12-14');
  });

  it('backspace over an inserted separator removes the digit before it', async () => {
    input.focus();
    for (const digit of '1412') await key(digit);
    expect(input.value).toBe('14/12/');
    await key('Backspace');
    expect(input.value).toBe('14/1');
    await key('Backspace');
    expect(input.value).toBe('14');
    await key('Backspace');
    expect(input.value).toBe('1');
    await key('4');
    for (const digit of '12') await key(digit);
    input.setSelectionRange(3, 3);
    await key('Backspace');
    expect(input.value).toBe('11/2');
  });

  it('keeps the caret right when a digit is edited in the middle', async () => {
    input.focus();
    for (const digit of '14122026') await key(digit);
    input.setSelectionRange(2, 2);
    await key('Backspace');
    expect(input.value).toBe('11/22/026');
    expect(input.selectionStart).toBe(1);
  });

  it('reads a pasted run of eight digits as ddmmyyyy', async () => {
    input.focus();
    input.value = '14122026';
    input.dispatchEvent(new InputEvent('input', { inputType: 'insertFromPaste' }));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(input.value).toBe('14/12/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-12-14']);
  });

  it('keeps typed or pasted separators exactly as written', async () => {
    for (const [text, iso] of [
      ['14-12-2026', '2026-12-14'],
      ['14.12.2026', '2026-12-14'],
      ['1/2/2026', '2026-02-01'],
    ] as const) {
      input.value = '';
      input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
      input.value = text;
      input.dispatchEvent(new InputEvent('input', { inputType: 'insertFromPaste' }));
      fixture.detectChanges();
      await fixture.whenStable();
      expect(input.value).toBe(text);
      expect(fixture.componentInstance.day).toBe(iso);
    }
  });

  it('typing the separators by hand never doubles the ones inserted for the reader', async () => {
    for (const [typed, shown, iso] of [
      ['14/12/2026', '14/12/2026', '2026-12-14'],
      ['14-12-2026', '14/12/2026', '2026-12-14'],
      ['14.12.2026', '14/12/2026', '2026-12-14'],
      ['1/2/2026', '1/2/2026', '2026-02-01'],
      ['14122026', '14/12/2026', '2026-12-14'],
      ['14//12//2026', '14/12/2026', '2026-12-14'],
    ] as const) {
      input.value = '';
      input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
      fixture.componentInstance.changes.length = 0;
      input.focus();
      for (const char of typed) await key(char);
      expect(input.value).withContext(typed).toBe(shown);
      expect(fixture.componentInstance.changes).withContext(typed).toEqual([iso]);
      // Backspace all the way back: never a doubled separator.
      for (let left = shown.replace(/\D/g, '').length - 1; left >= 0; left--) {
        await key('Backspace');
        expect(input.value).withContext(typed).not.toMatch(/\/\//);
        expect(input.value.replace(/\D/g, '').length)
          .withContext(typed)
          .toBeLessThanOrEqual(left + 1);
      }
    }
  });

  it('a separator typed right after an inserted one is a no-op', async () => {
    input.focus();
    await key('1');
    await key('4');
    expect(input.value).toBe('14/');
    for (const sep of ['/', '-', '.']) {
      await key(sep);
      expect(input.value).toBe('14/');
    }
  });

  it('never drops or reinterprets a digit: overlong input stays as typed, invalid, model unchanged', async () => {
    expect(input.hasAttribute('maxlength')).toBeFalse();
    await type('14/12/2026');
    const before = [...fixture.componentInstance.changes];
    for (const pasted of ['141220026', '1412202612', '14/12/20266', '141/2/2026']) {
      input.value = pasted;
      input.dispatchEvent(new InputEvent('input', { inputType: 'insertFromPaste' }));
      fixture.detectChanges();
      await fixture.whenStable();
      expect(input.value).withContext(pasted).toBe(pasted);
      expect(fixture.componentInstance.changes).withContext(pasted).toEqual(before);
      expect(fixture.componentInstance.day).withContext(pasted).toBe('2026-12-14');
      expect(fixture.componentInstance.model.errors?.['date']).withContext(pasted).toBeTrue();
      expect(input.getAttribute('aria-invalid')).withContext(pasted).toBe('true');
      expect(fixture.nativeElement.querySelector('.invalid-field-msg')).not.toBeNull();
    }
  });

  it('a ninth digit typed at the end does not change the year', async () => {
    input.focus();
    for (const digit of '14122026') await key(digit);
    expect(fixture.componentInstance.changes).toEqual(['2026-12-14']);
    await key('0');
    expect(input.value).toBe('14/12/20260');
    expect(fixture.componentInstance.changes).toEqual(['2026-12-14']);
    expect(fixture.componentInstance.model.errors?.['date']).toBeTrue();
    input.setSelectionRange(5, 5);
    await key('9');
    expect(fixture.componentInstance.day).toBe('2026-12-14');
    expect(fixture.componentInstance.model.errors?.['date']).toBeTrue();
  });

  it('a native change handler does not fire for an invalid or incomplete draft, once for a valid one', async () => {
    let fired = 0;
    input.addEventListener('change', () => fired++);
    for (const draft of ['31/0', '31/02/2027', '14/12/20266']) {
      await type(draft);
      input.dispatchEvent(new Event('change'));
    }
    expect(fired).toBe(0);
    await type('14/12/2026');
    input.dispatchEvent(new Event('change'));
    expect(fired).toBe(1);
  });
});

@Component({
  standalone: true,
  imports: [FormsModule, DateFieldDirective],
  template: `<input
    id="day"
    appDateField
    [emptyDefault]="fallback"
    [attr.min]="min"
    [attr.max]="max"
    [ngModel]="day"
    (ngModelChange)="pick($event)"
  />`,
})
class DayPickerHostComponent {
  fallback: string | null = '2026-12-14';
  min: string | null = null;
  max: string | null = null;
  day = '2026-12-14';
  changes: string[] = [];
  pick(value: string): void {
    this.changes.push(value);
    this.day = value;
  }
}

/**
 * QA R101-05 (a regression of #1669): a picker that always holds a day wrote today back the moment
 * it was emptied, the reader still in it, so the next keystrokes were appended to today
 * (« 14/12/202613122026 »). `[emptyDefault]`: emptied, the field stays empty and emits nothing;
 * the default comes back only when the field is left empty.
 */
describe('DateFieldDirective [emptyDefault] (QA R101-05)', () => {
  let fixture: ComponentFixture<DayPickerHostComponent>;
  let input: HTMLInputElement;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DayPickerHostComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    fixture = TestBed.createComponent(DayPickerHostComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    input = (fixture.nativeElement as HTMLElement).querySelector('input')!;
  });

  async function settle(): Promise<void> {
    fixture.detectChanges();
    await fixture.whenStable();
  }

  async function clear(): Promise<void> {
    input.value = '';
    input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
    await settle();
  }

  async function keys(digits: string): Promise<void> {
    for (const digit of digits) {
      input.value += digit;
      input.setSelectionRange(input.value.length, input.value.length);
      input.dispatchEvent(new InputEvent('input', { inputType: 'insertText' }));
      await settle();
    }
  }

  it('emptied, the field stays empty and emits nothing; a day typed there is emitted once', async () => {
    expect(input.value).toBe('14/12/2026');
    await clear();
    expect(input.value).toBe('');
    expect(fixture.componentInstance.changes).toEqual([]);
    await keys('13122026');
    expect(input.value).toBe('13/12/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-12-13']);
  });

  it('left empty, the field takes its default back and emits it once', async () => {
    await clear();
    input.dispatchEvent(new Event('blur'));
    await settle();
    expect(input.value).toBe('14/12/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-12-14']);
    expect(input.hasAttribute('aria-invalid')).toBeFalse();
    // Leaving it again, a day in it, emits nothing more.
    input.dispatchEvent(new Event('blur'));
    await settle();
    expect(fixture.componentInstance.changes).toEqual(['2026-12-14']);
  });

  it('left empty on another day, the default replaces that day in the model', async () => {
    input.value = '28/10/2026';
    input.dispatchEvent(new Event('input'));
    await settle();
    expect(fixture.componentInstance.day).toBe('2026-10-28');
    await clear();
    expect(fixture.componentInstance.day).toBe('2026-10-28');
    input.dispatchEvent(new Event('blur'));
    await settle();
    expect(fixture.componentInstance.day).toBe('2026-12-14');
    expect(input.value).toBe('14/12/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-10-28', '2026-12-14']);
  });

  it('a refused draft that is then emptied leaves the control valid, with nothing emitted', async () => {
    input.value = '31/02/2026';
    input.dispatchEvent(new Event('input'));
    await settle();
    expect(input.classList.contains('ng-invalid')).toBeTrue();
    await clear();
    expect(input.classList.contains('ng-invalid')).toBeFalse();
    expect(fixture.componentInstance.changes).toEqual([]);
  });

  /** The field holds `day` under the given bounds, is emptied, then left. */
  async function leaveEmptyOn(day: string, min: string | null, max: string | null): Promise<void> {
    const host = fixture.componentInstance;
    host.day = day;
    host.min = min;
    host.max = max;
    await settle();
    await settle();
    host.changes.length = 0;
    await clear();
    input.dispatchEvent(new Event('blur'));
    await settle();
  }

  it('review of #1670: a default past the max is never taken back; the field returns to its day', async () => {
    // The start of an older period (01/10 to 31/10): today as the start would reverse the period.
    await leaveEmptyOn('2026-10-01', null, '2026-10-31');
    expect(input.value).toBe('01/10/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-10-01']);
    expect(input.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('review of #1670: a default before the min is never taken back either', async () => {
    await leaveEmptyOn('2027-02-10', '2027-01-01', null);
    expect(input.value).toBe('10/02/2027');
    expect(fixture.componentInstance.changes).toEqual(['2027-02-10']);
  });

  it('review of #1670: with no day of its own inside the bounds, the default is brought to the bound', async () => {
    // The stored day is itself past the max (a bound that moved since): the nearest allowed day.
    await leaveEmptyOn('2026-11-20', null, '2026-10-31');
    expect(input.value).toBe('31/10/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-10-31']);
  });

  it('a default inside the bounds is taken back as before', async () => {
    await leaveEmptyOn('2026-10-01', '2026-09-01', '2026-12-31');
    expect(input.value).toBe('14/12/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-12-14']);
  });

  it('r101 follow-up: a second restore under other bounds goes back to the day taken back, not the day before it', async () => {
    // The stored day is past the max: the first restore brings the default to the bound.
    await leaveEmptyOn('2026-11-20', null, '2026-10-31');
    expect(input.value).toBe('31/10/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-10-31']);
    // The max moves, the default (14/12) is still past it: the field goes back to ITS day, which
    // is now 31/10, never to the 20/11 it held before the first restore.
    fixture.componentInstance.max = '2026-12-01';
    await settle();
    await clear();
    input.dispatchEvent(new Event('blur'));
    await settle();
    expect(input.value).toBe('31/10/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-10-31', '2026-10-31']);
  });

  it('r101 follow-up: a model written with no day leaves the field no day of its own to go back to', async () => {
    await leaveEmptyOn('2026-10-01', null, '2026-10-31');
    expect(input.value).toBe('01/10/2026');
    const host = fixture.componentInstance;
    host.day = '';
    await settle();
    host.changes.length = 0;
    await clear();
    input.dispatchEvent(new Event('blur'));
    await settle();
    // The default is past the max and the field holds no day: the nearest bound, not 01/10.
    expect(input.value).toBe('31/10/2026');
    expect(host.changes).toEqual(['2026-10-31']);
  });

  it('without a default, an emptied field is an explicit clear, as before', async () => {
    fixture.componentInstance.fallback = null;
    await settle();
    await clear();
    expect(fixture.componentInstance.changes).toEqual(['']);
    input.dispatchEvent(new Event('blur'));
    await settle();
    expect(input.value).toBe('');
    expect(fixture.componentInstance.changes).toEqual(['']);
  });
});

@Component({
  standalone: true,
  imports: [FormsModule, DateFieldDirective],
  template: `<input
    id="day"
    appDateField
    [emptyDefault]="today"
    [max]="today"
    [ngModel]="day"
    (ngModelChange)="pick($event)"
  />`,
})
class ClockPickerHostComponent {
  private readonly clock = inject(LocalDayService);
  /** As the pages bind it: a getter on the live clock, never a field read once. */
  get today(): string {
    return this.clock.today();
  }
  day = this.today;
  changes: string[] = [];
  pick(value: string): void {
    this.changes.push(value);
    this.day = value;
  }
}

/**
 * r101 follow-up: a page left open overnight. Its « today » default and limits must be today's
 * when the field is next used, without a reload; a day the reader picked is never moved.
 */
describe('DateFieldDirective with a live « today » (r101 follow-up)', () => {
  let fixture: ComponentFixture<ClockPickerHostComponent>;
  let input: HTMLInputElement;

  beforeEach(async () => {
    pinCalendar('2026-12-15', 22);
    await TestBed.configureTestingModule({
      imports: [ClockPickerHostComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    fixture = TestBed.createComponent(ClockPickerHostComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    input = (fixture.nativeElement as HTMLElement).querySelector('input')!;
  });

  afterEach(() => jasmine.clock().uninstall());

  async function settle(): Promise<void> {
    fixture.detectChanges();
    await fixture.whenStable();
  }

  async function clearAndLeave(): Promise<void> {
    input.value = '';
    input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
    await settle();
    input.dispatchEvent(new Event('blur'));
    await settle();
  }

  it('touching the field past midnight refreshes the default and the limit: today comes back, not yesterday', async () => {
    expect(input.value).toBe('15/12/2026');
    expect(input.getAttribute('max')).toBe('2026-12-15');
    expect(crossMidnight()).toBe('2026-12-16');
    input.dispatchEvent(new Event('focus'));
    await settle();
    expect(input.getAttribute('max')).toBe('2026-12-16');
    await clearAndLeave();
    expect(input.value).toBe('16/12/2026');
    expect(fixture.componentInstance.changes).toEqual(['2026-12-16']);
  });

  it('r101 review: emptied before midnight and left after it, the field takes the NEW today back', async () => {
    // Attached to the application as a page is: the field re-renders the page itself on such a blur.
    fixture.autoDetectChanges();
    input.dispatchEvent(new Event('focus'));
    input.value = '';
    input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
    await settle();
    expect(crossMidnight()).toBe('2026-12-16');
    // Nothing ticked yet: the page still binds yesterday. Leaving the field reads the clock and
    // re-renders the page before taking a day back: no render of the test's own in between.
    input.dispatchEvent(new Event('blur'));
    expect(input.value).toBe('16/12/2026');
    await settle();
    expect(fixture.componentInstance.changes).toEqual(['2026-12-16']);
    expect(fixture.componentInstance.day).toBe('2026-12-16');
    expect(input.getAttribute('max')).toBe('2026-12-16');
  });

  it('a day the reader chose stays; typing the new today is not refused as « too late »', async () => {
    input.value = '10/12/2026';
    input.dispatchEvent(new Event('input'));
    await settle();
    crossMidnight();
    input.dispatchEvent(new Event('focus'));
    await settle();
    expect(fixture.componentInstance.day).toBe('2026-12-10');
    expect(input.value).toBe('10/12/2026');
    input.value = '16/12/2026';
    input.dispatchEvent(new Event('input'));
    await settle();
    expect(fixture.componentInstance.day).toBe('2026-12-16');
    expect(input.classList.contains('ng-invalid')).toBeFalse();
  });
});

describe('range bound (follow-up to #1674)', () => {
  function storedDay(attrs: Record<string, string>): HTMLElement {
    const root = document.createElement('div');
    const input = document.createElement('input');
    input.setAttribute('data-date-field', '');
    input.value = '05/02/2026';
    input.setAttribute('min', '2026-02-10');
    for (const [k, v] of Object.entries(attrs)) input.setAttribute(k, v);
    root.appendChild(input);
    return root;
  }

  it('a stored day before its range start is refused when the field is a range bound', () => {
    expect(invalidDateInputs(storedDay({ 'data-range-bound': '' })).length).toBe(1);
  });

  it('any other stored day under a bound stays exempt; a typed one is checked', () => {
    expect(invalidDateInputs(storedDay({}))).toEqual([]);
    expect(invalidDateInputs(storedDay({ 'data-date-edited': '' })).length).toBe(1);
  });
});
