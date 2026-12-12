import { loadTemplates } from './lib/template-gate.mjs';

// r96 (PR1/T3): no screen is exempt any more. The raw `| date` pipe reads an instant in the
// BROWSER's zone; the shared `dateTime` pipe reads it in the hospital's.
export const reservedDateOwner = () => false;
export function rawDateFindings(text) {
  return [...text.matchAll(/\|\s*date\s*(?=:|[})])/g)].map((m) => m.index);
}
export function checkDisplayDates(ctx = {}) {
  const bad = (ctx.templates ?? loadTemplates()).filter(
    (t) => !reservedDateOwner(t.rel) && rawDateFindings(t.text).length,
  );
  for (const t of bad)
    console.error(
      `${t.rel}: use the shared dateTime pipe (hospital time zone), not the raw date pipe`,
    );
  return bad.length === 0;
}
