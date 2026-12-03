import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import assert from 'node:assert/strict';

/**
 * QA D4170 (r81, r82): the instrument form's section read « Calibration et maintenance » while every field said
 * « étalonnage ». A French laboratory says « étalonnage »: no French string says « calibration ».
 */
const fr = readFileSync(
  fileURLToPath(new URL('../src/assets/i18n/fr.json', import.meta.url)),
  'utf8',
);

function values(node, path = '', out = []) {
  if (typeof node === 'string') out.push([path, node]);
  else if (node && typeof node === 'object') {
    for (const [key, child] of Object.entries(node))
      values(child, path ? `${path}.${key}` : key, out);
  }
  return out;
}

test('no French string says « calibration »', () => {
  const offenders = values(JSON.parse(fr))
    .filter(([, text]) => /calibration/i.test(text))
    .map(([path, text]) => `${path}: ${text}`);
  assert.deepEqual(offenders, []);
});
