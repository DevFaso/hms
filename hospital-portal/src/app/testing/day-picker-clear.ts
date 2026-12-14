import { ComponentFixture } from '@angular/core/testing';

/**
 * QA R101-05: what a day picker that always holds a day (`[emptyDefault]`, the cash pages) does
 * when its box is emptied. Shared by the specs of every such page, so each proves the same thing:
 * emptied, the box STAYS empty while the reader is in it and nothing loads; a new day typed there
 * is that day, loaded once; left empty, the box takes today back, loaded once.
 */
interface DayPage {
  date: () => string;
  maxDate: string;
}

const pad = (n: number): string => String(n).padStart(2, '0');

/** Yesterday as the reader types it on a digit-only keypad (`13122026`) and as the model holds it. */
function yesterday(): { digits: string; iso: string; shown: string } {
  const d = new Date();
  d.setDate(d.getDate() - 1);
  const [day, month, year] = [pad(d.getDate()), pad(d.getMonth() + 1), String(d.getFullYear())];
  return {
    digits: `${day}${month}${year}`,
    iso: `${year}-${month}-${day}`,
    shown: `${day}/${month}/${year}`,
  };
}

/**
 * QA R101-18: the same for a picker of any page (`loads` counts its reads): emptied it reads
 * nothing; yesterday typed there is read exactly once; emptied again and left, exactly once more.
 * Returns yesterday (`yyyy-MM-dd`) for the page's own assertion on what was asked.
 */
export async function clearTypeThenLeaveEmpty(
  fixture: ComponentFixture<unknown>,
  input: HTMLInputElement,
  loads: () => number,
): Promise<string> {
  const page = fixture as ComponentFixture<DayPage>;
  await settle(page);
  expect(input.value).not.toBe('');
  const shown = input.value;
  const before = loads();
  await empty(page, input);
  expect(input.value).toBe('');
  expect(loads()).toBe(before);
  const target = yesterday();
  for (const digit of target.digits) await key(page, input, digit);
  expect(input.value).toBe(target.shown);
  expect(loads()).toBe(before + 1);
  await empty(page, input);
  expect(loads()).toBe(before + 1);
  input.dispatchEvent(new Event('blur'));
  await settle(page);
  expect(input.value).toBe(shown);
  expect(loads()).toBe(before + 2);
  return target.iso;
}

async function settle(fixture: ComponentFixture<DayPage>): Promise<void> {
  fixture.detectChanges();
  await fixture.whenStable();
  fixture.detectChanges();
  await fixture.whenStable();
}

async function empty(fixture: ComponentFixture<DayPage>, input: HTMLInputElement): Promise<void> {
  input.value = '';
  input.dispatchEvent(new InputEvent('input', { inputType: 'deleteContentBackward' }));
  await settle(fixture);
}

/** One keystroke at the end of the box, as a keypad sends it. */
async function key(
  fixture: ComponentFixture<DayPage>,
  input: HTMLInputElement,
  char: string,
): Promise<void> {
  input.value += char;
  input.setSelectionRange(input.value.length, input.value.length);
  input.dispatchEvent(new InputEvent('input', { inputType: 'insertText' }));
  await settle(fixture);
}

/** Empty the box, then type another day: the box holds that day alone, and it loads exactly once. */
export async function clearThenTypeADay(
  fixture: ComponentFixture<DayPage>,
  el: HTMLElement,
  selector: string,
  loads: jasmine.Spy,
): Promise<void> {
  await settle(fixture);
  const page = fixture.componentInstance;
  const input = el.querySelector<HTMLInputElement>(selector)!;
  expect(input.value).not.toBe('');
  const before = loads.calls.count();
  await empty(fixture, input);
  // Still in the box: nothing is written back, and nothing loads for a day nobody chose.
  expect(input.value).toBe('');
  expect(page.date()).toBe(page.maxDate);
  expect(loads.calls.count()).toBe(before);
  const target = yesterday();
  for (const digit of target.digits) {
    await key(fixture, input, digit);
    if (input.value !== target.shown) expect(loads.calls.count()).toBe(before);
  }
  expect(input.value).toBe(target.shown);
  expect(page.date()).toBe(target.iso);
  expect(loads.calls.count()).toBe(before + 1);
  expect(loads.calls.mostRecent().args[0]).toBe(target.iso);
}

/** Empty the box while it shows today, then leave it: today is back in the box, loaded once. */
export async function clearOnTodayThenLeave(
  fixture: ComponentFixture<DayPage>,
  el: HTMLElement,
  selector: string,
  loads: jasmine.Spy,
): Promise<void> {
  await settle(fixture);
  const page = fixture.componentInstance;
  const input = el.querySelector<HTMLInputElement>(selector)!;
  const shown = input.value;
  expect(shown).not.toBe('');
  const before = loads.calls.count();
  await empty(fixture, input);
  expect(input.value).toBe('');
  expect(loads.calls.count()).toBe(before);
  input.dispatchEvent(new Event('blur'));
  await settle(fixture);
  expect(page.date()).toBe(page.maxDate);
  expect(input.value).toBe(shown);
  // One clear is one load, not a second one from the box being rewritten.
  expect(loads.calls.count()).toBe(before + 1);
  expect(loads.calls.mostRecent().args[0]).toBe(page.maxDate);
}

/** Empty the box while it shows an earlier day, then leave it: back to today, loaded once. */
export async function clearEarlierDayThenLeave(
  fixture: ComponentFixture<DayPage>,
  el: HTMLElement,
  selector: string,
  loads: jasmine.Spy,
): Promise<void> {
  await settle(fixture);
  const page = fixture.componentInstance;
  const input = el.querySelector<HTMLInputElement>(selector)!;
  input.value = '28/10/2026';
  input.dispatchEvent(new Event('input'));
  await settle(fixture);
  expect(page.date()).toBe('2026-10-28');
  const before = loads.calls.count();
  await empty(fixture, input);
  expect(input.value).toBe('');
  expect(page.date()).toBe('2026-10-28');
  expect(loads.calls.count()).toBe(before);
  input.dispatchEvent(new Event('blur'));
  await settle(fixture);
  expect(page.date()).toBe(page.maxDate);
  expect(input.value).not.toBe('');
  expect(loads.calls.count()).toBe(before + 1);
  expect(loads.calls.mostRecent().args[0]).toBe(page.maxDate);
}
