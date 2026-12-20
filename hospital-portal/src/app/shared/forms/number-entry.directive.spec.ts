import { Component, ViewChild, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormControl, FormsModule, NgModel, ReactiveFormsModule } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';

import { refuseFields } from './invalid-fields';
import { withUnreadableNumbers } from './number-entry';
import { NumberEntryDirective } from './number-entry.directive';
import { typeKeys } from './number-entry.testing';

/**
 * QA R110-01: the nurse vitals dialog binds `[value]="model ?? ''"` and fills the model from `(input)`.
 * "37" then "x" (or "1" then "e") emptied the model, and the binding wrote the empty value back: the text
 * was wiped and the set saved without that reading. The same shape with a handler that turns the empty
 * value into a default wrote the default over it.
 */
@Component({
  standalone: true,
  imports: [FormsModule, ReactiveFormsModule, NumberEntryDirective],
  template: `
    <label for="echo">Température</label>
    <!-- Read before the field: a write the binding below makes must still reach it. -->
    @if (echoEntry.unreadable()) {
      <span data-testid="echo-unreadable">unreadable</span>
    }
    <input
      #echoEntry="numberEntry"
      id="echo"
      type="number"
      [value]="temp() ?? ''"
      (input)="temp.set(parse($any($event.target).value))"
    />
    <label for="snap">Quantité</label>
    <input
      id="snap"
      type="number"
      [value]="qty()"
      (input)="qty.set(parse($any($event.target).value) ?? 1)"
    />
    <label for="model">Montant</label>
    <input
      id="model"
      name="model"
      type="number"
      required
      [(ngModel)]="amount"
      #entry="numberEntry"
    />
    @if (entry.unreadable()) {
      <span data-testid="unreadable">unreadable</span>
    }
    <label for="dose">Dose</label>
    <input id="dose" type="number" [formControl]="dose" #doseEntry="numberEntry" />
    @if (doseEntry.unreadable()) {
      <span data-testid="dose-unreadable">unreadable</span>
    }
    <button id="elsewhere" type="button">x</button>
  `,
})
class HostComponent {
  readonly temp = signal<number | null>(null);
  readonly qty = signal<number>(1);
  amount: number | null = null;
  readonly dose = new FormControl<number | null>(null);
  @ViewChild(NgModel) model!: NgModel;

  parse(value: string): number | null {
    return value === '' ? null : Number(value);
  }
}

describe('NumberEntryDirective: text that is not a number stays, and stays refused (QA R110)', () => {
  let fixture: ComponentFixture<HostComponent>;
  let root: HTMLElement;
  const field = (id: string) => root.querySelector<HTMLInputElement>(`#${id}`)!;

  beforeEach(async () => {
    TestBed.configureTestingModule({ imports: [HostComponent, TranslateModule.forRoot()] });
    fixture = TestBed.createComponent(HostComponent);
    root = fixture.nativeElement as HTMLElement;
    document.body.appendChild(root);
    fixture.detectChanges();
    // ngModel writes its first value a tick later; the reader types after that.
    await fixture.whenStable();
  });

  afterEach(() => root.remove());

  it('R110-01: "37" then "e" is not wiped by the empty value the binding writes back', () => {
    const temp = field('echo');
    typeKeys(temp, ['37'], () => fixture.detectChanges());
    expect(fixture.componentInstance.temp()).toBe(37);
    typeKeys(temp, ['37', 'e'], () => fixture.detectChanges());
    // The model is empty (the browser reports no value), but the text is still there, and refused.
    expect(fixture.componentInstance.temp()).toBeNull();
    expect(temp.validity.badInput).toBeTrue();
    expect(temp.value).toBe('');
  });

  it('a handler that falls back to a default does not write it over the text', () => {
    const qty = field('snap');
    typeKeys(qty, ['4', 'e'], () => fixture.detectChanges());
    expect(fixture.componentInstance.qty()).toBe(1);
    expect(qty.validity.badInput).toBeTrue();
  });

  it('the control of an ngModel field carries numberInvalid; the template reads unreadable()', async () => {
    const amount = field('model');
    typeKeys(amount, ['1', 'e'], () => fixture.detectChanges());
    await fixture.whenStable();
    fixture.detectChanges();
    const control = fixture.componentInstance.model.control;
    expect(control.hasError('numberInvalid')).toBeTrue();
    expect(control.invalid).toBeTrue();
    expect(root.querySelector('[data-testid="unreadable"]')).not.toBeNull();

    typeKeys(amount, ['1500'], () => fixture.detectChanges());
    await fixture.whenStable();
    fixture.detectChanges();
    expect(control.hasError('numberInvalid')).toBeFalse();
    expect(control.valid).toBeTrue();
    expect(fixture.componentInstance.amount).toBe(1500);
    expect(root.querySelector('[data-testid="unreadable"]')).toBeNull();
  });

  it('leaving the field says COMMON.NUMBER_INVALID under it, once; a number takes the message away', () => {
    const temp = field('echo');
    typeKeys(temp, ['1', 'e'], () => fixture.detectChanges());
    temp.dispatchEvent(new FocusEvent('focusout'));
    temp.dispatchEvent(new Event('change'));
    expect(temp.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelectorAll('#echo-invalid-msg').length).toBe(1);
    expect(root.querySelector('#echo-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');

    typeKeys(temp, ['37.5'], () => fixture.detectChanges());
    expect(fixture.componentInstance.temp()).toBe(37.5);
    expect(root.querySelector('#echo-invalid-msg')).toBeNull();
    expect(temp.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('away from the field the page writes as before (a reset, another line loaded)', () => {
    const qty = field('snap');
    typeKeys(qty, ['4', 'e'], () => fixture.detectChanges());
    field('elsewhere').focus();
    qty.value = '2';
    expect(qty.value).toBe('2');
    expect(qty.validity.badInput).toBeFalse();
  });

  /** A page write that is no echo of the keystroke arrives in a later task (a click, a timer, a reply). */
  const laterTask = () => new Promise<void>((resolve) => setTimeout(resolve));

  it('#1728 review: a reset while the reader is still in the field is written, and the field is valid', async () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], () => fixture.detectChanges());
    expect(fixture.componentInstance.dose.hasError('numberInvalid')).toBeTrue();
    await laterTask();

    fixture.componentInstance.dose.reset(2);
    fixture.detectChanges();

    expect(document.activeElement).toBe(dose);
    expect(dose.value).toBe('2');
    expect(dose.validity.badInput).toBeFalse();
    expect(fixture.componentInstance.dose.valid).toBeTrue();
    expect(dose.hasAttribute('aria-invalid')).toBeFalse();
    expect(root.querySelector('[data-testid="dose-unreadable"]')).toBeNull();
  });

  it('#1728 review: the echo of the keystroke itself is still not written over the text', async () => {
    const temp = field('echo');
    typeKeys(temp, ['37', 'x'], () => fixture.detectChanges());
    typeKeys(temp, ['37', 'e'], () => fixture.detectChanges());
    await laterTask();
    fixture.detectChanges();
    expect(temp.validity.badInput).toBeTrue();
  });

  it('#1728 review: a value the page writes after the field was left clears the mark and unreadable()', () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], () => fixture.detectChanges());
    field('elsewhere').focus();
    fixture.detectChanges();
    expect(dose.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector('[data-testid="dose-unreadable"]')).not.toBeNull();

    // No input, change or focusout: the model alone changes.
    fixture.componentInstance.dose.setValue(5);
    fixture.detectChanges();

    expect(dose.value).toBe('5');
    expect(root.querySelector('[data-testid="dose-unreadable"]')).toBeNull();
    expect(root.querySelector('#dose-invalid-msg')).toBeNull();
    expect(dose.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('#1728 review: a [value] binding writing a number after the field was left clears the mark', () => {
    const temp = field('echo');
    typeKeys(temp, ['1', 'e'], () => fixture.detectChanges());
    field('elsewhere').focus();
    expect(temp.getAttribute('aria-invalid')).toBe('true');
    fixture.detectChanges();
    expect(root.querySelector('[data-testid="echo-unreadable"]')).not.toBeNull();
    fixture.componentInstance.temp.set(37);
    fixture.detectChanges();
    expect(temp.value).toBe('37');
    expect(root.querySelector('[data-testid="echo-unreadable"]')).toBeNull();
    expect(root.querySelector('#echo-invalid-msg')).toBeNull();
    expect(temp.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('#1728 review: a Save that refuses the field while the reader is in it gives the mark to the check', async () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], () => fixture.detectChanges());
    // The Save runs while the reader is still in the field (Enter, a shortcut).
    refuseFields(root, withUnreadableNumbers(root, ['dose'], [], 'COMMON.NUMBER_INVALID'), [
      'dose',
    ]);
    expect(root.querySelector('#dose-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');
    field('elsewhere').focus();
    await laterTask();

    fixture.componentInstance.dose.setValue(12);
    fixture.detectChanges();

    expect(root.querySelector('#dose-invalid-msg')).toBeNull();
    expect(dose.hasAttribute('aria-invalid')).toBeFalse();
    expect(dose.hasAttribute('aria-describedby')).toBeFalse();
  });

  it('a readable number typed over a default is written and read as usual', () => {
    const qty = field('snap');
    typeKeys(qty, ['12'], () => fixture.detectChanges());
    expect(fixture.componentInstance.qty()).toBe(12);
    expect(qty.value).toBe('12');
  });
});
