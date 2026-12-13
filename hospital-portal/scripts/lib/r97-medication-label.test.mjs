import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import assert from 'node:assert/strict';

const files = [
  'src/app/prescriptions/prescriptions.html',
  'src/app/pharmacy/dispensing.html',
  'src/app/pharmacy/pharmacy-checkout.html',
  'src/app/pharmacy/counter-sale.html',
];

// A catalogue name, strength and form must be composed in the shared helper,
// not independently in a template. Retain a synthetic bad case for the guard.
function manualLabel(text) {
  return /\{\{[^}]*name(?:Fr|\b)[^}]*strength[^}]*form[^}]*\}\}/i.test(text);
}

test('medication labels are not composed manually in templates', () => {
  assert.equal(manualLabel('{{ item.nameFr + item.strength + item.form }}'), true);
  for (const file of files) {
    assert.equal(manualLabel(readFileSync(file, 'utf8')), false, file);
  }
});
