// r100 (R100-1) guard: no time is displayed in the BROWSER's zone.
//
// The doctor dashboard's inbox widget showed an alert at 20:15 instead of 01:15 and « Dernière
// actualisation » in New York time, after PR1/T3 had moved every other page to the hospital's zone.
// The class: a `toLocale*String` / `Intl.DateTimeFormat` / `formatDate` with no zone, or the clock
// read with `getHours()`, on a server time. Use the `dateTime` pipe, `displayDate`,
// `inHospitalZone({...})` (shared/hospital-clock.ts) or `hospitalClock()`.
//
// A site that formats a CALENDAR day built at local midnight (a week header, « 3 novembre »), a
// wall time with no instant behind it, or a number is not a display of an instant: it is listed
// below with why. Templates are covered by check-display-dates (no raw `| date`).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';
import { browserZoneFindings } from './browser-zone-scan.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** `file#rule` -> why this site is not an instant read in the browser's zone. */
const ALLOWED = new Map([
  [
    'appointments/calendar/appointment-calendar.component.ts#clock-part',
    'toIsoTime of a slot the user picked on the calendar grid: a wall time, no instant',
  ],
  [
    'clinical-rules/rule-version.pipe.ts#formatDate',
    'a rule version label made of a calendar date (yyyy-MM-dd) with no clock',
  ],
  [
    'dashboard/dashboard.ts#toLocale',
    'formatApptTime: an appointment HH:mm wall time put on a throwaway Date; no instant',
  ],
  [
    'scheduling/scheduling.ts#toLocale',
    'calendar days of a week grid (built at local midnight from yyyy-MM-dd) and weekday names',
  ],
  [
    'staff/staff-detail.ts#toLocale',
    'calendar days of a week grid (local midnight) and shift dates; createdAt goes through inHospitalZone',
  ],
  [
    'shared/date-utils.ts#clock-part',
    'nowLocalDatetime / local-to-input helpers: they fill a datetime-local input with the reader entry, wall time',
  ],
  [
    'shared/i18n/app-locale.ts#toLocale',
    'formatClockTime of an HH:mm wall time on a throwaway Date, and number formatting (no date)',
  ],
  [
    'patient-portal/my-appointments/my-appointments.component.ts#intl-format',
    'the pre-check-in opening day: a local calendar day, not a server instant',
  ],
  [
    'services/patient-portal.service.ts#intl-format',
    'an HH:mm wall time on a throwaway Date (2000-01-01); no instant',
  ],
]);

function scanAll() {
  const found = [];
  for (const file of walk(appDir, ['.ts']).filter((f) => !f.endsWith('.spec.ts'))) {
    const rel = relative(appDir, file).replaceAll('\\', '/');
    for (const hit of browserZoneFindings(readFileSync(file, 'utf8')))
      found.push({ ...hit, file: rel, key: `${rel}#${hit.rule}` });
  }
  return found;
}

test('the scan catches each browser-zone shape', () => {
  const rules = (src) => browserZoneFindings(src).map((h) => h.rule);
  assert.deepEqual(rules('d.toLocaleTimeString(locale, { hour: "2-digit" })'), ['toLocale']);
  assert.deepEqual(rules('new Date().toLocaleString()'), ['toLocale']);
  assert.deepEqual(rules('const h = new Date().getHours();'), ['clock-part']);
  assert.deepEqual(rules('new Intl.DateTimeFormat(locale, { dateStyle: "long" })'), [
    'intl-format',
  ]);
  assert.deepEqual(
    rules("import { formatDate } from '@angular/common';\nformatDate(v, 'short', locale);"),
    ['formatDate'],
  );
});

test('the scan accepts a call that names the hospital zone, and ignores comments', () => {
  assert.deepEqual(browserZoneFindings('d.toLocaleTimeString(locale, inHospitalZone({}))'), []);
  assert.deepEqual(
    browserZoneFindings("new Intl.DateTimeFormat('en', { timeZone: displayTimeZone() })"),
    [],
  );
  assert.deepEqual(browserZoneFindings('// never d.getHours() here\n/* x.toLocaleString() */'), []);
  assert.deepEqual(browserZoneFindings('formatDate(date) { return date; }'), []);
});

test('no component, service or helper displays a time in the browser zone', () => {
  const unlisted = scanAll().filter((h) => !ALLOWED.has(h.key));
  assert.deepEqual(
    unlisted.map((h) => `${h.file}:${h.line} ${h.text} (${h.rule})`),
    [],
    'use the dateTime pipe, displayDate, inHospitalZone() or hospitalClock(); or list a calendar/wall-time site in ALLOWED with why',
  );
});

test('every allow-list entry still matches a site (no stale reasons)', () => {
  const keys = new Set(scanAll().map((h) => h.key));
  assert.deepEqual(
    [...ALLOWED.keys()].filter((k) => !keys.has(k)),
    [],
  );
});
