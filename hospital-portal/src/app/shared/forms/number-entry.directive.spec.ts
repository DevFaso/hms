import { ApplicationRef, Component, ViewChild, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormControl, FormsModule, NgModel, ReactiveFormsModule } from '@angular/forms';
import { TranslateService } from '@ngx-translate/core';

import { refuseFields } from './invalid-fields';
import { withUnreadableNumbers } from './number-entry';
import { NumberEntryDirective } from './number-entry.directive';
import { typeKeys } from './number-entry.testing';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * QA R110-01: the nurse vitals dialog binds `[value]="model ?? ''"` and filled the model from `(input)`.
 * "37" then "e" emptied the model, and the binding wrote the empty value back: the text was wiped and the
 * set saved without that reading. The same shape with a handler that turns the empty value into a default
 * wrote the default over it. Such a field now fills its model from `(numberInput)`, which is silent while
 * the text is unreadable: the model keeps its last reading and no echo is written (PR #1728 review).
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
      (numberInput)="temp.set(parse($event))"
    />
    <label for="snap">Quantité</label>
    <input id="snap" type="number" [value]="qty()" (numberInput)="qty.set(parse($event) ?? 1)" />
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

/** A page write that is no echo of the keystroke arrives in a later task (a click, a timer, a reply). */
const laterTask = () => new Promise<void>((resolve) => setTimeout(resolve));

describe('NumberEntryDirective: text that is not a number stays, and stays refused (QA R110)', () => {
  let fixture: ComponentFixture<HostComponent>;
  let root: HTMLElement;
  let render: () => void;
  const field = (id: string) => root.querySelector<HTMLInputElement>(`#${id}`)!;

  beforeEach(async () => {
    TestBed.configureTestingModule({ imports: [HostComponent, TranslateTestingModule.forRoot()] });
    fixture = TestBed.createComponent(HostComponent);
    root = fixture.nativeElement as HTMLElement;
    document.body.appendChild(root);
    // Rendered as the app renders it: through the application's tick, which runs the after-render hooks
    // and renders again a view they changed (the check reads a write of the page's after each render).
    const appRef = TestBed.inject(ApplicationRef);
    appRef.attachView(fixture.componentRef.hostView);
    render = () => appRef.tick();
    render();
    // ngModel writes its first value a tick later; the reader types after that.
    await fixture.whenStable();
  });

  afterEach(() => root.remove());

  it('R110-01: "37" then "e" is not wiped: the model keeps its last reading, so nothing is written back', () => {
    const temp = field('echo');
    typeKeys(temp, ['37'], render);
    expect(fixture.componentInstance.temp()).toBe(37);
    typeKeys(temp, ['37', 'e'], render);
    // (numberInput) was silent: the model still holds 37, the text is still there, and refused.
    expect(fixture.componentInstance.temp()).toBe(37);
    expect(temp.validity.badInput).toBeTrue();
    expect(temp.value).toBe('');
  });

  it('a handler that falls back to a default never sees the unreadable text, so writes nothing over it', () => {
    const qty = field('snap');
    typeKeys(qty, ['4', 'e'], render);
    expect(fixture.componentInstance.qty()).toBe(4);
    expect(qty.validity.badInput).toBeTrue();
  });

  it('#1728 review: a render delayed past any timer still finds no echo to write over the text', async () => {
    const temp = field('echo');
    typeKeys(temp, ['3', '7'], render);
    typeKeys(temp, ['37', 'e']);
    // No render with the unreadable keystroke: the binding renders only after later tasks have run.
    await laterTask();
    await laterTask();
    render();
    expect(temp.validity.badInput).toBeTrue();
    expect(fixture.componentInstance.temp()).toBe(37);
  });

  it('#1728 review: a reset in the same turn as the keystroke is written, and the field is valid', () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e']);
    expect(fixture.componentInstance.dose.hasError('numberInvalid')).toBeTrue();
    fixture.componentInstance.dose.reset(2);
    render();
    expect(document.activeElement).toBe(dose);
    expect(dose.value).toBe('2');
    expect(dose.validity.badInput).toBeFalse();
    expect(fixture.componentInstance.dose.value).toBe(2);
    expect(fixture.componentInstance.dose.valid).toBeTrue();
  });

  it('#1728 review: a reset in a microtask after the keystroke is written, and the field is valid', async () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], render);
    await Promise.resolve();
    fixture.componentInstance.dose.reset(2);
    render();
    expect(document.activeElement).toBe(dose);
    expect(dose.value).toBe('2');
    expect(dose.validity.badInput).toBeFalse();
    expect(fixture.componentInstance.dose.valid).toBeTrue();
    expect(root.querySelector('[data-testid="dose-unreadable"]')).toBeNull();
  });

  it('the control of an ngModel field carries numberInvalid; the template reads unreadable()', async () => {
    const amount = field('model');
    typeKeys(amount, ['1', 'e'], render);
    await fixture.whenStable();
    render();
    const control = fixture.componentInstance.model.control;
    expect(control.hasError('numberInvalid')).toBeTrue();
    expect(control.invalid).toBeTrue();
    expect(root.querySelector('[data-testid="unreadable"]')).not.toBeNull();

    typeKeys(amount, ['1500'], render);
    await fixture.whenStable();
    render();
    expect(control.hasError('numberInvalid')).toBeFalse();
    expect(control.valid).toBeTrue();
    expect(fixture.componentInstance.amount).toBe(1500);
    expect(root.querySelector('[data-testid="unreadable"]')).toBeNull();
  });

  it('leaving the field says COMMON.NUMBER_INVALID under it, once; a number takes the message away', () => {
    const temp = field('echo');
    typeKeys(temp, ['1', 'e'], render);
    temp.dispatchEvent(new FocusEvent('focusout'));
    temp.dispatchEvent(new Event('change'));
    expect(temp.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelectorAll('#echo-invalid-msg').length).toBe(1);
    expect(root.querySelector('#echo-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');

    typeKeys(temp, ['37.5'], render);
    expect(fixture.componentInstance.temp()).toBe(37.5);
    expect(root.querySelector('#echo-invalid-msg')).toBeNull();
    expect(temp.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('away from the field the page writes as before (a reset, another line loaded)', () => {
    const qty = field('snap');
    typeKeys(qty, ['4', 'e'], render);
    field('elsewhere').focus();
    qty.value = '2';
    expect(qty.value).toBe('2');
    expect(qty.validity.badInput).toBeFalse();
  });

  it('#1728 review: a reset while the reader is still in the field is written, and the field is valid', async () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], render);
    expect(fixture.componentInstance.dose.hasError('numberInvalid')).toBeTrue();
    await laterTask();

    fixture.componentInstance.dose.reset(2);
    render();

    expect(document.activeElement).toBe(dose);
    expect(dose.value).toBe('2');
    expect(dose.validity.badInput).toBeFalse();
    expect(fixture.componentInstance.dose.valid).toBeTrue();
    expect(dose.hasAttribute('aria-invalid')).toBeFalse();
    expect(root.querySelector('[data-testid="dose-unreadable"]')).toBeNull();
  });

  it('#1728 review: "37x" in Chromium is no unreadable text: the browser drops the "x", and 37 is a number', () => {
    // Chromium (the engine Karma runs) lets only "e", "+", "-" and the separators into a number field; any
    // other letter is dropped as it is typed. Firefox and Safari keep "37x" as unreadable text (the
    // cross-browser e2e run covers them where they are installed).
    const temp = field('echo');
    typeKeys(temp, ['37', 'x'], render);
    expect(temp.value).toBe('37');
    expect(temp.validity.badInput).toBeFalse();
    expect(fixture.componentInstance.temp()).toBe(37);
  });

  it('#1728 review: the Save refusal written in one language is lifted by a page write after a change to another', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', { COMMON: { NUMBER_INVALID: 'Saisissez un nombre.' } });
    translate.setTranslation('en', { COMMON: { NUMBER_INVALID: 'Enter a number.' } });
    translate.use('fr');
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], render);
    refuseFields(
      root,
      withUnreadableNumbers(root, ['dose'], [], translate.instant('COMMON.NUMBER_INVALID')),
      ['dose'],
    );
    expect(root.querySelector('#dose-invalid-msg')?.textContent).toBe('Saisissez un nombre.');
    translate.use('en');
    field('elsewhere').focus();

    fixture.componentInstance.dose.setValue(12);
    render();

    expect(root.querySelector('#dose-invalid-msg')).toBeNull();
    expect(dose.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('#1728 review: a value the page writes after the field was left clears the mark and unreadable()', () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], render);
    field('elsewhere').focus();
    render();
    expect(dose.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector('[data-testid="dose-unreadable"]')).not.toBeNull();

    // No input, change or focusout: the model alone changes.
    fixture.componentInstance.dose.setValue(5);
    render();

    expect(dose.value).toBe('5');
    expect(root.querySelector('[data-testid="dose-unreadable"]')).toBeNull();
    expect(root.querySelector('#dose-invalid-msg')).toBeNull();
    expect(dose.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('#1728 review: a [value] binding writing a number after the field was left clears the mark', () => {
    const temp = field('echo');
    typeKeys(temp, ['1', 'e'], render);
    field('elsewhere').focus();
    expect(temp.getAttribute('aria-invalid')).toBe('true');
    render();
    expect(root.querySelector('[data-testid="echo-unreadable"]')).not.toBeNull();
    fixture.componentInstance.temp.set(37);
    render();
    expect(temp.value).toBe('37');
    expect(root.querySelector('[data-testid="echo-unreadable"]')).toBeNull();
    expect(root.querySelector('#echo-invalid-msg')).toBeNull();
    expect(temp.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('#1728 review: a Save that refuses the field while the reader is in it gives the mark to the check', async () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], render);
    // The Save runs while the reader is still in the field (Enter, a shortcut).
    refuseFields(root, withUnreadableNumbers(root, ['dose'], [], 'COMMON.NUMBER_INVALID'), [
      'dose',
    ]);
    expect(root.querySelector('#dose-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');
    field('elsewhere').focus();
    await laterTask();

    fixture.componentInstance.dose.setValue(12);
    render();

    expect(root.querySelector('#dose-invalid-msg')).toBeNull();
    expect(dose.hasAttribute('aria-invalid')).toBeFalse();
    expect(dose.hasAttribute('aria-describedby')).toBeFalse();
  });

  it('#1728 review: a focused Save refusal is lifted by a reset to empty, the field read unreadable then readable', () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], render);
    render();
    // The Save runs while the reader is still in the field: no mark of the check's own, only the Save's.
    refuseFields(root, withUnreadableNumbers(root, ['dose'], [], 'COMMON.NUMBER_INVALID'), [
      'dose',
    ]);
    expect(document.activeElement).toBe(dose);
    expect(dose.getAttribute('aria-invalid')).toBe('true');

    // The form is reset to nothing, with no blur and no edit: the field is readable, and empty.
    fixture.componentInstance.dose.reset(null);
    render();

    expect(document.activeElement).toBe(dose);
    expect(dose.validity.badInput).toBeFalse();
    expect(fixture.componentInstance.dose.valid).toBeTrue();
    expect(root.querySelector('#dose-invalid-msg')).toBeNull();
    expect(dose.hasAttribute('aria-invalid')).toBeFalse();
    expect(dose.hasAttribute('aria-describedby')).toBeFalse();
  });

  it('#1728 review: a field removed from the page takes its "not a number" message with it', () => {
    const dose = field('dose');
    typeKeys(dose, ['1', 'e'], render);
    field('elsewhere').focus();
    render();
    const msg = root.querySelector('#dose-invalid-msg')!;
    expect(msg.textContent).toBe('COMMON.NUMBER_INVALID');
    // The message is a sibling the check put beside the field, outside any view of Angular's.
    expect(msg.previousElementSibling).toBe(dose);

    fixture.destroy();

    expect(root.querySelector('#dose-invalid-msg')).toBeNull();
    expect(document.getElementById('dose-invalid-msg')).toBeNull();
  });

  it('a readable number typed over a default is written and read as usual', () => {
    const qty = field('snap');
    typeKeys(qty, ['12'], render);
    expect(fixture.componentInstance.qty()).toBe(12);
    expect(qty.value).toBe('12');
  });
});
