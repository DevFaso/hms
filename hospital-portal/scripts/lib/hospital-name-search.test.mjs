// QA R104-01: « Clinique Nongr… » typed with its accent found nothing where the same name typed
// without it did: the hospital lists matched names by lower-casing them (`toLowerCase().includes`),
// which keeps « é » apart from « e ». Every place a typed term is matched against a hospital's or
// an organisation's name (and the place names shown beside it) goes through `textMatches`
// (shared/person-search.ts), as the staff and patient pickers do: case and accents fold alike.
// Department names (« Pédiatrie ») are held to the same rule. Review of #1699: the scan reads the
// syntax tree and judges the value that is lower-cased, not the text near it, so a callback over
// `[h.name, h.city]` whose body sits on later lines is caught, and a code matched beside a folded
// name is not.
//
// QA R108-02: the bed board's « Filtrer par hôpital » found a hospital only by the start of its full
// name. The picker asks the server, whose query matched a prefix of the name alone (fixed and guarded
// in hospital-core, TypedSearchPrefixGuardTest); the bed board's own network search matched the name
// and not the code. So two more shapes fail here: a hospital name or code matched by its start
// (`startsWith`, `indexOf(…) === 0`, a `^` regex), folded or not, in a component, a service or a
// template; and a filter over hospitals that matches their name but never their code. Any word or
// the code finds a hospital, as `hospital-network-workspace` and `hospital-list` do.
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

/** A field or variable that holds a hospital's (organisation's, facility's) code. */
const CODE_FIELDS = new Set([
  'hospitalCode',
  'organizationCode',
  'organisationCode',
  'facilityCode',
]);

/** Whether `e` is a hospital's code: `hospitalCode`, `h.code`, `this.hospital?.code`. */
function isCodeRef(e, sf) {
  e = bare(e);
  if (ts.isIdentifier(e)) return CODE_FIELDS.has(e.text);
  if (ts.isPropertyAccessExpression(e)) {
    if (CODE_FIELDS.has(e.name.text)) return true;
    return e.name.text === 'code' && HOSPITAL_RECEIVER.test(plain(bare(e.expression), sf));
  }
  return false;
}

/** Whether the value `e` is built from a hospital name or code (`foldSearchText(h.name)`, `h.code.toLowerCase()`). */
function holdsNameOrCode(e, sf) {
  e = bare(e);
  if (isCodeRef(e, sf) || holdsName(e, sf)) return true;
  let found = false;
  ts.forEachChild(e, (child) => {
    if (found || ts.isFunctionLike(child)) return;
    if (ts.isExpression(child) && holdsNameOrCode(child, sf)) found = true;
  });
  return found;
}

/** Whether `e` is a regular expression anchored at the start: `/^chu/i`, `new RegExp('^' + q)`. */
function isAnchoredRegex(e, sf) {
  e = bare(e);
  if (ts.isRegularExpressionLiteral(e)) return e.text.startsWith('/^');
  if ((ts.isNewExpression(e) || ts.isCallExpression(e)) && ts.isIdentifier(e.expression)) {
    if (e.expression.text !== 'RegExp') return false;
    const first = e.arguments?.[0];
    return !!first && /^[`'"]\^/.test(first.getText(sf));
  }
  return false;
}

const isZero = (e) => ts.isNumericLiteral(bare(e)) && bare(e).text === '0';
const EQUALITY = new Set([
  ts.SyntaxKind.EqualsEqualsEqualsToken,
  ts.SyntaxKind.EqualsEqualsToken,
  ts.SyntaxKind.ExclamationEqualsEqualsToken,
  ts.SyntaxKind.ExclamationEqualsToken,
]);

/** Each `line: text` of `source` where a hospital name or code is matched by its start only. */
export function prefixHospitalMatches(source, fileName = 'source.ts') {
  const sf = ts.createSourceFile(fileName, source, ts.ScriptTarget.Latest, true);
  const lines = source.split('\n');
  const found = [];
  const hit = (node) => {
    const line = sf.getLineAndCharacterOfPosition(node.getStart(sf)).line;
    found.push(`${line + 1}: ${lines[line].trim()}`);
  };
  /** `X.method(…)` where X holds a hospital name or code. */
  const methodOnName = (call, methods) => {
    if (!ts.isCallExpression(call)) return false;
    const callee = bare(call.expression);
    return (
      ts.isPropertyAccessExpression(callee) &&
      methods.has(callee.name.text) &&
      holdsNameOrCode(callee.expression, sf)
    );
  };
  const visit = (node) => {
    if (ts.isCallExpression(node)) {
      const callee = bare(node.expression);
      // `h.name.toLowerCase().startsWith(q)`, `foldSearchText(h.code).startsWith(q)`.
      if (methodOnName(node, new Set(['startsWith']))) hit(node);
      // `/^chu/i.test(h.name)`, `new RegExp('^' + q, 'i').test(h.hospitalName)`.
      else if (
        ts.isPropertyAccessExpression(callee) &&
        callee.name.text === 'test' &&
        isAnchoredRegex(callee.expression, sf) &&
        node.arguments[0] &&
        holdsNameOrCode(node.arguments[0], sf)
      )
        hit(node);
      // `h.name.match(/^chu/i)`.
      else if (
        methodOnName(node, new Set(['match'])) &&
        node.arguments[0] &&
        isAnchoredRegex(node.arguments[0], sf)
      )
        hit(node);
    }
    // `h.name.toLowerCase().indexOf(q) === 0`, `0 === h.code.search(re)`.
    if (ts.isBinaryExpression(node) && EQUALITY.has(node.operatorToken.kind)) {
      const methods = new Set(['indexOf', 'search']);
      if (
        (isZero(node.right) && methodOnName(bare(node.left), methods)) ||
        (isZero(node.left) && methodOnName(bare(node.right), methods))
      )
        hit(node);
    }
    ts.forEachChild(node, visit);
  };
  visit(sf);
  return found;
}

/** A callback over hospitals: its first parameter is one (`(h) => …`, `(hospital) => …`). */
const HOSPITAL_PARAM = /^(?:h|hospital|org|organization|organisation|facility)$/;

/**
 * Each `line: text` of `source` where a filter over hospitals matches the typed term against the
 * name but never against the code: `hospitals.filter((h) => textMatches(h.name, q))`.
 */
export function nameOnlyHospitalFilters(source, fileName = 'source.ts') {
  const sf = ts.createSourceFile(fileName, source, ts.ScriptTarget.Latest, true);
  const lines = source.split('\n');
  const found = [];
  const visit = (node) => {
    if ((ts.isArrowFunction(node) || ts.isFunctionExpression(node)) && node.parameters[0]) {
      const param = node.parameters[0].name;
      if (ts.isIdentifier(param) && HOSPITAL_PARAM.test(param.text)) {
        const body = node.body.getText(sf).replace(/\?\./g, '.');
        const p = param.text;
        const matchesName = new RegExp(`\\b${p}\\.name\\b`).test(body);
        const typedSearch = /\btextMatches\(|\.includes\(/.test(body);
        const matchesCode = new RegExp(`\\b${p}\\.(?:code|hospitalCode)\\b`).test(body);
        if (matchesName && typedSearch && !matchesCode) {
          const line = sf.getLineAndCharacterOfPosition(node.getStart(sf)).line;
          found.push(`${line + 1}: ${lines[line].trim()}`);
        }
      }
    }
    ts.forEachChild(node, visit);
  };
  visit(sf);
  return found;
}

/** A template expression matching a hospital name or code by its start. */
const TEMPLATE_PREFIX =
  /\b(?:hospitalName|hospitalCode|organizationName|(?:h|hospital|org|organization|facility)\??\.(?:name|code))\b[^"|}]*?\.(?:startsWith\(|indexOf\([^)]*\)\s*===?\s*0\b)/;

test('QA R108-02: no hospital name or code is matched by its start only, and a hospital filter reads the code', () => {
  const problems = [];
  let files = 0;
  for (const file of walk(appDir, ['.ts', '.html'])) {
    if (file.endsWith('.spec.ts')) continue;
    files++;
    const rel = relative(appDir, file).replaceAll('\\', '/');
    const source = readFileSync(file, 'utf8');
    if (file.endsWith('.html')) {
      source.split('\n').forEach((line, i) => {
        if (TEMPLATE_PREFIX.test(line)) problems.push(`${rel}:${i + 1}: ${line.trim()} (prefix)`);
      });
      continue;
    }
    for (const hit of prefixHospitalMatches(source, file)) problems.push(`${rel}:${hit} (prefix)`);
    for (const hit of nameOnlyHospitalFilters(source, file)) {
      problems.push(`${rel}:${hit} (name without the code)`);
    }
  }
  assert.ok(files > 900, `every source file and template must be read, saw ${files}`);
  assert.deepEqual(
    problems,
    [],
    'find a hospital by any word of its name or its code: [h.name, h.code].some((v) => textMatches(v, q))',
  );
});

test('the prefix scan sees every way of matching the start of a name or a code', () => {
  const prefix = [
    '  this.hospital?.name.toLowerCase().startsWith(term)',
    '  h.code.startsWith(q)',
    '  foldSearchText(h.name).startsWith(foldSearchText(q))',
    '  a.hospitalName?.toLocaleLowerCase().startsWith(q)',
    '  hospitalCode.toUpperCase().startsWith(q.toUpperCase())',
    '  h.name.toLowerCase().indexOf(q) === 0',
    '  0 == h.code.indexOf(q)',
    '  h.name.search(re) === 0',
    '  /^chu/i.test(h.name)',
    "  new RegExp('^' + escape(q), 'i').test(a.hospitalName)",
    '  RegExp(`^${q}`).test(h.code)',
    '  h.name.match(/^centre/i)',
    // The callback's element holds a name: `[h.name, h.code].some((v) => v.startsWith(q))`.
    '  [h.name, h.code].some((v) => v.toLowerCase().startsWith(q))',
  ];
  for (const source of prefix) assert.equal(prefixHospitalMatches(source).length, 1, source);
  const notPrefix = [
    '  textMatches(h.name, q) || textMatches(h.code, q)',
    '  h.name.toLowerCase().indexOf(q) >= 0',
    '  h.code.indexOf(q) !== -1',
    "  locale.startsWith('fr')",
    "  file.type.startsWith('image/')",
    '  /chu/i.test(h.name)',
    "  url.startsWith('https://') && h.name",
    "  patient.name.startsWith('A')",
  ];
  for (const source of notPrefix) assert.deepEqual(prefixHospitalMatches(source), [], source);
});

test('the name-only scan sees a hospital filter that never reads the code', () => {
  const nameOnly = [
    // The bed board's network search before R108-02.
    '  this.rows().filter((h) => textMatches(h.name, this.searchTerm()))',
    '  hospitals.filter((hospital) => hospital.name.toLowerCase().includes(q))',
    '  list.filter(function (org) { return textMatches(org?.name, q); })',
  ];
  for (const source of nameOnly) assert.equal(nameOnlyHospitalFilters(source).length, 1, source);
  const withCode = [
    '  this.rows().filter((h) => [h.name, h.code].some((v) => textMatches(v, q)))',
    '  hospitals.filter((h) => textMatches(h.name, q) || textMatches(h.code, q))',
    '  rows.filter((h) => textMatches(h.name, q) || (h.code?.toLowerCase().includes(q) ?? false))',
    // Not a typed search: a sort or a lookup by id.
    '  hospitals.sort((h, other) => h.name.localeCompare(other.name))',
    '  hospitals.find((h) => h.id === id)?.name',
    // Not a hospital: a staff member, a ward.
    '  staff.filter((s) => textMatches(s.name, q))',
  ];
  for (const source of withCode) assert.deepEqual(nameOnlyHospitalFilters(source), [], source);
});

test('the template scan sees a prefix match on a hospital name or code', () => {
  for (const line of [
    '@if (h.name.toLowerCase().startsWith(q)) {',
    '[hidden]="!hospital?.code.startsWith(term)"',
    '@if (row.hospitalName.indexOf(q) === 0) {',
  ]) {
    assert.ok(TEMPLATE_PREFIX.test(line), line);
  }
  for (const line of [
    '<h3>{{ h.name }}</h3>',
    "@if (locale.startsWith('fr')) {",
    '{{ h.code }} {{ item.name.startsWith("x") }}',
  ]) {
    assert.ok(!TEMPLATE_PREFIX.test(line), line);
  }
});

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
