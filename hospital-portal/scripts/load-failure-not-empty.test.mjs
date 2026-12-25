import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { compare, invalidPins, loadBaseline, writeBaseline } from './lib/baseline.mjs';
import { componentSources } from './lib/component-sources.mjs';
import { scanLoadFailure } from './lib/load-failure-scan.mjs';

/**
 * QA r117: the dispensing queue said « Aucune ordonnance en attente de dispensation » while the
 * server was not answering and thirteen orders were waiting. A list whose read failed says so,
 * with a retry (`<app-list-load-failed>`); its empty state is what a successful read of zero rows
 * shows.
 *
 * The scan (lib/load-failure-scan.mjs) reports every read that fills a list whose template has an
 * empty branch and raises no failure flag the template reads. The pharmacy screens and the clinical work lists
 * fixed with the defect are clean and must stay so. The lists not converted yet are pinned in
 * scripts/load-failure-baseline.json: a pin may only go (a stale pin fails), and a new list is
 * never pinned to pass. `node scripts/load-failure-not-empty.test.mjs --write-baseline` rewrites
 * the pins (read the diff, and give each new pin its reason).
 */
const here = dirname(fileURLToPath(import.meta.url));
const portal = resolve(here, '..');
const baselinePath = resolve(here, 'load-failure-baseline.json');

const MUST_BE_CLEAN = [
  'src/app/pharmacy/dispensing.ts',
  'src/app/pharmacy/mtm-review.ts',
  'src/app/pharmacy/pharmacy-claims.ts',
  'src/app/pharmacy/pharmacy-registry.ts',
  'src/app/pharmacy/pharmacy-checkout.ts',
  'src/app/pharmacy/controlled-register.ts',
  'src/app/pharmacy/pharmacy-reconciliation.ts',
  'src/app/pharmacy/goods-receipt.ts',
  'src/app/lab/lab-results/lab-results.ts',
  'src/app/imaging/imaging.ts',
  'src/app/reception/recalls-panel/recalls-panel.component.ts',
  'src/app/reception/payment-pending-panel/payment-pending-panel.component.ts',
  'src/app/transfusion/transfusion.ts',
  'src/app/prescriptions/prescriptions.ts',
  'src/app/appointments/appointment-list.ts',
  'src/app/mortality/mortality.ts',
  'src/app/transfusion/o-positive-releases/o-positive-releases.component.ts',
  'src/app/transfusion/incompatible-releases/incompatible-releases.component.ts',
  'src/app/shared/list-load-failed/list-load-failed.component.ts',
];

const COMMENT = [
  'QA r117: lists whose template has an empty branch and whose read raises no failure flag the',
  'template reads (scripts/lib/load-failure-scan.mjs). A failed read shows the empty state there.',
  'Fix: a loadFailed signal raised in the error path, <app-list-load-failed> in the template, the',
  'empty state only when the read succeeded; then delete the pin. Never add a pin for a new list.',
];

function findings() {
  const out = [];
  for (const { file, text } of componentSources()) {
    if (!text.includes('@Component(')) continue;
    const url = /templateUrl:\s*['"]([^'"]+)['"]/.exec(text);
    let template = text;
    if (url) {
      const path = resolve(portal, dirname(file), url[1]);
      if (!existsSync(path)) continue;
      template = readFileSync(path, 'utf8');
    }
    for (const hit of scanLoadFailure(text, template)) {
      out.push({ ...hit, file, id: `${file}::${hit.rule}::${hit.anchor}` });
    }
  }
  return out;
}

if (process.argv.includes('--write-baseline')) {
  writeBaseline(baselinePath, findings(), COMMENT, loadBaseline(baselinePath));
}

const component = (body) => `
  @Component({ selector: 'app-x', templateUrl: './x.html' })
  export class X {
    rows = signal<Row[]>([]);
    loading = signal(false);
    loadFailed = signal(false);
    state = signal<'loading' | 'ready' | 'error'>('loading');
    ${body}
  }`;
const EMPTY = `@if (loading()) { … } @else if (rows().length === 0) { <p>None</p> }`;
const EMPTY_WITH_FLAG = `@if (loadFailed()) { <app-list-load-failed /> } ${EMPTY}`;
const anchors = (source, template) => scanLoadFailure(source, template).map((f) => f.anchor);

test('a read whose error path only stops the spinner is reported', () => {
  const source = component(`
    load() {
      this.svc.list().subscribe({
        next: (rows) => { this.rows.set(rows); this.loading.set(false); },
        error: () => { this.loading.set(false); this.toast.error('x'); },
      });
    }`);
  assert.deepEqual(anchors(source, EMPTY), ['rows']);
  // The r117 shape exactly: the template has the flag, the error path never raises it.
  assert.deepEqual(anchors(source, EMPTY_WITH_FLAG), ['rows']);
});

test('a read with no error path, or one that empties the list, is reported', () => {
  assert.deepEqual(
    anchors(
      component(`load() { this.svc.list().subscribe((rows) => this.rows.set(rows)); }`),
      EMPTY,
    ),
    ['rows'],
  );
  assert.deepEqual(
    anchors(
      component(`
        load() {
          this.svc.list().subscribe({
            next: (rows) => this.rows.set(rows),
            error: () => this.rows.set([]),
          });
        }`),
      `@for (row of rows(); track row.id) { … } @empty { <p>None</p> }`,
    ),
    ['rows'],
  );
});

test('a failure flag the template reads clears the list', () => {
  const source = component(`
    load() {
      this.svc.list().subscribe({
        next: (rows) => { this.rows.set(rows); this.loadFailed.set(false); },
        error: () => this.loadFailed.set(true),
      });
    }`);
  assert.deepEqual(anchors(source, EMPTY_WITH_FLAG), []);
  // A flag nobody shows is no failure state.
  assert.deepEqual(anchors(source, EMPTY), ['rows']);
});

test('clearing the flag is not raising it', () => {
  const source = component(`
    load() {
      this.svc.list().subscribe({
        next: (rows) => this.rows.set(rows),
        error: () => this.loadFailed.set(false),
      });
    }`);
  assert.deepEqual(anchors(source, EMPTY_WITH_FLAG), ['rows']);
});

test('the flag may be raised one call deep, by a local function, or as a state', () => {
  const viaMethod = component(`
    load() {
      this.svc.list().subscribe({ next: (rows) => this.apply(rows), error: () => this.failed() });
    }
    private apply(rows: Row[]) { this.rows.set(rows); }
    private failed() { this.loadFailed.set(true); }`);
  assert.deepEqual(anchors(viaMethod, EMPTY_WITH_FLAG), []);

  const viaLocal = component(`
    load() {
      const failed = () => { this.loadFailed.set(true); };
      this.svc.list().subscribe({ next: (rows) => this.rows.set(rows), error: failed });
    }`);
  assert.deepEqual(anchors(viaLocal, EMPTY_WITH_FLAG), []);

  const viaState = component(`
    load() {
      this.svc.list().subscribe({
        next: (rows) => { this.rows.set(rows); this.state.set('ready'); },
        error: () => this.state.set('error'),
      });
    }`);
  assert.deepEqual(anchors(viaState, `@if (state() === 'error') { … } ${EMPTY}`), []);
});

test('a try/catch read is held to the same rule', () => {
  const read = (catchBody) =>
    component(`
      async load() {
        try { this.rows.set(await firstValueFrom(this.svc.list())); }
        catch { ${catchBody} }
      }`);
  assert.deepEqual(anchors(read(`this.loading.set(false);`), EMPTY_WITH_FLAG), ['rows']);
  assert.deepEqual(anchors(read(`this.loadFailed.set(true);`), EMPTY_WITH_FLAG), []);
});

test('a list derived by a computed is traced to the list that is read', () => {
  const source = `
    @Component({ selector: 'app-x', templateUrl: './x.html' })
    export class X {
      rows = signal<Row[]>([]);
      term = signal('');
      filtered = computed(() => this.rows().filter((row) => row.name.includes(this.term())));
      load() {
        this.svc.list().subscribe({ next: (rows) => this.rows.set(rows), error: () => undefined });
        this.svc.term().subscribe({ next: (term) => this.term.set(term) });
      }
    }`;
  assert.deepEqual(anchors(source, `@if (!filtered().length) { <p>None</p> }`), ['rows']);
});

test('every read that fills the list is held to it, not only the first', () => {
  // The r117 review: one read with its failure state hid a second read of the same list that had
  // none (the « critical » tab of the lab results, the Results view of imaging).
  const source = component(`
    load() {
      this.svc.list().subscribe({
        next: (rows) => this.rows.set(rows),
        error: () => this.loadFailed.set(true),
      });
    }
    loadOther() {
      this.svc.other().subscribe({
        next: (rows) => this.rows.set(rows),
        error: () => this.toast.error('x'),
      });
    }`);
  const found = scanLoadFailure(source, EMPTY_WITH_FLAG);
  assert.deepEqual(
    found.map((f) => f.anchor),
    ['rows'],
  );
  assert.match(source.split('\n')[found[0].line - 1], /other\(\)\.subscribe/);
});

test('a handler that puts the answer back after a write is excused only with its reason', () => {
  const save = (comment) =>
    component(`
      load() {
        this.svc.list().subscribe({
          next: (rows) => this.rows.set(rows),
          error: () => this.loadFailed.set(true),
        });
      }
      save() {
        ${comment}
        this.svc.save().subscribe({
          next: (rows) => this.rows.set(rows),
          error: (err) => this.toast.error(refusalReason(err)),
        });
      }`);
  assert.deepEqual(anchors(save(''), EMPTY_WITH_FLAG), ['rows']);
  assert.deepEqual(anchors(save('// load-failure-ok:'), EMPTY_WITH_FLAG), ['rows']);
  assert.deepEqual(
    anchors(save('// load-failure-ok: a save; its refusal is said in the toast'), EMPTY_WITH_FLAG),
    [],
  );
});

test('an @else of « has rows », and an @let of « is empty », are empty branches', () => {
  const source = component(`load() { this.svc.list().subscribe((rows) => this.rows.set(rows)); }`);
  assert.deepEqual(anchors(source, `@if (rows().length > 0) { … } @else { <p>None</p> }`), [
    'rows',
  ]);
  assert.deepEqual(anchors(source, `@if (rows().length) { … } @else { <p>None</p> }`), ['rows']);
  assert.deepEqual(anchors(source, `<ul *ngIf="rows().length > 0; else none"></ul>`), ['rows']);
  assert.deepEqual(anchors(source, `@let none = rows().length === 0; @if (none) { <p>None</p> }`), [
    'rows',
  ]);
  // « has rows » with no @else shows nothing when empty: no empty state to get wrong.
  assert.deepEqual(anchors(source, `@if (rows().length > 0) { … }`), []);
});

test('a flag named only in an HTML comment is read by nobody', () => {
  const source = component(`
    load() {
      this.svc.list().subscribe({
        next: (rows) => this.rows.set(rows),
        error: () => this.loadFailed.set(true),
      });
    }`);
  assert.deepEqual(anchors(source, `<!-- loadFailed() is shown elsewhere --> ${EMPTY}`), ['rows']);
  // And an empty test that sits in a comment is no empty branch.
  assert.deepEqual(anchors(source, `<!-- @if (rows().length === 0) { None } -->`), []);
});

test('a template with no empty branch is not scanned', () => {
  const source = component(`load() { this.svc.list().subscribe((rows) => this.rows.set(rows)); }`);
  assert.deepEqual(anchors(source, `@for (row of rows(); track row.id) { … }`), []);
});

test('the dispensing queue and the lists fixed with it keep their failure state', () => {
  const dirty = new Set(findings().map((f) => f.file));
  assert.deepEqual(
    MUST_BE_CLEAN.filter((file) => dirty.has(file)),
    [],
  );
  for (const file of MUST_BE_CLEAN) assert.ok(existsSync(resolve(portal, file)), file);
});

test('no other list gains an empty state without a failure state, and no pin is stale', () => {
  const baseline = loadBaseline(baselinePath);
  const { fresh, stale } = compare(findings(), baseline);
  assert.deepEqual(
    fresh.map((f) => `${f.file}:${f.line}: ${f.message}`),
    [],
    'a failed read must raise a flag the template reads (see <app-list-load-failed>)',
  );
  assert.deepEqual(stale, [], 'the list was fixed: delete its pin in load-failure-baseline.json');
  assert.deepEqual(invalidPins(baseline), []);
  for (const id of Object.keys(baseline.pinned)) {
    assert.ok(!MUST_BE_CLEAN.includes(id.split('::')[0]), `${id} is in a file that must be clean`);
  }
});
