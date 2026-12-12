// QA PR12: a panel embedded in the patient record must not ask for a hospital the record
// already has. The record gives each such panel `recordHospitalId()` (the selected hospital,
// else the one the patient is registered at), and its own scope chip cannot be cleared.
//
// The scan finds the panels by what they do, not by a list: any component whose template shows
// a hospital prompt (a hospital picker, or a « choose / select a hospital » message) and that
// takes a `hospitalId` input. Each use of one in a template under src/app/patients must bind
// that input to the record's hospital.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, existsSync } from 'node:fs';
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

const PROMPT =
  /<app-hospital-typeahead\b|'[A-Z_.]*(?:CHOOSE_HOSPITAL|SELECT_HOSPITAL|HOSPITAL_CONTEXT)'/;
const HOSPITAL_INPUT = /@Input\([^)]*\)\s*hospitalId\b|\bhospitalId\s*=\s*input[<(.]/;

/** The selector of a component that prompts for a hospital and takes one as an input, or null. */
export function promptingSelector(componentSource, templateSource) {
  if (!PROMPT.test(templateSource) || !HOSPITAL_INPUT.test(componentSource)) return null;
  return /selector:\s*'([^']+)'/.exec(componentSource)?.[1] ?? null;
}

/** Every opening tag of `selector` in a template, with its attributes. */
function tagsOf(template, selector) {
  const tags = [];
  const open = new RegExp(`<${selector}(?=[\\s/>])`, 'g');
  for (let m = open.exec(template); m; m = open.exec(template)) {
    const end = template.indexOf('>', m.index);
    tags.push(template.slice(m.index, end < 0 ? template.length : end + 1));
  }
  return tags;
}

/** The uses of prompting panels in a record template that are not given the record's hospital. */
export function unboundPanels(template, selectors) {
  const problems = [];
  for (const selector of selectors) {
    for (const tag of tagsOf(template, selector)) {
      if (!/\[hospitalId\]="recordHospitalId\(\)"/.test(tag)) {
        problems.push(`${selector}: [hospitalId]="recordHospitalId()" is missing`);
      }
    }
  }
  return problems;
}

/** The record's scope chips that could still be cleared to « all hospitals ». */
export function clearableChips(template) {
  return tagsOf(template, 'app-hospital-scope-chip').filter(
    (tag) => !/\[hospitalRequired\]="true"/.test(tag),
  );
}

function promptingSelectors() {
  const selectors = new Set();
  for (const file of walk(APP)) {
    if (!file.endsWith('.ts') || file.endsWith('.spec.ts')) continue;
    const source = readFileSync(file, 'utf8');
    const templateUrl = /templateUrl:\s*'([^']+)'/.exec(source)?.[1];
    const templateFile = templateUrl ? join(file, '..', templateUrl) : null;
    const template =
      templateFile && existsSync(templateFile) ? readFileSync(templateFile, 'utf8') : source;
    const selector = promptingSelector(source, template);
    if (selector) selectors.add(selector);
  }
  return selectors;
}

test('the scan knows the panels that prompt for a hospital', () => {
  const selectors = promptingSelectors();
  assert.ok(selectors.has('app-nursing-notes-panel'), [...selectors].join(', '));
  assert.ok(selectors.has('app-front-desk-visit-history'), [...selectors].join(', '));
});

test('every hospital-prompting panel of the patient record is given the record’s hospital', () => {
  const selectors = promptingSelectors();
  const problems = [];
  let uses = 0;
  for (const file of walk(RECORD)) {
    if (!file.endsWith('.html')) continue;
    const template = readFileSync(file, 'utf8');
    for (const selector of selectors) uses += tagsOf(template, selector).length;
    for (const problem of unboundPanels(template, selectors)) {
      problems.push(`${relative(APP, file)} — ${problem}`);
    }
    for (const tag of clearableChips(template)) {
      problems.push(
        `${relative(APP, file)} — the record's hospital chip must carry [hospitalRequired]="true": ${tag.replace(/\s+/g, ' ')}`,
      );
    }
  }
  assert.ok(uses >= 3, `expected the record to embed its prompting panels, found ${uses}`);
  assert.deepEqual(problems, []);
});

test('the record resolves its hospital from the scope, then from the patient’s registration', () => {
  const source = readFileSync(join(RECORD, 'patient-detail.ts'), 'utf8');
  const body = /recordHospitalId\(\): string \| null \{([\s\S]*?)\n {2}\}/.exec(source)?.[1] ?? '';
  assert.match(body, /scopedHospitalId\(\)/);
  assert.match(body, /patient\(\)\?\.hospitalId/);
  assert.match(body, /isSuperAdmin\(\)/);
});

test('self-test: the scan sees a prompting panel, an unbound use and a clearable chip', () => {
  const component = `@Component({ selector: 'app-x-panel', templateUrl: './x.html' })
    export class X { @Input() hospitalId?: string | null; }`;
  assert.equal(
    promptingSelector(component, `<p>{{ 'X.CHOOSE_HOSPITAL' | translate }}</p>`),
    'app-x-panel',
  );
  assert.equal(promptingSelector(component, '<app-hospital-typeahead />'), 'app-x-panel');
  assert.equal(
    promptingSelector(
      `@Component({ selector: 'app-y' }) export class Y { readonly hospitalId = input<string>(); }`,
      `{{ 'PATIENTS.VISIT_HISTORY.SELECT_HOSPITAL' | translate }}`,
    ),
    'app-y',
  );
  // No prompt, or no input to receive the hospital: not a panel of this class.
  assert.equal(promptingSelector(component, '<p>notes</p>'), null);
  assert.equal(
    promptingSelector(
      `@Component({ selector: 'app-z' }) export class Z {}`,
      '<app-hospital-typeahead />',
    ),
    null,
  );

  const selectors = new Set(['app-x-panel']);
  assert.deepEqual(
    unboundPanels('<app-x-panel [patientId]="id" [hospitalId]="recordHospitalId()" />', selectors),
    [],
  );
  assert.equal(unboundPanels('<app-x-panel [patientId]="id" />', selectors).length, 1);
  assert.equal(
    unboundPanels(
      '<app-x-panel\n  [patientId]="id"\n  [hospitalId]="scopedHospitalId()"\n/>',
      selectors,
    ).length,
    1,
  );
  // A longer selector that merely starts the same way is another component.
  assert.deepEqual(unboundPanels('<app-x-panel-list />', selectors), []);

  assert.equal(clearableChips('<app-hospital-scope-chip [preserveScope]="true" />').length, 1);
  assert.equal(
    clearableChips(
      '<app-hospital-scope-chip\n [preserveScope]="true"\n [hospitalRequired]="true"\n/>',
    ).length,
    0,
  );
});
