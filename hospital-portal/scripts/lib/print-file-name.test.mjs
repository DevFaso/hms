// A printable PDF whose tab the browser blocks (Safari, once the document has
// arrived) is saved instead (services/print-label.service.ts printPdf →
// shared/download-file.ts openBlob). It was saved as "etiquette.pdf" whatever
// it was: a prescription printed from the prescriptions page or the pharmacy
// routing page landed in the downloads as a label. Every call names what it
// prints (printFileName: "ordonnance-1a2b3c4d.pdf", never a patient's name).
//
// Review of #1729: the last two unnamed callers (the ordonnance and the
// wristband) are named; the name is also what the offer shows, so two labels of
// one order are told apart. No allowlist.
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { componentSources } from './component-sources.mjs';

const ALLOWED = new Set([]);

/** The `printPdf(…)` calls of a source that pass the request alone: their lines. */
export function unnamedPrintCalls(text) {
  const out = [];
  for (const m of text.matchAll(
    /\.printPdf\(((?:[^()]|\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\))*)\)/g,
  )) {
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
  assert.deepEqual(offenders, [], "pass printFileName('…', id) as printPdf's second argument");
  assert.deepEqual(
    [...ALLOWED].filter((f) => !allowedHit.has(f)),
    [],
    'named now: remove from ALLOWED',
  );
});

test('self-test: a call with the request alone is found, a named one is not', () => {
  assert.deepEqual(unnamedPrintCalls('x.printPdf(this.svc.read(p.id));'), [1]);
  assert.deepEqual(
    unnamedPrintCalls("x.printPdf(this.svc.read(p.id), printFileName('ordonnance', p.id));"),
    [],
  );
  assert.deepEqual(
    unnamedPrintCalls(
      "x.printPdf(\n  this.svc.read(id).pipe(filter(() => ok(a))),\n  printFileName('ordonnance', id),\n);",
    ),
    [],
  );
  assert.deepEqual(unnamedPrintCalls('a;\nthis.printService.printPdf(\n  req$,\n);'), [2]);
});
