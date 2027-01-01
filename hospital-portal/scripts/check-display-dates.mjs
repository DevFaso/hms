import { readFileSync } from 'node:fs';
import { relative } from 'node:path';

import { PORTAL_DIR, SRC_DIR, loadTemplates } from './lib/template-gate.mjs';
import { walk } from './lib/walk.mjs';

// r96 (PR1/T3): no screen is exempt any more. The raw `| date` pipe reads an instant in the
// BROWSER's zone; the shared `dateTime` pipe reads it in the hospital's.
export const reservedDateOwner = () => false;
export function rawDateFindings(text) {
  return [...text.matchAll(/\|\s*date\s*(?=:|[})])/g)].map((m) => m.index);
}

// QA r129 B-02: French writes the first of a month "1er"; `Intl` and Angular's `formatDate` write
// "1 janv. 2027". A date with a spelled month (`month: 'short' | 'long'`, a medium/long/full
// `dateStyle`, Angular's `formatDate`) is written inside `frenchFirst(...)` (shared/i18n/app-locale.ts).
const SPELLED_MONTH =
  /\bmonth\s*:\s*['"](?:short|long)['"]|\bdateStyle\s*:\s*['"](?:medium|long|full)['"]/g;
const ANGULAR_FORMAT_DATE = /(?<![.\w])formatDate\(/g;
const IMPORTS_ANGULAR_FORMAT_DATE =
  /import\s*\{[^}]*\bformatDate\b[^}]*\}\s*from\s*'@angular\/common'/;
/** The `dateTime` pipe owns `formatDate` and adds the ordinal itself, for its spelled styles only. */
export const SPELLED_DATE_OWNERS = new Set(['src/app/shared/pipes/date-time.pipe.ts']);

/** The [start, end) ranges of the arguments of every `frenchFirst(` call. */
function frenchFirstRanges(text) {
  const ranges = [];
  for (const m of text.matchAll(/\bfrenchFirst\(/g)) {
    let depth = 1;
    let i = m.index + m[0].length;
    for (; i < text.length && depth > 0; i++) {
      if (text[i] === '(') depth++;
      else if (text[i] === ')') depth--;
    }
    ranges.push([m.index, i]);
  }
  return ranges;
}

/** 1-based lines of a spelled date written outside `frenchFirst(...)`. */
export function spelledDateFindings(text) {
  const ranges = frenchFirstRanges(text);
  const patterns = IMPORTS_ANGULAR_FORMAT_DATE.test(text)
    ? [SPELLED_MONTH, ANGULAR_FORMAT_DATE]
    : [SPELLED_MONTH];
  const lines = [];
  for (const re of patterns) {
    for (const m of text.matchAll(re)) {
      if (!ranges.some(([from, to]) => m.index >= from && m.index < to)) {
        lines.push(text.slice(0, m.index).split('\n').length);
      }
    }
  }
  return lines.sort((a, b) => a - b);
}

export function checkSpelledDates() {
  let ok = true;
  for (const file of walk(SRC_DIR, ['.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    const rel = relative(PORTAL_DIR, file).replaceAll('\\', '/');
    if (SPELLED_DATE_OWNERS.has(rel)) continue;
    for (const line of spelledDateFindings(readFileSync(file, 'utf8'))) {
      console.error(
        `${rel}:${line}: a date with a spelled month goes through frenchFirst(...) (« 1er janv. », QA r129 B-02)`,
      );
      ok = false;
    }
  }
  return ok;
}

export function checkDisplayDates(ctx = {}) {
  const bad = (ctx.templates ?? loadTemplates()).filter(
    (t) => !reservedDateOwner(t.rel) && rawDateFindings(t.text).length,
  );
  for (const t of bad)
    console.error(
      `${t.rel}: use the shared dateTime pipe (hospital time zone), not the raw date pipe`,
    );
  return checkSpelledDates() && bad.length === 0;
}
