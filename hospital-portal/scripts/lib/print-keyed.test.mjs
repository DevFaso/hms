// Review of #1729 (gpt-6.2-astra, confirmed): the offer to save a PDF whose tab
// the browser blocked held one document, replaced only when the NEXT one
// arrived, and did not say which it was. With specimen A's label offered, a
// clinician who asked for specimen B's label of the same order saw the same
// « Télécharger le PDF » while B loaded, and saved A's label: another tube's.
//
// Class: a printed or offered PDF that is not keyed to the request it answers.
//
// Rule: a PDF is opened or offered only through PrintLabelService.printPdf, or
// BlockedPdfService.begin() → open(…, ticket) in the same file. begin() lets the
// previous offer go when the next document is asked for, and open() drops an
// answer whose ticket is not the latest. The offer names the file
// (blocked-pdf-offer.component.ts).
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { componentSources } from './component-sources.mjs';

const KEEPERS = new Set([
  'src/app/shared/blocked-pdf/blocked-pdf.service.ts',
  'src/app/services/print-label.service.ts',
]);

/** Comments blanked, line breaks kept, so a commented-out call is not code. */
function code(text) {
  return text.replace(/\/\*[\s\S]*?\*\/|\/\/[^\n]*/g, (c) => c.replace(/[^\n]/g, ' '));
}

const lineAt = (text, index) => text.slice(0, index).split('\n').length;

/**
 * The places a source opens or offers a PDF without keying it: an `openForPrint(`
 * call (the unkeyed API, removed), or an injected BlockedPdfService's `.open(`
 * in a file that never calls its `.begin(`. `[{ line, what }]`.
 */
export function unkeyedOpenings(text) {
  const src = code(text);
  const out = [];
  for (const m of src.matchAll(/\.openForPrint\s*\(/g)) {
    out.push({ line: lineAt(src, m.index), what: 'openForPrint (unkeyed)' });
  }
  const field = /([\w$]+)\s*=\s*inject\(\s*BlockedPdfService\b/.exec(src)?.[1];
  if (field) {
    const begins = new RegExp(`\\b${field}\\s*\\.\\s*begin\\s*\\(`).test(src);
    for (const m of src.matchAll(new RegExp(`\\b${field}\\s*\\.\\s*open\\s*\\(`, 'g'))) {
      if (!begins)
        out.push({ line: lineAt(src, m.index), what: 'BlockedPdfService.open without begin()' });
    }
  }
  return out;
}

test('every PDF opened or offered is keyed to the request it answers', () => {
  const offenders = [];
  for (const { file, text } of componentSources()) {
    if (KEEPERS.has(file)) continue;
    for (const { line, what } of unkeyedOpenings(text)) offenders.push(`${file}:${line} ${what}`);
  }
  assert.deepEqual(
    offenders,
    [],
    'open a PDF with PrintLabelService.printPdf(request, printFileName(…)), or BlockedPdfService.begin() then open(blob, name, ticket)',
  );
});

test('the keepers key it: begin() lets the offer go, open() drops a superseded answer, the offer names it', () => {
  const sources = new Map(componentSources().map((s) => [s.file, s.text]));
  const service = code(sources.get('src/app/shared/blocked-pdf/blocked-pdf.service.ts') ?? '');
  assert.match(
    service,
    /begin\(\): number \{\s*this\.blocked\.set\(null\);\s*return \+\+this\.ticket;/,
  );
  assert.match(
    service,
    /open\(blob: Blob, filename: string, ticket: number\): boolean \{\s*if \(ticket !== this\.ticket\) return false;/,
  );
  const print = code(sources.get('src/app/services/print-label.service.ts') ?? '');
  assert.match(
    print,
    /const ticket = this\.pdf\.begin\(\);\s*return request\.pipe\(tap\(\(blob\) => this\.pdf\.open\(blob, filename, ticket\)\)\);/,
  );
  assert.doesNotMatch(print, /openForPrint/);
  const offer = sources.get('src/app/shared/blocked-pdf/blocked-pdf-offer.component.ts') ?? '';
  assert.match(offer, /'BLOCKED_PDF\.DOCUMENT' \| translate: \{ name: blocked\.filename \}/);
});

test('self-test: unkeyed openings are found; keyed ones and comments are not', () => {
  assert.deepEqual(
    unkeyedOpenings('this.printService.openForPrint(blob, name);').map((h) => h.what),
    ['openForPrint (unkeyed)'],
  );
  const unkeyed = `class C {
  private readonly pdf = inject(BlockedPdfService);
  show(blob: Blob) { this.pdf.open(blob, 'x.pdf', 1); }
}`;
  assert.deepEqual(
    unkeyedOpenings(unkeyed).map((h) => h.line),
    [3],
  );
  const keyed = `class C {
  private readonly pdf = inject(BlockedPdfService);
  show(blob: Blob) { const t = this.pdf.begin(); this.pdf.open(blob, 'x.pdf', t); }
}`;
  assert.deepEqual(unkeyedOpenings(keyed), []);
  assert.deepEqual(unkeyedOpenings('// this.printService.openForPrint(blob);'), []);
});
