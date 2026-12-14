import { Component, ViewChild } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormsModule, NgModel } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';

import { DateFieldDirective, parseTypedDate, showDate } from './date-field.directive';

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
      imports: [HostComponent, TranslateModule.forRoot()],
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
});
