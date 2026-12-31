import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, resolve, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * QA r127 A-16: the hand-over card of the pharmacy read « 5 comprimé » beside « 5 comprimés ».
 * The first was written `{{ qty }} {{ unit }}` (the unit as stored, always singular), the
 * second went through the `countUnit` pipe (shared/pipes/count-unit.pipe.ts).
 *
 * Rule, on the screens that show medicines and stock: a figure is never followed by a bare
 * unit. `{{ quantity | countUnit: unit }}` writes both; a page that formats the figure itself
 * writes `{{ quantity | number }} {{ quantity | unitForCount: unit }}`.
 *
 * QA r127 A-12 too: an item separator is never on a line of its own in a template (a comma
 * alone on its line is shown after a space: « Contact , Gouttelettes »).
 */
const app = resolve(dirname(fileURLToPath(import.meta.url)), '../src/app');

const MEDICINE_SCREENS = [
  'pharmacy',
  'prescriptions',
  'refills',
  'medication-history',
  'nurse-station/ward-stock',
  'patient-portal/my-medications',
  'patient-portal/prescription-document',
];

function htmlFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    return entry.isDirectory() ? htmlFiles(path) : entry.name.endsWith('.html') ? [path] : [];
  });
}

/** A closing interpolation, then one that names a unit and is not piped. */
const BARE_UNIT = /\}\}\s+\{\{[^}|]*[uU]nit\b[^}|]*\}\}/g;

export function bareUnitsAfterFigure(html) {
  return html.replaceAll('\r\n', '\n').match(BARE_UNIT) ?? [];
}

/** A line that holds a separator and nothing else. */
export function loneSeparators(html) {
  return html
    .replaceAll('\r\n', '\n')
    .split('\n')
    .map((line, index) => ({ line: line.trim(), number: index + 1 }))
    .filter(({ line }) => line === ',' || line === ';');
}

test('the guard sees a bare unit after a figure and accepts the pipes', () => {
  assert.equal(bareUnitsAfterFigure("{{ qty }} {{ rx.unit ?? '' }}").length, 1);
  assert.equal(
    bareUnitsAfterFigure('{{ q | number }}\n  {{ e.unitSnapshot ?? drug.unit }}').length,
    1,
  );
  assert.deepEqual(bareUnitsAfterFigure('{{ qty | countUnit: rx.unit }}'), []);
  assert.deepEqual(
    bareUnitsAfterFigure('{{ q | number }} {{ q | unitForCount: rx.quantityUnit }}'),
    [],
  );
  assert.deepEqual(bareUnitsAfterFigure('<small>({{ drug.unit }})</small>'), []);
});

test('a figure on a medicine or stock screen is never followed by a bare unit', () => {
  const found = MEDICINE_SCREENS.flatMap((screen) =>
    htmlFiles(resolve(app, screen)).flatMap((file) =>
      bareUnitsAfterFigure(readFileSync(file, 'utf8')).map(
        (match) => `${relative(app, file).replaceAll('\\', '/')}: ${match.replace(/\s+/g, ' ')}`,
      ),
    ),
  );
  assert.deepEqual(found, [], 'write the unit with countUnit or unitForCount');
});

test('the guard sees a separator alone on its line', () => {
  assert.equal(loneSeparators('@if (!last) {\n  ,\n}').length, 1);
  assert.deepEqual(loneSeparators("{{ name }}{{ last ? '' : ',' }}"), []);
});

test('no template writes an item separator on a line of its own', () => {
  const found = htmlFiles(app).flatMap((file) =>
    loneSeparators(readFileSync(file, 'utf8')).map(
      ({ number }) => `${relative(app, file).replaceAll('\\', '/')}:${number}`,
    ),
  );
  assert.deepEqual(found, [], 'write the separator against the word before it');
});
