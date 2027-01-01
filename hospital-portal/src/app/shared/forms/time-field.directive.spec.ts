import { ChangeDetectionStrategy, Component, ViewChild } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormsModule, NgModel } from '@angular/forms';

import { TimeFieldDirective, parseTypedTime } from './time-field.directive';
import { invalidDateInputs } from './date-submit-guard';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

@Component({
  standalone: true,
  // The host's fields are set directly by the tests, as a page's are.
  changeDetection: ChangeDetectionStrategy.Eager,
  imports: [FormsModule, TimeFieldDirective],
  template: `<form (ngSubmit)="saved = saved + 1">
    <input
      id="t"
      appTimeField
      name="t"
      [seconds]="seconds"
      [(ngModel)]="time"
      (ngModelChange)="changes.push($event)"
      [attr.min]="min"
      [attr.max]="max"
      #model="ngModel"
    />
    <button type="submit" id="save">Enregistrer</button>
    <button type="button" id="cancel" (click)="cancelled = cancelled + 1">Annuler</button>
  </form>`,
})
class HostComponent {
  time = '';
  seconds = false;
  min: string | null = null;
  max: string | null = null;
  changes: string[] = [];
  saved = 0;
  cancelled = 0;
  @ViewChild('model') model!: NgModel;
}

/** QA R101-06: a time field reads HH:mm on 24 hours whatever the browser's language; the model stays what the native input gave. */
describe('TimeFieldDirective (QA R101-06)', () => {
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

  it('day change: takes its listeners off the element when the field goes, the capture change included', () => {
    const directive = fixture.debugElement
      .query((d) => d.nativeElement === input)
      .injector.get(TimeFieldDirective) as unknown as Record<string, EventListener>;
    const removed = spyOn(input, 'removeEventListener').and.callThrough();
    fixture.destroy();
    expect(removed).toHaveBeenCalledWith('change', directive['onNativeChange'], true);
    expect(removed.calls.allArgs().some(([, fn]) => fn === directive['onPairChange'])).toBeTrue();
  });

  async function type(value: string): Promise<void> {
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
  }

  async function key(char: string): Promise<void> {
    input.value += char;
    input.setSelectionRange(input.value.length, input.value.length);
    input.dispatchEvent(new InputEvent('input', { inputType: 'insertText' }));
    fixture.detectChanges();
    await fixture.whenStable();
  }

  it('is a 24-hour text field, never a native time input', () => {
    expect(input.type).toBe('text');
    expect(input.hasAttribute('data-time-field')).toBeTrue();
    expect(input.getAttribute('placeholder')).toBe('TIME_FIELD.PLACEHOLDER');
  });

  it('reads what a reader types, 24 hours, and refuses what is not a time of day', () => {
    expect(parseTypedTime('09:30')).toBe('09:30');
    expect(parseTypedTime('9:30')).toBe('09:30');
    expect(parseTypedTime('9h30')).toBe('09:30');
    expect(parseTypedTime('0930')).toBe('09:30');
    expect(parseTypedTime('930')).toBe('09:30');
    expect(parseTypedTime('19:30')).toBe('19:30');
    expect(parseTypedTime('23:59')).toBe('23:59');
    expect(parseTypedTime('24:00')).toBeNull();
    expect(parseTypedTime('12:60')).toBeNull();
    expect(parseTypedTime('7:30 PM')).toBeNull();
    expect(parseTypedTime('09:3')).toBeNull();
    expect(parseTypedTime('09:30:15')).toBeNull();
    // Review of #1674: a whole-minute time with seconds is that minute in a minute field.
    expect(parseTypedTime('17:30:00')).toBe('17:30');
    expect(parseTypedTime('09:30:15', true)).toBe('09:30:15');
    expect(parseTypedTime('093015', true)).toBe('09:30:15');
    expect(parseTypedTime('09:30', true)).toBe('09:30');
  });

  it('writes the model as HH:mm, exactly what <input type="time"> gave', async () => {
    await type('19:30');
    expect(fixture.componentInstance.time).toBe('19:30');
    await type('7:05');
    expect(fixture.componentInstance.time).toBe('07:05');
  });

  it('shows a model value as is and emits nothing until the time is complete, then once', async () => {
    fixture.componentInstance.time = '08:15';
    fixture.detectChanges();
    await fixture.whenStable();
    expect(input.value).toBe('08:15');
    fixture.componentInstance.changes = [];
    for (const draft of ['1', '14', '14:', '14:3']) {
      await type(draft);
      expect(fixture.componentInstance.model.control.value).withContext(draft).toBe('08:15');
      expect(fixture.componentInstance.model.errors?.['time']).withContext(draft).toBeTrue();
    }
    expect(fixture.componentInstance.changes).toEqual([]);
    await type('14:30');
    expect(fixture.componentInstance.changes).toEqual(['14:30']);
  });

  it('review of #1674: a stored whole-minute time with seconds (17:30:00, as the API sends it) reads 17:30 and is valid, the model untouched', async () => {
    fixture.componentInstance.time = '17:30:00';
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(input.value).toBe('17:30');
    expect(fixture.componentInstance.model.errors).toBeNull();
    expect(fixture.componentInstance.time).toBe('17:30:00');
    expect(fixture.componentInstance.changes).toEqual([]);
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([]);
  });

  it('a digit-only keypad completes a time: the separator is inserted, one model emit', async () => {
    input.focus();
    const seen: string[] = [];
    for (const digit of '0930') {
      await key(digit);
      seen.push(input.value);
    }
    expect(seen).toEqual(['0', '09:', '09:3', '09:30']);
    expect(fixture.componentInstance.changes).toEqual(['09:30']);
  });

  it('with seconds, reads and writes HH:mm:ss as a step="1" input did', async () => {
    fixture.componentInstance.seconds = true;
    fixture.detectChanges();
    input.focus();
    for (const digit of '093015') await key(digit);
    expect(input.value).toBe('09:30:15');
    expect(fixture.componentInstance.time).toBe('09:30:15');
    expect(input.getAttribute('placeholder')).toBe('TIME_FIELD.PLACEHOLDER_SECONDS');
  });

  async function paste(text: string): Promise<void> {
    input.value = text;
    input.setSelectionRange(text.length, text.length);
    input.dispatchEvent(new InputEvent('input', { inputType: 'insertFromPaste' }));
    fixture.detectChanges();
    await fixture.whenStable();
  }

  it('follow-up to #1674: a time pasted into a field with seconds reads hh:mm or hh:mm:ss, never a trailing « : »', async () => {
    fixture.componentInstance.seconds = true;
    fixture.detectChanges();
    input.focus();
    await paste('09:30');
    expect(input.value).toBe('09:30');
    expect(fixture.componentInstance.time).toBe('09:30');
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([]);
    await paste('0930');
    expect(input.value).toBe('09:30');
    await paste('9h30');
    expect(input.value).toBe('09:30');
    await paste('093015');
    expect(input.value).toBe('09:30:15');
    expect(fixture.componentInstance.time).toBe('09:30:15');
  });

  it('follow-up to #1674: typing a time with seconds inserts the seconds separator with the first seconds digit', async () => {
    fixture.componentInstance.seconds = true;
    fixture.detectChanges();
    input.focus();
    const seen: string[] = [];
    for (const digit of '09301') {
      await key(digit);
      seen.push(input.value);
    }
    expect(seen).toEqual(['0', '09:', '09:3', '09:30', '09:30:1']);
  });

  it('follow-up to #1674: a time pasted into a minute field reads hh:mm', async () => {
    input.focus();
    await paste('9h30');
    expect(input.value).toBe('09:30');
    expect(fixture.componentInstance.time).toBe('09:30');
  });

  it("an impossible time is said once the field is left, and the form's Save is held while Cancel is not", async () => {
    await type('25:10');
    expect(fixture.componentInstance.model.errors?.['time']).toBeTrue();
    expect(fixture.componentInstance.time).toBe('');
    input.dispatchEvent(new Event('blur'));
    expect(input.getAttribute('aria-invalid')).toBe('true');
    expect(fixture.nativeElement.querySelector('.invalid-field-msg')?.textContent).toBe(
      'TIME_FIELD.INVALID',
    );
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([input]);
    (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>('#save')!.click();
    expect(fixture.componentInstance.saved).toBe(0);
    (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>('#cancel')!.click();
    expect(fixture.componentInstance.cancelled).toBe(1);
    await type('23:10');
    expect(input.getAttribute('aria-invalid')).toBeNull();
    expect(fixture.nativeElement.querySelector('.invalid-field-msg')).toBeNull();
  });

  it('applies min and max (HH:mm) as validators, with the bound in the message', async () => {
    fixture.componentInstance.min = '08:00';
    fixture.componentInstance.max = '18:00';
    fixture.detectChanges();
    await type('07:59');
    expect(fixture.componentInstance.model.errors?.['min']).toBeDefined();
    input.dispatchEvent(new Event('blur'));
    expect(fixture.nativeElement.querySelector('.invalid-field-msg')?.textContent).toBe(
      'TIME_FIELD.TOO_EARLY',
    );
    await type('18:01');
    expect(fixture.componentInstance.model.errors?.['max']).toBeDefined();
    await type('12:00');
    expect(fixture.componentInstance.model.errors).toBeNull();
  });

  it('a native change handler does not fire for a draft the field refuses, once for a time', async () => {
    let fired = 0;
    input.addEventListener('change', () => fired++);
    await type('99:99');
    input.dispatchEvent(new Event('change'));
    expect(fired).toBe(0);
    await type('10:00');
    input.dispatchEvent(new Event('change'));
    expect(fired).toBe(1);
  });
});
