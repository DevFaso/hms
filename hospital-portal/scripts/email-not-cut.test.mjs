import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * QA D4278: the staff card cut every e-mail address (« r81s.r81sgone.r81@wendpan… »)
 * at 390, 768 and 1440 px, with no way to read the rest. An address is an
 * identifier: a style for one wraps it, it never cuts it with an ellipsis or keeps
 * it on one clipped line.
 */
test('no style cuts an e-mail address', () => {
  const root = fileURLToPath(new URL('../src/app/', import.meta.url));
  const failures = [];
  function walk(dir) {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const file = join(dir, entry.name);
      if (entry.isDirectory()) {
        walk(file);
        continue;
      }
      if (!file.endsWith('.scss')) continue;
      const text = readFileSync(file, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
      for (const [, selector, body] of text.matchAll(/([^{};]+)\{([^{}]*)\}/g)) {
        if (!/email/i.test(selector)) continue;
        if (/text-overflow\s*:\s*ellipsis/.test(body) || /white-space\s*:\s*nowrap/.test(body)) {
          failures.push(`${file}: ${selector.trim()}`);
        }
      }
    }
  }
  walk(root);
  assert.deepEqual(
    failures,
    [],
    'let an e-mail wrap (overflow-wrap: anywhere) instead of cutting it',
  );
});
