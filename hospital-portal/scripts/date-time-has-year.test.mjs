import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import assert from 'node:assert/strict';

/**
 * QA D4161 (r81, r82): the in-basket and its urgent banner read « 27 nov., 5:34 » while every lane screen reads
 * « 27 nov. 2026, 05:34 ». A date with a time built by hand (`toLocaleString` options naming an hour) names the
 * year and a two-digit hour, or uses the `dateTime` pipe.
 */
const APP = fileURLToPath(new URL('../src/app', import.meta.url));
const files = readdirSync(APP, { recursive: true })
  .map(String)
  .filter((file) => file.endsWith('.ts') && !file.endsWith('.spec.ts'));

test('a hand-built date and time names the year and a two-digit hour', () => {
  const offenders = [];
  for (const file of files) {
    const text = readFileSync(join(APP, file), 'utf8');
    for (const match of text.matchAll(/toLocale(?:Date)?String\([^{;]*?\{([^}]*)\}/g)) {
      const options = match[1];
      if (!/\bhour\s*:/.test(options)) continue;
      if (!/\byear\s*:/.test(options) || !/hour\s*:\s*'2-digit'/.test(options)) {
        offenders.push(`${file}:${text.slice(0, match.index).split('\n').length}`);
      }
    }
  }
  assert.deepEqual(offenders, []);
});
