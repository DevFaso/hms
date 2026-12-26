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
 * call (the unkeyed API, removed), or a direct `.open(` / `.begin(` on an injected
 * BlockedPdfService. Review of #1743 (gpt-6.2-astra): a `.begin()` anywhere in the
 * file used to satisfy every `.open()` in it, so a ticket taken when the answer
 * arrived passed; only the keepers touch the ticket now, and a page asks through
 * PrintLabelService (printPdf, or reserve() for a print of several requests).
 * `[{ line, what }]`.
 */
export function unkeyedOpenings(text) {
  const src = code(text);
  const out = [];
  for (const m of src.matchAll(/\.openForPrint\s*\(/g)) {
    out.push({ line: lineAt(src, m.index), what: 'openForPrint (unkeyed)' });
  }
  const field = /([\w$]+)\s*=\s*inject\(\s*BlockedPdfService\b/.exec(src)?.[1];
  if (field) {
    for (const m of src.matchAll(new RegExp(`\\b${field}\\s*\\.\\s*(open|begin)\\s*\\(`, 'g'))) {
      out.push({
        line: lineAt(src, m.index),
        what: `BlockedPdfService.${m[1]} outside PrintLabelService`,
      });
    }
  }
  return out;
}

/** Callbacks that run when an answer arrives: a ticket taken in one is taken too late. */
const ANSWER_CALLS = new Set([
  'subscribe',
  'tap',
  'map',
  'switchMap',
  'mergeMap',
  'concatMap',
  'exhaustMap',
  'then',
  'finalize',
]);

/**
 * The `.reserve(` calls of a source made inside an answer's callback (`subscribe(`,
 * `tap(`, `switchMap(`, …) rather than at the click: `[{ line, inside }]`. The
 * enclosing calls are tracked by parenthesis depth, with the name before each `(`.
 */
export function lateReservations(text) {
  const src = code(text);
  const out = [];
  const stack = [];
  for (let i = 0; i < src.length; i++) {
    const c = src[i];
    if (c === '(') {
      const name = /([\w$]+)\s*$/.exec(src.slice(Math.max(0, i - 40), i))?.[1] ?? '';
      stack.push(name);
      if (name === 'reserve' && /\.\s*reserve\s*$/.test(src.slice(Math.max(0, i - 40), i))) {
        const inside = stack.slice(0, -1).filter((n) => ANSWER_CALLS.has(n));
        if (inside.length) out.push({ line: lineAt(src, i), inside: inside.at(-1) });
      }
    } else if (c === ')') {
      stack.pop();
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
    'open a PDF with PrintLabelService.printPdf(request, printFileName(…)); a print of several requests takes PrintLabelService.reserve() at the click and gives it to printPdf',
  );
  const late = [];
  for (const { file, text } of componentSources()) {
    if (file.endsWith('.spec.ts')) continue;
    for (const { line, inside } of lateReservations(text))
      late.push(`${file}:${line} (in ${inside})`);
  }
  assert.deepEqual(late, [], 'take the ticket at the click, never when an answer arrives');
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
    // Review of #1745: a ticket spent since it was reserved asks for nothing.
    /const taken = ticket \?\? this\.reserve\(\);\s*if \(!this\.pdf\.isCurrent\(taken\.value\)\) return EMPTY;\s*return request\.pipe\(tap\(\(blob\) => this\.pdf\.open\(blob, filename, taken\.value\)\)\);/,
  );
  // Review of #1745: a change of page, patient, order or hospital, or the end of the session,
  // spends every ticket already taken, a reserved one included.
  assert.match(
    service,
    /private letGo\(\): void \{\s*this\.blocked\.set\(null\);\s*this\.ticket\+\+;/,
  );
  assert.match(
    service,
    /identityEnded\$\?\.subscribe\(\(\) => \{\s*this\.ended = true;\s*this\.letGo\(\);/,
  );
  assert.match(service, /contextChanged\$\.subscribe\(\(\) => this\.letGo\(\)\)/);
  assert.doesNotMatch(print, /openForPrint/);
  const offer = sources.get('src/app/shared/blocked-pdf/blocked-pdf-offer.component.ts') ?? '';
  assert.match(offer, /'BLOCKED_PDF\.DOCUMENT' \| translate: \{ name: blocked\.filename \}/);
  // Review of #1743: the button saves the offer it was drawn for, only while it is current.
  assert.match(offer, /\(click\)="pdf\.download\(blocked\)"/);
  assert.match(
    service,
    /download\(offer: BlockedPdf\): void \{\s*const pdf = this\.blocked\(\);\s*if \(!pdf \|\| pdf !== offer\) return;/,
  );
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
  // Review of #1743: a begin() in the same file no longer makes an open() keyed: a page never
  // touches the ticket itself.
  const sameFile = `class C {
  private readonly pdf = inject(BlockedPdfService);
  show(blob: Blob) { const t = this.pdf.begin(); this.pdf.open(blob, 'x.pdf', t); }
}`;
  assert.deepEqual(
    unkeyedOpenings(sameFile).map((h) => h.what),
    [
      'BlockedPdfService.begin outside PrintLabelService',
      'BlockedPdfService.open outside PrintLabelService',
    ],
  );
  assert.deepEqual(unkeyedOpenings('this.printService.printPdf(req$, name);'), []);
  assert.deepEqual(unkeyedOpenings('// this.printService.openForPrint(blob);'), []);
});

test('self-test: a ticket taken when the answer arrives is found; one taken at the click is not', () => {
  const late = `class C {
  print() {
    this.svc.record(id).subscribe({ next: () => { const t = this.printService.reserve(); this.copy(t); } });
    this.svc.record(id).pipe(tap(() => this.printService.reserve())).subscribe();
  }
}`;
  assert.deepEqual(
    lateReservations(late).map((h) => [h.line, h.inside]),
    [
      [3, 'subscribe'],
      [4, 'tap'],
    ],
  );
  const atClick = `class C {
  print() {
    const ticket = this.printService.reserve();
    this.svc.record(id).subscribe({ next: () => this.copy(ticket) });
  }
}`;
  assert.deepEqual(lateReservations(atClick), []);
  assert.deepEqual(lateReservations('// x.subscribe(() => this.printService.reserve());'), []);
});
