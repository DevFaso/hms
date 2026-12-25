import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, resolve, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * QA r117: `name-cell` is a BOX, never the cell. The shared sheet
 * (shared/styles/_page-common.scss) lays `.name-cell` out as a flex row, so a
 * `<td class="name-cell">` stops being a cell of its row: the column no longer
 * lines up with its header and a pinned column no longer pins (QA D4304 class).
 * Three lists had it (a department's staff, organisations, users) and three
 * more carried the class with a local override that only held while nobody
 * touched it.
 *
 * Rule: no `<td>` or `<th>` carries the class `name-cell`, in a static `class`
 * or a `[class.name-cell]` binding. The cell stays a plain cell and the flex
 * layout goes on an element inside it: `<td><div class="name-cell">…</div></td>`.
 */
const app = resolve(dirname(fileURLToPath(import.meta.url)), '../src/app');

function htmlFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    return entry.isDirectory() ? htmlFiles(path) : entry.name.endsWith('.html') ? [path] : [];
  });
}

/** The opening tags of table cells in `template` that carry the class `name-cell`. */
export function nameCellTags(template) {
  const found = [];
  for (const match of template.matchAll(/<t[dh]\b[^>]*>/g)) {
    const tag = match[0];
    const classes = /\bclass="([^"]*)"/.exec(tag)?.[1].split(/\s+/) ?? [];
    if (classes.includes('name-cell') || /\[class\.name-cell\]/.test(tag)) found.push(tag);
  }
  return found;
}

test('the guard sees a name-cell table cell and accepts the box inside one', () => {
  assert.equal(nameCellTags('<td class="name-cell">x</td>').length, 1);
  assert.equal(nameCellTags('<th scope="col"\n  class="wide name-cell">x</th>').length, 1);
  assert.equal(nameCellTags('<td [class.name-cell]="true">x</td>').length, 1);
  assert.deepEqual(nameCellTags('<td><div class="name-cell">x</div></td>'), []);
  assert.deepEqual(nameCellTags('<td class="patient-name-cell">x</td>'), []);
  assert.deepEqual(nameCellTags('<thead class="name-cell"></thead>'), []);
});

test('no <td> or <th> carries the shared flex class name-cell', () => {
  const offenders = [];
  for (const html of htmlFiles(app)) {
    for (const tag of nameCellTags(readFileSync(html, 'utf8'))) {
      offenders.push(`${relative(app, html)}: ${tag.replace(/\s+/g, ' ')}`);
    }
  }
  assert.deepEqual(
    offenders,
    [],
    `name-cell belongs on an element inside the cell:\n${offenders.join('\n')}`,
  );
});
