import { test } from 'node:test';
import assert from 'node:assert/strict';
import { checkDisplayDates, rawDateFindings, reservedDateOwner } from '../check-display-dates.mjs';
test('r94 shared display dates cover all non-reserved templates, including inline templates', () => {
  assert.equal(checkDisplayDates(), true);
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
  assert.equal(reservedDateOwner('src/app/billing/cash-session/cash-session.component.html'), true);
});
