// QA D4195 (r81, r82): one way of writing a date across the pharmacy screens.
//
// Dispensing, the checkout, stock and the register wrote « 27 nov. 2026 » while the claims list, the
// renewals and the stock movement lines wrote « 28/11/2026 », sometimes in the same panel. The pharmacy
// screens use the locale's medium date (`date: 'mediumDate'`, or the `dateTime` pipe for a date and a
// time); never the short numeric date. This reads every template and component of the pharmacy and
// prescription screens for the short forms:
//
// - rule `pipe`: `| date: 'short'` or `| date: 'shortDate'`, or a numeric pattern (`dd/MM`, `d/M`);
// - rule `intl`: `dateStyle: 'short'` in component code.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');
const rel = (file) => relative(appDir, file).split('\\').join('/');
const SCREENS = ['pharmacy', 'prescriptions'];

/** The short-date shapes of one template or component source. */
export function shortDatesIn(source) {
  const out = [];
  for (const m of source.matchAll(/\|\s*date\s*:\s*'([^']*)'/g)) {
    if (m[1] === 'short' || m[1] === 'shortDate' || /d{1,2}\/M{1,2}/.test(m[1]))
      out.push(`pipe:${m[1]}`);
  }
  for (const m of source.matchAll(/\bdateStyle\s*:\s*'short'/g))
    out.push(`intl:${m[0].replace(/\s+/g, '')}`);
  return out;
}

test('the rule sees each short form, and not the medium ones', () => {
  assert.deepEqual(shortDatesIn("{{ a | date: 'shortDate' }} {{ b | date: 'short' }}"), [
    'pipe:shortDate',
    'pipe:short',
  ]);
  assert.deepEqual(shortDatesIn("{{ a | date: 'dd/MM/yyyy' }}"), ['pipe:dd/MM/yyyy']);
  assert.deepEqual(shortDatesIn("new Intl.DateTimeFormat(l, { dateStyle: 'short' })"), [
    "intl:dateStyle:'short'",
  ]);
  assert.deepEqual(
    shortDatesIn("{{ a | date: 'mediumDate' }} {{ b | date: 'shortTime' }} {{ c | dateTime }}"),
    [],
  );
});

test('the pharmacy and prescription screens write no short numeric date', () => {
  const found = [];
  for (const dir of SCREENS) {
    for (const file of walk(join(appDir, dir), ['.html', '.ts'])) {
      if (file.endsWith('.spec.ts')) continue;
      for (const hit of shortDatesIn(readFileSync(file, 'utf8')))
        found.push(`${rel(file)}: ${hit}`);
    }
  }
  assert.deepEqual(found, [], `short dates on a pharmacy screen:\n${found.join('\n')}`);
});
