import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, resolve, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * QA r117 (dev, 1440 px): the prescriptions list showed « Paracétamo / l 500 mg » and the
 * admissions list « Modéré / e ». A lone « l » before a strength reads as a 1.
 *
 * Cause: `overflow-wrap: anywhere` on a table cell. It lets the browser count a column as
 * narrow as one letter, so a column can be given less than its longest word although the list
 * has the room, and the word is cut. `word-break: break-all` does the same, everywhere.
 *
 * Rule: the text of a table cell wraps at its spaces (and after a hyphen or a slash). A rule
 * whose selector names a `td` or a `th`, and the mixins of shared/styles/_desktop-fit.scss, use
 * `overflow-wrap: break-word` at most (it cuts a word only when the word alone is wider than
 * its column). The one exception is a cell that holds a single token with no place to wrap (a
 * reference, a number): it says so on the line above the declaration with a comment that
 * starts `word-break-excused:` and gives the reason.
 *
 * Cells that already broke this rule when the guard was written are pinned below, to be
 * given back their whole words page by page: the list only shrinks (a stale pin fails) and
 * nothing new may join it.
 */
const src = resolve(dirname(fileURLToPath(import.meta.url)), '../src');

function scssFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    return entry.isDirectory() ? scssFiles(path) : entry.name.endsWith('.scss') ? [path] : [];
  });
}

const CUTS_WORDS = /^(?:overflow-wrap:\s*anywhere|word-break:\s*break-all)\b/;
const NAMES_A_CELL = /(?:^|[\s>+~,(&])t[dh](?![\w-])/;
const CELL_MIXIN = /@mixin\s+absorb/;

/**
 * The declarations of `scss` that cut words in a table cell, as `<selector> { <declaration> }`.
 * Nested rules are followed: the selector is the whole chain down to the declaration.
 */
export function cellWordCuts(scss) {
  const found = [];
  const stack = [];
  let buffer = '';
  let excused = false;
  const text = scss.replaceAll('\r\n', '\n');
  for (let i = 0; i < text.length; i++) {
    const char = text[i];
    const block = char === '/' && text[i + 1] === '*';
    const line = char === '/' && text[i + 1] === '/' && text[i - 1] !== ':';
    if (block || line) {
      const end = block ? text.indexOf('*/', i + 2) + 2 : text.indexOf('\n', i);
      const stop = end < (block ? 2 : 0) ? text.length : end;
      if (/word-break-excused:\s*\S/.test(text.slice(i, stop))) excused = true;
      i = stop - 1;
      continue;
    }
    if (char === '{') {
      stack.push(buffer.trim().replace(/\s+/g, ' '));
      buffer = '';
      excused = false;
    } else if (char === '}') {
      stack.pop();
      buffer = '';
      excused = false;
    } else if (char === ';') {
      const declaration = buffer.trim().replace(/\s+/g, ' ');
      buffer = '';
      const selector = stack.join(' ');
      const cell = NAMES_A_CELL.test(selector) || CELL_MIXIN.test(selector);
      if (CUTS_WORDS.test(declaration) && cell && !excused) {
        found.push(`${selector} { ${declaration} }`);
      }
      excused = false;
    } else {
      buffer += char;
    }
  }
  return found;
}

test('the guard sees a cell that cuts words, follows nesting, and accepts an excused token', () => {
  assert.equal(cellWordCuts('.list td { overflow-wrap: anywhere; }').length, 1);
  assert.equal(cellWordCuts('.list { tbody td.name { word-break: break-all; } }').length, 1);
  assert.equal(
    cellWordCuts('.list {\n  th,\n  td {\n    overflow-wrap: anywhere;\n  }\n}').length,
    1,
  );
  assert.equal(cellWordCuts('@mixin absorb($floor) { overflow-wrap: anywhere; }').length, 1);
  assert.equal(
    cellWordCuts('table > tbody > tr > td:nth-child(2) { overflow-wrap: anywhere; }').length,
    1,
  );
  // At most `break-word`; and a rule that names no cell is not this guard's business.
  assert.deepEqual(cellWordCuts('.list td { overflow-wrap: break-word; }'), []);
  assert.deepEqual(cellWordCuts('.note { overflow-wrap: anywhere; }'), []);
  assert.deepEqual(cellWordCuts('.std-box { overflow-wrap: anywhere; }'), []);
  assert.deepEqual(cellWordCuts('// td { overflow-wrap: anywhere; }\n.a { color: red; }'), []);
  // The excuse sits on the line above the declaration and gives a reason.
  assert.deepEqual(
    cellWordCuts(
      'td.ref {\n  // word-break-excused: a reference is one token.\n  overflow-wrap: anywhere;\n}',
    ),
    [],
  );
  assert.equal(
    cellWordCuts('td.ref {\n  // word-break-excused:\n  overflow-wrap: anywhere;\n}').length,
    1,
  );
  // An excuse covers the next declaration only.
  assert.equal(
    cellWordCuts(
      'td.ref {\n  // word-break-excused: one token.\n  color: red;\n  overflow-wrap: anywhere;\n}',
    ).length,
    1,
  );
});

/** `<file>: <selector> { <declaration> }`, as the guard found them when it was written. */
const KNOWN = new Set([
  'app/billing/payer-shares/payer-shares-list.component.scss: .share-acts th, td { overflow-wrap: anywhere }',
  'app/lab/lab-results/lab-results.scss: .data-table @include desktop-fit.compact td.order-code { overflow-wrap: anywhere }',
  'app/lab/lab-staff-list/lab-staff-list.scss: .staff-table td:nth-child(2) { overflow-wrap: anywhere }',
  'app/micro/microbiology.scss: .data-table td:nth-child(4), td:nth-child(5), td:last-child { overflow-wrap: anywhere }',
  'app/patients/patient-list.scss: .data-table td.patient-name .name-stack { overflow-wrap: anywhere }',
  'app/pharmacy/controlled-register.scss: .register-table th, td { overflow-wrap: anywhere }',
  // A medicine's name, in the pharmacist's queue: the next one to give back its whole words
  // (its widths are guarded by e2e/layout-overflow.spec.ts, to be re-measured with the change).
  'app/pharmacy/dispensing.scss: .queue-table td.medication-cell { overflow-wrap: anywhere }',
  'app/pharmacy/medication-catalog-approvals.scss: .version-table th, td { overflow-wrap: anywhere }',
  'app/staff/staff-list.scss: .staff-table th, td { overflow-wrap: anywhere }',
  'app/super-admin-key-ring/key-ring.scss: table th, td { overflow-wrap: anywhere }',
  'styles.scss: :where(td, th) :where(.cell-secondary, .cell-sub) { overflow-wrap: anywhere }',
  // Card mode (a phone): a cell is a line of a card there, not a column, so no column can be
  // given less than its longest word; a word is cut only when it is wider than the card.
  'styles.scss: @mixin card-mode($sel) > :is(tbody, tfoot) > tr > :is(td, th):not([hidden]) { overflow-wrap: anywhere }',
  'styles.scss: @mixin card-mode($sel) > :is(tbody, tfoot) > tr > :is(td, th) :not(.material-symbols-outlined, .material-icons, .id-nowrap) { overflow-wrap: anywhere }',
]);

test('no table cell cuts a word to make room (overflow-wrap: anywhere, word-break: break-all)', () => {
  const offenders = [];
  for (const file of scssFiles(src)) {
    const name = relative(src, file).replaceAll('\\', '/');
    for (const cut of cellWordCuts(readFileSync(file, 'utf8'))) {
      offenders.push(`${name}: ${cut.replace(/;? \}$/, ' }')}`);
    }
  }
  const pinned = (line) => KNOWN.has(line);
  const fresh = offenders.filter((line) => !pinned(line));
  assert.deepEqual(
    fresh,
    [],
    `a table cell wraps at its spaces (overflow-wrap: break-word at most); a single token says \`// word-break-excused: <reason>\` on the line above:\n${fresh.join('\n')}`,
  );
  const stale = [...KNOWN].filter((line) => !offenders.includes(line));
  assert.deepEqual(stale, [], `fixed: remove from KNOWN:\n${stale.join('\n')}`);
});

test('the lists that give way wrap at spaces: the shared mixin never cuts a word', () => {
  const shared = readFileSync(resolve(src, 'app/shared/styles/_desktop-fit.scss'), 'utf8');
  const absorb = /@mixin absorb\(\$floor\)\s*\{[\s\S]*?\n\}/.exec(shared)?.[0] ?? '';
  assert.match(absorb, /overflow-wrap: break-word;/);
  assert.doesNotMatch(absorb, /anywhere|break-all/);
});
