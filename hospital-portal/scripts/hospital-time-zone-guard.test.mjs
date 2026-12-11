import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const app = resolve(fileURLToPath(new URL('../src/app/', import.meta.url)));
function typescriptFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    return entry.isDirectory()
      ? typescriptFiles(path)
      : entry.name.endsWith('.ts') && !entry.name.endsWith('.spec.ts')
        ? [path]
        : [];
  });
}

const literalZone = /\btimeZone\s*:\s*['"][A-Za-z_+-]+\/[A-Za-z_+/-]+['"]/;

test('the guard detects a hard-coded formatter zone', () => {
  assert.equal(
    literalZone.test("new Intl.DateTimeFormat('fr', { timeZone: 'Europe/Paris' })"),
    true,
  );
  assert.equal(
    literalZone.test('new Intl.DateTimeFormat(locale, { timeZone: hospitalZone })'),
    false,
  );
});

test('date formatters do not hard-code a hospital IANA zone', () => {
  const bad = typescriptFiles(app)
    .filter((file) => literalZone.test(readFileSync(file, 'utf8')))
    .map((file) => relative(app, file));
  assert.deepEqual(bad, []);
});
