// QA R104-01: « Clinique Nongr… » typed with its accent found nothing where the same name typed
// without it did: the hospital lists matched names by lower-casing them (`toLowerCase().includes`),
// which keeps « é » apart from « e ». Every place a typed term is matched against a hospital's or
// an organisation's name (and the place names shown beside it) goes through `textMatches`
// (shared/person-search.ts), as the staff and patient pickers do: case and accents fold alike.
// Department names (« Pédiatrie ») are held to the same rule. Review of #1699: the scan reads the
// syntax tree and judges the value that is lower-cased, not the text near it, so a callback over
// `[h.name, h.city]` whose body sits on later lines is caught, and a code matched beside a folded
// name is not.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import ts from 'typescript';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** A field or variable that holds a hospital, organisation, facility or department name. */
const NAME_FIELDS = new Set([
  'hospitalName',
  'organizationName',
  'organisationName',
  'facilityName',
  'departmentName',
]);
/** `name`, `city` and `country` are a hospital's only on a hospital: `h.name`, `x.hospital?.city`. */
const PLACE_FIELDS = new Set(['name', 'city', 'country']);
const HOSPITAL_RECEIVER = /^(?:h|hospital|org|organization|organisation|facility)$|\.hospital$/;
/** A lower-cased value searched: `x.toLowerCase().includes(term)`. */
const LOWER = new Set(['toLowerCase', 'toLocaleLowerCase']);
const SEARCH = new Set(['includes', 'startsWith', 'indexOf']);
/** An array method whose callback receives each element: `[h.name, h.city].some((v) => …)`. */
const ELEMENT_CALLBACK = new Set(['some', 'every', 'find', 'filter', 'map', 'findIndex']);

/** `e` without the parentheses, `!` and `as` around it. */
function bare(e) {
  while (
    ts.isParenthesizedExpression(e) ||
    ts.isNonNullExpression(e) ||
    ts.isAsExpression(e) ||
    ts.isTypeAssertionExpression(e)
  ) {
    e = e.expression;
  }
  return e;
}

/** The text of an expression with `?.` and `!` read as `.`: `this.hospital?.name` -> `this.hospital.name`. */
const plain = (e, sf) => e.getText(sf).replace(/\?\./g, '.').replace(/!/g, '');

/** Whether `e` is itself a hospital, organisation, facility or department name. */
function isNameRef(e, sf) {
  e = bare(e);
  if (ts.isIdentifier(e)) return NAME_FIELDS.has(e.text);
  if (ts.isPropertyAccessExpression(e)) {
    const field = e.name.text;
    if (NAME_FIELDS.has(field)) return true;
    return PLACE_FIELDS.has(field) && HOSPITAL_RECEIVER.test(plain(bare(e.expression), sf));
  }
  return false;
}

/**
 * Whether the value `e` is built from a name: the name itself, `(a.hospitalName ?? '')`,
 * `[h.name, h.city].join(' ')`, a template, or the element of an array of names that a callback
 * receives (`[h.name, h.city].some((v) => v.toLowerCase()…)`). Nested functions are not entered.
 */
function holdsName(e, sf, seen = new Set()) {
  e = bare(e);
  if (isNameRef(e, sf)) return true;
  if (ts.isIdentifier(e)) return isElementOfNames(e, sf, seen);
  let found = false;
  ts.forEachChild(e, (child) => {
    if (found || ts.isFunctionLike(child)) return;
    if (ts.isExpression(child) && holdsName(child, sf, seen)) found = true;
  });
  return found;
}

/** Whether identifier `id` is the element parameter of a callback over an array holding a name. */
function isElementOfNames(id, sf, seen) {
  for (let node = id.parent; node; node = node.parent) {
    if (!ts.isArrowFunction(node) && !ts.isFunctionExpression(node)) continue;
    const first = node.parameters[0];
    if (!first || !ts.isIdentifier(first.name) || first.name.text !== id.text) continue;
    if (seen.has(node)) return false;
    seen.add(node);
    const call = node.parent;
    if (!ts.isCallExpression(call) || call.arguments[0] !== node) return false;
    const callee = bare(call.expression);
    if (!ts.isPropertyAccessExpression(callee) || !ELEMENT_CALLBACK.has(callee.name.text)) {
      return false;
    }
    return holdsName(callee.expression, sf, seen);
  }
  return false;
}

/** Each `line: text` of `source` where a hospital or department name is matched without folding accents. */
export function rawHospitalNameMatches(source, fileName = 'source.ts') {
  const sf = ts.createSourceFile(fileName, source, ts.ScriptTarget.Latest, true);
  const lines = source.split('\n');
  const found = [];
  const visit = (node) => {
    // `<value>.toLowerCase().includes(term)`: the receiver of the lower-casing is the matched value.
    if (ts.isCallExpression(node)) {
      const search = bare(node.expression);
      if (ts.isPropertyAccessExpression(search) && SEARCH.has(search.name.text)) {
        const lowered = bare(search.expression);
        if (ts.isCallExpression(lowered)) {
          const lower = bare(lowered.expression);
          if (
            ts.isPropertyAccessExpression(lower) &&
            LOWER.has(lower.name.text) &&
            holdsName(lower.expression, sf)
          ) {
            const line = sf.getLineAndCharacterOfPosition(node.getStart(sf)).line;
            found.push(`${line + 1}: ${lines[line].trim()}`);
          }
        }
      }
    }
    ts.forEachChild(node, visit);
  };
  visit(sf);
  return found;
}

test('QA R104-01: no hospital name is matched by lower-casing alone; it goes through textMatches', () => {
  const problems = [];
  let files = 0;
  for (const file of walk(appDir, ['.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    files++;
    const rel = relative(appDir, file).replaceAll('\\\\', '/');
    for (const hit of rawHospitalNameMatches(readFileSync(file, 'utf8'), file)) {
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

test('the scan sees the matched value, not the text around it', () => {
  const raw = [
    '  h.name.toLowerCase().includes(term) ||',
    "  (a.hospitalName ?? '').toLowerCase().includes(term) ||",
    '  [h.name, h.code, h.city, h.organizationName].some((v) =>\n    v?.toLocaleLowerCase().includes(query),\n  )',
    '  this.rows().filter((h) =>\n    h.name.toLowerCase().includes(this.searchTerm().toLowerCase()),\n  )',
    // Review of #1699: the callback's body on its own lines, the name two lines above its match.
    '  [h.name, h.city].some((v) => {\n    return v?.toLowerCase().includes(q);\n  })',
    '  [h.name, h.city].join(" ").toLowerCase().includes(q)',
    "  (e.departmentName ?? '').toLowerCase().includes(term)",
    '  this.hospital?.name.toLowerCase().startsWith(term)',
  ];
  for (const source of raw) assert.equal(rawHospitalNameMatches(source).length, 1, source);
  const folded = [
    '  textMatches(h.name, term) ||',
    '  textMatches(a.hospitalName, term) ||',
    '  [h.name, h.code].some((v) => textMatches(v, query))',
    '  .sort((a, b) => a.hospitalName.localeCompare(b.hospitalName))',
    // Review of #1699: the name folded, a code beside it lower-cased on the same line.
    '  textMatches(h.name, q) || h.code.toLowerCase().includes(q)',
    '  [h.code, h.phone].some((v) => v?.toLowerCase().includes(q))',
    "  (a.patientMrn ?? '').toLowerCase().includes(term) || textMatches(a.departmentName, term)",
  ];
  for (const source of folded) assert.deepEqual(rawHospitalNameMatches(source), [], source);
});
