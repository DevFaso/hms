// QA D4318 (r81) and r82 (« English labels » seen again): every name and description the
// platform writes into an organization's security governance (V3 seed, OrganizationSecuritySeeder,
// the rule-set templates of SecurityRuleGovernanceServiceImpl) is stored in English, so the
// portal reads each one through a translation key (admin-governance/default-names.ts). A new
// seeded text without a key would show English on a French screen again.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const core = '../hospital-core/src/main';
const seeder = readFileSync(
  `${core}/java/com/example/hms/seed/OrganizationSecuritySeeder.java`,
  'utf8',
);
const templates = readFileSync(
  `${core}/java/com/example/hms/service/SecurityRuleGovernanceServiceImpl.java`,
  'utf8',
);
const map = readFileSync('src/app/admin-governance/default-names.ts', 'utf8');
const fr = JSON.parse(readFileSync('src/assets/i18n/fr.json', 'utf8'));
const en = JSON.parse(readFileSync('src/assets/i18n/en.json', 'utf8'));

function mapped(text) {
  // The seeded texts hold no apostrophe; the map quotes each one in single quotes, and a
  // long entry may sit on two lines.
  const needle = `'${text}':`;
  const at = map.indexOf(needle);
  if (at < 0) return null;
  const match = /^\s*'([^']+)'/.exec(map.slice(at + needle.length));
  return match ? match[1] : null;
}

function resolve(bundle, key) {
  return key.split('.').reduce((node, part) => (node ? node[part] : undefined), bundle);
}

const seeded = [
  ...[...seeder.matchAll(/\.(?:name|description)\("([^"]+)"\)/g)].map((m) => m[1]),
  ...[...templates.matchAll(/createDefinition\(\s*"([^"]+)"/g)].map((m) => m[1]),
];

test('the seeds and templates are found', () => {
  assert.ok(
    seeded.length >= 30,
    `expected the seeded names and descriptions, found ${seeded.length}`,
  );
});

test('every platform-written governance text has a key, in French and in English', () => {
  const missing = [];
  for (const text of new Set(seeded)) {
    const key = mapped(text);
    if (!key) {
      missing.push(`${text}: no key in default-names.ts`);
      continue;
    }
    for (const [lang, bundle] of [
      ['fr', fr],
      ['en', en],
    ]) {
      if (typeof resolve(bundle, key) !== 'string')
        missing.push(`${text}: ${key} missing in ${lang}.json`);
    }
  }
  assert.deepEqual(missing, []);
});
