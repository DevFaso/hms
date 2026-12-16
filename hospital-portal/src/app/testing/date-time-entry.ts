import { ComponentFixture } from '@angular/core/testing';

/**
 * QA R101-06: the date-and-time pair (`<app-date-time-field id="x">`) and the time field
 * (`<input id="x" appTimeField>`) as a reader fills them: the day typed `jj/mm/aaaa` in `#x`, the
 * time typed `HH:mm` in `#x-time` (or in `#x` for a time field). What the form then sends must be
 * byte for byte what it sent from the native input holding the same `yyyy-MM-ddTHH:mm` / `HH:mm`.
 */

/** The page's model reaches the pair, then the pair's halves reach their fields: NgModel writes asynchronously at each level. */
async function settle(fixture: ComponentFixture<unknown>): Promise<void> {
  for (let i = 0; i < 4; i++) {
    fixture.detectChanges();
    await fixture.whenStable();
  }
  fixture.detectChanges();
}

function typeInto(input: HTMLInputElement, text: string): void {
  input.value = text;
  input.dispatchEvent(new Event('input'));
}

/** Types `value` (`yyyy-MM-ddTHH:mm[:ss]`) into the pair whose date field has `id`. */
export async function enterDateTime(
  fixture: ComponentFixture<unknown>,
  id: string,
  value: string,
): Promise<void> {
  const el = fixture.nativeElement as HTMLElement;
  const day = el.querySelector<HTMLInputElement>(`#${CSS.escape(id)}`);
  const time = el.querySelector<HTMLInputElement>(`#${CSS.escape(id)}-time`);
  if (!day || !time) throw new Error(`no date-time pair with id ${id}`);
  const [d, t] = value.split('T');
  const [y, m, dd] = d.split('-');
  typeInto(day, `${dd}/${m}/${y}`);
  await settle(fixture);
  typeInto(time, t);
  await settle(fixture);
}

/** Types `value` (`HH:mm`) into the time field `#id`. */
export async function enterTime(
  fixture: ComponentFixture<unknown>,
  id: string,
  value: string,
): Promise<void> {
  const el = fixture.nativeElement as HTMLElement;
  const input = el.querySelector<HTMLInputElement>(`#${CSS.escape(id)}`);
  if (!input || !input.hasAttribute('data-time-field'))
    throw new Error(`no time field with id ${id}`);
  typeInto(input, value);
  await settle(fixture);
}
