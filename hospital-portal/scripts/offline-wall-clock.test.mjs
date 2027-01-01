// Offline phase 1: a waiting set of vital signs is dated by its age, and the age is
// only as good as the device's clock. Every reading of that clock by the offline
// capture goes through src/app/offline/offline-clock.ts: an age is trusted only from
// the page that saw the capture, read from its steady clock, while that clock has run
// uninterrupted (no reload, no sleep, no time of day moved forward or back).
//
// This test fails for a new place that reads the clock on its own: an age or an
// elapsed time computed there would be believed without that watch.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

const OFFLINE = 'src/app/offline';
const CLOCK_MODULE = 'offline-clock.ts';
/** A reading of the device's clocks. */
const CLOCK_READS = [
  /\bDate\.now\s*\(/,
  /\bnew Date\s*\(\s*\)/,
  /\bperformance\.(now|timeOrigin)\b/,
];

/** The source with its comments removed: a sentence about the clock is not a reading of it. */
function code(path) {
  return readFileSync(path, 'utf8')
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/(^|[^:])\/\/.*$/gm, '$1');
}

function offlineSources() {
  return readdirSync(OFFLINE)
    .filter((name) => name.endsWith('.ts') && !name.endsWith('.spec.ts'))
    .sort();
}

test('the offline capture reads the clock in one module only', () => {
  const sources = offlineSources();
  assert.ok(sources.includes(CLOCK_MODULE), 'the clock module is where it is expected');
  assert.ok(sources.length > 3, 'the offline sources were found');
  for (const name of sources.filter((source) => source !== CLOCK_MODULE)) {
    const text = code(join(OFFLINE, name));
    for (const read of CLOCK_READS) {
      assert.doesNotMatch(text, read, `${name} reads the device clock itself (${read})`);
    }
  }
});

test('the clock module judges the wall clock against real time, in both directions', () => {
  const text = code(join(OFFLINE, CLOCK_MODULE));
  assert.match(text, /\bDate\.now\s*\(/);
  assert.match(text, /\bperformance\.now\s*\(/);
  // A one-sided comparison is how a clock moved forward went unseen.
  assert.match(text, /Math\.abs\(\s*byWall\s*-\s*really\s*\)\s*>\s*CLOCK_TOLERANCE_MS/);
});

test('a trusted age is read from the steady clock alone', () => {
  const text = code(join(OFFLINE, CLOCK_MODULE));
  const body = text.slice(text.indexOf('trustedAgeSeconds('), text.indexOf('estimatedAgeSeconds('));
  assert.ok(body.length > 50, 'the trusted age was found');
  assert.match(body, /this\.clocks\.steady\(\)/);
  // A difference of two times of day is how a clock set back read as « age zero ».
  assert.doesNotMatch(body, /wall\b/);
  assert.doesNotMatch(body, /capturedAt/);
});

test('nothing outside the clock module computes an age, or trusts a stored time', () => {
  for (const name of offlineSources().filter((source) => source !== CLOCK_MODULE)) {
    // The order of the line (oldest first) compares two times of capture: not an age.
    const text = code(join(OFFLINE, name)).replaceAll('a.capturedAt - b.capturedAt', '');
    assert.doesNotMatch(text, /-\s*[\w.]*capturedAt\b/, `${name} subtracts a time of capture`);
    assert.doesNotMatch(text, /\bseenAt\b/, `${name} keeps a time last seen`);
  }
});

test('the nurse station takes the time of a capture from the offline capture', () => {
  const text = code('src/app/nurse-station/nurse-station.ts');
  assert.match(text, /const captured = this\.offlineQueue\.startCapture\(\);/);
  assert.doesNotMatch(text, /capturedAt\s*[:=]\s*Date\.now/);
});

test('the guard sees a reading of the clock, and not a comment about one', () => {
  const sample =
    'const a = 1; // Date.now() in a comment\n/* performance.now() */\nconst b = Date.now();';
  const stripped = sample.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|[^:])\/\/.*$/gm, '$1');
  assert.equal(CLOCK_READS.filter((read) => read.test(stripped)).length, 1);
  assert.equal(
    CLOCK_READS.some((read) => read.test(stripped.replace('Date.now()', '0'))),
    false,
  );
});

// A set is sent, and written, only for the session that asked. Everything in the queue is
// awaited (the device's storage, the encryption, the browser's locks), and the session can
// change during any of those waits: the request would then go out under another account's
// name. So each sending and each writing of a set is the very next statement after a check
// of the session, with nothing awaited in between. Deletions and the mark of an uncertain
// time carry nobody's name and are not held to this.
test('every sending and writing of a set follows a check of the session, with no wait between', () => {
  const lines = code(join(OFFLINE, 'offline-vitals-queue.service.ts'))
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line !== '');
  const acts = /\bthis\.send\(|\bthis\.store\.put\(|\bthis\.store\.putIfPresent\(/;
  const check = /this\.stillOf\(session, generation\)|this\.keys\.current\(\) !== session/;
  const sites = lines.flatMap((line, index) => (acts.test(line) ? [index] : []));
  // The sending, the first writing of a set, and its rewriting.
  assert.equal(sites.length, 3, 'the sending and the two writings were found');
  for (const index of sites) {
    assert.match(lines[index - 1], check, `no check of the session right before: ${lines[index]}`);
    assert.match(lines[index - 1], /^if \(.*\) (return|throw)\b/, 'the check stops the act');
  }
});
