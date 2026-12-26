// QA R110-01 / R110-02 / R110-04 (class: a number field whose unreadable text —
// `validity.badInput`, an empty value — is treated as empty or replaced by a
// default). Every `<input type="number">` in every template (each `.html`, and
// each inline `template:`) is bound to the shared check, NumberEntryDirective
// (src/app/shared/forms/number-entry.directive.ts): its component imports it.
// Rule and terms: lib/number-entry-directive-scan.mjs.
//
// Exceptions only through ALLOWED below, each with its reason; an entry that no
// longer matches fails too (it is fixed: drop it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { basename, dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { templatesIn } from './inline-templates.mjs';
import {
  DIRECTIVE,
  echoingNumberInputs,
  numberInputs,
  staleDerivedHints,
  unboundNumberInputs,
} from './number-entry-directive-scan.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');
const rel = (file) => relative(appDir, file).split('\\').join('/');

/**
 * `file` (relative to src/app) → why its number fields are not bound to the
 * shared check. Empty: every number field of the portal is bound.
 */
const ALLOWED = new Map([]);

function componentSourceOf(file) {
  if (file.endsWith('.ts')) return readFileSync(file, 'utf8');
  const ts = file.replace(/\.html$/, '.ts');
  return existsSync(ts) ? readFileSync(ts, 'utf8') : '';
}

function findings() {
  const out = [];
  for (const { file, text, lineOffset } of templatesIn(appDir)) {
    const templateFile = file.endsWith('.html') ? basename(file) : null;
    for (const f of unboundNumberInputs(
      { html: text, lineOffset, templateFile },
      componentSourceOf(file),
    )) {
      out.push({ file: rel(file), at: `${rel(file)}:${f.line} #${f.id || '?'} — ${f.reason}` });
    }
  }
  return out;
}

test(`every number field of the portal is bound to the shared bad-input check (${DIRECTIVE})`, () => {
  const all = findings();
  assert.deepEqual(
    all.filter((f) => !ALLOWED.has(f.file)).map((f) => f.at),
    [],
    `import ${DIRECTIVE} (shared/forms/number-entry.directive.ts) in the component, or add the file to ALLOWED with its reason`,
  );
  for (const [file, reason] of ALLOWED) {
    assert.ok(reason && reason.trim().length > 10, `ALLOWED ${file}: give the reason`);
  }
  const stale = [...ALLOWED.keys()].filter((file) => !all.some((f) => f.file === file));
  assert.deepEqual(stale, [], 'bound now: remove from ALLOWED');
});

/**
 * `file` (relative to src/app) → why a `[value]`-bound number field of it may fill its model from `(input)`
 * or `(change)`. Empty: every such field goes through `(numberInput)`.
 */
const ECHO_ALLOWED = new Map([]);

test('every [value]-bound number field fills its model from (numberInput), never (input)/(change) (QA R110-01)', () => {
  const all = [];
  for (const { file, text, lineOffset } of templatesIn(appDir)) {
    for (const f of echoingNumberInputs(text)) {
      all.push({
        file: rel(file),
        at: `${rel(file)}:${f.line + lineOffset} #${f.id || '?'} — [value] with ${f.event}`,
      });
    }
  }
  assert.deepEqual(
    all.filter((f) => !ECHO_ALLOWED.has(f.file)).map((f) => f.at),
    [],
    'fill the model from (numberInput)="…($event)" (NumberEntryDirective: silent while the text is not a number), so the binding never writes the empty value back over it',
  );
  for (const [file, reason] of ECHO_ALLOWED) {
    assert.ok(reason && reason.trim().length > 10, `ECHO_ALLOWED ${file}: give the reason`);
  }
  const stale = [...ECHO_ALLOWED.keys()].filter((file) => !all.some((f) => f.file === file));
  assert.deepEqual(stale, [], 'fixed now: remove from ECHO_ALLOWED');
});

test('the scan sees the [value]-bound number fields that fill a model (the vitals, the pre-check-in answer)', () => {
  const count = templatesIn(appDir).reduce(
    (n, t) => n + (t.text.match(/\(numberInput\)=/g) ?? []).length,
    0,
  );
  assert.ok(count >= 12, `only ${count} (numberInput) bindings found: the scan lost its way`);
});

test('self-test: [value] with (input) or (change) is found; with (numberInput), or without [value], it is not', () => {
  assert.deepEqual(
    echoingNumberInputs(HTML).map((f) => [f.line, f.id, f.event]),
    [[3, 'vf-temp', '(input)']],
  );
  const change =
    '<input id="q" type="number" [value]="qty()" (change)="qty.set(+$any($event.target).value)" />';
  assert.deepEqual(
    echoingNumberInputs(change).map((f) => f.event),
    ['(change)'],
  );
  const routed =
    '<input id="vf-temp" type="number" [value]="temp ?? \'\'" (numberInput)="setTemp($event)" />';
  assert.deepEqual(echoingNumberInputs(routed), []);
  const ngModel = '<input id="n" type="number" [(ngModel)]="n" (input)="note($event)" />';
  assert.deepEqual(echoingNumberInputs(ngModel), []);
  const text = '<input id="t" type="text" [value]="t" (input)="t = $any($event.target).value" />';
  assert.deepEqual(echoingNumberInputs(text), []);
  const save = '<input #p id="p" type="number" [value]="price" (keydown.enter)="save(p.value)" />';
  assert.deepEqual(echoingNumberInputs(save), []);
});

test('the scan sees the number fields it guards (there are well over a hundred)', () => {
  const count = templatesIn(appDir).reduce((n, t) => n + numberInputs(t.text).length, 0);
  assert.ok(count > 150, `only ${count} number fields found: the scan lost its way`);
});

const HTML = `
  <label for="vf-temp">Température</label>
  <input
    id="vf-temp"
    type="number"
    [value]="temp ?? ''"
    (input)="setTemp($any($event.target).value)"
  />
  <input id="vf-note" type="text" />`;

test('self-test: a template whose component does not import the directive is found, field by field', () => {
  const ts = `
    @Component({ selector: 'app-x', standalone: true, imports: [FormsModule], templateUrl: './x.html' })
    export class X {}`;
  assert.deepEqual(
    unboundNumberInputs({ html: HTML, templateFile: 'x.html' }, ts).map((f) => [f.line, f.id]),
    [[3, 'vf-temp']],
  );
});

test('self-test: importing it (directly, or through a constant array) clears the template', () => {
  const direct = `
    @Component({ selector: 'app-x', imports: [FormsModule, NumberEntryDirective], templateUrl: './x.html' })
    export class X {}`;
  assert.deepEqual(unboundNumberInputs({ html: HTML, templateFile: 'x.html' }, direct), []);
  const viaConstant = `
    const SHARED = [NumberEntryDirective, TranslateModule];
    @Component({ selector: 'app-x', imports: [...SHARED], templateUrl: './x.html' })
    export class X {}`;
  assert.deepEqual(unboundNumberInputs({ html: HTML, templateFile: 'x.html' }, viaConstant), []);
});

test('self-test: a comment or a string naming the directive is not an import; nor is another component of the file', () => {
  const comment = `
    // imports: [NumberEntryDirective]
    @Component({ selector: 'app-x', imports: [FormsModule], templateUrl: './x.html' })
    export class X {}
    @Component({ selector: 'app-y', imports: [NumberEntryDirective], templateUrl: './y.html' })
    export class Y {}`;
  assert.equal(unboundNumberInputs({ html: HTML, templateFile: 'x.html' }, comment).length, 1);
});

test('self-test: an inline template is matched to its own decorator by line', () => {
  const ts = [
    '@Component({ selector: \'app-a\', imports: [NumberEntryDirective], template: `<input type="number" />` })',
    'export class A {}',
    '@Component({ selector: \'app-b\', imports: [], template: `<input id="b" type="number" />` })',
    'export class B {}',
  ].join('\n');
  assert.deepEqual(unboundNumberInputs({ html: '<input type="number" />', lineOffset: 0 }, ts), []);
  assert.deepEqual(
    unboundNumberInputs({ html: '<input id="b" type="number" />', lineOffset: 2 }, ts).map(
      (f) => f.line,
    ),
    [3],
  );
});

// PR #1728 review: the shared refusal's example must be one every engine reads as a number. "37,5" stays
// unreadable in WebKit's number field (and "37.5" in a field set to a comma locale), so a reader who
// copies the example is refused again. A whole number reads the same with either separator.
test('COMMON.NUMBER_INVALID gives an example every browser reads: a whole number, no decimal separator, never "digits only"', () => {
  const i18nDir = join(appDir, '..', 'assets', 'i18n');
  for (const lang of ['en', 'fr', 'es']) {
    const text = JSON.parse(readFileSync(join(i18nDir, `${lang}.json`), 'utf8')).COMMON
      ?.NUMBER_INVALID;
    assert.equal(typeof text, 'string', `${lang}: COMMON.NUMBER_INVALID is missing`);
    assert.doesNotMatch(text, /\d[.,]\d/, `${lang}: "${text}" gives a decimal example`);
    assert.match(text, /\d/, `${lang}: "${text}" gives no example`);
    // #1728 follow-up: a clinical reading may be decimal (37.5 is valid): never "digits only".
    assert.doesNotMatch(
      text,
      /digits only|only digits|chiffres uniquement|uniquement des chiffres|solo cifras|s[oó]lo d[ií]gitos/i,
      `${lang}: "${text}" says digits only, wrong for a decimal reading`,
    );
  }
});

// Review of #1728 (Rex Medium): "7" then "7e" in the glucose field left the 7's equivalents on screen,
// and a unit change recalculated them, while the field read as no number at all.
test('a value derived from a (numberInput) field is hidden while the field holds no number', () => {
  const all = [];
  for (const { file, text, lineOffset } of templatesIn(appDir)) {
    for (const f of staleDerivedHints(text)) {
      all.push(`${rel(file)}:${f.line + lineOffset} #${f.id || '?'} — ${f.reason}`);
    }
  }
  assert.deepEqual(
    all,
    [],
    'wrap the derived value in @if (!ref.unreadable()) { … } with #ref="numberEntry" on the field',
  );
  // The glucose equivalents are the instance: the scan must keep seeing them.
  const vitals = readFileSync(join(appDir, 'nurse-station', 'nurse-station.html'), 'utf8');
  assert.equal(
    staleDerivedHints(vitals.replace(/#glucose="numberEntry"/, '')).length,
    1,
    'the scan no longer sees the glucose equivalents',
  );
});

test('self-test: a derived hint outside the unreadable check is found; inside it, or a plain hint, is not', () => {
  const field = (attrs) =>
    `<input id="g" type="number" ${attrs} aria-describedby="g-eq" [value]="v()" (numberInput)="set($event)" />`;
  const hint = (body) => `<small id="g-eq">${body}</small>`;
  const found = (html) => staleDerivedHints(html).map((f) => f.describedBy);
  assert.deepEqual(found(field('') + hint('@if (eq(); as o) { {{ o }} }')), ['g-eq']);
  assert.deepEqual(found(field('#g="numberEntry"') + hint('{{ eq() }}')), ['g-eq']);
  assert.deepEqual(
    found(
      field('#g="numberEntry"') + hint('@if (!g.unreadable()) { @if (eq(); as o) { {{ o }} } }'),
    ),
    [],
  );
  // Static text, or an ngModel field (its model goes null), is not a derived value of a stale model.
  assert.deepEqual(found(field('') + hint('In mmol/L')), []);
  assert.deepEqual(
    staleDerivedHints(
      '<input id="g" type="number" aria-describedby="g-eq" [(ngModel)]="v" />' + hint('{{ eq() }}'),
    ),
    [],
  );
});
