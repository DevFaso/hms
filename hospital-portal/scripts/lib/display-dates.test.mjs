import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  checkDisplayDates,
  rawDateFindings,
  reservedDateOwner,
  spelledDateFindings,
} from '../check-display-dates.mjs';
test('r94/r96 shared display dates cover every template, including inline templates', () => {
  assert.equal(checkDisplayDates(), true);
});
// QA r129 B-02: « 1 janv. 2027 » on the insurer pages and « vendredi 1 janvier » on the dashboards.
test('guard rejects a spelled date written outside frenchFirst', () => {
  for (const value of [
    "d.toLocaleDateString(locale, { month: 'short', day: 'numeric' })",
    "new Intl.DateTimeFormat(locale, inHospitalZone({ dateStyle: 'medium' })).format(at)",
    "d.toLocaleDateString(tag, inHospitalZone({ weekday: 'long', month: 'long', day: 'numeric' }))",
    "const opts: Intl.DateTimeFormatOptions = { month: 'short', day: 'numeric' };",
    "import { formatDate } from '@angular/common';\nconst label = formatDate(day, 'mediumDate', locale);",
  ]) {
    assert.equal(spelledDateFindings(value).length, 1, value);
  }
  for (const value of [
    "frenchFirst(d.toLocaleDateString(locale, { month: 'short', day: 'numeric' }), locale)",
    "frenchFirst(\n  new Intl.DateTimeFormat(locale, inHospitalZone({ dateStyle: 'long' })).format(at),\n)",
    "import { formatDate } from '@angular/common';\nconst label = frenchFirst(formatDate(day, 'mediumDate', locale), locale);",
    // A numeric date, a weekday alone, a component's own formatDate method: no spelled month.
    "d.toLocaleDateString(locale, { day: 'numeric', month: 'numeric' })",
    "d.toLocaleDateString(locale, { weekday: 'short' })",
    'formatDate(iso: string): string { return this.formatDate(iso); }',
  ]) {
    assert.deepEqual(spelledDateFindings(value), [], value);
  }
});
test('guard rejects raw named, custom, dynamic and default date pipes', () => {
  for (const value of [
    "{{ d | date: 'short' }}",
    "{{ d | date: 'yyyy-MM-dd' }}",
    '{{ d | date: style }}',
    '{{ d | date }}',
  ]) {
    assert.equal(rawDateFindings(value).length, 1, value);
  }
  assert.equal(rawDateFindings("{{ d | dateTime: 'date' }}").length, 0);
  assert.equal(rawDateFindings('<input type="date" [value]="iso">').length, 0);
  assert.equal(reservedDateOwner('src/app/billing/billing.html'), false);
  // r96: the screens once reserved are held to the rule too.
  assert.equal(
    reservedDateOwner('src/app/billing/cash-session/cash-session.component.html'),
    false,
  );
});
