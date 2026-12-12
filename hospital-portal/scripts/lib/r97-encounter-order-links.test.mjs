// QA r97 (R97-05): the visit's detail links to the prescription, lab and imaging order forms with
// `?new=1&patientId=…&encounterId=…`. An order screen that opens its form from `?new=1` and ignored
// `encounterId` would attach the order to another visit (its default: the latest open one, or none).
//
// 1. Every screen that opens a form from `?new=1` and lets the order be linked to a visit reads the
//    requested visit through `takeRequestedEncounter` (shared/encounter-option-label.ts).
// 2. Every path the visit's detail links to is one of those screens.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');
const rel = (file) => relative(appDir, file).replaceAll('\\', '/');

/** Whether a screen opens a form from `?new=1`. */
export function opensFromNewLink(source) {
  return /\.get\('new'\)/.test(source);
}

/** Whether a screen that opens from `?new=1` honours the visit the link names. */
export function honoursRequestedEncounter(source) {
  return /\.get\('encounterId'\)/.test(source) && /\btakeRequestedEncounter\(/.test(source);
}

function screens() {
  return walk(appDir, ['.ts'])
    .filter((file) => !file.endsWith('.spec.ts'))
    .map((file) => ({ file: rel(file), source: readFileSync(file, 'utf8') }))
    .filter(({ source }) => opensFromNewLink(source));
}

test('R97-05: every order form opened from ?new=1 is opened on the visit the link names', () => {
  const found = screens();
  assert.ok(
    found.length >= 3,
    `the prescription, lab and imaging screens must be read, saw ${found.length}`,
  );
  const offenders = found
    .filter(({ source }) => /encounterId/.test(source))
    .filter(({ source }) => !honoursRequestedEncounter(source))
    .map(({ file }) => file);
  assert.deepEqual(
    offenders,
    [],
    'read ?encounterId= and choose it through takeRequestedEncounter (shared/encounter-option-label)',
  );
});

test('R97-05: the visit detail links only to screens that honour the visit', () => {
  const summary = readFileSync(
    join(appDir, 'encounters', 'encounter-triage-summary', 'encounter-triage-summary.component.ts'),
    'utf8',
  );
  const paths = [...summary.matchAll(/path: '\/([a-z-]+)'/g)].map((m) => m[1]);
  assert.deepEqual(paths.sort(), ['imaging', 'lab', 'prescriptions']);
  assert.match(summary, /encounterId: e\.id/);
  assert.match(summary, /patientId: e\.patientId/);
  const honouring = new Set(
    screens()
      .filter(({ source }) => honoursRequestedEncounter(source))
      .map(({ file }) => file.split('/')[0]),
  );
  assert.deepEqual(
    paths.filter((path) => !honouring.has(path)),
    [],
  );
});

test('R97-05 guard: the scan sees a screen that drops the visit', () => {
  const dropping = `if (params.get('new') === '1') { this.openCreate(); this.form.encounterId = ''; }`;
  assert.equal(opensFromNewLink(dropping), true);
  assert.equal(honoursRequestedEncounter(dropping), false);
  const honouring = `this.requested = params.get('encounterId');
    const id = takeRequestedEncounter(this.requested, open);`;
  assert.equal(honoursRequestedEncounter(honouring), true);
});
