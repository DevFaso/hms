import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * QA D4319 (r82): an icon-only button says what it does on hover too. « Réactiver » in the
 * staff list was a lone icon; a screen reader had its aria-label (the a11y-names gate),
 * a mouse user had nothing. Every `<button>` or `<a>` whose only content is a Material
 * icon carries a `title`.
 *
 * The staff, assignment and user lists are clean and must stay so. Elsewhere the existing
 * buttons are pinned per file in scripts/icon-button-title-baseline.json: a count may only
 * shrink. `node scripts/icon-button-title.test.mjs --write-baseline` rewrites the pins
 * (read the diff).
 */
const here = dirname(fileURLToPath(import.meta.url));
const app = resolve(here, '../src/app');
const baselinePath = resolve(here, 'icon-button-title-baseline.json');

const MUST_BE_CLEAN = [
  'staff/staff-list.html',
  'admin-assignments/admin-assignments.html',
  'users/user-list.html',
  'lab/lab-staff-list/lab-staff-list.html',
];

const ICON_ONLY =
  /<(button|a)\b((?:[^>"']|"[^"]*"|'[^']*')*)>\s*<span\b[^>]*class="[^"]*material-(?:symbols-outlined|icons)[^"]*"[^>]*>\s*[a-z_]+\s*<\/span\s*>\s*<\/\1>/g;
const HAS_TITLE = /(\[title\]|\btitle=|\[attr\.title\])/;

function htmlFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    return entry.isDirectory() ? htmlFiles(path) : entry.name.endsWith('.html') ? [path] : [];
  });
}

export function untitled(template) {
  return [...template.matchAll(ICON_ONLY)].filter((m) => !HAS_TITLE.test(m[2])).length;
}

function counts() {
  const out = {};
  for (const file of htmlFiles(app)) {
    const n = untitled(readFileSync(file, 'utf8'));
    if (n > 0) out[relative(app, file).split(/[\\/]/).join('/')] = n;
  }
  return Object.fromEntries(Object.entries(out).sort(([a], [b]) => a.localeCompare(b)));
}

if (process.argv.includes('--write-baseline')) {
  writeFileSync(baselinePath, `${JSON.stringify(counts(), null, 2)}\n`);
}

test('the guard sees an icon-only button with no title', () => {
  assert.equal(
    untitled(
      '<button type="button" [attr.aria-label]="x"><span class="material-symbols-outlined">edit</span></button>',
    ),
    1,
  );
  assert.equal(
    untitled(
      '<button type="button" [title]="x" [attr.aria-label]="x"><span class="material-symbols-outlined">edit</span></button>',
    ),
    0,
  );
});

test('the staff, assignment and user lists give every icon-only button a title', () => {
  const found = counts();
  assert.deepEqual(
    MUST_BE_CLEAN.filter((file) => found[file]),
    [],
  );
});

test('no other template gains an icon-only button without a title', () => {
  const baseline = JSON.parse(readFileSync(baselinePath, 'utf8'));
  const grown = Object.entries(counts())
    .filter(([file, n]) => n > (baseline[file] ?? 0))
    .map(([file, n]) => `${file}: ${n} (pinned ${baseline[file] ?? 0})`);
  assert.deepEqual(grown, []);
});
