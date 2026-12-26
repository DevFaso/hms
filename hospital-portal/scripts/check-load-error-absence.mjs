#!/usr/bin/env node
/**
 * Load-error-as-absence gate (QA r121 S-1).
 *
 * The patient page answered ANY failed read of the chart (a dropped connection, a 503) with « this
 * record cannot be opened here: register the patient at the front desk ». Staff could then register
 * a patient who was already registered. Only the server's 404 says a record is not here.
 *
 * Rule 1, component code: an error callback (`error: … =>`, `catchError(…)`, `catch (…) {`) that
 * presents an absence (a `…NOT_FOUND`, `…NOT_REGISTERED`, `…CHART_UNAVAILABLE` key, a `notFound` /
 * `unavailable` state) must first ask what the server answered: `isRecordAbsent(err)`
 * (shared/load-failure.ts), `isNotAvailable(err)`, or the 404 itself.
 *
 * Rule 2, templates: a template that shows such a key belongs to a component that asks the same
 * question somewhere, so « not found » is never just "the record signal is still empty".
 *
 * An exemption names the file and the token, and says why the text shown is not an absence.
 *
 * Usage: node scripts/check-load-error-absence.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { componentSources } from './lib/component-sources.mjs';
import { PORTAL_DIR, SRC_DIR } from './lib/template-gate.mjs';
import { walk } from './lib/walk.mjs';

/** A translation key whose name says "this does not exist / is not registered here". */
const ABSENCE_KEY =
  /['"`]([A-Za-z0-9_.]*(?:NOT_FOUND|NOT_REGISTERED|NOT_EXIST|NO_SUCH|CHART_UNAVAILABLE)[A-Za-z0-9_]*)['"`]/g;
/** A component state that says the same. */
const ABSENCE_STATE =
  /\b(notFound|unavailable|notRegistered|missing)\.set\(\s*true\s*\)|\.set\(\s*['"](not-found|unavailable|not-registered)['"]\s*\)|=\s*['"](not-found|not-registered)['"]/g;
/**
 * The callback asked whether the server answered "not here" (its 404). Reading the status for
 * something else is not enough: the patient page tested it for the restricted chart's 403 only.
 */
const ASKS_SERVER = /\bisRecordAbsent\(|\bisNotAvailable\(|\b404\b/;

/**
 * The code alone: comments are blanked and string contents emptied, so a `404` or an
 * `isRecordAbsent(` written in a comment or a message never counts as asking the server.
 */
export function executableText(text) {
  let out = '';
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (ch === '/' && text[i + 1] === '/') {
      const end = text.indexOf('\n', i);
      i = (end < 0 ? text.length : end) - 1;
    } else if (ch === '/' && text[i + 1] === '*') {
      const end = text.indexOf('*/', i + 2);
      i = end < 0 ? text.length : end + 1;
      out += ' ';
    } else if (ch === "'" || ch === '"' || ch === '`') {
      for (i++; i < text.length && text[i] !== ch; i++) if (text[i] === '\\') i++;
      out += ch + ch;
    } else {
      out += ch;
    }
  }
  return out;
}

/** Whether the code (not its comments or strings) asks for the server's "not here". */
export function asksServer(text) {
  return ASKS_SERVER.test(executableText(text));
}

/** file -> token -> why the text shown there is not an absence. */
export const EXEMPT = {
  'src/app/imaging/imaging.ts': {
    'IMAGING.ORDER_NOT_FOUND':
      'the text is « This imaging order could not be opened. »: a failed read, despite the key name',
  },
};

/** The offset just past the bracket that closes the one at `open`; strings and comments are skipped. */
export function balancedEnd(text, open) {
  const pairs = { '(': ')', '{': '}', '[': ']' };
  const stack = [];
  for (let i = open; i < text.length; i++) {
    const ch = text[i];
    if (ch === '/' && text[i + 1] === '/') {
      i = text.indexOf('\n', i);
      if (i < 0) return text.length;
      continue;
    }
    if (ch === '/' && text[i + 1] === '*') {
      i = text.indexOf('*/', i + 2);
      if (i < 0) return text.length;
      i++;
      continue;
    }
    if (ch === "'" || ch === '"' || ch === '`') {
      for (i++; i < text.length && text[i] !== ch; i++) if (text[i] === '\\') i++;
      continue;
    }
    if (pairs[ch]) stack.push(pairs[ch]);
    else if (ch === stack[stack.length - 1]) {
      stack.pop();
      if (stack.length === 0) return i + 1;
    }
  }
  return text.length;
}

/** The end of an arrow function's expression body: the first `,` `)` `}` `;` outside any bracket. */
function expressionEnd(text, from) {
  for (let i = from; i < text.length; i++) {
    const ch = text[i];
    if (ch === '(' || ch === '{' || ch === '[') {
      i = balancedEnd(text, i) - 1;
    } else if (ch === "'" || ch === '"' || ch === '`') {
      for (i++; i < text.length && text[i] !== ch; i++) if (text[i] === '\\') i++;
    } else if (ch === ',' || ch === ')' || ch === '}' || ch === ';') {
      return i;
    }
  }
  return text.length;
}

const ERROR_CALLBACK =
  /\berror\s*:\s*(?:async\s*)?(?:\([^()]*\)|[A-Za-z_$][\w$]*)\s*=>\s*|\bcatchError\s*\(|\bcatch\s*(?:\([^()]*\))?\s*(?=\{)/g;

/** Every error callback of a source: `{ start, body }`. */
export function errorCallbacks(text) {
  const out = [];
  for (const m of text.matchAll(ERROR_CALLBACK)) {
    const after = m.index + m[0].length;
    let end;
    if (m[0].trimEnd().endsWith('(')) end = balancedEnd(text, after - 1);
    else if (text[after] === '{') end = balancedEnd(text, after);
    else end = expressionEnd(text, after);
    out.push({ start: m.index, body: text.slice(after, end) });
  }
  return out;
}

function absenceTokens(body) {
  const tokens = [];
  for (const m of body.matchAll(ABSENCE_KEY)) tokens.push(m[1]);
  for (const m of body.matchAll(ABSENCE_STATE)) tokens.push(m[1] ?? m[2] ?? m[3]);
  return tokens;
}

/** Rule 1 for one component source. */
export function componentFindings(text, file, exempt = EXEMPT) {
  const findings = [];
  for (const { start, body } of errorCallbacks(text)) {
    if (asksServer(body)) continue;
    const tokens = absenceTokens(body).filter((token) => !exempt[file]?.[token]);
    if (tokens.length === 0) continue;
    const line = text.slice(0, start).split('\n').length;
    findings.push(
      `${file}:${line}: an error callback presents an absence (${[...new Set(tokens)].join(', ')}) for every failure: ask isRecordAbsent(err) first, and show a "could not load, try again" state otherwise`,
    );
  }
  return findings;
}

/** Rule 2 for one template and its component. */
export function templateFindings(html, file, componentText, exempt = EXEMPT) {
  const tokens = [...html.matchAll(ABSENCE_KEY)]
    .map((m) => m[1])
    .filter((token) => !exempt[file]?.[token]);
  if (tokens.length === 0 || asksServer(componentText ?? '')) return [];
  return [
    `${file}: the template shows ${[...new Set(tokens)].join(', ')}, and its component never asks what the server answered (isRecordAbsent): a failed read would read as an absence`,
  ];
}

export function loadErrorAbsenceFindings(ctx = {}) {
  const findings = [];
  const components = ctx.components ?? componentSources();
  for (const { file, text } of components) findings.push(...componentFindings(text, file));
  const byFile = new Map(components.map((c) => [c.file, c.text]));
  for (const abs of walk(SRC_DIR, ['.html'])) {
    const file = abs.slice(PORTAL_DIR.length + 1).replaceAll('\\', '/');
    const sibling = file.replace(/\.html$/, '.ts');
    const componentText =
      byFile.get(sibling) ??
      (existsSync(resolve(PORTAL_DIR, sibling))
        ? readFileSync(resolve(PORTAL_DIR, sibling), 'utf8')
        : '');
    findings.push(...templateFindings(readFileSync(abs, 'utf8'), file, componentText));
  }
  return findings;
}

/** The gate as check-guards.mjs runs it: prints every finding, returns whether it passed. */
export function checkLoadErrorAbsence(ctx = {}) {
  const findings = loadErrorAbsenceFindings(ctx);
  if (findings.length === 0) {
    console.log(
      '✓ load error as absence: no failed read is presented as "not found / not registered" (QA r121 S-1)',
    );
    return true;
  }
  console.error('✗ load error as absence (QA r121 S-1):');
  for (const f of findings) console.error(`  ${f}`);
  return false;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exit(checkLoadErrorAbsence() ? 0 : 1);
}
