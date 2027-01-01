import assert from 'node:assert/strict';
import { test } from 'node:test';

import { loadTemplates } from './template-gate.mjs';

/**
 * QA r129 A L-01: the consultant list read « Test Medecin \u2014 Médecine générale ». Angular prints
 * template text as written: a JavaScript escape (`\u2014`, `\u{2014}`, `\xA0`) means something in a
 * `.ts` string only. In a template, write the character itself or an HTML entity (`&mdash;`).
 *
 * Inline `template:` strings arrive here with their escapes resolved (lib/inline-templates.mjs), so
 * one that still holds a backslash escape was doubly escaped and would print it too.
 */
const JS_ESCAPE = /\\u[0-9a-fA-F]{4}|\\u\{[0-9a-fA-F]{1,6}\}|\\x[0-9a-fA-F]{2}/g;

/** The escapes of a template's text, each with its 1-based line. */
export function jsEscapesIn(text) {
  return [...text.matchAll(JS_ESCAPE)].map((m) => ({
    escape: m[0],
    line: text.slice(0, m.index).split('\n').length,
  }));
}

test('the scan sees a JavaScript escape written in a template', () => {
  assert.deepEqual(jsEscapesIn('<option>\n  {{ s.name }} \\u2014\n</option>'), [
    { escape: '\\u2014', line: 2 },
  ]);
  assert.deepEqual(
    jsEscapesIn('a \\u{2014} b \\xA0 c').map((hit) => hit.escape),
    ['\\u{2014}', '\\xA0'],
  );
  assert.deepEqual(jsEscapesIn('<p>{{ a }} — {{ b }} &mdash; &#x2014;</p>'), []);
});

test('no portal template prints a JavaScript escape', () => {
  const failures = [];
  for (const { rel, text, lineOffset } of loadTemplates()) {
    for (const hit of jsEscapesIn(text)) {
      failures.push(`${rel}:${hit.line + lineOffset} ${hit.escape}`);
    }
  }
  assert.deepEqual(failures, [], 'write the character itself (—) or an HTML entity (&mdash;)');
});
