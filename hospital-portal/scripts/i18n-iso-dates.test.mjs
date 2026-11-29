// QA D5008 (r82): « Règle provisoire (rapport de recherche du 2026-11-26) » — an ISO date
// inside a sentence the reader sees. A date written into a translation is written the way
// the language writes it (« 26 novembre 2026 », "26 November 2026"), never yyyy-mm-dd.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const ISO_DATE = /(?<!\d)\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])(?!\d)/;

function leaves(node, path = '') {
  if (typeof node === 'string') return [[path, node]];
  if (node && typeof node === 'object') {
    return Object.entries(node).flatMap(([key, value]) =>
      leaves(value, path ? `${path}.${key}` : key),
    );
  }
  return [];
}

for (const lang of ['fr', 'en', 'es']) {
  test(`${lang}.json writes no ISO date into a sentence`, () => {
    const bundle = JSON.parse(readFileSync(`src/assets/i18n/${lang}.json`, 'utf8'));
    const hits = leaves(bundle)
      .filter(([, value]) => ISO_DATE.test(value))
      .map(([key, value]) => `${key}: ${value.match(ISO_DATE)[0]}`);
    assert.deepEqual(hits, []);
  });
}
