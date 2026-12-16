// QA Low 2026-12-16: the « Consultations » list (/encounters) also showed inpatient stays. GET
// /encounters has no type filter: it answers every encounter of the hospital, the admissions'
// stays (`AdmissionStayEncounterService`, type INPATIENT, `admissionId` set) included.
//
// Rule: a screen that reads the hospital's encounters (`encounterService.list(…)` without a
// `patientId`) leaves stays out through `isInpatientStay` (services/encounter.service.ts), or is
// listed below with why a stay belongs on it. The triage queues of the dashboard and the nurse
// station tested only `encounterType === 'INPATIENT'`, missing a stay of another type that carries
// its admission (`admissionId`); they share the helper now. A per-patient read (`{ patientId }`) is an encounter
// picker for one patient's orders, where the stay is a valid choice.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';
import { balanced } from './js-scan.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/**
 * Hospital-wide reads where a stay is meant to appear, each with why. None today: the two triage
 * queues (dashboard walk-ins, nurse station) are outpatient arrivals and leave stays out too.
 */
const STAYS_BELONG = new Map();

/** The hospital-wide `encounterService.list(…)` calls of one source (no `patientId` in the arguments). */
export function hospitalWideReads(source) {
  const out = [];
  for (const m of source.matchAll(/\bencounterService\s*\.list\(/g)) {
    const open = m.index + m[0].length - 1;
    const args = balanced(source, open);
    if (!/\bpatientId\b/.test(args)) out.push(source.slice(0, m.index).split('\n').length);
  }
  return out;
}

test('the scan tells a hospital-wide read from a per-patient one', () => {
  assert.deepEqual(
    hospitalWideReads('this.encounterService.list(hospitalId ? { hospitalId } : undefined)'),
    [1],
  );
  assert.deepEqual(hospitalWideReads('this.encounterService.list({ patientId, hospitalId })'), []);
});

test('a hospital-wide encounter list leaves inpatient stays out', () => {
  const problems = [];
  for (const file of walk(appDir, ['.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    const rel = relative(appDir, file).replaceAll('\\', '/');
    const source = readFileSync(file, 'utf8');
    const reads = hospitalWideReads(source);
    if (reads.length === 0 || STAYS_BELONG.has(rel)) continue;
    if (!/\bisInpatientStay\(/.test(source)) {
      problems.push(
        `${rel}:${reads.join(',')}: reads GET /encounters and keeps the stays (isInpatientStay)`,
      );
    }
  }
  assert.deepEqual(problems, []);
});
