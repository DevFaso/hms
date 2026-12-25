// QA r118 (M-4) guard: every surface that starts a visit asks the one rule.
//
// A walk-in nobody had triaged could be examined, given a signed note and a
// prescription, yet no surface offered « Démarrer »: each one compared the
// status with WAITING_FOR_PHYSICIAN in its own words, so the visit could be
// neither started nor ended and stayed unbilled. The server starts a visit
// whose patient is here and not yet seen, triaged or not
// (EncounterServiceImpl.startEncounter, EncounterStatus.WAITING_FOR_CARE).
//
// Every component that sends the start request therefore:
//   - offers it on `isStartableVisit` (core/encounter-start), never on a
//     status literal of its own;
//   - sends it through `UntriagedStartService.start`, which asks the clinician
//     to confirm a start that skips the triage.
// A sender that leaves both to another component is listed with its reason; a
// listed file that no longer sends the request fails too.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const appDir = join(here, '..', '..', 'src', 'app');

/** Senders whose offer and confirmation are another component's, and whose. */
const DELEGATED = {
  'dashboard/dashboard.ts':
    'sends the start the doctor worklist asked for: dashboard/doctor-worklist/doctor-worklist.ts offers and confirms it',
};

/** The service that owns the request itself. */
const REQUEST_OWNER = 'services/encounter.service.ts';

function sourcesIn(dir) {
  const found = [];
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) found.push(...sourcesIn(path));
    else if (name.endsWith('.ts') && !name.endsWith('.spec.ts')) found.push(path);
  }
  return found;
}

const senders = sourcesIn(appDir)
  .map((path) => ({
    file: relative(appDir, path).replaceAll('\\', '/'),
    text: readFileSync(path, 'utf8'),
  }))
  .filter(({ file, text }) => file !== REQUEST_OWNER && /\.startEncounter\(/.test(text));

test('the start request has senders to guard', () => {
  assert.ok(senders.length >= 3, `found ${senders.map((s) => s.file).join(', ')}`);
});

test('every surface that starts a visit offers it on the one rule and confirms a start without triage', () => {
  const problems = [];
  for (const { file, text } of senders) {
    if (DELEGATED[file]) continue;
    if (!/\bisStartableVisit\(/.test(text)) {
      problems.push(`${file}: offers the start without isStartableVisit (core/encounter-start)`);
    }
    if (!/\buntriagedStart\.start\(/.test(text)) {
      problems.push(`${file}: sends the start without UntriagedStartService.start`);
    }
  }
  assert.deepEqual(problems, []);
});

test('the doctor worklist, whose start the dashboard sends, asks the rule and confirms', () => {
  const worklist = readFileSync(
    join(appDir, 'dashboard', 'doctor-worklist', 'doctor-worklist.ts'),
    'utf8',
  );
  assert.match(worklist, /\bisStartableVisit\(/);
  assert.match(worklist, /\buntriagedStart\.start\(/);
});

test('review of #1838: the question before an untriaged start claims nothing about what was recorded', () => {
  // The visit's status says triage was not COMPLETED. Vital signs and an urgency level may already
  // be on the chart (a nurse who started the triage), so the sentence must not say there are none.
  const claim =
    /\bno (vital|urgency|triage has been recorded)|ni constantes|ni nivel|aucun triage n|ningún triaje/i;
  for (const lang of ['en', 'fr', 'es']) {
    const file = join(here, '..', '..', 'src', 'assets', 'i18n', `${lang}.json`);
    const message = JSON.parse(readFileSync(file, 'utf8')).ENCOUNTERS.START_UNTRIAGED_MESSAGE;
    assert.ok(message, `${lang}: ENCOUNTERS.START_UNTRIAGED_MESSAGE is missing`);
    assert.doesNotMatch(message, claim, `${lang}: claims nothing was recorded`);
  }
});

test('a delegated sender still sends the request', () => {
  const sending = new Set(senders.map((s) => s.file));
  for (const file of Object.keys(DELEGATED)) {
    assert.ok(sending.has(file), `${file} no longer sends the start: remove it from DELEGATED`);
  }
});
