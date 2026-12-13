/**
 * Test helpers for the quantity fields of the witness picker. A test cannot type "1e" into a number
 * field: the browser clears a value set by script. What a keyboard leaves behind is an empty value with
 * `validity.badInput`, which these reproduce on the real input element.
 */

/** What the browser reports for "1e" typed in a number field: an empty value, and `badInput`. */
export function typeNotANumber(field: HTMLInputElement): void {
  field.value = '';
  Object.defineProperty(field, 'validity', { configurable: true, value: { badInput: true } });
  field.dispatchEvent(new Event('input'));
}

export function typeNumber(field: HTMLInputElement, value: string): void {
  Object.defineProperty(field, 'validity', { configurable: true, value: { badInput: false } });
  field.value = value;
  field.dispatchEvent(new Event('input'));
}
