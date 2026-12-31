import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * QA R127-B-11: « Créances assureurs » was in English when the portal was in Spanish. The keys
 * were all present in es.json (the coverage gate passed), 182 of them holding the English text.
 * The Spanish ratchet (check-i18n-untranslated.mjs) only stops the whole file getting worse; this
 * keeps the insurer-claims screens (shares, claim sheets, payments, receivables, write-offs)
 * translated: no value of the namespace may be the English one, except a word the two languages
 * share, listed here with its text.
 */
const i18n = resolve(dirname(fileURLToPath(import.meta.url)), '../src/assets/i18n');
const load = (locale) => JSON.parse(readFileSync(resolve(i18n, `${locale}.json`), 'utf8'));

function flatten(node, prefix, out = {}) {
  for (const [key, value] of Object.entries(node)) {
    const path = `${prefix}.${key}`;
    if (value && typeof value === 'object') flatten(value, path, out);
    else out[path] = value;
  }
  return out;
}

/** The same word in English and in Spanish. */
const SHARED = { 'INSURER_CLAIMS.PAYMENT_METHOD.CHEQUE': 'Cheque' };

test('the insurer-claims screens are translated into Spanish', () => {
  const en = flatten(load('en').INSURER_CLAIMS, 'INSURER_CLAIMS');
  const es = flatten(load('es').INSURER_CLAIMS, 'INSURER_CLAIMS');
  const untranslated = Object.keys(en).filter(
    (key) => es[key] === en[key] && /\p{L}{3}/u.test(String(en[key])) && SHARED[key] !== en[key],
  );
  assert.deepEqual(untranslated, []);
});
