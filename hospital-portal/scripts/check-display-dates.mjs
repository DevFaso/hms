import { loadTemplates } from './lib/template-gate.mjs';

// r94 plan: these actively owned screens are left to Claude. No other raw display pipes.
export const reservedDateOwner = (file) =>
  /src\/app\/(?:billing\/cash-|pharmacy\/counter-sale|patient-portal\/my-family-access\/|privacy-policy\/|legal\/|errors\/)/.test(
    file,
  );
export function rawDateFindings(text) {
  return [...text.matchAll(/\|\s*date\s*(?=:|[})])/g)].map((m) => m.index);
}
export function checkDisplayDates(ctx = {}) {
  const bad = (ctx.templates ?? loadTemplates()).filter(
    (t) => !reservedDateOwner(t.rel) && rawDateFindings(t.text).length,
  );
  for (const t of bad) console.error(`${t.rel}: use the shared dateTime display styles`);
  return bad.length === 0;
}
