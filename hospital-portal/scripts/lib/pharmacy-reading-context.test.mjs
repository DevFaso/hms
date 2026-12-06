import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { test } from 'node:test';
const read = (p) => readFileSync(new URL('../../' + p, import.meta.url), 'utf8');
const consumers = [
  'pharmacy/dispensing',
  'pharmacy/stock-adjustment',
  'pharmacy/controlled-register',
  'pharmacy/inventory-dashboard',
  'pharmacy/goods-receipt',
  'pharmacy/medication-catalog',
  'pharmacy/stock-consumption',
  'pharmacy/stock-count',
  'pharmacy/drug-interactions',
  'prescriptions/prescriptions',
  'refills/refill-approval-list.component',
];
test('eligible pharmacy workspaces use one domain label; protected money pages are not in this migration', () => {
  for (const name of consumers) {
    assert.match(read('src/app/' + name + '.html'), /<app-pharmacy-eyebrow/);
    assert.doesNotMatch(read('src/app/' + name + '.html'), /<p class="workspace-eyebrow"/);
    assert.match(read('src/app/' + name + '.ts'), /PharmacyEyebrowComponent/);
    assert.doesNotMatch(name, /checkout|reconciliation|billing-deferrals|counter-sale|claims/);
  }
  assert.doesNotMatch(read('src/app/refills/refill-approval-list.component.html'), /←/);
});
test('catalogue and interaction navigation icons have distinct meanings', () => {
  const source = read('src/app/shell/shell.ts');
  const icon = (key) =>
    Array.from(
      source
        .slice(0, source.indexOf("translationKey: '" + key + "'"))
        .matchAll(/icon:\s*'([^']+)'/g),
    ).at(-1)[1];
  assert.notEqual(icon('NAV.PRESCRIPTIONS'), icon('NAV.MEDICATION_CATALOG'));
  assert.notEqual(icon('NAV.MEDICATION_HISTORY'), icon('NAV.DRUG_INTERACTIONS'));
});
test('the separate maternity circuit and unread-notification scope have explicit localized explanations', () => {
  for (const lang of ['fr', 'en', 'es']) {
    const text = JSON.parse(read(`src/assets/i18n/${lang}.json`));
    assert.ok(text.inBasket.counterScope);
    assert.ok(text.ULTRASOUND.CIRCUIT_SCOPE);
    assert.ok(text.ULTRASOUND.OPEN_IMAGING);
  }
});
