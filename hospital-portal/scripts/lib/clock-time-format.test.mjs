// QA Low 2026-12-16 (« Résultats à examiner »): a result's time read « 2:04 » on a French screen.
// The panel formatted it with `hour: 'numeric'`, which French and Spanish print without the leading
// zero; the dashboard's clock and schedule slots did the same. A clock time takes its hour options
// from ONE place, `clockTimeOptions(locale)` (shared/i18n/app-locale.ts): « 02:04 » in French and
// Spanish, « 2:04 AM » in English.
//
// Rule: no `.ts` or `.html` source of the portal (specs excluded) writes `hour: 'numeric'` but the
// helper itself. A date pipe pattern with a one-digit hour (`'H:mm'`, `'h:mm'`) is the same class.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');
const HELPER = 'shared/i18n/app-locale.ts';

const NUMERIC_HOUR = /\bhour\s*:\s*['"]numeric['"]/g;
const ONE_DIGIT_HOUR_PATTERN = /['"`][^'"`\n]*(?<![Hh])[Hh]:mm[^'"`\n]*['"`]/g;

export function unpaddedHours(source) {
  const lines = [];
  for (const re of [NUMERIC_HOUR, ONE_DIGIT_HOUR_PATTERN]) {
    for (const m of source.matchAll(re)) lines.push(source.slice(0, m.index).split('\n').length);
  }
  return lines.sort((a, b) => a - b);
}

test('the scan sees a one-digit hour and accepts the padded one', () => {
  assert.deepEqual(
    unpaddedHours("x.toLocaleTimeString(l, { hour: 'numeric', minute: '2-digit' })"),
    [1],
  );
  assert.deepEqual(unpaddedHours("{{ t | date: 'H:mm' }}"), [1]);
  assert.deepEqual(unpaddedHours("{{ t | date: 'HH:mm' }}"), []);
  assert.deepEqual(
    unpaddedHours('x.toLocaleTimeString(l, inHospitalZone(clockTimeOptions(l)))'),
    [],
  );
  assert.deepEqual(unpaddedHours("{ hour: '2-digit', minute: '2-digit' }"), []);
});

test('every clock time of the portal takes its hour from clockTimeOptions', () => {
  const problems = [];
  for (const file of walk(appDir, ['.ts', '.html'])) {
    if (file.endsWith('.spec.ts')) continue;
    const rel = relative(appDir, file).replaceAll('\\', '/');
    if (rel === HELPER) continue;
    for (const line of unpaddedHours(readFileSync(file, 'utf8'))) {
      problems.push(`${rel}:${line}: a one-digit hour (use clockTimeOptions(locale))`);
    }
  }
  assert.deepEqual(problems, []);
});
