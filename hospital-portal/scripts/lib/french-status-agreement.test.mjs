import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { frenchStatusAgreementProblems, statusProperties } from './french-status-agreement.mjs';

const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');
const fr = JSON.parse(read('../../src/assets/i18n/fr.json'));
const policy = JSON.parse(read('../french-status-agreement.json'));
const server = Object.fromEntries(
  policy.families
    .filter((family) => family.server)
    .map(({ server }) => [
      server.file,
      statusProperties(read(`../../../hospital-core/src/main/resources/i18n/${server.file}`)),
    ]),
);

test('all declared status families and their actual server messages agree', () => {
  assert.deepEqual(frenchStatusAgreementProblems(fr, policy, server), []);
});

test('masculine consultation or feminine appointment regressions are rejected', () => {
  for (const [family, code, wrong] of [
    ['ENCOUNTER_STATUS', 'COMPLETED', 'Terminé'],
    ['APPOINTMENT_STATUS', 'COMPLETED', 'Terminée'],
    ['DISPENSE_STATUS', 'COMPLETED', 'Délivré'],
    ['LAB_ORDER_PRIORITY', 'STAT', 'Immédiat (STAT)'],
  ]) {
    const changed = globalThis.structuredClone(fr);
    changed.PORTAL.ENUM[family][code] = wrong;
    assert.ok(frenchStatusAgreementProblems(changed, policy, server).length > 0, family);
  }
});

test('a new enum member requires an explicit agreement decision', () => {
  const changed = globalThis.structuredClone(fr);
  changed.PORTAL.ENUM.ENCOUNTER_STATUS.FUTURE_STATE = 'À préciser';
  assert.match(
    frenchStatusAgreementProblems(changed, policy, server).join('\n'),
    /added or removed/u,
  );
});

test('backend drift and the crossmatch neologism cannot return', () => {
  const changedServer = globalThis.structuredClone(server);
  changedServer['messages-clinical_fr.properties']['encounter.statusLabel.COMPLETED'] = 'Terminé';
  assert.ok(frenchStatusAgreementProblems(fr, policy, changedServer).length > 0);
  const changed = globalThis.structuredClone(fr);
  changed.TRANSFUSION.UNIT_STATUS_CROSSMATCHED = 'Compatibilisée';
  assert.ok(frenchStatusAgreementProblems(changed, policy, server).length > 0);
});

test('parenthetical inclusive forms stay consistent and ordinary separator dots remain valid', () => {
  const changed = globalThis.structuredClone(fr);
  changed.EXAMPLE = 'Infirmier·ère';
  assert.ok(frenchStatusAgreementProblems(changed, policy, server).length > 0);
  changed.EXAMPLE = 'Infirmier(ère) · garde de nuit';
  assert.deepEqual(frenchStatusAgreementProblems(changed, policy, server), []);
});
