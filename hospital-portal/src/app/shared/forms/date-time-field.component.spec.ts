import { ChangeDetectionStrategy, Component, ViewChild } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormsModule, NgModel } from '@angular/forms';
import { TranslateService } from '@ngx-translate/core';

import { DateTimeFieldComponent } from './date-time-field.component';
import { clearRefusedDates, invalidDateInputs, refuseInvalidDates } from './date-submit-guard';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

@Component({
  standalone: true,
  // The host's fields are set directly by the tests, as a page's are.
  changeDetection: ChangeDetectionStrategy.Eager,
  imports: [FormsModule, DateTimeFieldComponent],
  template: `<form>
    <label for="when">Quand</label>
    <app-date-time-field
      id="when"
      name="when"
      data-server-field="occurredAt"
      [(ngModel)]="when"
      (ngModelChange)="changes.push($event)"
      [min]="min"
      [max]="max"
      [seconds]="seconds"
      [required]="required"
      #model="ngModel"
    />
    <button type="submit" id="save">Enregistrer</button>
    <button type="button" id="reset" data-date-guard="clear">Effacer les filtres</button>
  </form>`,
})
class HostComponent {
  when = '';
  min: string | null = null;
  max: string | null = null;
  seconds = false;
  required = false;
  changes: string[] = [];
  @ViewChild('model') model!: NgModel;
}

/** QA R101-06: a date-and-time is the date field and the 24-hour time field; the model stays `yyyy-MM-ddTHH:mm`. */
describe('DateTimeFieldComponent (QA R101-06)', () => {
  let fixture: ComponentFixture<HostComponent>;
  let day: HTMLInputElement;
  let time: HTMLInputElement;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [HostComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    day = el.querySelector<HTMLInputElement>('#when')!;
    time = el.querySelector<HTMLInputElement>('#when-time')!;
  });

  /** Two rounds: the outer model reaches the pair, then the pair's halves reach their fields (NgModel writes asynchronously). */
  async function settle(): Promise<void> {
    for (let i = 0; i < 4; i++) {
      fixture.detectChanges();
      await fixture.whenStable();
    }
    fixture.detectChanges();
  }

  async function type(input: HTMLInputElement, value: string): Promise<void> {
    input.value = value;
    input.dispatchEvent(new Event('input'));
    await settle();
  }

  it('is a date field and a time field, labelled; the host keeps no id or server field of its own', () => {
    const el = fixture.nativeElement as HTMLElement;
    expect(day.hasAttribute('data-date-field')).toBeTrue();
    expect(time.hasAttribute('data-time-field')).toBeTrue();
    expect(el.querySelectorAll('#when').length).toBe(1);
    expect(day.getAttribute('data-server-field')).toBe('occurredAt');
    expect(el.querySelector('app-date-time-field')!.hasAttribute('id')).toBeFalse();
    expect(el.querySelector('app-date-time-field')!.hasAttribute('data-server-field')).toBeFalse();
    expect(time.getAttribute('aria-label')).toBe('TIME_FIELD.LABEL');
    expect((el.querySelector('label[for="when"]') as HTMLLabelElement).control).toBe(day);
  });

  it('writes the model as yyyy-MM-ddTHH:mm, exactly what <input type="datetime-local"> gave, once both halves are there', async () => {
    await type(day, '14/12/2026');
    expect(fixture.componentInstance.changes).toEqual([]);
    expect(fixture.componentInstance.model.errors?.['dateTime']).toBeTrue();
    await type(time, '19:30');
    expect(fixture.componentInstance.when).toBe('2026-12-14T19:30');
    expect(fixture.componentInstance.changes).toEqual(['2026-12-14T19:30']);
    expect(fixture.componentInstance.model.errors).toBeNull();
  });

  it('shows a model value in both halves, and a half emptied clears the model once', async () => {
    fixture.componentInstance.when = '2026-03-09T07:05';
    await settle();
    expect(day.value).toBe('09/03/2026');
    expect(time.value).toBe('07:05');
    fixture.componentInstance.changes = [];
    await type(time, '');
    expect(fixture.componentInstance.when).toBe('');
    expect(fixture.componentInstance.changes).toEqual(['']);
    await type(time, '08:00');
    expect(fixture.componentInstance.when).toBe('2026-03-09T08:00');
  });

  it('with seconds, carries HH:mm:ss as a step="1" input did', async () => {
    fixture.componentInstance.seconds = true;
    fixture.componentInstance.when = '2026-03-09T07:05:30';
    await settle();
    expect(time.value).toBe('07:05:30');
    await type(time, '07:05:31');
    expect(fixture.componentInstance.when).toBe('2026-03-09T07:05:31');
  });

  it('bounds the day on the date field and, on that day, the time on the time field', async () => {
    fixture.componentInstance.min = '2026-12-10T08:00';
    fixture.componentInstance.max = '2026-12-20T18:00';
    await settle();
    expect(day.getAttribute('min')).toBe('2026-12-10');
    expect(day.getAttribute('max')).toBe('2026-12-20');
    await type(day, '15/12/2026');
    expect(time.getAttribute('min')).toBeNull();
    await type(day, '10/12/2026');
    expect(time.getAttribute('min')).toBe('08:00');
    await type(time, '07:00');
    expect(fixture.componentInstance.model.errors?.['min']).toBeDefined();
    await type(time, '09:00');
    expect(fixture.componentInstance.when).toBe('2026-12-10T09:00');
    expect(fixture.componentInstance.model.errors).toBeNull();
  });

  it('review of #1674: one half filled and the other empty holds Save, marking the empty half; a wholly empty pair does not', async () => {
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([]);
    await type(day, '14/12/2026');
    expect(fixture.componentInstance.when).toBe('');
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([time]);
    expect(fixture.componentInstance.model.errors?.['dateTime']).toBeTrue();
    await type(day, '');
    await type(time, '09:00');
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([day]);
    await type(time, '');
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([]);
    expect(fixture.componentInstance.model.errors).toBeNull();
  });

  it("a refused draft in either half holds the form's Save", async () => {
    await type(day, '31/02/2026');
    // The refused day, and (review of #1674) the empty time beside a typed day.
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([day, time]);
    await type(day, '14/12/2026');
    await type(time, '25:00');
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([time]);
    expect(fixture.componentInstance.when).toBe('');
  });
  it('review of #1674: Save with the time left empty beside a day is refused and focuses the empty time; an empty pair submits', async () => {
    const form = (fixture.nativeElement as HTMLElement).querySelector('form')!;
    const submitted = jasmine.createSpy('submit');
    form.addEventListener('submit', (e) => {
      e.preventDefault();
      submitted();
    });
    const save = fixture.nativeElement.querySelector('#save') as HTMLButtonElement;
    save.click();
    expect(submitted).toHaveBeenCalledTimes(1);
    await type(day, '14/12/2026');
    save.click();
    expect(submitted).toHaveBeenCalledTimes(1);
    expect(document.activeElement).toBe(time);
  });

  it('review of #1674, round 2: the empty half says what is missing, and the message goes when the pair is completed or emptied', async () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      TIME_FIELD: { MISSING: 'Saisissez l’heure.' },
      DATE_FIELD: { MISSING: 'Saisissez la date.' },
    });
    translate.use('fr');
    await type(day, '14/12/2026');
    refuseInvalidDates(fixture.nativeElement);
    await settle();
    const said = () =>
      document.getElementById(time.getAttribute('aria-describedby') ?? '')?.textContent;
    expect(time.getAttribute('aria-invalid')).toBe('true');
    expect(said()).toBe('Saisissez l’heure.');
    await type(time, '09:00');
    expect(time.getAttribute('aria-invalid')).toBeNull();
    await type(time, '');
    time.dispatchEvent(new Event('blur'));
    await settle();
    expect(time.getAttribute('aria-invalid')).toBe('true');
    await type(day, '');
    expect(time.getAttribute('aria-invalid')).toBeNull();
    expect(said()).toBeUndefined();
  });

  it('review of #1674: the clear button empties both halves of a half-filled pair, though the model was already empty', async () => {
    await type(day, '14/12/2026');
    expect(fixture.componentInstance.when).toBe('');
    clearRefusedDates(fixture.nativeElement);
    await settle();
    expect(day.value).toBe('');
    expect(time.value).toBe('');
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([]);
    await type(day, '14/12/2026');
    (fixture.nativeElement.querySelector('#reset') as HTMLButtonElement).click();
    await settle();
    expect(day.value).toBe('');
  });

  it('re-test of R117 (F6): a form emptied after a save shows no « missing » message on either half', async () => {
    await type(day, '14/12/2026');
    day.dispatchEvent(new Event('blur'));
    await type(time, '09:00');
    time.dispatchEvent(new Event('blur'));
    await settle();
    expect(fixture.componentInstance.when).toBe('2026-12-14T09:00');

    // What a page does once its save succeeded: the form's object is replaced by an empty one.
    fixture.componentInstance.when = '';
    await settle();

    expect(day.value).toBe('');
    expect(time.value).toBe('');
    for (const half of [day, time]) {
      expect(half.getAttribute('aria-invalid')).toBeNull();
      expect(half.getAttribute('aria-describedby')).toBeNull();
    }
    expect(fixture.nativeElement.querySelector('.invalid-field-msg')).toBeNull();
    expect(invalidDateInputs(fixture.nativeElement)).toEqual([]);
  });
});
