// r100 (DT1) guard: a native date input on a French page.
//
// `<input type="date">` is drawn by the browser in ITS language: « mm/dd/yyyy » on an English
// browser, so 12/01/2026 is 1 December or 12 January depending on the reader. Every date field of
// the portal is the shared `appDateField` text field (shared/forms/date-field.directive.ts):
// jj/mm/aaaa, same `yyyy-MM-dd` model value. This fails the build when a template still has
// `type="date"`, or uses `appDateField` in a component that does not import `DateFieldDirective`
// (Angular ignores an attribute directive nobody imported, silently).
//
// `type="datetime-local"` is a separate control, not covered here.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative, basename } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** `file#line` of a native date input that may stay, each with why. Empty: none does. */
const NATIVE_ALLOWED = new Map([]);

const NATIVE = /\btype\s*=\s*["']date["']/;
const FIELD = /\bappDateField\b/;

/** A `.ts` file without its block comments (docs quote the markup); an `.html` is returned whole. */
function stripComments(text, file) {
  return file.endsWith('.ts')
    ? text.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '))
    : text;
}

function sources() {
  return walk(appDir, ['.html', '.ts'])
    .filter((f) => !f.endsWith('.spec.ts'))
    .map((file) => ({
      file,
      rel: relative(appDir, file).replaceAll('\\', '/'),
      text: stripComments(readFileSync(file, 'utf8'), file),
    }));
}

/** Each `<input …>` tag of a template, with its line. */
function inputTags(html) {
  return [...html.matchAll(/<input\b(?:"[^"]*"|'[^']*'|[^>"'])*>/g)].map((m) => ({
    tag: m[0],
    line: html.slice(0, m.index).split('\n').length,
  }));
}

/** Findings of one template (or inline-template source): native date inputs. */
export function nativeDateInputs(text) {
  return inputTags(text).filter((t) => NATIVE.test(t.tag));
}

test('the scan tells a native date input from the shared field', () => {
  assert.equal(nativeDateInputs('<input type="date" [(ngModel)]="x" />').length, 1);
  assert.equal(nativeDateInputs("<input type='date'>").length, 1);
  assert.equal(nativeDateInputs('<input appDateField [(ngModel)]="x" />').length, 0);
  assert.equal(nativeDateInputs('<input type="datetime-local" />').length, 0);
  assert.equal(nativeDateInputs('<input type="text" />').length, 0);
});

test('no template has a native <input type="date">', () => {
  const bad = sources().flatMap((s) =>
    nativeDateInputs(s.text)
      .map((t) => `${s.rel}#${t.line}`)
      .filter((k) => !NATIVE_ALLOWED.has(k)),
  );
  assert.deepEqual(
    bad,
    [],
    'use <input appDateField [(ngModel)]="..."> and import DateFieldDirective',
  );
});

test('every component that uses appDateField imports DateFieldDirective', () => {
  const all = sources();
  const bad = [];
  for (const s of all.filter((x) => x.file.endsWith('.html') && FIELD.test(x.text))) {
    const owner = all.find(
      (t) =>
        t.file.endsWith('.ts') &&
        dirname(t.file) === dirname(s.file) &&
        t.text.includes(`templateUrl: './${basename(s.file)}'`),
    );
    if (!owner || !/\bimports:\s*\[[^\]]*\bDateFieldDirective\b/s.test(owner.text)) bad.push(s.rel);
  }
  for (const s of all.filter(
    (x) => x.file.endsWith('.ts') && /template:\s*`/.test(x.text) && FIELD.test(x.text),
  )) {
    if (!/\bimports:\s*\[[^\]]*\bDateFieldDirective\b/s.test(s.text)) bad.push(s.rel);
  }
  assert.deepEqual(bad, []);
});
