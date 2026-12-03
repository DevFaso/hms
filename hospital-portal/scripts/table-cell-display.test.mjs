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
