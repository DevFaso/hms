/** Guard a pair of rendered inline labels or actions against running together in text. */
export function expectReadableSeparator(before: Element | null, after: Element | null): void {
  expect(before).withContext('first label or action is rendered').not.toBeNull();
  expect(after).withContext('second label or action is rendered').not.toBeNull();
  if (!before || !after) return;
  const range = document.createRange();
  range.setStartAfter(before);
  range.setEndBefore(after);
  expect(range.toString()).withContext('rendered items have a separator').toMatch(/\s/);
}
