// QA R101-06 guard: a native time input on a French page.
//
// `<input type="time">` and `<input type="datetime-local">` are drawn by the browser in ITS
// language: « 07:30 PM » on an English browser. Every time of the portal is the shared 24-hour
// text field (`appTimeField`, shared/forms/time-field.directive.ts) and every date-and-time the
// pair `<app-date-time-field>` (shared/forms/date-time-field.component.ts), with the same model
// values the native inputs gave. This fails the build when a template still has one, or uses the
// directive / the pair in a component that does not import it (Angular ignores an attribute
// directive or an element nobody imported, silently, or refuses the build for an unknown element).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative, basename } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** `file#line` of a native time input that may stay, each with why. Empty: none does. */
const NATIVE_ALLOWED = new Map([]);

const NATIVE = /\btype\s*=\s*["'](?:time|datetime-local)["']/;

function stripComments(text, file) {
  text = text.replace(/\r\n?/g, '\n');
  return file.endsWith('.ts')
    ? text.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '))
    : text;
}

/** Templates, and the inline `template:` of a component source (a selector list in a directive is not a template). */
function sources() {
  return walk(appDir, ['.html', '.ts'])
    .filter((f) => !f.endsWith('.spec.ts'))
    .map((file) => {
      const whole = stripComments(readFileSync(file, 'utf8'), file);
      const text = file.endsWith('.ts') ? inlineTemplate(whole) : whole;
      return { file, rel: relative(appDir, file).replaceAll('\\', '/'), whole, text };
    });
}

function inlineTemplate(source) {
  const m = /template:\s*`([\s\S]*?)`/.exec(source);
  return m ? m[1] : '';
}

function inputTags(html) {
  return [...html.matchAll(/<input\b(?:"[^"]*"|'[^']*'|[^>"'])*>/g)].map((m) => ({
    tag: m[0],
    line: html.slice(0, m.index).split('\n').length,
  }));
}

/** Findings of one template: native time or datetime-local inputs. */
export function nativeTimeInputs(text) {
  return inputTags(text).filter((t) => NATIVE.test(t.tag));
}

test('the scan tells a native time input from the shared fields', () => {
  assert.equal(nativeTimeInputs('<input type="time" [(ngModel)]="x" />').length, 1);
  assert.equal(nativeTimeInputs("<input type='datetime-local'>").length, 1);
  assert.equal(nativeTimeInputs('<input appTimeField [(ngModel)]="x" />').length, 0);
  assert.equal(nativeTimeInputs('<app-date-time-field [(ngModel)]="x" />').length, 0);
  assert.equal(nativeTimeInputs('<input type="date" />').length, 0);
  assert.equal(nativeTimeInputs('<input type="text" placeholder="time" />').length, 0);
});

test('no template has a native <input type="time"> or <input type="datetime-local">', () => {
  const bad = sources().flatMap((s) =>
    nativeTimeInputs(s.text)
      .map((t) => `${s.rel}#${t.line}`)
      .filter((k) => !NATIVE_ALLOWED.has(k)),
  );
  assert.deepEqual(
    bad,
    [],
    'use <input appTimeField [(ngModel)]="..."> (HH:mm) or <app-date-time-field [(ngModel)]="..."> (yyyy-MM-ddTHH:mm) and import TimeFieldDirective / DateTimeFieldComponent',
  );
});

const USES = [
  [/\bappTimeField\b/, 'TimeFieldDirective'],
  [/<app-date-time-field\b/, 'DateTimeFieldComponent'],
];

test('every component that uses appTimeField or app-date-time-field imports it', () => {
  const all = sources();
  const bad = [];
  for (const [use, symbol] of USES) {
    for (const s of all.filter((x) => x.file.endsWith('.html') && use.test(x.text))) {
      const owner = all.find(
        (t) =>
          t.file.endsWith('.ts') &&
          dirname(t.file) === dirname(s.file) &&
          t.whole.includes(`templateUrl: './${basename(s.file)}'`),
      );
      if (!owner || !new RegExp(`\\bimports:\\s*\\[[^\\]]*\\b${symbol}\\b`, 's').test(owner.whole))
        bad.push(`${s.rel}: ${symbol}`);
    }
    for (const s of all.filter((x) => x.file.endsWith('.ts') && use.test(x.text))) {
      if (
        !s.rel.endsWith('date-time-field.component.ts') &&
        !new RegExp(`\\bimports:\\s*\\[[^\\]]*\\b${symbol}\\b`, 's').test(s.whole)
      )
        bad.push(`${s.rel}: ${symbol}`);
    }
  }
  assert.deepEqual(bad, []);
});
