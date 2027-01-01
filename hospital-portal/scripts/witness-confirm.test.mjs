import { readFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import { test } from 'node:test';
import assert from 'node:assert/strict';

/**
 * QA D2679 (r65 → r77): the witness of a controlled-drug movement was a name picked in a list, and never
 * confirmed. The class: a witness picker of the pharmacy with nothing for the witness to do. Every `<select>`
 * of the pharmacy screens that lists `witnessCandidates()` must be followed, in the same field, by
 * `<app-witness-confirm>` bound to the same choice; a new witness picker cannot ship without it.
 *
 * The server is the gate (ControlledStockWitness refuses a movement whose witness has not confirmed, and
 * ControlledStockWitnessTest pins it); this keeps the place where the witness acts on every form.
 */
const PHARMACY = fileURLToPath(new URL('../src/app/pharmacy/', import.meta.url));
const read = (path) => readFileSync(path, 'utf8');

const templates = readdirSync(PHARMACY)
  .filter((name) => name.endsWith('.html'))
  .map((name) => ({ name, html: read(join(PHARMACY, name)) }));

/** Each witness `<select>…</select>` of a template, with what follows it. */
function witnessPickers(html) {
  const pickers = [];
  const select = /<select\b[^>]*>[\s\S]*?<\/select>/g;
  for (const match of html.matchAll(select)) {
    if (!match[0].includes('witnessCandidates()')) continue;
    const model = /\[\(ngModel\)\]="([^"]+)"/.exec(match[0])?.[1];
    pickers.push({
      model,
      after: html.slice(match.index + match[0].length, match.index + match[0].length + 500),
    });
  }
  return pickers;
}

test('the pharmacy has witness pickers to guard (not vacuous)', () => {
  const count = templates.reduce((n, t) => n + witnessPickers(t.html).length, 0);
  assert.ok(count >= 6, `only ${count} witness picker(s) found`);
});

for (const { name, html } of templates) {
  for (const picker of witnessPickers(html)) {
    test(`${name}: the witness picked in ${picker.model} confirms`, () => {
      assert.ok(picker.model, `${name} has a witness picker with no model`);
      const confirm = /^\s*(?:<!--[\s\S]*?-->\s*)?<app-witness-confirm\b([^>]*)\/>/.exec(
        picker.after,
      );
      assert.ok(confirm, `${name}: nothing for the witness of ${picker.model} to confirm with`);
      assert.ok(
        confirm[1].includes(`[witnessId]="${picker.model}"`),
        `${name}: the confirmation is not bound to ${picker.model}`,
      );
      assert.match(confirm[1], /\[candidates\]="witnessCandidates\(\)"/);
      assert.match(confirm[1], /fieldId="\w+Secret"/);
    });
  }
}

/**
 * QA R117-D-13: the same class for the second person of a manual stock adjustment. Every `<select>` of the
 * pharmacy screens that lists `secondPersonCandidates()` is followed, in the same field, by
 * `<app-witness-confirm>` bound to the same choice and to the pharmacy service's own call for it. The server
 * is the gate (StockAdjustmentSecondPerson refuses a second person who has not confirmed).
 */
function secondPersonPickers(html) {
  const pickers = [];
  for (const match of html.matchAll(/<select\b[^>]*>[\s\S]*?<\/select>/g)) {
    if (!match[0].includes('secondPersonCandidates()')) continue;
    pickers.push({
      model: /\[\(ngModel\)\]="([^"]+)"/.exec(match[0])?.[1],
      after: html.slice(match.index + match[0].length, match.index + match[0].length + 500),
    });
  }
  return pickers;
}

test('every second-person picker of the pharmacy has the second person confirm', () => {
  let count = 0;
  for (const { name, html } of templates) {
    for (const picker of secondPersonPickers(html)) {
      count++;
      assert.ok(picker.model, `${name} has a second-person picker with no model`);
      const confirm = /^\s*(?:<!--[\s\S]*?-->\s*)?<app-witness-confirm\b([^>]*)\/>/.exec(
        picker.after,
      );
      assert.ok(
        confirm,
        `${name}: nothing for the second person of ${picker.model} to confirm with`,
      );
      assert.ok(confirm[1].includes(`[witnessId]="${picker.model}"`));
      assert.match(confirm[1], /\[candidates\]="secondPersonCandidates\(\)"/);
      assert.match(confirm[1], /\[confirmWith\]="confirmSecondPerson"/);
      // Review of #1926: the form knows when the second person has confirmed, and when that has run out.
      assert.match(confirm[1], /\(confirmed\)="onSecondPersonConfirmed\(\$event\)"/);
      assert.match(confirm[1], /\(expired\)="secondPersonConfirmedId\.set\(null\)"/);
      assert.match(confirm[1], /fieldId="\w+Secret"/);
    }
  }
  assert.ok(count >= 1, 'no second-person picker found (vacuous)');
  const service = read(
    fileURLToPath(new URL('../src/app/services/pharmacy.service.ts', import.meta.url)),
  );
  assert.match(
    service,
    /confirmAdjustmentSecondPerson\([\s\S]{0,300}'\/pharmacy\/stock-transactions\/second-person-confirmations',[\s\S]{0,80}\{ witnessedBy, secret \}/,
  );
});

test('the secret is posted in the body of the one confirmation call, never put in a URL or kept', () => {
  const service = read(
    fileURLToPath(new URL('../src/app/services/pharmacy.service.ts', import.meta.url)),
  );
  assert.match(
    service,
    /confirmWitness\([\s\S]{0,300}'\/pharmacy\/stock-transactions\/witness-confirmations',[\s\S]{0,80}\{ witnessedBy, secret \}/,
  );
  const component = read(join(PHARMACY, 'witness-confirm', 'witness-confirm.component.ts'));
  assert.doesNotMatch(component, /localStorage|sessionStorage/);
  // Cleared on success and on refusal.
  assert.ok((component.match(/this\.secret\.set\(''\);/g) ?? []).length >= 2);
});

/**
 * QA R97-28: the same class at the bedside. The witness of a controlled dose was a name picked in a list.
 * The one witness picker of the station MAR and the eMAR holds the confirmation itself, bound to the
 * colleague picked and to the nurse service's own call; both dose dialogs use that picker and wait for
 * the confirmation. The server is the gate (ControlledAdministrationWitness refuses a dose whose witness
 * has not confirmed); this keeps the place where the witness acts in both dialogs.
 */
const APP = fileURLToPath(new URL('../src/app/', import.meta.url));

test('the bedside witness picker has the witness confirm, through the nurse service', () => {
  const picker = read(join(APP, 'nurse-station', 'witness-picker', 'witness-picker.component.ts'));
  const confirm = /<app-witness-confirm\b([^>]*)\/>/.exec(picker);
  assert.ok(confirm, 'the bedside witness picker has nothing for the witness to confirm with');
  assert.match(confirm[1], /\[witnessId\]="selected\(\)"/);
  assert.match(confirm[1], /\[candidates\]="candidates\(\)"/);
  assert.match(confirm[1], /\[confirmWith\]="confirmAtBedside"/);
  assert.match(
    picker,
    /confirmAtBedside = [\s\S]{0,120}confirmAdministrationWitness\(witnessId, secret\)/,
  );
  const service = read(join(APP, 'services', 'nurse-task.service.ts'));
  assert.match(
    service,
    /confirmAdministrationWitness\([\s\S]{0,300}\/medications\/mar\/witness-confirmations`,[\s\S]{0,80}\{ witnessUserId, secret \}/,
  );
  assert.doesNotMatch(picker, /localStorage|sessionStorage/);
});

for (const dialog of ['nurse-station/nurse-station', 'nurse-station/emar/emar.component']) {
  test(`${dialog}: a controlled dose waits for the witness's confirmation`, () => {
    const html = read(join(APP, `${dialog}.html`));
    const picker = /<app-witness-picker\b([^>]*)\/>/.exec(html);
    assert.ok(picker, `${dialog} gives a controlled dose without the witness picker`);
    assert.match(picker[1], /\(confirmedChange\)="witnessConfirmed\.set\(\$event\)"/);
    assert.match(picker[1], /\(wasteChange\)="doseWaste\.set\(\$event\)"/);
    const code = read(join(APP, `${dialog}.ts`));
    assert.match(
      code,
      /!this\.witnessConfirmed\(\)/,
      `${dialog} never asks whether the witness confirmed`,
    );
    assert.match(code, /wasteFields\(this\.doseWaste\(\)\)/);
  });
}
