import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { glossaryProblems } from './french-glossary.mjs';

const { rules } = JSON.parse(
  readFileSync(new URL('../french-glossary.json', import.meta.url), 'utf8'),
);

test('forbidden variants are checked at nested keys', () => {
  for (const [key, value] of [
    ['PATIENTS.GENDER', 'Genre'],
    ['PATIENTS.OPTIONAL', 'Optionnel'],
    ['PROFILE.EMAIL', 'Courriel'],
    ['NAV.DEPARTMENTS', 'Départements'],
    ['PORTAL.CARE_TEAM', 'Mon équipe de soins'],
    ['NAV.LAB_RESULTS', 'Résultats de laboratoire'],
    ['PATIENTS.BLOOD_PRESSURE', 'Pression artérielle'],
    ['DISCHARGE.TITLE', 'Résumé de sortie'],
    ['STORYBOARD.ACTIVE', 'Visite active'],
    ['PHARMACY.TITLE', 'Prescriptions'],
    ['PHARMACY_CLAIMS.TITLE', 'Demandes de remboursement'],
    ['CONSULTATIONS.NEW', 'Nouvelle consultation'],
    ['SCHEDULING.TITLE', 'Quarts'],
    ['SCHEDULING.CREATE_SHIFT', 'Créer une garde'],
    ['ROLE_DESCRIPTIONS.BILLING_SPECIALIST', 'Demandes de remboursement'],
    ['PORTAL.NO_CLAIMS', 'Aucune réclamation de pharmacie'],
    ['ADMISSIONS.DIAGNOSIS_FROM_SUMMARY', 'Modifiez-le dans le résumé.'],
    ['RECEPTION.CLOSE_UNSEEN_TITLE', 'Clôturer sans consultation'],
    ['RECEPTION.PROVIDER', 'Prestataire'],
    ['RECEPTION.CHECKED_IN', 'Enregistré'],
    ['COMMON.PAGE', 'Page {{page}} de {{total}}'],
  ]) {
    const [group, field] = key.split('.');
    assert.ok(glossaryProblems({ [group]: { [field]: value } }, rules).length, key);
  }
});

test('distinct clinical concepts and prescribing actions remain distinct', () => {
  const messages = {
    ENCOUNTERS: { TITLE: 'Consultations', AVS: 'Résumé de visite' },
    CONSULTATIONS: { TITLE: 'Demandes d’avis', NEW: 'Nouvelle demande d’avis' },
    PHARMACY_CLAIMS: { TITLE: 'Demandes de prise en charge' },
    BILLING: { REFUNDS: 'Remboursements' },
    SCHEDULING: { ON_CALL: 'De garde', CREATE_SHIFT: 'Créer un créneau de travail' },
    ON_CALL: { TITLE: 'Gardes' },
    PORTAL: { SUMMARY: 'Résumé de visite', DISCHARGE: 'Compte rendu de sortie' },
    PHARMACY: { CATALOG_APPROVAL: { INTRO: 'La prescription utilise la version en vigueur.' } },
    PROVIDER: { TITLE: 'Établissements prestataires' },
    PATIENTS: { GENDER: 'Sexe' },
  };
  assert.deepEqual(glossaryProblems(messages, rules), []);
});
