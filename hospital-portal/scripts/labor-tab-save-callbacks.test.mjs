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
 *  - every write goes through `beginSave`, and BOTH of its callbacks are `settle(outcome, …)` (`'saved'`,
 *    or `'action-needed'` when the answer holds an urgent alert, and `'failed'`), which runs the body only
 *    while the record the save was sent from is still the one open and the tab still on screen;
 *  - every read of a patient's data checks, in its success AND its error callback, that it is still the
 *    LATEST read asked for before it writes what it read (`isCurrentRead`, or the open-stay read's own
 *    counter). `isShown` alone is not enough: it let through a read from the first opening of a patient
 *    opened again (A → B → A);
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
/** Reads of one patient's data, each with the check both of its callbacks make: still the latest read. */
const PATIENT_READS = new Map([
  ['leftInLabour', 'request !== this.stayLeftRequest'],
  ['episodes', 'this.isCurrentRead(read)'],
  ['entries', 'this.isCurrentRead(read)'],
  ['delivery', 'this.isCurrentRead(read)'],
]);

/** The text of the `next:` callback and of the `error:` callback of a subscribe body. */
function callbacks(body) {
  const error = body.search(/\n\s*error:/);
  return error < 0 ? [body] : [body.slice(0, error), body.slice(error)];
}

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
    ...text.slice(0, index).matchAll(/\n {2}(?:private |protected |readonly )*(\w+)\(/g),
  ];
  return members.length ? members[members.length - 1][1] : null;
}

function problems(text) {
  const out = [];
  for (const sub of subscriptions(text)) {
    const where = `labor-tab.ts:${sub.line} (${sub.method ?? 'unknown call'})`;
    if (sub.method && OPENING_READS.has(sub.method)) continue;
    if (sub.method && PATIENT_READS.has(sub.method)) {
      const check = PATIENT_READS.get(sub.method);
      const parts = callbacks(sub.body);
      if (parts.length !== 2 || !parts.every((part) => part.includes(check))) {
        out.push(
          `${where}: a read of a patient's data does not check it is the latest read in both callbacks`,
        );
      }
      continue;
    }
    // Anything else is a write.
    if (!/const settle = this\.beginSave\(patient\.id\);/.test(sub.before)) {
      out.push(`${where}: a save does not start with beginSave`);
    }
    // 'saved', or a choice between 'action-needed' and 'saved' made from the answer.
    const success = /\bnext:\s*\([^)]*\)\s*=>\s*settle\(([\s\S]*?),\s*\(\)\s*=>/.exec(sub.body);
    if (!success || !success[1].includes("'saved'") || success[1].includes("'failed'")) {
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

test('labour tab: every save settles through beginSave, every patient read checks it is the latest', () => {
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
  for (const read of PATIENT_READS.keys()) assert.ok(methods.includes(read), read);
  for (const read of OPENING_READS.keys()) assert.ok(methods.includes(read), read);
  assert.ok(!methods.includes(null), 'every subscribe follows a service call the scan can name');
});

test('labour tab: the scan refuses a callback that skips the helper or the latest-read check', () => {
  const direct = source.replace(
    /next: \(\) =>\s*settle\('saved', \(\) => \{/,
    'next: () => {\n this.saving.set(false); (() => {',
  );
  assert.notEqual(direct, source);
  const found = problems(direct).join('\n');
  assert.match(found, /startEpisode\): the success callback is not settle\('saved'/);
  assert.match(found, /the saving flag is set in submitStart/);

  const bareError = source.replace(
    /error: \(err: unknown\) =>\s*settle\('failed', \(\) => \{/,
    'error: (err: unknown) => {{',
  );
  assert.notEqual(bareError, source);
  assert.match(problems(bareError).join('\n'), /the error callback is not settle\('failed'/);

  // A read that only asks whether the patient is the one shown (the A → B → A hole).
  const shownOnly = source.replaceAll('this.isCurrentRead(read)', 'this.isShown(patientId)');
  assert.notEqual(shownOnly, source);
  const reads = problems(shownOnly).join('\n');
  for (const read of ['episodes', 'entries', 'delivery']) {
    assert.match(reads, new RegExp(`\\(${read}\\): a read of a patient's data`));
  }

  // The check dropped from the error callback alone.
  const errorUnchecked = source.replace(
    /error: \(\) => \{\s*if \(this\.isCurrentRead\(read\)\) this\.delivery\.set\(null\);\s*\}/,
    'error: () => this.delivery.set(null)',
  );
  assert.notEqual(errorUnchecked, source);
  assert.match(problems(errorUnchecked).join('\n'), /\(delivery\): a read of a patient's data/);
});
