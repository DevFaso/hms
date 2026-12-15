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
/** A date field of a template for the region and loader scans: the date field, or the date-and-time pair that holds one (QA R101-06). */
const isDateField = (name, attrs) =>
  (name === 'input' && FIELD.test(attrs)) || name === 'app-date-time-field';

/** A `.ts` file without its block comments (docs quote the markup); an `.html` is returned whole. */
function stripComments(text, file) {
  text = text.replace(/\r\n?/g, '\n');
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

// QA R101-12: an « Appliquer » beside a date field sent its request while the field showed a date
// it refuses. The submit guard (shared/forms/date-submit-guard.ts) holds every button of the
// field's region: its form, its dialog, or an element marked `data-submit-scope` /
// `data-date-guard-region`. A field outside every region is held by nothing, so each one is listed
// here with why no button can commit it. A new filter bar with a button gets
// `data-date-guard-region` on the element that wraps its fields and its button.
// r101 follow-up: the tag name is matched whole: `<form-row>` and `<dialog-content>` are not regions.
// QA R101-06 review: a shared dialog component (its template wraps the projected content in
// appModalDialog) is a dialog region at every use; DIALOG_COMPONENTS is checked against its template below.
const DIALOG_COMPONENTS = ['app-reason-dialog'];
const REGION =
  /^<(?:form|dialog|app-reason-dialog)(?=[\s/>])|\brole\s*=\s*"(?:dialog|alertdialog)"|\baria-modal\s*=\s*"true"|\bclass\s*=\s*"[^"]*(?<![\w-])modal(?![\w-])[^"]*"|\bappModalDialog\b|\bappDialogA11y\b|\bappDialogFocus\b|\bdata-submit-scope\b|\bdata-date-guard-region\b/;

const VOID_TAGS = new Set(['input', 'br', 'hr', 'img', 'meta', 'link', 'col', 'source', 'wbr']);

/** `file` → how many of its date fields stand outside every region, and why that is safe. */
const OUTSIDE_REGION_ALLOWED = new Map([
  ['appointments/appointment-list.html', [2, 'filters the loaded list on change; no button']],
  ['billing/cash-session/cash-session.component.html', [1, 'reloads on change; no button']],
  ['dashboard/doctor-worklist/doctor-worklist.html', [1, 'filters on change; no button']],
  ['imaging/imaging.html', [2, 'filters on change; the only button clears the dates']],
  ['mortality/mortality.html', [2, 'reloads on (change), which a refused draft never fires']],
  ['on-call/on-call.html', [2, 'reloads on (change), which a refused draft never fires']],
  ['pharmacy/pharmacy-reconciliation.html', [1, 'reloads on change; no button']],
  ['pharmacy/stock-adjustment.html', [2, 'filters on change; the only button clears the filters']],
  [
    'pharmacy/stock-consumption.html',
    [2, "reloads on change; the error banner's Retry checks the fields itself (see below)"],
  ],
  [
    'reception/reception-cockpit/reception-cockpit.component.html',
    [1, 'reloads on change; Refresh checks the field itself (see below)'],
  ],
  [
    'super-admin/providers/provider-evidence-form/provider-evidence-form.html',
    [3, 'a child form: both hosts mount it inside a data-submit-scope card or a dialog'],
  ],
]);

/** The line of each `appDateField` input of a template that no guard region contains. */
export function dateFieldsOutsideRegion(text) {
  const stack = [];
  const found = [];
  for (const m of text.matchAll(/<(\/?)([a-zA-Z][\w-]*)((?:"[^"]*"|'[^']*'|[^>"'])*)>/g)) {
    const [tag, closing, name, attrs] = m;
    if (closing) {
      const at = stack.map((s) => s.name).lastIndexOf(name);
      if (at >= 0) stack.length = at;
      continue;
    }
    if (isDateField(name, attrs) && !stack.some((s) => REGION.test(s.tag))) {
      found.push(text.slice(0, m.index).split('\n').length);
    }
    if (!VOID_TAGS.has(name) && !/\/\s*$/.test(attrs)) stack.push({ name, tag });
  }
  return found;
}

test('the scan tells a date field inside a guard region from one outside', () => {
  const field = '<input appDateField [(ngModel)]="x" />';
  const button = '<button (click)="apply()">Appliquer</button>';
  assert.equal(dateFieldsOutsideRegion(`<div class="filters">${field}${button}</div>`).length, 1);
  assert.equal(dateFieldsOutsideRegion(`<div data-date-guard-region>${field}</div>`).length, 0);
  assert.equal(
    dateFieldsOutsideRegion(`<section data-submit-scope><p>${field}</p></section>`).length,
    0,
  );
  assert.equal(dateFieldsOutsideRegion(`<form (ngSubmit)="save()">${field}</form>`).length, 0);
  assert.equal(
    dateFieldsOutsideRegion(`<div class="modal" appModalDialog>${field}</div>`).length,
    0,
  );
  assert.equal(dateFieldsOutsideRegion(`<div class="modal-body">${field}</div>`).length, 1);
  // QA R101-06: the date-and-time pair is a date field for the scan.
  assert.equal(
    dateFieldsOutsideRegion('<div class="filters"><app-date-time-field [(ngModel)]="x" /></div>')
      .length,
    1,
  );
  assert.equal(
    dateFieldsOutsideRegion('<form><app-date-time-field [(ngModel)]="x" /></form>').length,
    0,
  );
  // A region that closed before the field does not hold it.
  assert.equal(dateFieldsOutsideRegion(`<form><br /></form><div>${field}</div>`).length, 1);
  // r101 follow-up: a custom element whose name only starts like one is no region.
  assert.equal(dateFieldsOutsideRegion(`<form-row>${field}</form-row>`).length, 1);
  assert.equal(dateFieldsOutsideRegion(`<dialog-content>${field}</dialog-content>`).length, 1);
  assert.equal(dateFieldsOutsideRegion(`<form\n  #f="ngForm"\n>${field}</form>`).length, 0);
  assert.equal(dateFieldsOutsideRegion(`<dialog open>${field}</dialog>`).length, 0);
});

test('every date field is in a region the submit guard holds, or is a listed self-loading filter', () => {
  const counts = new Map();
  for (const s of sources()) {
    // The building blocks themselves: a field they draw is held by the region of the page that hosts them.
    if (s.rel.endsWith('date-field.directive.ts') || s.rel.endsWith('date-time-field.component.ts'))
      continue;
    const lines = dateFieldsOutsideRegion(s.text);
    if (lines.length > 0) counts.set(s.rel, lines);
  }
  const bad = [];
  for (const [rel, lines] of counts) {
    const allowed = OUTSIDE_REGION_ALLOWED.get(rel)?.[0] ?? 0;
    if (lines.length !== allowed) {
      bad.push(
        `${rel}: ${lines.length} date field(s) outside a guard region (lines ${lines.join(', ')}), ${allowed} listed`,
      );
    }
  }
  for (const rel of OUTSIDE_REGION_ALLOWED.keys()) {
    if (!counts.has(rel))
      bad.push(`${rel}: listed, but has no date field outside a region any more`);
  }
  assert.deepEqual(
    bad,
    [],
    'wrap the fields and their button in an element marked data-date-guard-region (see date-submit-guard.ts)',
  );
});

// QA R101-14: neighbouring screens bound the same kind of day the same way. Each field below
// carries its bound in the template (the directive refuses a newly typed day outside it; a stored
// day is never refused).
const BOUNDED_FIELDS = [
  ['appointments/appointment-form.html', 'id="date"', ['[min]="today"']],
  ['appointments/appointment-detail.html', 'id="reschedDate"', ['[min]="today"']],
  [
    'patient-portal/my-appointments/my-appointments.component.html',
    'id="reschedDate"',
    ['[min]="todayDate"'],
  ],
  [
    'patients/coverage-tab/coverage-tab.component.html',
    'id="cov-expiration"',
    ['[min]="editForm.effectiveDate || null"'],
  ],
  [
    'patients/coverage-tab/coverage-tab.component.html',
    'id="cov-effective"',
    ['[max]="editForm.expirationDate || null"'],
  ],
  // A history is also recorded late (postpartum, a past pregnancy) and the server sets no floor:
  // the 44-week floor is the prenatal schedule's (a current pregnancy), never this field's.
  ['maternity/maternity.html', 'id="history-lmp"', ['[max]="today"'], ['[min]', '[attr.min]']],
  ['maternity/prenatal-tab.html', 'id="pn-lmp"', ['[min]="lmpEarliest"', '[max]="today"']],
];

test('appointment, coverage and LMP date fields carry their bounds', () => {
  const bad = [];
  for (const [rel, id, bounds, refused = []] of BOUNDED_FIELDS) {
    const tag = inputTags(readFileSync(join(appDir, rel), 'utf8')).find((t) => t.tag.includes(id));
    if (!tag || !FIELD.test(tag.tag)) bad.push(`${rel} ${id}: no such date field`);
    else {
      for (const b of bounds) if (!tag.tag.includes(b)) bad.push(`${rel} ${id}: missing ${b}`);
      for (const b of refused)
        if (tag.tag.includes(b)) bad.push(`${rel} ${id}: must not have ${b}`);
    }
  }
  assert.deepEqual(bad, []);
});

// r101 follow-up: the discharge header's « Actualiser » called the same loader as the range's
// « Appliquer », but stood outside the range's guard region, so with a start the field refuses on
// screen it loaded the previous start. A loader that a button outside the fields' region can reach
// (a header Refresh, an error banner's Retry) checks the visible fields itself, in the shared
// loading path (`refuseInvalidDates`, shared/forms/date-submit-guard.ts), so every caller respects
// them. The scan below finds such buttons; the component must then call the check.

/** Method names a template handler calls directly (`load()`, not `x.set()` nor `$event`). */
function calledMethods(handler) {
  return [...handler.matchAll(/(?<![.\w$])([a-zA-Z_]\w*)\s*\(/g)].map((m) => m[1]);
}

/** The body of a component method, or '' when the source has none of that name. Line endings are read as LF (a CRLF checkout must not run a body on to the end of the file). */
function methodBody(source, method) {
  source = source.replace(/\r\n?/g, '\n');
  const start = source.search(new RegExp(`^  (?:\\w+ )*${method}\\([^)]*\\)[^{\\n]*\\{`, 'm'));
  if (start < 0) return '';
  const end = source.indexOf('\n  }\n', start);
  return source.slice(start, end < 0 ? undefined : end);
}

/** Method names a component method calls on itself (`this.load()`), one level down. */
function selfCallsOf(source, method) {
  return [...methodBody(source, method).matchAll(/\bthis\.([a-zA-Z_]\w*)\s*\(/g)].map((m) => m[1]);
}

/**
 * r101 review: whether the loader a button names checks the visible date fields itself
 * (`refuseInvalidDates(`), in its own body or in one it calls directly. Credited per path, never
 * for a check elsewhere in the component: a Refresh pointed at the unchecked after-change reload
 * is found.
 */
/** Whether a component method reads data (subscribes), itself or through what it calls, three levels down. */
export function readsData(source, method, depth = 3) {
  if (depth < 0) return false;
  if (/\.subscribe\(/.test(methodBody(source, method))) return true;
  return selfCallsOf(source, method).some((inner) => readsData(source, inner, depth - 1));
}

/**
 * The data-reading methods a component method reaches (itself or through what it calls, three
 * levels down): the methods whose body subscribes. Two handlers that reach the same one read the
 * same data, whatever their own names (Apply through `loadSummaries`, Refresh through
 * `reloadAfterChange`, both into `readSummaries`).
 */
export function readTargets(source, method, depth = 3, seen = new Set()) {
  const out = new Set();
  if (depth < 0 || seen.has(method)) return out;
  seen.add(method);
  // A method that subscribes itself is the read (a save, a delete, a list): what its callbacks
  // reload afterwards is an after-change re-read, not what this button asks for.
  if (/\.subscribe\(/.test(methodBody(source, method))) return out.add(method);
  for (const inner of selfCallsOf(source, method)) {
    for (const t of readTargets(source, inner, depth - 1, seen)) out.add(t);
  }
  return out;
}

export function loaderChecksDates(source, method) {
  if (/\brefuseInvalidDates\(/.test(methodBody(source, method))) return true;
  return selfCallsOf(source, method).some((inner) =>
    /\brefuseInvalidDates\(/.test(methodBody(source, inner)),
  );
}

/** The bodies of a method and of what it calls on itself, three levels down ('' when the source has none of it). */
function pathText(source, method, depth = 3, seen = new Set()) {
  if (depth < 0 || seen.has(method)) return '';
  seen.add(method);
  const body = methodBody(source, method);
  if (!body) return '';
  return [
    body,
    ...selfCallsOf(source, method).map((m) => pathText(source, m, depth - 1, seen)),
  ].join('\n');
}

/** `readTargets` with a fresh visited set per call. */
function targetsOf(source, method) {
  return readTargets(source, method, 3, new Set());
}

/** A region that is a dialog: while it is open, a button outside it is behind its overlay and cannot be clicked. */
const DIALOG =
  /^<(?:dialog|app-reason-dialog)(?=[\s/>])|\brole\s*=\s*"(?:dialog|alertdialog)"|\baria-modal\s*=\s*"true"|\bclass\s*=\s*"[^"]*(?<![\w-])modal(?![\w-])[^"]*"|\bappModalDialog\b|\bappDialogA11y\b|\bappDialogFocus\b/;

/** Every date field and button of a template with the region (by index) that holds it, or null, and whether that region is a dialog. */
function regionsOf(text) {
  const stack = [];
  const fields = [];
  const buttons = [];
  const dialogs = new Set();
  let regions = 0;
  for (const m of text.matchAll(/<(\/?)([a-zA-Z][\w-]*)((?:"[^"]*"|'[^']*'|[^>"'])*)>/g)) {
    const [tag, closing, name, attrs] = m;
    if (closing) {
      const at = stack.map((s) => s.name).lastIndexOf(name);
      if (at >= 0) stack.length = at;
      continue;
    }
    const region = stack.findLast((s) => s.region !== null)?.region ?? null;
    if (isDateField(name, attrs)) {
      const handlers = [...attrs.matchAll(/\((?:ngModelChange|change)\)="([^"]*)"/g)].map(
        (h) => h[1],
      );
      const models = [...attrs.matchAll(/\[\(?ngModel\)?\]="([^"]+)"/g)].map((b) =>
        b[1].trim().replace(/\(\)$/, ''),
      );
      fields.push({ region, handlers, models });
    } else if (name === 'button' && !/\bdata-date-guard\s*=/.test(attrs)) {
      const click = /\(click\)="([^"]*)"/.exec(attrs);
      if (click) buttons.push({ region, handler: click[1] });
    }
    if (!VOID_TAGS.has(name) && !/\/\s*$/.test(attrs)) {
      const region = REGION.test(tag) ? regions++ : null;
      if (region !== null && DIALOG.test(tag)) dialogs.add(region);
      stack.push({ name, region });
    }
  }
  return { fields, buttons, dialogs };
}

/**
 * The loaders of a template's date fields (what their change handlers and the buttons of their
 * region call, following one `this.x()` level in `source`) that a button OUTSIDE their region
 * calls too: `[{ method, handler }]`. Empty when every reload of the fields goes through the region.
 */
export function loadersReachableOutsideRegion(text, source = '') {
  const { fields, buttons, dialogs } = regionsOf(text);
  const found = [];
  for (const field of fields) {
    // A field in a dialog: the page's buttons behind the overlay cannot be clicked while a
    // draft is on screen; only the dialog's own buttons commit or dismiss it (the guard holds them).
    if (field.region !== null && dialogs.has(field.region)) continue;
    const loaders = new Set();
    for (const handler of field.handlers) for (const m of calledMethods(handler)) loaders.add(m);
    if (field.region !== null) {
      for (const b of buttons.filter((x) => x.region === field.region)) {
        for (const m of calledMethods(b.handler)) loaders.add(m);
      }
    }
    for (const m of [...loaders]) for (const inner of selfCallsOf(source, m)) loaders.add(inner);
    // What the field's loaders read, by the method that subscribes: a button whose own path reads
    // the same data is a loader of the field too, whatever its handler is called.
    const targets = new Set();
    for (const m of loaders) for (const t of targetsOf(source, m)) targets.add(t);
    // A button counts when its path reads the field's model: a save another button shares (an
    // update that reads no date of this field) is not a loader of it. Unknown code: counted.
    const readsModel = (m) => {
      const text = pathText(source, m);
      if (!text || field.models.length === 0) return true;
      return field.models.some((model) =>
        new RegExp(`\\b${model.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`).test(text),
      );
    };
    const reaches = (m) =>
      (loaders.has(m) || [...targetsOf(source, m)].some((t) => targets.has(t))) && readsModel(m);
    // A field in no region is held by no button: every button of the page stands outside.
    for (const b of buttons.filter((x) => field.region === null || x.region !== field.region)) {
      for (const m of calledMethods(b.handler)) {
        if (reaches(m) && !found.some((f) => f.method === m && f.handler === b.handler)) {
          found.push({ method: m, handler: b.handler });
        }
      }
    }
  }
  return found;
}

test('the scan finds a loader of the fields that a button outside their region reaches', () => {
  const field = '<input appDateField [(ngModel)]="from" />';
  const region = `<div data-date-guard-region>${field}<button (click)="load()">Appliquer</button></div>`;
  assert.deepEqual(
    loadersReachableOutsideRegion(`<header><button (click)="load()">R</button></header>${region}`),
    [{ method: 'load', handler: 'load()' }],
  );
  assert.deepEqual(
    loadersReachableOutsideRegion(`${region}<button (click)="tab() ? other() : load()">R</button>`),
    [{ method: 'load', handler: 'tab() ? other() : load()' }],
  );
  // A button of the region itself is held by the guard; one that only dismisses is never a loader.
  assert.deepEqual(loadersReachableOutsideRegion(region), []);
  assert.deepEqual(
    loadersReachableOutsideRegion(
      `${region}<button data-date-guard="allow" (click)="load()">X</button>`,
    ),
    [],
  );
  // A field in a dialog region: the page's buttons behind it are not reachable, nothing is reported.
  const dialog = `<div class="modal" appModalDialog>${field}<button (click)="save()">OK</button></div>`;
  assert.deepEqual(
    loadersReachableOutsideRegion(
      `<button (click)="load()">R</button>${dialog}`,
      '  save(): void {\n    this.api.save().subscribe(() => this.load());\n  }\n  load(): void {\n    this.api.list().subscribe();\n  }\n',
    ),
    [],
  );
  // A save another button shares, reading no date of the field: not a loader of it.
  const saves = [
    '  schedule(): void {',
    '    this.update({ at: this.scheduledAt });',
    '  }',
    '',
    '  complete(): void {',
    "    this.update({ status: 'DONE' });",
    '  }',
    '',
    '  update(payload: object): void {',
    '    this.api.update(payload).subscribe();',
    '  }',
    '',
  ].join('\n');
  assert.deepEqual(
    loadersReachableOutsideRegion(
      '<button (click)="complete()">Done</button><div data-submit-scope><app-date-time-field [(ngModel)]="scheduledAt" /><button (click)="schedule()">OK</button></div>',
      saves,
    ),
    [],
  );
  // A field inside a shared dialog component is held by that dialog.
  assert.deepEqual(
    loadersReachableOutsideRegion(
      `<button (click)="load()">R</button><app-reason-dialog (confirmed)="save()">${field}</app-reason-dialog>`,
    ),
    [],
  );
  // A field with no region: its change handler's loader, reached by any button.
  const bare = '<input appDateField [ngModel]="d" (ngModelChange)="pick($event)" />';
  assert.deepEqual(
    loadersReachableOutsideRegion(`${bare}<button (click)="pick(day)">Go</button>`),
    [{ method: 'pick', handler: 'pick(day)' }],
  );
  assert.deepEqual(
    loadersReachableOutsideRegion(`${bare}<button (click)="export()">E</button>`),
    [],
  );
  // One level down: the handler's method reloads through another the button names.
  const source = '  onDateChange(): void {\n    this.clear();\n    this.loadAll();\n  }\n';
  const indirect = '<input appDateField [ngModel]="d" (ngModelChange)="onDateChange()" />';
  assert.deepEqual(
    loadersReachableOutsideRegion(`${indirect}<button (click)="loadAll()">R</button>`, source),
    [{ method: 'loadAll', handler: 'loadAll()' }],
  );
  assert.deepEqual(
    loadersReachableOutsideRegion(`${indirect}<button (click)="loadAll()">R</button>`),
    [],
  );
});

test('the guard is credited per path: a Refresh pointed at an unchecked reload is found', () => {
  const source = [
    '  loadSummaries(): void {',
    '    if (refuseInvalidDates(this.host.nativeElement)) return;',
    '    this.readSummaries();',
    '  }',
    '',
    '  reloadAfterChange(): void {',
    '    this.readSummaries();',
    '  }',
    '',
    '  refresh(): void {',
    '    this.loadSummaries();',
    '  }',
    '',
    '  readSummaries(): void {',
    '    this.api.list(this.d).subscribe();',
    '  }',
    '',
  ].join('\n');
  assert.equal(loaderChecksDates(source, 'loadSummaries'), true);
  assert.equal(loaderChecksDates(source, 'refresh'), true);
  assert.equal(loaderChecksDates(source, 'reloadAfterChange'), false);
  assert.equal(loaderChecksDates(source, 'missing'), false);
  // A CRLF checkout: each method still ends where it ends, a later method's check credits nobody else.
  const crlf = source.replaceAll('\n', '\r\n');
  assert.equal(loaderChecksDates(crlf, 'loadSummaries'), true);
  assert.equal(loaderChecksDates(crlf, 'reloadAfterChange'), false);
  assert.equal(
    readsData(
      crlf.replace(
        '    this.readSummaries();\r\n  }\r\n\r\n  refresh',
        '    this.api.x().subscribe();\r\n  }\r\n\r\n  refresh',
      ),
      'reloadAfterChange',
    ),
    true,
  );
  // A method the field's handler calls that reads nothing (clearing filters) is not a loader.
  const desk = [
    '  onDateChange(): void {',
    '    this.clearFilters();',
    '    this.loadAll();',
    '  }',
    '',
    '  clearFilters(): void {',
    "    this.filter.set('');",
    '  }',
    '',
    '  loadAll(): void {',
    '    this.part(this.api.queue());',
    '  }',
    '',
    '  part(source: Observable<unknown>): void {',
    '    source.subscribe();',
    '  }',
    '',
  ].join('\n');
  assert.equal(readsData(desk, 'loadAll'), true);
  assert.equal(readsData(desk, 'onDateChange'), true);
  assert.equal(readsData(desk, 'clearFilters'), false);
  // Apply and Refresh under different names, into the same read: Refresh is found by what it
  // reads, and reported as unguarded while Apply stays guarded.
  const shared = [
    '  loadSummaries(): void {',
    '    if (refuseInvalidDates(this.host.nativeElement)) return;',
    '    this.readSummaries();',
    '  }',
    '',
    '  reloadAfterChange(): void {',
    '    this.readSummaries();',
    '  }',
    '',
    '  readSummaries(): void {',
    '    this.api.list(this.from).subscribe();',
    '  }',
    '',
    '  openForm(): void {',
    '    this.open.set(true);',
    '  }',
    '',
  ].join('\n');
  assert.deepEqual([...readTargets(shared, 'reloadAfterChange')], ['readSummaries']);
  // A save that re-reads the list in its callback is the save, not a read of the fields.
  const saving = `${shared}  submit(): void {\n    this.api.save().subscribe(() => this.reloadAfterChange());\n  }\n`;
  assert.deepEqual([...readTargets(saving, 'submit')], ['submit']);
  assert.deepEqual(
    loadersReachableOutsideRegion(
      '<button (click)="submit()">S</button><div data-date-guard-region><input appDateField [(ngModel)]="from" /><button (click)="loadSummaries()">A</button></div>',
      saving,
    ),
    [],
  );
  const page =
    '<header><button (click)="reloadAfterChange()">R</button><button (click)="openForm()">O</button></header>' +
    '<div data-date-guard-region><input appDateField [(ngModel)]="from" /><button (click)="loadSummaries()">Appliquer</button></div>';
  const reported = loadersReachableOutsideRegion(page, shared);
  assert.deepEqual(reported, [{ method: 'reloadAfterChange', handler: 'reloadAfterChange()' }]);
  assert.deepEqual(
    reported.filter((p) => readsData(shared, p.method) && !loaderChecksDates(shared, p.method)),
    [{ method: 'reloadAfterChange', handler: 'reloadAfterChange()' }],
  );
  assert.equal(loaderChecksDates(shared, 'loadSummaries'), true);
  // Guarded Apply in the region, the header's Refresh pointed at the unchecked reload: the
  // unchecked path is reported although the component checks elsewhere.
  const viaField = '<input appDateField [ngModel]="d" (ngModelChange)="loadSummaries()" />';
  const header = '<header><button (click)="reloadAfterChange()">R</button></header>';
  const checked = '<button (click)="loadSummaries()">Appliquer</button>';
  const paths = loadersReachableOutsideRegion(`${header}${viaField}${checked}`, source);
  // Both reach the field's read (readSummaries reads `d`); only Refresh's path skips the check.
  assert.deepEqual(paths, [
    { method: 'reloadAfterChange', handler: 'reloadAfterChange()' },
    { method: 'loadSummaries', handler: 'loadSummaries()' },
  ]);
  assert.deepEqual(
    paths.filter((p) => !loaderChecksDates(source, p.method)),
    [{ method: 'reloadAfterChange', handler: 'reloadAfterChange()' }],
  );
  const broken = '<input appDateField [ngModel]="d" (ngModelChange)="reloadAfterChange()" />';
  const unchecked = loadersReachableOutsideRegion(`${header}${broken}`, source).filter(
    (p) => !loaderChecksDates(source, p.method),
  );
  assert.deepEqual(unchecked, [{ method: 'reloadAfterChange', handler: 'reloadAfterChange()' }]);
});

/**
 * `file` → the handlers that may skip the check, each with why: the scan sees them reach a read the
 * date fields' loader also reaches (through a shared subscribe), but they read nothing a date field
 * filters. A handler that does read a field's date is never listed: its loader checks the fields.
 */
const UNCHECKED_LOADER_ALLOWED = new Map([
  [
    'super-admin/audit-search/audit-search.html',
    [
      ['applySaved', 'selectTab'],
      'applySaved reads the saved search it has just written into the fields, never a draft; selectTab loads the aggregated tab on its first visit only, before its fields can hold one',
    ],
  ],
  [
    'slot-admin/slot-admin.html',
    [
      ['setSection'],
      'a tab re-renders its section (the draft goes with it); the slots read itself, searchSlots, checks the filter bar',
    ],
  ],
]);

test("a loader a button outside the date fields' region reaches checks the visible fields itself", () => {
  const all = sources();
  const bad = [];
  for (const s of all.filter(
    (x) =>
      x.file.endsWith('.html') && (FIELD.test(x.text) || /<app-date-time-field\b/.test(x.text)),
  )) {
    const owner = all.find(
      (t) =>
        t.file.endsWith('.ts') &&
        dirname(t.file) === dirname(s.file) &&
        t.text.includes(`templateUrl: './${basename(s.file)}'`),
    );
    const source = owner?.text ?? '';
    const unchecked = loadersReachableOutsideRegion(s.text, source).filter(
      (r) => readsData(source, r.method) && !loaderChecksDates(source, r.method),
    );
    const allowed = new Set(UNCHECKED_LOADER_ALLOWED.get(s.rel)?.[0] ?? []);
    const methods = new Set(unchecked.map((r) => r.method));
    for (const m of allowed) {
      if (!methods.has(m))
        bad.push(`${s.rel}: ${m}() listed, but it checks the fields now (or is gone)`);
    }
    const left = unchecked.filter((r) => !allowed.has(r.method));
    if (left.length > 0) {
      bad.push(
        `${s.rel}: ${left.map((r) => `${r.method}() via (click)="${r.handler}"`).join(', ')}`,
      );
    }
  }
  assert.deepEqual(
    bad,
    [],
    'the loader must return early on refuseInvalidDates(host) (see discharge.ts loadSummaries), so Refresh and Retry respect the fields as Apply does',
  );
});

// r101 follow-up: a page read « today » once, when it opened (`readonly today = localDateString()`),
// and bound it to its date fields as the day an emptied picker takes back (`[emptyDefault]`) or as
// a limit (`[min]` / `[max]`). Left open overnight, the picker took yesterday back and today was
// refused as « too early ». Such a bound reads the live clock (shared/local-day.service.ts,
// `LocalDayService.today`) through a getter or a method, never a field set once.

/** A field initializer that reads the clock when the class is built: `new Date()`, `Date.now()`, a « today » helper with no day given. */
const CLOCK_READ =
  /\bnew Date\s*\(\s*\)|\bDate\.now\s*\(\s*\)|\b(?:local(?:Date|Iso)\w*|cashDay|today\w*|\w*Today|earliest\w*|latest\w*|\w*DaysAgo)\s*\(\s*\d*\s*\)/;
const BOUND = /\[(?:attr\.)?(?:min|max|emptyDefault)\]="([^"]*)"/g;

/** The member a bound names when it is one of the component's own (`today`, `today()`, `x || null`). */
function boundMember(expr) {
  const m =
    /^(?:[^?]*\?\s*null\s*:\s*)?([A-Za-z_]\w*)(?:\(\))?(?:\s*(?:\|\||\?\?)\s*(?:null|undefined|''))?$/.exec(
      expr.trim(),
    );
  return m ? m[1] : null;
}

/** What a component source sets `member` to as a field (its declaration, then each `this.member =`); empty for a getter, a method or none. */
export function fieldInitializers(source, member) {
  const decl = new RegExp(
    `^\\s*(?:(?:readonly|protected|public|private|override)\\s+)*${member}\\s*(?::[^=\\n]*)?=\\s*([^;]*);`,
    'm',
  ).exec(source);
  const assigned = [...source.matchAll(new RegExp(`\\bthis\\.${member}\\s*=\\s*([^;]*);`, 'g'))];
  return [...(decl ? [decl[1]] : []), ...assigned.map((m) => m[1])];
}

/** The bounds of a template's date fields set from a field that read the clock once: `[{ line, member }]`. */
export function clockBoundsReadOnce(html, source) {
  const found = [];
  const models = new Set(
    [...html.matchAll(/\[\(?ngModel\)?\]="([A-Za-z_]\w*)"/g)].map((m) => m[1]),
  );
  for (const t of inputTags(html).filter((x) => FIELD.test(x.tag))) {
    for (const b of t.tag.matchAll(BOUND)) {
      const member = boundMember(b[1]);
      if (!member) continue;
      // A value the reader edits (the model of one of the template's date fields: a period's start
      // bound as the end's floor) is a value, not a bound read once, however it was seeded.
      if (models.has(member)) continue;
      if (fieldInitializers(source, member).some((init) => CLOCK_READ.test(init))) {
        found.push({ line: t.line, member });
      }
    }
  }
  return found;
}

test('the scan tells a bound read from the clock once from a live one', () => {
  const html = '<input appDateField [min]="today" [emptyDefault]="maxDate" [(ngModel)]="d" />';
  assert.deepEqual(
    clockBoundsReadOnce(html, '  readonly today = localDateString();\n  maxDate = cashDay();\n'),
    [
      { line: 1, member: 'today' },
      { line: 1, member: 'maxDate' },
    ],
  );
  assert.deepEqual(
    clockBoundsReadOnce(
      html,
      '  today = signal(localDateString());\n  maxDate = computed(() => isoDaysAgo(0));\n',
    ),
    [
      { line: 1, member: 'today' },
      { line: 1, member: 'maxDate' },
    ],
  );
  assert.deepEqual(
    clockBoundsReadOnce(
      html,
      "  today = '';\n  constructor() {\n    this.today = new Date().toISOString();\n  }\n",
    ),
    [{ line: 1, member: 'today' }],
  );
  // A getter or a method reads the clock each time it is asked; a field another field feeds is not the clock.
  assert.deepEqual(
    clockBoundsReadOnce(
      html,
      '  get today(): string {\n    return this.clock.today();\n  }\n  readonly maxDate = this.to;\n',
    ),
    [],
  );
  assert.deepEqual(
    clockBoundsReadOnce(
      '<input appDateField [max]="today()" />',
      '  today(): string {\n    return localDateString();\n  }\n',
    ),
    [],
  );
  // A day computed from a record (`new Date(value)`, a helper given a day) is not the clock.
  assert.deepEqual(
    clockBoundsReadOnce(
      '<input appDateField [min]="earliest()" />',
      '  readonly earliest = computed(() => dayAfter(this.lastCareDate()));\n',
    ),
    [],
  );
  assert.deepEqual(
    clockBoundsReadOnce(
      '<input appDateField [max]="form.end" [min]="editing() ? null : today" />',
      '  readonly today = latestBirthDate();\n',
    ),
    [{ line: 1, member: 'today' }],
  );
  // A period's start the reader edits (a field's model), seeded from the clock as the page opens,
  // is a value, not a bound read once; a limit seeded the same way is read once and is found.
  const pair =
    '<input appDateField [(ngModel)]="from" [max]="to" /><input appDateField [(ngModel)]="to" [min]="from" [max]="maxDate" />';
  assert.deepEqual(
    clockBoundsReadOnce(
      pair,
      '  from = shiftDay(this.clock.freshToday(), -29);\n  to = this.clock.today();\n  readonly maxDate = this.clock.freshToday();\n',
    ),
    [{ line: 1, member: 'maxDate' }],
  );
});

/** `file#member` → why the bound may stay a field set once. */
const CLOCK_BOUND_ALLOWED = new Map([
  [
    'billing/insurer-claims/claim-batches.component.html#periodFrom',
    "the reader's own « from », seeded with last month: a value they edit, not a limit",
  ],
  [
    'pharmacy/mtm-review.html#minFollowUp',
    'set again each time the form opens; a kept follow-up date that has passed stays valid',
  ],
]);

test('no date field bound (min, max, emptyDefault) is a field that read the clock once', () => {
  const all = sources();
  const bad = [];
  const seen = new Set();
  for (const s of all.filter((x) => x.file.endsWith('.html') && FIELD.test(x.text))) {
    const owner = all.find(
      (t) =>
        t.file.endsWith('.ts') &&
        dirname(t.file) === dirname(s.file) &&
        t.text.includes(`templateUrl: './${basename(s.file)}'`),
    );
    for (const { line, member } of clockBoundsReadOnce(s.text, owner?.text ?? '')) {
      const key = `${s.rel}#${member}`;
      seen.add(key);
      if (!CLOCK_BOUND_ALLOWED.has(key)) bad.push(`${key} (line ${line})`);
    }
  }
  for (const key of CLOCK_BOUND_ALLOWED.keys()) {
    if (!seen.has(key)) bad.push(`${key}: listed, but no longer a field read once`);
  }
  assert.deepEqual(
    bad,
    [],
    'bind a getter that reads LocalDayService.today() (shared/local-day.service.ts), so the default and the limits follow the calendar past midnight',
  );
});

test('a listed dialog component wraps its projected content in a modal', () => {
  const all = sources();
  for (const selector of DIALOG_COMPONENTS) {
    const owner = all.find(
      (s) => s.file.endsWith('.ts') && s.text.includes(`selector: '${selector}'`),
    );
    assert.ok(owner, `${selector}: no component`);
    const template = /template:\s*`([\s\S]*?)`/.exec(owner.text)?.[1] ?? '';
    assert.match(
      template,
      /appModalDialog[\s\S]*<ng-content/,
      `${selector}: no appModalDialog around <ng-content>`,
    );
  }
});
