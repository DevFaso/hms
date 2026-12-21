// A number field whose text the browser cannot read (`validity.badInput`)
// reports an empty value: a save that does not refuse it sends the reading
// as missing, without a word (the nurse-station vitals Save dropped an
// unreadable temperature beside a valid heart rate). Rule and its terms:
// lib/number-entry-submit-scan.mjs. Every action that sends a number field
// carries the submit guard in the field's form, dialog or scope, or refuses
// unreadable numbers itself (shared/forms/number-entry.ts).
//
// Allowlist: a screen being changed by another open pull request; each entry is
// fixed in the follow-up once it merges, never left silently.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { templatesIn } from './inline-templates.mjs';
import { tags } from './html-tags.mjs';
import { nestedNumbersWithoutSave, uncheckedNumberFindings } from './number-entry-submit-scan.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');
const rel = (file) => relative(appDir, file).split('\\').join('/');

/** `file handler` pairs owned by open pull requests. Empty: QA R110 fixed the three of the PR-1714 review. */
const ALLOWED = new Set([]);

function componentSource(file) {
  if (file.endsWith('.ts')) return readFileSync(file, 'utf8');
  const ts = file.replace(/\.html$/, '.ts');
  return existsSync(ts) ? readFileSync(ts, 'utf8') : '';
}

/**
 * Shared components (by selector) that project their host's fields
 * (`<ng-content>`) and whose own buttons carry the submit guard: the guard's
 * root (their dialog) holds the projected fields.
 */
function guardedHosts(templates) {
  const out = new Set();
  for (const { file, text } of templates) {
    if (!text.includes('<ng-content')) continue;
    const buttons = tags(text).filter((t) => t.type === 'open' && t.name === 'button');
    if (!buttons.some((b) => b.attrs.has('appSubmitGuard') || b.attrs.has('[appSubmitGuard]')))
      continue;
    const selector = /selector:\s*'([\w-]+)'/.exec(componentSource(file))?.[1];
    if (selector) out.add(selector);
  }
  return out;
}

function findings() {
  const templates = templatesIn(appDir);
  const hosts = guardedHosts(templates);
  const out = [];
  for (const { file, text, lineOffset } of templates) {
    for (const f of uncheckedNumberFindings(text, componentSource(file), hosts)) {
      out.push({ key: `${rel(file)} ${f.handler}`, at: `${rel(file)}:${f.line + lineOffset}` });
    }
  }
  return out;
}

test('every action that sends a number field refuses text the browser cannot read', () => {
  const all = findings();
  const found = [
    ...new Set(all.filter((f) => !ALLOWED.has(f.key)).map((f) => `${f.at} ← ${f.key}`)),
  ];
  assert.deepEqual(
    found,
    [],
    "add appSubmitGuard (in the field's form, dialog or data-submit-scope), or refuse with withUnreadableNumbers in the handler",
  );
  // An allowlist entry that no longer matches is fixed: drop it.
  const stale = [...ALLOWED].filter((key) => !all.some((f) => f.key === key));
  assert.deepEqual(stale, [], 'fixed: remove from ALLOWED');
});

const TS = `
  submitVitals(): void {
    this.api.captureVitals(this.form).subscribe();
  }
  save(): void {
    const refusals = withUnreadableNumbers(this.host.nativeElement, IDS, [], 'x');
    if (refusals.length > 0) {
      refuseFields(this.host.nativeElement, refusals, IDS);
      return;
    }
    this.api.save().subscribe();
  }
  ignores(): void {
    const refusals = withUnreadableNumbers(this.host.nativeElement, IDS, [], 'x');
    this.api.save().subscribe();
  }
  guarded(): void {
    if (this.refuseUnreadableNumbers()) return;
    this.api.save().subscribe();
  }
  inverted(): void {
    if (!this.refuseUnreadableNumbers()) return;
    this.api.save().subscribe();
  }
  invertedRefusals(): void {
    const refusals = withUnreadableNumbers(this.host.nativeElement, IDS, [], 'x');
    if (refusals.length === 0) return;
    this.api.save().subscribe();
  }
  invertedLength(): void {
    const refusals = withUnreadableNumbers(this.host.nativeElement, IDS, [], 'x');
    if (!refusals.length) return;
    this.api.save().subscribe();
  }
  invertedVariable(): void {
    const valid = !this.refuseUnreadableNumbers();
    if (valid) return;
    this.api.save().subscribe();
  }
  invertedCount(): void {
    const none = withUnreadableNumbers(this.host.nativeElement, IDS, [], 'x').length === 0;
    if (none) return;
    this.api.save().subscribe();
  }
  invertedHelper(): void {
    const valid = this.isValid();
    if (valid) return;
    this.api.save().subscribe();
  }
  private isValid(): boolean {
    return withUnreadableNumbers(this.host.nativeElement, IDS, [], 'x').length === 0;
  }
  invertedHelperCall(): void {
    const valid = this.payRefusals().length === 0;
    if (valid) return;
    this.api.pay().subscribe();
  }
  calledOnly(): void {
    this.refuseUnreadableNumbers();
    this.api.save().subscribe();
  }
  pay(): void {
    const refusals = this.payRefusals();
    if (refusals.length > 0) return;
    this.api.pay().subscribe();
  }
  private payRefusals(): FieldRefusal[] {
    return withUnreadableNumbers(this.host.nativeElement, IDS, [], 'x');
  }
  async keep(): Promise<void> {
    await firstValueFrom(this.api.keep());
  }
  resetAge(): void {
    this.api.reset().subscribe();
  }
`;

test('self-test: an unguarded dialog save is found; a guard or a handler check clears it', () => {
  const dialog = (button) => `
    <div role="dialog">
      <input id="vf-temp" type="number" />
      <div class="actions"><button (click)="close()">x</button>${button}</div>
    </div>`;
  const unguarded = uncheckedNumberFindings(
    dialog('<button (click)="submitVitals()">ok</button>'),
    TS,
  );
  assert.deepEqual(
    unguarded.map((f) => [f.id, f.handler]),
    [['vf-temp', 'submitVitals']],
  );
  assert.deepEqual(
    uncheckedNumberFindings(
      dialog('<button appSubmitGuard (click)="submitVitals()">ok</button>'),
      TS,
    ),
    [],
  );
  // A check whose result decides a branch that returns refuses: directly, by
  // the refusals it built, or by those a method built and returned.
  for (const handler of ['save', 'guarded', 'pay']) {
    assert.deepEqual(
      uncheckedNumberFindings(dialog(`<button (click)="${handler}()">ok</button>`), TS),
      [],
      handler,
    );
  }
  // Calling the check and sending regardless is no refusal (PR #1714 review).
  // A negated test returns when nothing is refused and sends the unreadable input (PR #1728 review).
  for (const handler of [
    'ignores',
    'calledOnly',
    'inverted',
    'invertedRefusals',
    'invertedLength',
    'invertedVariable',
    'invertedCount',
    'invertedHelper',
    'invertedHelperCall',
  ]) {
    assert.equal(
      uncheckedNumberFindings(dialog(`<button (click)="${handler}()">ok</button>`), TS).length,
      1,
      handler,
    );
  }
  // An async handler that awaits a request sends too.
  assert.equal(
    uncheckedNumberFindings(dialog('<button (click)="keep()">ok</button>'), TS).length,
    1,
  );
  // A reset to the default does not send the field beside it.
  assert.deepEqual(
    uncheckedNumberFindings(dialog('<button (click)="resetAge()">r</button>'), TS),
    [],
  );
});

test('self-test: outside any form or scope a guard reads nothing; a data-submit-scope makes it count', () => {
  const page = (scope) => `
    <section class="card"${scope}>
      <input id="max" type="number" />
      <button appSubmitGuard (click)="submitVitals()">run</button>
    </section>`;
  assert.equal(uncheckedNumberFindings(page(''), TS).length, 1);
  assert.deepEqual(uncheckedNumberFindings(page(' data-submit-scope'), TS), []);
});

test("self-test: a row's Save sends its own quantity, not the form's; a form's secondary action reads only what it lists", () => {
  const form = (rowScope, rowGuard) => `
    <form (ngSubmit)="submitVitals()">
      <input id="qty" type="number" />
      <div class="lot-row"${rowScope}>
        <input id="lot-qty" type="number" />
        <button type="button"${rowGuard} (click)="save2()">save lot</button>
      </div>
      <button type="submit" appSubmitGuard>save</button>
    </form>`;
  const ts = `${TS}\n  save2(): void {\n    this.api.lot().subscribe();\n  }\n`;
  assert.deepEqual(
    uncheckedNumberFindings(form('', ''), ts).map((f) => f.id),
    ['lot-qty'],
  );
  // Guarded but secondary (no scope of its own): it reads only listed fields.
  assert.deepEqual(
    uncheckedNumberFindings(form('', ' appSubmitGuard'), ts).map((f) => f.id),
    ['lot-qty'],
  );
  assert.deepEqual(uncheckedNumberFindings(form(' data-submit-scope', ' appSubmitGuard'), ts), []);
});

test('self-test: fields projected into a shared dialog are sent by its button', () => {
  const html = `
    <app-confirm-dialog (confirmed)="submitVitals()">
      <input id="volume" type="number" />
    </app-confirm-dialog>`;
  assert.equal(uncheckedNumberFindings(html, TS).length, 1);
  assert.deepEqual(uncheckedNumberFindings(html, TS, new Set(['app-confirm-dialog'])), []);
});

// #1728 review (owner's guard): the submit guard skips a number field inside a dialog, `.modal` or
// `[data-submit-scope]` nested in its root (submit-guard.directive.ts reads()), because that container
// has its own Save. A nested container WITHOUT a Save of its own would let "1e" go out as empty.
// No template has that layout (checked 2026-12-20); this keeps it so.
test('a number field in a nested dialog or scope has a Save of its own there, or the enclosing guard lists it', () => {
  const all = [];
  for (const { file, text, lineOffset } of templatesIn(appDir)) {
    for (const f of nestedNumbersWithoutSave(text)) {
      all.push(
        `${relative(appDir, file).split('\\').join('/')}:${f.line + lineOffset} #${f.id || '?'} (guard at line ${f.actionLine + lineOffset})`,
      );
    }
  }
  assert.deepEqual(
    all,
    [],
    "the enclosing appSubmitGuard skips this field (submit-guard.directive.ts reads()): give its container a Save of its own, or list the field in the guard's [submitGuardFields]",
  );
});

test('self-test: a nested editor without its own Save is found; with its own Save, listed, or a plain field, it is not', () => {
  const page = (inner) =>
    `<form (ngSubmit)="save()">
  <input id="qty" type="number" />
  ${inner}
  <button type="submit" appSubmitGuard [submitGuardFields]="['qty'${inner.includes('LIST') ? ", 'dose'" : ''}]">Save</button>
</form>`;
  const ids = (html) => nestedNumbersWithoutSave(html).map((f) => f.id);
  // Nested editor, no Save of its own: the form's Save skips it.
  assert.deepEqual(ids(page('<div data-submit-scope><input id="dose" type="number" /></div>')), [
    'dose',
  ]);
  assert.deepEqual(
    ids(
      page(
        '<div class="modal" role="dialog"><input id="dose" type="number" /><button type="button" (click)="close()">Fermer</button></div>',
      ),
    ),
    ['dose'],
  );
  // Its own Save (a guarded button, or a submit) reads it.
  assert.deepEqual(
    ids(
      page(
        '<div data-submit-scope><input id="dose" type="number" /><button type="button" appSubmitGuard (click)="saveRow()">Enregistrer</button></div>',
      ),
    ),
    [],
  );
  // Review of #1729 (gpt-6.2-astra): a submit inside the container that submits the OUTER form is
  // the enclosing Save, which skips the field: not the container's own.
  assert.deepEqual(
    ids(
      page(
        '<div class="modal"><input id="dose" type="number" /><input type="submit" value="OK" /></div>',
      ),
    ),
    ['dose'],
  );
  assert.deepEqual(
    ids(page('<div data-submit-scope><input id="dose" type="number" /><button>OK</button></div>')),
    ['dose'],
  );
  // A form of its own inside the container, with its submit: its own Save.
  assert.deepEqual(
    ids(
      page(
        '<div class="modal"><form (ngSubmit)="saveDose()"><input id="dose" type="number" /><input type="submit" value="OK" /></form></div>',
      ),
    ),
    [],
  );
  // Review of #1743 (gpt-6.2-astra): a sibling form in the same container saves something else:
  // its submit, or its guard, does not read a field outside it.
  assert.deepEqual(
    ids(
      page(
        '<div class="modal"><input id="dose" type="number" /><form (ngSubmit)="saveNote()"><input type="submit" value="OK" /></form></div>',
      ),
    ),
    ['dose'],
  );
  assert.deepEqual(
    ids(
      page(
        '<div class="modal"><input id="dose" type="number" /><form><button type="button" appSubmitGuard (click)="saveNote()">OK</button></form></div>',
      ),
    ),
    ['dose'],
  );
  // Listed by the enclosing guard: always read.
  assert.deepEqual(
    ids(page('<div data-submit-scope><input id="dose" type="number" /></div><!-- LIST -->')),
    [],
  );
  // A plain field of the form.
  assert.deepEqual(ids(page('')), []);
});
