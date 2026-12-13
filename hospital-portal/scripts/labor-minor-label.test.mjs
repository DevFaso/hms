import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

test('the minor labour warning states the age is at admission', () => {
  for (const [locale, phrase] of [
    ['fr', 'à l’admission'],
    ['en', 'at admission'],
    ['es', 'al ingreso'],
  ]) {
    const translations = JSON.parse(
      readFileSync(new URL(`../src/assets/i18n/${locale}.json`, import.meta.url), 'utf8'),
    );
    assert.ok(translations.LABOR.WARD_MINOR.includes(phrase), locale);
    assert.ok(translations.LABOR.WARD_MINOR.includes('{{years}}'), locale);
  }
});
