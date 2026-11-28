import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * QA D4908 (r82): the labour and postpartum patient searches (#labor-patient, #pp-patient) had no label, and four
 * other filter bars were the same. Every <app-patient-picker> given an inputId is named by a <label for="…"> of
 * that id in the same template (visible, or .sr-only in a filter bar).
 */
test('every patient picker with an inputId has a label for it', () => {
  const root = fileURLToPath(new URL('../src/app/', import.meta.url));
  const failures = [];
  function walk(dir) {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const file = join(dir, entry.name);
      if (entry.isDirectory()) {
        walk(file);
        continue;
      }
      if ((!file.endsWith('.html') && !file.endsWith('.ts')) || file.endsWith('.spec.ts')) continue;
      const text = readFileSync(file, 'utf8');
      for (const [picker] of text.matchAll(/<app-patient-picker\b[\s\S]*?\/?>/g)) {
        const id = /\binputId="([^"]+)"/.exec(picker)?.[1];
        if (id && !text.includes(`for="${id}"`)) failures.push(`${relative(root, file)}: ${id}`);
      }
    }
  }
  walk(root);
  assert.deepEqual(failures, [], 'patient searches with no label');
});
