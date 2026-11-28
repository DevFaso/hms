import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * QA D4318 (r81, r82): the policies and rules the platform seeds for every organization
 * are stored in English with codes (« Default access control rules for healthcare
 * organizations », DEFAULT_ACCESS_CONTROL), and « Gouvernance » showed them as stored.
 * Every name and description the seeder writes has a translation key in
 * admin-governance/default-names.ts, and every code it writes is in the set the screen
 * does not show; the French bundle has each key.
 */
const here = dirname(fileURLToPath(import.meta.url));
const seeder = readFileSync(
  resolve(
    here,
    '../../hospital-core/src/main/java/com/example/hms/seed/OrganizationSecuritySeeder.java',
  ),
  'utf8',
);
const constants = readFileSync(
  resolve(
    here,
    '../../hospital-core/src/main/java/com/example/hms/config/OrganizationSecurityConstants.java',
  ),
  'utf8',
);
const names = readFileSync(resolve(here, '../src/app/admin-governance/default-names.ts'), 'utf8');
const fr = JSON.parse(readFileSync(resolve(here, '../src/assets/i18n/fr.json'), 'utf8'));

function written(field) {
  return [...seeder.matchAll(new RegExp(`\\.${field}\\("([^"]+)"\\)`, 'g'))].map((m) => m[1]);
}

function mapping(source, constName) {
  const block = new RegExp(`${constName}[^=]*=\\s*\\{([\\s\\S]*?)\\n\\};`).exec(source);
  assert.ok(block, `${constName} not found`);
  return Object.fromEntries(
    [...block[1].matchAll(/'([^']+)':\s*'([^']+)'/g)].map((m) => [m[1], m[2]]),
  );
}

function frText(key) {
  return key.split('.').reduce((node, part) => (node == null ? undefined : node[part]), fr);
}

test('every name and description the seeder writes reads in French', () => {
  const known = {
    ...mapping(names, 'GOVERNANCE_DEFAULT_NAMES'),
    ...mapping(names, 'GOVERNANCE_DEFAULT_DESCRIPTIONS'),
  };
  const texts = [...written('name'), ...written('description')];
  assert.ok(texts.length >= 20, `only ${texts.length} seeded texts found`);
  const missing = texts.filter((text) => !known[text]);
  assert.deepEqual(missing, [], 'seeded texts with no translation key');
  const untranslated = Object.values(known).filter((key) => typeof frText(key) !== 'string');
  assert.deepEqual(untranslated, [], 'keys missing from fr.json');
});

test('every code the seeder writes for a policy or rule is one the screen does not show', () => {
  const codes = [...seeder.matchAll(/\.code\(OrganizationSecurityConstants\.(\w+)\)/g)].map((m) => {
    const value = new RegExp(`${m[1]}\\s*=\\s*"([^"]+)"`).exec(constants);
    assert.ok(value, `${m[1]} not found in OrganizationSecurityConstants`);
    return value[1];
  });
  assert.ok(codes.length >= 10, `only ${codes.length} seeded codes found`);
  const hidden = /GOVERNANCE_DEFAULT_CODES[^=]*=\s*new Set\(\[([\s\S]*?)\]\)/.exec(names);
  assert.ok(hidden, 'GOVERNANCE_DEFAULT_CODES not found');
  const set = new Set([...hidden[1].matchAll(/'([^']+)'/g)].map((m) => m[1]));
  assert.deepEqual(
    codes.filter((code) => !set.has(code)),
    [],
  );
});
