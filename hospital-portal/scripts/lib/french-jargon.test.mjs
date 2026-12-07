import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { frenchJargonProblems } from './french-jargon.mjs';

test('raw codes, English control phrases and developer wording fail in display prose', () => {
  for (const value of [
    'WHOLE_BLOOD',
    'REAGENT',
    'FORCE LOGOUT ALL',
    'JWT actif',
    'Un feature flag',
    'UUID du rapport',
    'total serveur',
    'Rechercher (UI)',
    'Lots 837',
    'avis 835',
    'InventoryBridge Stub',
    'staging',
    'Dossiers chargés',
  ]) {
    assert.ok(frenchJargonProblems({ label: value }).length > 0, value);
  }
});

test('legitimate clinical acronyms and French confirmation phrases pass', () => {
  assert.deepEqual(
    frenchJargonProblems({ label: 'Score APGAR, FHIR et DICOM ; DÉCONNECTER TOUT LE MONDE' }),
    [],
  );
});

test('machine-code examples are allowed only in the actual code field', () => {
  assert.deepEqual(
    frenchJargonProblems({ ROLES: { CODE_PLACEHOLDER_EXAMPLE: 'ROLE_PHARMACIST' } }),
    [],
  );
  assert.ok(frenchJargonProblems({ STATUS: 'ROLE_PHARMACIST' }).length > 0);
});

test('all French resource values are checked and interpolation identifiers remain syntax', () => {
  const fr = JSON.parse(
    readFileSync(new URL('../../src/assets/i18n/fr.json', import.meta.url), 'utf8'),
  );
  assert.deepEqual(frenchJargonProblems(fr), []);
  assert.deepEqual(frenchJargonProblems({ text: 'Auprès de {{WHOLE_BLOOD}}' }), []);
  assert.ok(frenchJargonProblems({ nested: { text: 'WHOLE_BLOOD' } }).length > 0);
});

test('dynamic display paths retain their label/name projection', () => {
  const source = (path) => readFileSync(new URL(`../../src/app/${path}`, import.meta.url), 'utf8');
  assert.match(
    source('lab/lab-inventory/lab-inventory.html'),
    /enumLabel:\s*'labInventoryCategory'/u,
  );
  assert.match(source('pharmacy/drug-interactions.html'), /row\.displayDrug1Name/u);
  assert.match(source('pharmacy/drug-interactions.html'), /row\.displayDrug2Name/u);
  assert.match(
    source('platform/platform.html'),
    /rel\.environment\s*\|\s*enumLabel:\s*'releaseEnvironment'/u,
  );
  assert.match(source('billing/price-list/price-list.component.html'), /displayLinkLabel\(item\)/u);
});
