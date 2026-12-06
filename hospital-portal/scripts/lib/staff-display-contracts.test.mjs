import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { test } from 'node:test';
const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');
test('clinical display classes preserve sentence case, compact checklists and mobile identity facts', () => {
  assert.match(
    read('src/app/patients/patient-detail.scss'),
    /\.vital-label\s*\{[^}]*text-transform: none/s,
  );
  assert.doesNotMatch(
    read('src/app/patients/chart-review/chart-review.component.scss'),
    /text-transform: uppercase/,
  );
  for (const name of ['organ-damage-symptoms', 'maternal-concerns']) {
    assert.match(read(`src/app/shared/${name}/${name}.component.ts`), /font-size: 0.8125rem/);
  }
  assert.match(
    read('src/app/patients/patient-detail.scss'),
    /grid-template-columns: auto minmax\(0, 1fr\)/,
  );
});
test('admission cancellation keeps its reason and never presents a delete action', () => {
  const template = read('src/app/admissions/admissions.html');
  assert.match(template, /ADMISSIONS.CANCEL_ACTION/);
  assert.match(template, /admission-cancel-reason/);
  assert.doesNotMatch(template, /COMMON.DELETE|COMMON.DELETING|>delete<\/span>/);
  for (const language of ['fr', 'en', 'es']) {
    const text = JSON.parse(read(`src/assets/i18n/${language}.json`));
    assert.doesNotMatch(text.ADMISSIONS.DELETE_TITLE, /supprim|delete/i);
    assert.doesNotMatch(text.REFILLS.ACTION_PAUSE, /attente|pending/i);
  }
});
test('French empty allergies describe recorded data and consent question keeps punctuation attached', () => {
  const fr = JSON.parse(read('src/assets/i18n/fr.json'));
  for (const section of ['PATIENT_SAFETY', 'STORYBOARD', 'DASHBOARD'])
    assert.equal(fr[section].NO_KNOWN_ALLERGIES, 'Aucune allergie enregistrée');
  assert.match(read('src/app/nurse-station/nurse-station.html'), /NURSE.SECTION_VIEW/);
  const question = fr.BREAK_GLASS.PROMPT;
  assert.ok(question.includes('consentement\u00a0?'));
});

test('mobile status layout and maternal action describe their displayed purpose', () => {
  assert.match(
    read('src/app/dashboard/dashboard.scss'),
    /@media \(max-width: 640px\)[\s\S]*?\.roomed-top\s*\{[^}]*flex-direction: column/,
  );
  const fr = JSON.parse(read('src/assets/i18n/fr.json'));
  assert.equal(fr.MATERNITY.NEW_HISTORY, 'Enregistrer des antécédents maternels');
});
