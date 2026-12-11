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
const ianaLiteral =
  /['"](?:Africa|America|Antarctica|Arctic|Asia|Atlantic|Australia|Europe|Indian|Pacific|Etc)\/[A-Za-z_+\-/]+['"]/;
// These files contain options offered in a time-zone picker, not display defaults.
const pickerCatalogs = new Set([
  'services/hospital.service.ts',
  'organizations/organization-list.ts',
]);

function forbiddenZoneLines(file, source) {
  return source.split(/\r?\n/).flatMap((line, index) => {
    if (!ianaLiteral.test(line)) return [];
    if (
      file === 'shared/hospital-time-zone.service.ts' &&
      /^export const DEFAULT_HOSPITAL_TIME_ZONE = ['"]Africa\/Ouagadougou['"];?$/.test(line.trim())
    )
      return [];
    if (pickerCatalogs.has(file) && /^['"][A-Za-z_+\-/]+['"],?$/.test(line.trim())) return [];
    return [`${file}:${index + 1}`];
  });
}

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

test('a zone literal cannot become a hidden default or comparison', () => {
  assert.deepEqual(forbiddenZoneLines('analytics/analytics.ts', "const zone = 'Europe/Paris';"), [
    'analytics/analytics.ts:1',
  ]);
  assert.deepEqual(forbiddenZoneLines('services/hospital.service.ts', "  'Europe/Paris',"), []);
  assert.deepEqual(
    forbiddenZoneLines('services/hospital.service.ts', "const zone = 'Europe/Paris';"),
    ['services/hospital.service.ts:1'],
  );
  const bad = typescriptFiles(app).flatMap((file) =>
    forbiddenZoneLines(relative(app, file).replaceAll('\\', '/'), readFileSync(file, 'utf8')),
  );
  assert.deepEqual(bad, []);
});
