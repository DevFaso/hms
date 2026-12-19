/**
 * Test helpers for number fields (shared/forms/number-entry.ts). A test cannot set "1e" as the value of a
 * number field: the browser clears a value set by script. What a keyboard leaves behind is an empty value
 * with `validity.badInput`. {@link typeNotANumber} and {@link typeNumber} reproduce it on the real input
 * element; {@link typeKeys} types through the browser's own editing path, a piece at a time, as a keyboard
 * does (the field must be in the document).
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

/**
 * Types each of `pieces` into `field` through the browser's editing path (focus, then `insertText`), the
 * first replacing what the field held; `after` runs after each piece (a test's `fixture.detectChanges()`,
 * the change detection a key press gets in the app). "1" then "e" leaves the field holding "1e", which is
 * not a number in any engine.
 */
export function typeKeys(
  field: HTMLInputElement,
  pieces: readonly string[],
  after?: () => void,
): void {
  field.focus();
  field.select();
  for (const piece of pieces) {
    field.ownerDocument.execCommand('insertText', false, piece);
    after?.();
  }
}
