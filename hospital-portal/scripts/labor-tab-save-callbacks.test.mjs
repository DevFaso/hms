import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * Review of #1802: on the labour tab a save or a read for patient A must never touch what the clinician
 * sees or types for patient B. A save that ended after another record was opened emptied nothing of A's
 * draft (so A's observations could be sent for B), named A's alerts and newborns under B, and painted
 * A's refusal on B's form.
 *
 * The rule is held by the source, so the next callback cannot forget it:
 *  - every write goes through `beginSave`, and BOTH of its callbacks are `settle('saved' | 'failed', …)`,
 *    which runs the body only while the record the save was sent from is still the one open;
 *  - every read of a patient's data checks `isShown` before it writes what it read;
 *  - the saving flag is set nowhere but in `beginSave` and `resetDrafts`.
 * A call that is none of these is listed in OPENING_READS with its reason.
 */
const file = join(
  fileURLToPath(new URL('.', import.meta.url)),
  '..',
  'src',
  'app',
  'maternity',
  'labor-tab.ts',
);
const source = readFileSync(file, 'utf8').replace(/\r\n/g, '\n');

/** Reads that belong to no patient on screen, with the reason. */
const OPENING_READS = new Map([
  ['activeEpisodes', 'the ward list: every woman in labour at this hospital, not one record'],
  ['getById', 'opens a record from the ward list: its answer is what selects the patient'],
  ['directory', 'the hospitals a labour can be transferred to: the same for every patient'],
]);
/** Reads of one patient's data: each checks the patient is still the one shown. */
const PATIENT_READS = new Set(['leftInLabour', 'episodes', 'entries', 'delivery']);

/** The index after the parenthesis that closes the one opened at `open`. */
function closing(text, open) {
  let depth = 0;
  for (let i = open; i < text.length; i++) {
    if (text[i] === '(') depth++;
    else if (text[i] === ')' && --depth === 0) return i + 1;
  }
  throw new Error('unbalanced parentheses');
}

/** Every `.subscribe(` of the file: the service method it follows, the callbacks, the line. */
function subscriptions(text) {
  const found = [];
  const call = /\.subscribe\(/g;
  let m;
  while ((m = call.exec(text))) {
    const before = text.slice(Math.max(0, m.index - 900), m.index);
    const services = [...before.matchAll(/this\.\w+Service\s*\.\s*(\w+)\(/g)];
    found.push({
      method: services.length ? services[services.length - 1][1] : null,
      body: text.slice(m.index, closing(text, m.index + '.subscribe'.length)),
      before,
      line: text.slice(0, m.index).split('\n').length,
    });
  }
  return found;
}

/** The name of the method that encloses `index` (two-space class member indentation). */
function enclosingMethod(text, index) {
  const members = [
    ...text.slice(0, index).matchAll(/\n {2}(?:private |protected |readonly )*(\w+)\([^\n]*\{\n/g),
  ];
  return members.length ? members[members.length - 1][1] : null;
}

function problems(text) {
  const out = [];
  for (const sub of subscriptions(text)) {
    const where = `labor-tab.ts:${sub.line} (${sub.method ?? 'unknown call'})`;
    if (sub.method && OPENING_READS.has(sub.method)) continue;
    if (sub.method && PATIENT_READS.has(sub.method)) {
      if (!sub.body.includes('this.isShown(')) {
        out.push(`${where}: a read of a patient's data writes it without checking isShown`);
      }
      continue;
    }
    // Anything else is a write.
    if (!/const settle = this\.beginSave\(patient\.id\);/.test(sub.before)) {
      out.push(`${where}: a save does not start with beginSave`);
    }
    if (!/\bnext:\s*\([^)]*\)\s*=>\s*settle\(\s*'saved',/.test(sub.body)) {
      out.push(`${where}: the success callback is not settle('saved', …)`);
    }
    if (!/\berror:\s*\([^)]*\)\s*=>\s*settle\(\s*'failed',/.test(sub.body)) {
      out.push(`${where}: the error callback is not settle('failed', …)`);
    }
  }
  const flag = /this\.saving\.set\(/g;
  let m;
  while ((m = flag.exec(text))) {
    const method = enclosingMethod(text, m.index);
    if (method !== 'beginSave' && method !== 'resetDrafts') {
      const line = text.slice(0, m.index).split('\n').length;
      out.push(
        `labor-tab.ts:${line}: the saving flag is set in ${method}, outside beginSave and resetDrafts`,
      );
    }
  }
  return out;
}

test('labour tab: every save settles through beginSave, every patient read checks isShown', () => {
  assert.deepEqual(problems(source), []);
});

test('labour tab: the scan sees the five saves, the patient reads and the opening reads', () => {
  const methods = subscriptions(source).map((s) => s.method);
  for (const save of [
    'startEpisode',
    'addEntry',
    'recordDelivery',
    'transfer',
    'arrivalWithoutHandover',
  ]) {
    assert.equal(methods.filter((name) => name === save).length, 1, save);
  }
  for (const read of PATIENT_READS) assert.ok(methods.includes(read), read);
  for (const read of OPENING_READS.keys()) assert.ok(methods.includes(read), read);
  assert.ok(!methods.includes(null), 'every subscribe follows a service call the scan can name');
});

test('labour tab: the scan refuses a callback that skips the helper', () => {
  const direct = source.replace(
    /next: \(entry\) =>\n\s*settle\('saved', \(\) => \{/,
    'next: (entry) => {\n this.saving.set(false); (() => {',
  );
  assert.notEqual(direct, source);
  const found = problems(direct).join('\n');
  assert.match(found, /addEntry\): the success callback is not settle\('saved'/);
  assert.match(found, /the saving flag is set in submitEntry/);

  const bareError = source.replace(
    /error: \(err: unknown\) =>\n\s*settle\('failed', \(\) => \{/,
    'error: (err: unknown) => {{',
  );
  assert.notEqual(bareError, source);
  assert.match(problems(bareError).join('\n'), /the error callback is not settle\('failed'/);

  const unguardedRead = source.replaceAll('if (!this.isShown(patientId)) return;\n', '');
  assert.notEqual(unguardedRead, source);
  assert.match(problems(unguardedRead).join('\n'), /episodes\): a read of a patient's data/);
});
