import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * QA r117 M-03: a cashier refused by the server read « La ligne n'a pas pu être enregistrée » and nothing of
 * why. On the billing screens a refusal is read through the shared readers (`refusalReason`,
 * `serverFieldErrors`), and a write never shows a failure message of its own without them. The body itself is
 * made readable by `refusalBodyInterceptor`, below every interceptor that reads a refusal.
 */
const app = fileURLToPath(new URL('../src/app/', import.meta.url));

function billingSources() {
  const out = [];
  const walk = (dir) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const file = join(dir, entry.name);
      if (entry.isDirectory()) walk(file);
      else if (file.endsWith('.ts') && !file.endsWith('.spec.ts')) {
        out.push([relative(app, file), readFileSync(file, 'utf8')]);
      }
    }
  };
  walk(join(app, 'billing'));
  return out;
}

test('a billing screen reads a refusal through the shared readers', () => {
  const failures = [];
  for (const [file, text] of billingSources()) {
    if (/\.error\s*\??\.\s*message\b/.test(text)) failures.push(file);
  }
  assert.deepEqual(failures, [], 'use refusalReason(err), which also reads the field reasons');
});

/** Failures that are not a refused write: a read, an outcome nobody knows, a report shown on the page. */
const NOT_A_REFUSAL = /LOAD_FAILED|OUTCOME_UNKNOWN|IMPORT\.APPLY_FAILED|EMAIL_UNAVAILABLE/;

test('a billing write never shows its failure without the reason of the server', () => {
  const failures = [];
  for (const [file, text] of billingSources()) {
    for (const call of text.matchAll(/toast\s*\.\s*(?:error|warning)\(([\s\S]*?)\);?\n/g)) {
      const shown = call[1];
      const key = /instant\(\s*(['"`]?[\w.$]+)/.exec(shown)?.[1];
      if (!key || !/FAILED|ERROR|UNKNOWN|UNAVAILABLE/.test(key) || NOT_A_REFUSAL.test(key))
        continue;
      if (!/refusalReason|refusedReason|[rR]eason\w*\s*(?:\(|\?\?)/.test(shown))
        failures.push(`${file}: ${key}`);
    }
  }
  assert.deepEqual(failures, []);
});

test('the refusal body is made readable, below every interceptor that reads a refusal', () => {
  const config = readFileSync(join(app, 'app.config.ts'), 'utf8');
  const chain = /withInterceptors\(\[([\s\S]*?)\]\)/.exec(config)?.[1] ?? '';
  const names = [...chain.replace(/\/\/.*$/gm, '').matchAll(/\b(\w+Interceptor)\b/g)].map(
    (m) => m[1],
  );
  assert.equal(
    names.at(-2),
    'refusalBodyInterceptor',
    'under every reader of a refusal; only connectivity is nearer the network',
  );
});
