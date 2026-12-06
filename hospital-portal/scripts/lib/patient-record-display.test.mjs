import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { test } from 'node:test';
const read = (p) => readFileSync(new URL('../../' + p, import.meta.url), 'utf8');
test('frequency display aliases are exactly the three existing picker vocabularies', () => {
  const aliases = JSON.parse(read('src/app/shared/frequency-choice-labels.json'));
  for (const lang of ['fr', 'en', 'es']) {
    const choices = JSON.parse(read(`src/assets/i18n/${lang}.json`)).PRESCRIPTIONS
      .FREQUENCY_CHOICES;
    assert.deepEqual(Object.keys(aliases).sort(), Object.keys(choices).sort());
    for (const [key, value] of Object.entries(choices))
      assert.ok(aliases[key].includes(value), key + ' ' + lang);
  }
});
test('patient invoice explanation preserves fiscal qualification and uses recorded insurer status', () => {
  const source = read('src/app/patient-portal/my-billing/my-billing.component.html');
  assert.match(source, /<app-fiscal-notice/);
  assert.match(source, /BILLING.PAYER_SHARES.STATUSES/);
  assert.match(source, /share.amount \| cfa/);
  assert.match(source, /payment-method-summary/);
});
