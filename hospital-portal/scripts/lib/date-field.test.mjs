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

/** A `.ts` file without its block comments (docs quote the markup); an `.html` is returned whole. */
function stripComments(text, file) {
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
const REGION =
  /^<(?:form|dialog)\b|\brole\s*=\s*"(?:dialog|alertdialog)"|\baria-modal\s*=\s*"true"|\bclass\s*=\s*"[^"]*(?<![\w-])modal(?![\w-])[^"]*"|\bappModalDialog\b|\bappDialogA11y\b|\bappDialogFocus\b|\bdata-submit-scope\b|\bdata-date-guard-region\b/;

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
  ['pharmacy/stock-consumption.html', [2, 'reloads on change; no button']],
  [
    'reception/reception-cockpit/reception-cockpit.component.html',
    [1, 'reloads on change; Refresh re-reads the last accepted day'],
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
    if (name === 'input' && FIELD.test(attrs) && !stack.some((s) => REGION.test(s.tag))) {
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
  // A region that closed before the field does not hold it.
  assert.equal(dateFieldsOutsideRegion(`<form><br /></form><div>${field}</div>`).length, 1);
});

test('every date field is in a region the submit guard holds, or is a listed self-loading filter', () => {
  const counts = new Map();
  for (const s of sources()) {
    if (s.rel.endsWith('date-field.directive.ts')) continue;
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
