// QA R104-01: « Clinique Nongr… » typed with its accent found nothing where the same name typed
// without it did: the hospital lists matched names by lower-casing them (`toLowerCase().includes`),
// which keeps « é » apart from « e ». Every place a typed term is matched against a hospital's or
// an organisation's name (and the place names shown beside it) goes through `textMatches`
// (shared/person-search.ts), as the staff and patient pickers do: case and accents fold alike.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** A hospital, organisation or facility name (or its place), as read in a filter. */
const NAME =
  /\b(?:hospitalName|organizationName|organisationName|facilityName|hospital\??\.(?:name|city|country)|h\??\.(?:name|city|country|organizationName))\b/;
/** A match that only lower-cases: accents stay apart. */
const RAW_MATCH = /\.(?:toLowerCase|toLocaleLowerCase)\(\)\??\.(?:includes|startsWith|indexOf)\(/;

/** Each `line: text` of `source` where a hospital name is matched without folding accents. */
export function rawHospitalNameMatches(source) {
  const lines = source.split('\n');
  const found = [];
  lines.forEach((text, i) => {
    if (!NAME.test(text)) return;
    // The name and its match on one line, or the name in a callback opened at the end of the line
    // and matched on the next ones (`[h.name, h.city].some((v) =>` then `v.toLowerCase().includes(q)`).
    const opensCallback = !/textMatches/.test(text) && /(?:=>|\()\s*$/.test(text);
    const matched = opensCallback ? lines.slice(i, i + 3).join('\n') : text;
    if (RAW_MATCH.test(matched)) found.push(`${i + 1}: ${text.trim()}`);
  });
  return found;
}

test('QA R104-01: no hospital name is matched by lower-casing alone; it goes through textMatches', () => {
  const problems = [];
  let files = 0;
  for (const file of walk(appDir, ['.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    files++;
    const rel = relative(appDir, file).replaceAll('\\\\', '/');
    for (const hit of rawHospitalNameMatches(readFileSync(file, 'utf8'))) {
      problems.push(`${rel}:${hit}`);
    }
  }
  assert.ok(files > 500, `every source file must be read, saw ${files}`);
  assert.deepEqual(
    problems,
    [],
    'match a hospital name with textMatches (shared/person-search.ts)',
  );
});

test('the scan sees the shapes the hospital lists used, and passes textMatches', () => {
  const raw = [
    '  h.name.toLowerCase().includes(term) ||',
    "  (a.hospitalName ?? '').toLowerCase().includes(term) ||",
    '  [h.name, h.code, h.city, h.organizationName].some((v) =>\n    v?.toLocaleLowerCase().includes(query),\n  )',
    '  this.rows().filter((h) =>\n    h.name.toLowerCase().includes(this.searchTerm().toLowerCase()),\n  )',
  ];
  for (const source of raw) assert.equal(rawHospitalNameMatches(source).length, 1, source);
  const folded = [
    '  textMatches(h.name, term) ||',
    '  textMatches(a.hospitalName, term) ||',
    '  [h.name, h.code].some((v) => textMatches(v, query))',
    '  .sort((a, b) => a.hospitalName.localeCompare(b.hospitalName))',
  ];
  for (const source of folded) assert.deepEqual(rawHospitalNameMatches(source), [], source);
});
