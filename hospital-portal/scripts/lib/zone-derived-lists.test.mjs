// QA Low 2026-12-16 (« Médicaments en cours »): the active-medications summary filtered the
// chart review's medications ONCE, when they arrived, with `isActiveMedication`, which judges a
// treatment's end on the hospital's calendar (`displayTimeZone`). The hospital's zone answers
// after the chart (GET /me/hospital, ActingCapabilitiesService), so the summary kept the platform
// default's verdict. The patient portal's « Mes rendez-vous » split its lists the same way.
//
// Rule: a value read on the hospital's clock or calendar is derived in a `computed` (or read in
// the template), never inside a `.subscribe(…)` callback where it is computed once and stored. The
// scan looks for the zone readers below inside the arguments of a `.subscribe(` call.
//
// Partial guard: a reader reached through a component method called from the callback
// (`this.formatTime()`) is not followed; the dashboard's clock and greeting, set from ngOnInit and
// a one-minute interval, now also follow the zone through an effect (dashboard.ts).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';
import { balanced } from './js-scan.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** Calls whose answer depends on the hospital's zone (shared/hospital-clock.ts and its users). */
const ZONE_READER =
  /\b(isActiveMedication|hospitalDay|hospitalClock|displayTimeZone|inHospitalZone|hospitalDateTimeInput|isUpcomingAppointment|displayDate)\(/g;

/** Zone readers inside `.subscribe(…)` arguments: `[line, reader]`. */
export function zoneReadsInSubscribe(source) {
  const out = [];
  for (const m of source.matchAll(/\.subscribe\(/g)) {
    const open = m.index + m[0].length - 1;
    const args = balanced(source, open);
    for (const z of args.matchAll(ZONE_READER)) {
      out.push([source.slice(0, open + z.index).split('\n').length, z[1]]);
    }
  }
  return out;
}

test('the scan sees a zone reader in a callback and accepts a computed', () => {
  assert.deepEqual(
    zoneReadsInSubscribe(
      'x.subscribe({\n next: (all) => this.meds.set(all.filter((m) => isActiveMedication(m))),\n});',
    ),
    [[2, 'isActiveMedication']],
  );
  assert.deepEqual(
    zoneReadsInSubscribe(
      'readonly meds = computed(() => this.read().filter((m) => isActiveMedication(m)));\nx.subscribe({ next: (all) => this.read.set(all) });',
    ),
    [],
  );
});

test('no value read on the hospital clock is computed once inside a subscription', () => {
  const problems = [];
  for (const file of walk(appDir, ['.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    const rel = relative(appDir, file).replaceAll('\\', '/');
    for (const [line, reader] of zoneReadsInSubscribe(readFileSync(file, 'utf8'))) {
      problems.push(`${rel}:${line}: ${reader}() inside .subscribe(…) (derive it in a computed)`);
    }
  }
  assert.deepEqual(problems, []);
});
