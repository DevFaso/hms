import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import assert from 'node:assert/strict';

/**
 * QA DF-01: the labour board read « 80 bpm (10:30) » for a pulse charted five days earlier. An hour with no day
 * is read as today's. A time shown on a screen is the full `dateTime` (day and hour, always: a view left open
 * over midnight must not turn into yesterday's bare hour); the bare `dateTime: 'time'` stays only where the day
 * cannot be mistaken, each place listed here with the reason.
 */
const APP = fileURLToPath(new URL('../src/app', import.meta.url));

/** file -> how many bare times it may show, and why the day is not in doubt there. */
const DAY_IS_KNOWN = {
  // « Updated at », stamped by this screen a moment ago.
  'labour-board/labour-board.html': 3,
  'nurse-station/nurse-station.html': 1,
  'patient-tracker/patient-tracker.component.html': 1,
  // The date is written beside the time.
  'patients/chart-review/chart-review.component.html': 1,
  'slot-admin/slot-admin.html': 2,
  // A list of one day: today's sales, one cash session, one closing day.
  'pharmacy/counter-sale.html': 1,
  'billing/cash-session/cash-session.component.html': 1,
  'billing/cash-closing/cash-closing.component.ts': 1,
  // Minutes or hours ahead, inside a sentence: a code or a confirmation that expires, the end of a shift on call.
  'shared/patient-recipient-verification.component.ts': 1,
  'pharmacy/witness-confirm/witness-confirm.component.html': 1,
  'dashboard/dashboard.html': 1,
};

test('a time on a screen names its day unless the day is known', () => {
  const found = {};
  for (const entry of readdirSync(APP, { recursive: true })) {
    const file = String(entry).replaceAll('\\', '/');
    if (!/\.(html|ts)$/.test(file) || file.endsWith('.spec.ts')) continue;
    const count = readFileSync(join(APP, file), 'utf8').match(/dateTime:\s*'time'/g)?.length ?? 0;
    if (count) found[file] = count;
  }
  assert.deepEqual(found, DAY_IS_KNOWN);
});

test('the labour board never shows a charted value with a bare time', () => {
  const template = readFileSync(join(APP, 'labour-board/labour-board.html'), 'utf8');
  const values = template.slice(template.indexOf('class="labour-board-values"'));
  assert.ok(values.length > 0 && values.length < template.length);
  assert.doesNotMatch(values, /dateTime:/);
  assert.equal(values.match(/\| serverTime \| dateTime\b/g)?.length, 7);
});
