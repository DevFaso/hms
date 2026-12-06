import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const fr = JSON.parse(
  readFileSync(new URL('../../src/assets/i18n/fr.json', import.meta.url), 'utf8'),
);
test('r94: shared administration concepts keep one French display label', () => {
  assert.equal(fr.NAV.ORDER_SETS, fr.ORDER_SETS.ADMIN_TITLE);
  assert.equal(fr.NAV.COST_CHARGEBACK, fr.COST_PANEL.TITLE);
  assert.equal(fr.BEDS.WORKSPACE, fr.BED_BOARD.WORKSPACE);
  assert.equal(fr.DASHBOARD.ROLE.HOSPITAL_ADMIN, fr.PORTAL.ENUM.ROLE.HOSPITAL_ADMIN);
  const bad = [];
  function visit(object, path = '') {
    for (const [key, value] of Object.entries(object)) {
      if (value && typeof value === 'object') visit(value, `${path}${key}.`);
      else if (/dossier médical informatisé|^Module de facturation$/i.test(value))
        bad.push(`${path}${key}`);
    }
  }
  visit(fr);
  assert.deepEqual(bad, []);
});

test('collection chart exposes every existing point with its date and amount', () => {
  const html = readFileSync(
    new URL('../../src/app/dashboard/dashboard.html', import.meta.url),
    'utf8',
  );
  const details = html.match(/<details class="collection-values"[\s\S]*?<\/details>/)?.[0];
  assert.ok(details);
  assert.match(details, /@for \(point of paymentTrend\(\); track point.date\)/);
  assert.match(details, /point.amount \| cfa/);
  assert.match(details, /point.date \| dayMonth: undefined : true/);
});
