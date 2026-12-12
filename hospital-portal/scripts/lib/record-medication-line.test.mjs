// QA R96-N6: the patient record printed « Métronidazole 250 mg — 250 mg »: the product's
// strength and the dose per intake, with nothing to tell them apart. Every medication line of
// the record is written by the `medicationLine` pipe (product, then the dose named as the dose).
//
// A template under src/app/patients therefore never prints a `dosage` itself, a template that
// prints a medication's name uses the pipe, and the chart review's chronology writes its
// medication rows through it instead of the server's joined title.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join, relative } from 'node:path';

const APP = fileURLToPath(new URL('../../src/app/', import.meta.url));
const RECORD = join(APP, 'patients');

function walk(dir, out = []) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) walk(path, out);
    else out.push(path);
  }
  return out;
}

// Comments are blanked in place (line numbers kept), as the other template scanners do.
const withoutComments = (template) =>
  template.replace(/<!--[\s\S]*?-->/g, (comment) => comment.replace(/[^\n]/g, ' '));

/** What a record template gets wrong about a medication line. */
export function medicationLineProblems(template) {
  const html = withoutComments(template);
  const problems = [];
  if (/\.(?:dosage|doseUnit)\b/.test(html)) {
    problems.push('prints a dosage itself: write it with the medicationLine pipe');
  }
  if (/\.medicationName\b/.test(html) && !/\|\s*medicationLine\b/.test(html)) {
    problems.push('prints a medication without the medicationLine pipe');
  }
  return problems;
}

/** The chronology must write a MEDICATION row through the pipe before it falls back to the title. */
export function chronologyProblems(template) {
  const html = withoutComments(template);
  const title = html.indexOf('{{ event.title }}');
  if (title < 0) return [];
  const branch = /event\.section === 'MEDICATION'[\s\S]*?\|\s*medicationLine\b/.exec(html);
  return branch && branch.index < title
    ? []
    : ['the chronology prints a medication row from the raw server title'];
}

test('no template of the patient record writes a medication line by hand', () => {
  const problems = [];
  let piped = 0;
  for (const file of walk(RECORD)) {
    if (!file.endsWith('.html')) continue;
    const template = readFileSync(file, 'utf8');
    if (/\|\s*medicationLine\b/.test(withoutComments(template))) piped++;
    for (const problem of [...medicationLineProblems(template), ...chronologyProblems(template)]) {
      problems.push(`${relative(APP, file)} — ${problem}`);
    }
  }
  // The chart review and the summary's active medications.
  assert.ok(piped >= 2, `expected the record's medication lines to use the pipe, found ${piped}`);
  assert.deepEqual(problems, []);
});

test('the pipe names the dose in the three languages', () => {
  for (const lang of ['fr', 'en', 'es']) {
    const labels = JSON.parse(
      readFileSync(new URL(`../../src/assets/i18n/${lang}.json`, import.meta.url), 'utf8'),
    );
    const label = labels.PATIENTS?.MEDICATION_DOSE ?? '';
    assert.match(label, /\{\{dose\}\}/, lang);
    assert.notEqual(label.trim(), '{{dose}}', `${lang}: the dose must be named`);
  }
  const pipe = readFileSync(join(APP, 'shared/pipes/medication-line.pipe.ts'), 'utf8');
  assert.match(pipe, /'PATIENTS\.MEDICATION_DOSE'/);
});

test('self-test: the scan sees a hand-written dose and a raw chronology title', () => {
  assert.equal(medicationLineProblems('<td>{{ m.dosage || "—" }}</td>').length, 1);
  assert.equal(
    medicationLineProblems('<td>{{ m.medicationName }} — {{ m.dosage }}</td>').length,
    2,
  );
  assert.equal(medicationLineProblems('<td>{{ m.medicationName }}</td>').length, 1);
  assert.deepEqual(medicationLineProblems('<td>{{ m | medicationLine }}</td>'), []);
  assert.deepEqual(
    medicationLineProblems(
      '<td>{{ m.medicationName }}</td><td>{{ m | medicationLine: "dose" }}</td>',
    ),
    [],
  );
  // A comment that quotes the old form is not a rendering.
  assert.deepEqual(medicationLineProblems('<!-- was {{ m.dosage }} --><p>x</p>'), []);

  assert.equal(chronologyProblems('@if (event.title) { <p>{{ event.title }}</p> }').length, 1);
  assert.deepEqual(
    chronologyProblems(
      `@if (event.section === 'MEDICATION') { <p>{{ timelineMedication(event) | medicationLine }}</p> }
       @else if (event.title) { <p>{{ event.title }}</p> }`,
    ),
    [],
  );
  // The pipe after the raw title does not cover the medication row.
  assert.equal(
    chronologyProblems(
      `@if (event.title) { <p>{{ event.title }}</p> }
       @else if (event.section === 'MEDICATION') { <p>{{ x | medicationLine }}</p> }`,
    ).length,
    1,
  );
  assert.deepEqual(chronologyProblems('<p>no chronology here</p>'), []);
});
