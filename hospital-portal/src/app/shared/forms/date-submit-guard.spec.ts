import { Component } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';

import { DateFieldDirective } from './date-field.directive';
import { invalidDateInputs } from './date-submit-guard';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

@Component({
  standalone: true,
  imports: [FormsModule, DateFieldDirective],
  template: `
    <button id="open" class="btn-primary" (click)="opened = opened + 1">New</button>
    <form (ngSubmit)="saved.push(day)">
      <input id="d" appDateField name="d" [(ngModel)]="day" />
      <button id="save" type="submit">Save</button>
    </form>
    <div id="region" data-date-guard-region>
      <input id="e" appDateField [(ngModel)]="other" />
      <button id="apply" type="button" class="btn-primary" (click)="applied = applied + 1">
        Apply
      </button>
      <button id="cancel" type="button" class="btn-secondary" (click)="cancelled = cancelled + 1">
        Cancel
      </button>
      <button id="save2" type="button" class="btn-secondary" (click)="saves = saves + 1">
        Save
      </button>
      <button id="untyped" (click)="saves = saves + 10">Do it</button>
      <button id="tagged" type="button" (click)="tagged = tagged + 1" data-date-guard="allow">
        Preview
      </button>
      <button id="x" type="button" class="btn-close" (click)="tagged = tagged + 1">x</button>
      <button id="clear" type="button" data-date-guard="clear" (click)="clear()">
        Effacer les filtres
      </button>
    </div>
  `,
})
class HostComponent {
  day = '';
  other = '';
  saved: string[] = [];
  applied = 0;
  cancelled = 0;
  saves = 0;
  opened = 0;
  tagged = 0;
  cleared = 0;
  clear(): void {
    this.cleared++;
    this.other = '';
  }
}

/** The shared guard: a draft the field refuses blocks every committing button, whatever the handler reads. */
describe('date submit guard (#1667 review)', () => {
  let fixture: ComponentFixture<HostComponent>;
  let el: HTMLElement;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [HostComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    el = fixture.nativeElement;
  });

  async function type(id: string, text: string): Promise<void> {
    const input = el.querySelector<HTMLInputElement>(`#${id}`)!;
    input.value = text;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
  }

  it('refuses a form submit while the draft is impossible, then lets a valid day through', async () => {
    await type('d', '14/12/2026');
    await type('d', '31/02/2027');
    expect(invalidDateInputs(el).map((i) => i.id)).toEqual(['d']);
    el.querySelector<HTMLButtonElement>('#save')!.click();
    expect(fixture.componentInstance.saved).toEqual([]);
    expect(el.querySelector('#d')?.getAttribute('aria-invalid')).toBe('true');
    await type('d', '15/12/2026');
    el.querySelector<HTMLButtonElement>('#save')!.click();
    expect(fixture.componentInstance.saved).toEqual(['2026-12-15']);
  });

  it('refuses a primary click handler next to an invalid draft, never a cancel', async () => {
    await type('e', '31/0');
    el.querySelector<HTMLButtonElement>('#apply')!.click();
    expect(fixture.componentInstance.applied).toBe(0);
    el.querySelector<HTMLButtonElement>('#cancel')!.click();
    expect(fixture.componentInstance.cancelled).toBe(1);
    await type('e', '');
    el.querySelector<HTMLButtonElement>('#apply')!.click();
    expect(fixture.componentInstance.applied).toBe(1);
  });

  it('default-deny: a save of any shape (secondary, type-less) is refused; dismissals and tagged buttons still work', async () => {
    await type('e', '31/02/2027');
    const host = fixture.componentInstance;
    el.querySelector<HTMLButtonElement>('#save2')!.click();
    el.querySelector<HTMLButtonElement>('#untyped')!.click();
    expect(host.saves).toBe(0);
    el.querySelector<HTMLButtonElement>('#tagged')!.click();
    el.querySelector<HTMLButtonElement>('#x')!.click();
    el.querySelector<HTMLButtonElement>('#cancel')!.click();
    expect(host.tagged).toBe(2);
    expect(host.cancelled).toBe(1);
    await type('e', '');
    el.querySelector<HTMLButtonElement>('#save2')!.click();
    expect(host.saves).toBe(1);
  });

  it('a button outside every form, dialog and marked region is never held by a field elsewhere', async () => {
    await type('e', '31/02/2027');
    el.querySelector<HTMLButtonElement>('#open')!.click();
    expect(fixture.componentInstance.opened).toBe(1);
  });

  it('QA R101-12: a clear-filters button is never refused, and empties the refused draft with its message', async () => {
    // The refused draft never reached the model (still ''), so resetting the model alone would
    // leave the text and its message on screen.
    await type('e', '31/02/2027');
    el.querySelector<HTMLButtonElement>('#apply')!.click();
    expect(fixture.componentInstance.applied).toBe(0);
    const field = el.querySelector<HTMLInputElement>('#e')!;
    expect(field.getAttribute('aria-invalid')).toBe('true');
    el.querySelector<HTMLButtonElement>('#clear')!.click();
    fixture.detectChanges();
    await fixture.whenStable();
    expect(fixture.componentInstance.cleared).toBe(1);
    expect(fixture.componentInstance.other).toBe('');
    expect(field.value).toBe('');
    expect(field.hasAttribute('aria-invalid')).toBeFalse();
    expect(el.querySelector('#region .invalid-field-msg')).toBeNull();
    el.querySelector<HTMLButtonElement>('#apply')!.click();
    expect(fixture.componentInstance.applied).toBe(1);
  });

  it('an empty field is not an invalid one', () => {
    expect(invalidDateInputs(el)).toEqual([]);
  });
});
