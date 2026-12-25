import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, resolve, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * QA D4304 (r82): a table cell stays a table cell. On « Messages d'intégration »
 * the actions `<td>` was `display: flex`: a flex `<td>` is no longer a cell of its
 * row (the browser wraps it in an anonymous cell), so the pinned « Actions »
 * column no longer pinned or painted over the cells scrolling under it, and the
 * error text showed past it. Twenty-four templates had the same rule.
 *
 * A `<td class="x">` whose own stylesheet gives `.x` a flex, grid or block
 * display must also say `td.x { display: table-cell; }` and lay its content out
 * in a box inside the cell (`<div class="cell-box">`, `row-actions` for buttons).
 */
const app = resolve(dirname(fileURLToPath(import.meta.url)), '../src/app');

function htmlFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    return entry.isDirectory() ? htmlFiles(path) : entry.name.endsWith('.html') ? [path] : [];
  });
}

function escape(text) {
  return text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/** Classes that `<td>` elements of the template carry. */
function cellClasses(template) {
  const classes = new Set();
  for (const match of template.matchAll(/<td\b[^>]*?\bclass="([^"]+)"/g)) {
    for (const name of match[1].split(/\s+/)) if (name) classes.add(name);
  }
  return classes;
}

/** A rule whose selector ends with `.name` and whose own declarations set a non-cell display. */
export function offendingRule(stylesheet, name) {
  const keepsCell = new RegExp(`td\\.${escape(name)}\\s*\\{\\s*display:\\s*table-cell`);
  if (keepsCell.test(stylesheet)) return null;
  const rule = new RegExp(`([^{};\\n]*\\.${escape(name)}\\b[^{};,]*)\\{([^{}]*)`, 'g');
  for (const match of stylesheet.matchAll(rule)) {
    const selector = match[1].trim();
    if (!new RegExp(`\\.${escape(name)}\\s*$`).test(selector)) continue;
    const display =
      /(?:^|;|\s)display:\s*(flex|grid|inline-flex|inline-grid|block|inline-block)/.exec(match[2]);
    if (display) return `${selector} { display: ${display[1]} }`;
  }
  return null;
}

test('the guard sees a flex cell and accepts one that stays a table cell', () => {
  assert.ok(offendingRule('.actions-cell {\n  display: flex;\n  gap: 4px;\n}', 'actions-cell'));
  assert.equal(
    offendingRule(
      '.actions-cell {\n  display: flex;\n}\ntd.actions-cell {\n  display: table-cell;\n}',
      'actions-cell',
    ),
    null,
  );
  assert.equal(offendingRule('.actions-cell button {\n  display: flex;\n}', 'actions-cell'), null);
});

test('no <td> is laid out as a flex, grid or block box by its own stylesheet', () => {
  const offenders = [];
  for (const html of htmlFiles(app)) {
    const scss = html.replace(/\.html$/, '.scss');
    if (!existsSync(scss)) continue;
    const classes = cellClasses(readFileSync(html, 'utf8'));
    if (classes.size === 0) continue;
    const stylesheet = readFileSync(scss, 'utf8');
    for (const name of classes) {
      const rule = offendingRule(stylesheet, name);
      if (rule) offenders.push(`${relative(app, html)}: <td class="${name}"> → ${rule}`);
    }
  }
  assert.deepEqual(offenders, [], `table cells laid out as boxes:\n${offenders.join('\n')}`);
});

// ── Review of #1808 (r117): the shared sheets a component uses ──
// The admissions list gave its patient cell the class `name-cell` to carry a column floor. The
// component's own sheet says nothing about `.name-cell`, so the test above passed; but
// admissions.scss `@use`s shared/styles/_page-common.scss, which lays `.name-cell` out as a flex
// row (it is a BOX inside a cell on the pages that own the name): the `<td>` became a flex box,
// the name and the stay's reference sat side by side, and the cell left its row (D4304 again).
// Rule: a `<td>`/`<th>` class is checked against every sheet its component `@use`s (followed
// through, partials included) and the global sheet, not only against the component's own file.
// The component's `td.x { display: table-cell; }` still settles it. Cells that were already in
// this state before the guard saw them are pinned below, to be fixed page by page: the list
// only shrinks (a stale pin fails), and nothing new may join it.
const src = resolve(app, '..');

/** The sheets `file` brings in with `@use` (relative paths, with or without the partial's `_`), followed through. */
export function usedSheets(file, seen = new Set()) {
  for (const match of readFileSync(file, 'utf8').matchAll(/@use\s+['"]([^'"]+)['"]/g)) {
    const target = match[1];
    if (/^(sass:|@|~)/.test(target)) continue;
    const base = resolve(dirname(file), target);
    const partial = resolve(dirname(base), `_${base.split(/[\\/]/).pop()}`);
    const found = [`${base}.scss`, `${partial}.scss`, base].find(
      (path) => path.endsWith('.scss') && existsSync(path),
    );
    if (!found || seen.has(found)) continue;
    seen.add(found);
    usedSheets(found, seen);
  }
  return [...seen];
}

/** Classes that `<td>` and `<th>` elements of the template carry. */
export function tableCellClasses(template) {
  const classes = new Set();
  for (const match of template.matchAll(/<t[dh]\b[^>]*?\bclass="([^"]+)"/g)) {
    for (const name of match[1].split(/\s+/)) if (/^[\w-]+$/.test(name)) classes.add(name);
  }
  return classes;
}

/**
 * Cells a used or global sheet already laid out as a box when this guard was written
 * (`<template>: <class> ← <sheet>`). Not a licence: each is a cell to give back to its row.
 */
// r117: the three cells pinned here (a department's staff, organisations, users: `name-cell`
// from _page-common.scss) are cells of their rows again; scripts/td-name-cell.test.mjs keeps
// that class off every `<td>` and `<th>`. Nothing is pinned; nothing new may be.
const KNOWN = new Set([]);

function sharedOffenders() {
  const global = resolve(src, 'styles.scss');
  const offenders = [];
  for (const html of htmlFiles(app)) {
    const scss = html.replace(/\.html$/, '.scss');
    if (!existsSync(scss)) continue;
    const classes = tableCellClasses(readFileSync(html, 'utf8'));
    if (classes.size === 0) continue;
    const own = readFileSync(scss, 'utf8');
    for (const sheet of [...usedSheets(scss), global]) {
      const shared = readFileSync(sheet, 'utf8');
      for (const name of classes) {
        // The component's own reset keeps the cell a cell, whatever a shared sheet says.
        if (offendingRule(`${own}\n${shared}`, name) === null) continue;
        if (offendingRule(shared, name) === null) continue;
        offenders.push(
          `${relative(app, html)}: ${name} ← ${relative(src, sheet)}`.replaceAll('\\', '/'),
        );
      }
    }
  }
  return offenders;
}

test('the guard follows @use, partials included, and reads <th> as well as <td>', () => {
  const admissions = usedSheets(resolve(app, 'admissions/admissions.scss')).map((path) =>
    relative(src, path).replaceAll('\\', '/'),
  );
  assert.ok(admissions.includes('app/shared/styles/_page-common.scss'), admissions.join(', '));
  assert.ok(admissions.includes('app/shared/styles/_desktop-fit.scss'), admissions.join(', '));
  assert.deepEqual(
    [...tableCellClasses('<th class="col-actions x">A</th><td class="name-cell" [title]="t">')],
    ['col-actions', 'x', 'name-cell'],
  );
  // The case of the review: page-common lays `.name-cell` out as a flex row.
  const pageCommon = readFileSync(resolve(app, 'shared/styles/_page-common.scss'), 'utf8');
  assert.ok(offendingRule(pageCommon, 'name-cell'));
  assert.equal(
    offendingRule(`td.name-cell {\n  display: table-cell;\n}\n${pageCommon}`, 'name-cell'),
    null,
  );
});

test('no <td> or <th> is laid out as a box by a sheet its component uses, or by the global sheet', () => {
  const offenders = sharedOffenders();
  const fresh = offenders.filter((line) => !KNOWN.has(line));
  assert.deepEqual(
    fresh,
    [],
    `table cells laid out as boxes by a shared sheet (rename the class, or add td.x { display: table-cell; }):\n${fresh.join('\n')}`,
  );
  const stale = [...KNOWN].filter((line) => !offenders.includes(line));
  assert.deepEqual(stale, [], `fixed: remove from KNOWN:\n${stale.join('\n')}`);
});

test('the admissions patient cell carries no class a shared sheet lays out as a box', () => {
  const offenders = sharedOffenders().filter((line) => line.startsWith('admissions/'));
  assert.deepEqual(offenders, []);
});
