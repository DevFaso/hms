import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

test('the no-plan state explains full module access', () => {
  for (const [locale, phrase] of [
    ['fr', 'accès complet à tous les modules'],
    ['en', 'full access to all modules'],
    ['es', 'acceso completo a todos los módulos'],
  ]) {
    const translations = JSON.parse(
      readFileSync(new URL(`../src/assets/i18n/${locale}.json`, import.meta.url), 'utf8'),
    );
    assert.ok(translations.PLATFORM_SETUP.PLANS.NO_PLAN.includes(phrase), locale);
  }
});
