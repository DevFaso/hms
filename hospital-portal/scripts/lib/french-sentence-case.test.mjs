import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { frenchSentenceCaseProblems } from './french-sentence-case.mjs';

const policy = JSON.parse(
  readFileSync(new URL('../french-sentence-case.json', import.meta.url), 'utf8'),
);
const fr = JSON.parse(
  readFileSync(new URL('../../src/assets/i18n/fr.json', import.meta.url), 'utf8'),
);

test('the owning French resource is in sentence case', () => {
  assert.deepEqual(frenchSentenceCaseProblems(fr, policy), []);
});

test('every reported title-case example is rejected at its real label path', () => {
  const changed = globalThis.structuredClone(fr);
  for (const [group, key, value] of [
    ['DASHBOARD', 'CLINICAL_INBOX', 'Boîte Clinique'],
    ['DASHBOARD', 'CRITICAL_RESULTS', 'Résultats Critiques'],
    ['DASHBOARD', 'PATIENT_SCHEDULE', 'Planning Patient'],
    ['NAV', 'DIGITAL_SIGNATURES', 'Signatures Numériques'],
    ['NAV', 'NURSE_STATION', 'Poste Infirmier'],
    ['SCHEDULING', 'COVERAGE_REQUIRED', 'Couverture Requise'],
    ['STAFF', 'WEEKLY_SHIFTS', 'Quarts Hebdomadaires'],
  ]) {
    changed[group][key] = value;
    assert.ok(
      frenchSentenceCaseProblems(changed, policy).some((issue) =>
        issue.startsWith(`${group}.${key}:`),
      ),
      value,
    );
    changed[group][key] = fr[group][key];
  }
});

test('two common capitalised words in general prose fail too', () => {
  assert.ok(
    frenchSentenceCaseProblems(
      { TEXT: 'Les résultats Critiques nécessitent une revue Clinique.' },
      policy,
    ).length > 0,
  );
});

test('sentence starts, quoted labels, acronym names, proper brands and interpolation are preserved', () => {
  assert.deepEqual(
    frenchSentenceCaseProblems(
      {
        TITLE: 'Score de Glasgow et APGAR',
        ACUITY_LABEL: 'ESI-1 (Réanimation)',
        TEXT: 'Voir « Résultats critiques ». Une revue est nécessaire. Le médecin répond.',
        PROVIDER_LABEL: 'Orange Money / Moov Money',
        HOSPITAL_TITLE: 'Centre Test B',
        VALUE: 'Un résultat pour {{PatientName}}. Adresse : https://example.test/BoiteClinique',
      },
      policy,
    ),
    [],
  );
});

test('typed confirmations remain exact control values', () => {
  const changed = globalThis.structuredClone(fr);
  changed.EMERGENCY.FORCE_LOGOUT.CONFIRM_PLACEHOLDER = 'Déconnecter Tout Le Monde';
  assert.deepEqual(frenchSentenceCaseProblems(changed, policy), []);
  changed.EXAMPLE_TITLE = 'Déconnecter Tout Le Monde';
  assert.ok(frenchSentenceCaseProblems(changed, policy).length > 0);
});
