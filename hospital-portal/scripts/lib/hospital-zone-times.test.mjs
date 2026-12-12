// r96 (PR1/T3): a time on screen is the hospital's, not the reader's. Prescriptions, bed-board
// admissions, "updated at", the patient tracker and the platform dashboard moved by five hours
// when the browser sat in New York. The shared `dateTime` pipe now reads every instant in the
// hospital's zone (shared/hospital-clock.ts); this guard keeps hand-made formatters on the same
// rule: `toLocale*String` and `Intl.DateTimeFormat` name a zone (`inHospitalZone(...)` or an
// explicit `timeZone`), or the file is listed below with why it formats no instant.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const app = resolve(fileURLToPath(new URL('../../src/app/', import.meta.url)));

function sources(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    if (entry.isDirectory()) return sources(path);
    return /\.(?:ts|html)$/.test(entry.name) && !entry.name.endsWith('.spec.ts') ? [path] : [];
  });
}

/** The text of the call opened at `open` (the index just after its "("), parentheses balanced. */
function callText(text, open) {
  let depth = 1;
  let i = open;
  while (i < text.length && depth > 0) {
    if ('([{'.includes(text[i])) depth += 1;
    else if (')]}'.includes(text[i])) depth -= 1;
    i += 1;
  }
  return text.slice(open, i);
}

const FORMATTER = /\.toLocale(?:Date|Time)?String\(|new Intl\.DateTimeFormat\(/g;

/** Formatter calls that name no zone. */
export function unzonedFormatters(text) {
  const found = [];
  for (const match of text.matchAll(FORMATTER)) {
    const call = callText(text, match.index + match[0].length);
    if (!/\binHospitalZone\(|\btimeZone\b/.test(call)) found.push(match.index);
  }
  return found;
}

/**
 * Files whose remaining formatters show no server instant, with the count allowed. A count only
 * goes down: a new formatter in one of these files fails like anywhere else.
 */
const NOT_AN_INSTANT = {
  // Calendar days built at local midnight (week headers, day cells, a leave's start and end).
  'scheduling/scheduling.ts': 6,
  'staff/staff-detail.ts': 5,
  // A clock time of day ("08:30") put on a sample date, and decimal numbers.
  'shared/i18n/app-locale.ts': 3,
  'dashboard/dashboard.ts': 1,
  'services/patient-portal.service.ts': 1,
  // A local calendar day computed in the browser (the day pre-check-in opens).
  'patient-portal/my-appointments/my-appointments.component.ts': 1,
  // A reporting window bound: a calendar date as the API sends it.
  'analytics/kpi-cards/kpi-cards.component.ts': 1,
};

test('the guard sees a formatter with no zone and accepts a zoned one', () => {
  assert.equal(unzonedFormatters('at.toLocaleTimeString(locale, { hour: "2-digit" })').length, 1);
  assert.equal(unzonedFormatters('at.toLocaleString(locale)').length, 1);
  assert.equal(
    unzonedFormatters('new Intl.DateTimeFormat(locale, { dateStyle: "long" })').length,
    1,
  );
  assert.equal(
    unzonedFormatters('at.toLocaleTimeString(locale, inHospitalZone({ hour: "2-digit" }))').length,
    0,
  );
  assert.equal(
    unzonedFormatters('new Intl.DateTimeFormat(locale, { month: "long", timeZone: "UTC" })').length,
    0,
  );
});

test('no hand-made formatter shows an instant in the browser zone', () => {
  const counts = {};
  for (const file of sources(app)) {
    const hits = unzonedFormatters(readFileSync(file, 'utf8')).length;
    if (hits) counts[relative(app, file).replaceAll('\\', '/')] = hits;
  }
  assert.deepEqual(
    counts,
    NOT_AN_INSTANT,
    'wrap the options in inHospitalZone(...) from shared/hospital-clock (or lower the count of a fixed file)',
  );
});

test('the shared date pipe reads the hospital zone by default', () => {
  const pipe = readFileSync(resolve(app, 'shared/pipes/date-time.pipe.ts'), 'utf8');
  assert.match(pipe, /readsInHospitalZone\(value\)\) \{\s*timezone = displayTimeZone\(\);/);
  assert.match(pipe, /pure: false/);
});
