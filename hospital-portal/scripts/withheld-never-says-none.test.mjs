import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import assert from 'node:assert/strict';

/**
 * QA R116-P5-04 (clinical safety): the patient closed sharing, so hospital A's severe penicillin allergy was
 * withheld at hospital B, and B's top alert block said « Aucune allergie, aucun problème… au dossier ». The
 * class: a « none recorded » safety statement (no allergy, no current medication, no weight, blood group not
 * documented, nothing on record) printed while other hospitals' rows are withheld from the read.
 *
 * Every staff template that prints one of those statements decides it next to the withheld signal (the read's
 * `allergiesWithheld` / `recordsWithheld`, or a component's `withheld` / `incomplete()` built from them), so the
 * statement is replaced by « may be incomplete » when anything is withheld. The patient's own portal reads every
 * hospital (nothing is withheld from the patient) and the blood bank works on its own grouping: both are outside.
 */
const SRC = fileURLToPath(new URL('../src/app', import.meta.url));

/** The « none recorded » safety statements. */
const NONE_KEYS = [
  "'STORYBOARD.EMPTY'",
  "'STORYBOARD.NO_KNOWN_ALLERGIES'",
  "'PATIENT_SAFETY.NO_KNOWN_ALLERGIES'",
  "'DASHBOARD.NO_KNOWN_ALLERGIES'",
  "'CHART.NO_ALLERGIES'",
  "'PATIENT_SAFETY.NOT_WEIGHED'",
  "'PATIENTS.ACTIVE_MEDICATIONS_EMPTY'",
  "'PATIENT_SAFETY.NOT_DOCUMENTED'",
];

/** Outside the rule, with the reason. */
const OUTSIDE = {
  'patient-portal/':
    'the patient reads their own record from every hospital: nothing is withheld from them',
  'transfusion/':
    'the blood bank decides on its own grouping; another hospital’s is never a crossmatch basis',
};

/** How far above the statement (in lines) the withheld decision must be. */
const WINDOW = 8;
const WITHHELD = /withheld|Withheld|incomplete\(\)/;

function templates(dir) {
  const out = [];
  for (const name of readdirSync(dir)) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) out.push(...templates(full));
    else if (name.endsWith('.html')) out.push(full);
  }
  return out;
}

export function unguardedStatements(text) {
  const lines = text.split(/\r?\n/);
  const hits = [];
  lines.forEach((line, index) => {
    for (const key of NONE_KEYS) {
      if (!line.includes(key)) continue;
      const above = lines.slice(Math.max(0, index - WINDOW), index + 1).join('\n');
      if (!WITHHELD.test(above)) hits.push(`${index + 1}: ${key}`);
    }
  });
  return hits;
}

test('no « none recorded » safety statement is made without the withheld decision beside it', () => {
  const offenders = [];
  let seen = 0;
  for (const file of templates(SRC)) {
    const rel = relative(SRC, file).replaceAll('\\', '/');
    if (Object.keys(OUTSIDE).some((prefix) => rel.startsWith(prefix))) continue;
    const text = readFileSync(file, 'utf8');
    if (!NONE_KEYS.some((key) => text.includes(key))) continue;
    seen++;
    for (const hit of unguardedStatements(text)) offenders.push(`${rel}:${hit}`);
  }
  assert.ok(seen >= 7, `the statements were found (${seen} templates)`);
  assert.deepEqual(offenders, [], 'a « none recorded » statement made while rows may be withheld');
});

test('the scanner sees an unguarded statement', () => {
  assert.equal(
    unguardedStatements(`@if (x) {\n  {{ 'STORYBOARD.EMPTY' | translate }}\n}`).length,
    1,
  );
  assert.equal(
    unguardedStatements(
      `@if (!s.allergiesWithheld) {\n  {{ 'PATIENT_SAFETY.NO_KNOWN_ALLERGIES' | translate }}\n}`,
    ).length,
    0,
  );
});
