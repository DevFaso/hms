import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const fr = JSON.parse(
  readFileSync(new URL('../../src/assets/i18n/fr.json', import.meta.url), 'utf8'),
);
test('r94: generic report export actions use one French construction', () => {
  const bad = [];
  function visit(object, prefix = '') {
    for (const [key, value] of Object.entries(object)) {
      if (value && typeof value === 'object') visit(value, `${prefix}${key}.`);
      else if (/^Exporter(?: la grille)? ?(?:\((?:CSV|PDF)\)|(?:CSV|PDF))$/.test(value))
        bad.push(`${prefix}${key}`);
    }
  }
  visit(fr);
  assert.deepEqual(bad, []);
});
