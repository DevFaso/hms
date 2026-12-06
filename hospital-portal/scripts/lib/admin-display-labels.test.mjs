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
