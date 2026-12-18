// A printable PDF whose tab the browser blocks (Safari, once the document has
// arrived) is saved instead (services/print-label.service.ts openForPrint →
// shared/download-file.ts openBlob). It was saved as "etiquette.pdf" whatever
// it was: a prescription printed from the prescriptions page or the pharmacy
// routing page landed in the downloads as a label. Every call names what it
// prints (printFileName: "ordonnance-1a2b3c4d.pdf", never a patient's name).
//
// Allowlist: callers in files another open pull request is changing; they
// fall back to the neutral "document.pdf" until the follow-up names them.
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { componentSources } from './component-sources.mjs';

const ALLOWED = new Set([
  'src/app/prescriptions/prescriptions.ts',
  'src/app/patients/patient-detail.ts',
]);

/** The `openForPrint(…)` calls of a source that pass the blob alone: their lines. */
export function unnamedPrintCalls(text) {
  const out = [];
  for (const m of text.matchAll(/\.openForPrint\(([^()]*(?:\([^()]*\)[^()]*)*)\)/g)) {
    const args = m[1].trim();
    if (args === '' || !/,\s*\S/.test(args)) out.push(text.slice(0, m.index).split('\n').length);
  }
  return out;
}

test('every PDF opened for printing names what it is, for the browser that saves it instead', () => {
  const offenders = [];
  const allowedHit = new Set();
  for (const { file, text } of componentSources()) {
    if (file.endsWith('.spec.ts')) continue;
    for (const line of unnamedPrintCalls(text)) {
      if (ALLOWED.has(file)) allowedHit.add(file);
      else offenders.push(`${file}:${line}`);
    }
  }
  assert.deepEqual(offenders, [], "pass printFileName('…', id) as openForPrint's second argument");
  assert.deepEqual(
    [...ALLOWED].filter((f) => !allowedHit.has(f)),
    [],
    'named now: remove from ALLOWED',
  );
});

test('self-test: a call with the blob alone is found, a named one is not', () => {
  assert.deepEqual(unnamedPrintCalls('x.openForPrint(blob);'), [1]);
  assert.deepEqual(
    unnamedPrintCalls("x.openForPrint(blob, printFileName('ordonnance', p.id));"),
    [],
  );
  assert.deepEqual(unnamedPrintCalls('a;\nthis.printService.openForPrint(\n  blob,\n);'), [2]);
});
