import { ChangeDetectionStrategy, Component } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';

import { installFocusRescue, rescueFocus, uninstallFocusRescue } from '../a11y/focus-rescue';
import { DateFieldDirective } from './date-field.directive';
import { DateTimeFieldComponent } from './date-time-field.component';
import { TimeFieldDirective } from './time-field.directive';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

@Component({
  standalone: true,
  changeDetection: ChangeDetectionStrategy.Eager,
  imports: [FormsModule, DateFieldDirective, TimeFieldDirective, DateTimeFieldComponent],
  template: `<form>
    <input id="day" name="day" appDateField [(ngModel)]="day" [attr.max]="max" />
    <input id="hour" name="hour" appTimeField [(ngModel)]="hour" />
    <app-date-time-field id="when" name="when" [(ngModel)]="when" [max]="maxWhen" required />
    <textarea id="reason" name="reason" [(ngModel)]="reason"></textarea>
  </form>`,
})
class HostComponent {
  day = '';
  hour = '';
  when = '';
  reason = '';
  max: string | null = '2026-12-24';
  maxWhen: string | null = '2026-12-24T16:00';
}

/**
 * QA r117 RT-G defect 1: « Nouvelle admission », date 25/12/2026 (refused), then Tab or a click
 * on « Motif principal »: focus came back to the date and the reason was typed into it.
 *
 * In a browser the page observer of the focus rescue runs between the `blur` of the field being
 * left and the `focus` of the next one (a microtask checkpoint follows the blur handler that drew
 * the message), while `document.activeElement` is the body. A script-driven `focus()` has no such
 * checkpoint, so the specs make it happen: a blur listener, registered after the field's own,
 * runs the rescue exactly where the browser runs it.
 */
describe('date and time fields: leaving a field never brings focus back (QA r117 defect 1)', () => {
  let fixture: ComponentFixture<HostComponent>;
  let root: HTMLElement;
  let reason: HTMLTextAreaElement;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [HostComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    fixture = TestBed.createComponent(HostComponent);
    root = fixture.nativeElement as HTMLElement;
    document.body.appendChild(root);
    fixture.detectChanges();
    await fixture.whenStable();
    reason = root.querySelector<HTMLTextAreaElement>('#reason')!;
    installFocusRescue(document);
  });

  afterEach(() => {
    uninstallFocusRescue();
    root.remove();
  });

  const settle = () => new Promise((resolve) => setTimeout(resolve, 0));

  /** Types `text` in `field`, then moves to `next` as Tab or a click does, the observer running in between. */
  async function typeThenLeave(
    field: HTMLInputElement,
    text: string,
    next: HTMLElement,
  ): Promise<void> {
    field.focus();
    field.value = text;
    field.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    let ranBetween = false;
    field.addEventListener(
      'blur',
      () => {
        fixture.detectChanges();
        ranBetween = document.activeElement === document.body;
        rescueFocus(document);
      },
      { once: true },
    );
    next.focus();
    fixture.detectChanges();
    await settle();
    // The spec stands where the defect was: the rescue ran while focus was on neither field.
    expect(ranBetween).withContext('the rescue ran between blur and focus').toBeTrue();
  }

  it('a refused day (after the latest allowed): the next field keeps focus and the message is shown', async () => {
    const day = root.querySelector<HTMLInputElement>('#day')!;
    await typeThenLeave(day, '25/12/2026', reason);
    expect(document.activeElement).toBe(reason);
    expect(day.getAttribute('aria-invalid')).toBe('true');
    expect(day.nextElementSibling?.getAttribute('role')).toBe('alert');
  });

  it('an impossible day: the next field keeps focus', async () => {
    const day = root.querySelector<HTMLInputElement>('#day')!;
    await typeThenLeave(day, '31/02/2026', reason);
    expect(document.activeElement).toBe(reason);
    expect(day.getAttribute('aria-invalid')).toBe('true');
  });

  it('a valid day: the next field keeps focus', async () => {
    const day = root.querySelector<HTMLInputElement>('#day')!;
    await typeThenLeave(day, '20/12/2026', reason);
    expect(document.activeElement).toBe(reason);
    expect(day.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('a refused day left twice (the message is redrawn each time): the next field keeps focus', async () => {
    const day = root.querySelector<HTMLInputElement>('#day')!;
    await typeThenLeave(day, '25/12/2026', reason);
    await typeThenLeave(day, '26/12/2026', reason);
    expect(document.activeElement).toBe(reason);
  });

  it('an impossible time: the next field keeps focus', async () => {
    const hour = root.querySelector<HTMLInputElement>('#hour')!;
    await typeThenLeave(hour, '25:99', reason);
    expect(document.activeElement).toBe(reason);
    expect(hour.getAttribute('aria-invalid')).toBe('true');
  });

  it('the date-and-time field (the admission form): a refused day, then the reason', async () => {
    const [day, time] = Array.from(
      root.querySelectorAll<HTMLInputElement>('app-date-time-field input'),
    );
    await typeThenLeave(day, '25/12/2026', reason);
    expect(document.activeElement).toBe(reason);
    reason.focus();
    await typeThenLeave(day, '25/12/2026', time);
    expect(document.activeElement).toBe(time);
    await typeThenLeave(time, '23:50', reason);
    expect(document.activeElement).toBe(reason);
  });
});
