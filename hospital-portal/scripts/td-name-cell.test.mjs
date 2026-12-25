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
 * Rule: no `<td>` or `<th>` carries the class `name-cell`, however it is written: a static
 * `class` (double or single quotes), `[class.name-cell]`, or a `[class]` / `[ngClass]` /
 * `[className]` binding whose expression names it. The cell stays a plain cell and the flex
 * layout goes on an element inside it: `<td><div class="name-cell">…</div></td>`. Templates
 * written inline in a component's `.ts` are read too.
 */
const app = resolve(dirname(fileURLToPath(import.meta.url)), '../src/app');

function sourceFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    if (entry.isDirectory()) return sourceFiles(path);
    const template = entry.name.endsWith('.html');
    const component = entry.name.endsWith('.ts') && !entry.name.endsWith('.spec.ts');
    return template || component ? [path] : [];
  });
}

/**
 * The opening `<td>` / `<th>` tags of `template`, each read to its real end: a `>` inside a
 * quoted attribute value (`[title]="a > b ? x : y"`) does not close the tag.
 */
export function cellTags(template) {
  const tags = [];
  for (const match of template.matchAll(/<t[dh](?=[\s>/])/g)) {
    let quote = null;
    let end = match.index + match[0].length;
    for (; end < template.length; end++) {
      const char = template[end];
      if (quote) {
        if (char === quote) quote = null;
      } else if (char === '"' || char === "'") quote = char;
      else if (char === '>') break;
    }
    tags.push(template.slice(match.index, end + 1));
  }
  return tags;
}

const CLASS_ATTRIBUTE = /^\[?(?:class|ngClass|className|attr\.class)\]?$/;
const NAMES_IT = /(?:^|[^\w-])name-cell(?![\w-])/;

/** The opening tags of table cells in `template` that carry the class `name-cell`. */
export function nameCellTags(template) {
  return cellTags(template).filter((tag) => {
    if (/\[class\.name-cell\]/.test(tag)) return true;
    for (const attribute of tag.matchAll(/([^\s"'=<>/]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/g)) {
      const value = attribute[2] ?? attribute[3] ?? '';
      if (CLASS_ATTRIBUTE.test(attribute[1]) && NAMES_IT.test(value)) return true;
    }
    return false;
  });
}

test('the guard sees a name-cell table cell and accepts the box inside one', () => {
  assert.equal(nameCellTags('<td class="name-cell">x</td>').length, 1);
  assert.equal(nameCellTags('<th scope="col"\n  class="wide name-cell">x</th>').length, 1);
  assert.equal(nameCellTags('<td [class.name-cell]="true">x</td>').length, 1);
  assert.deepEqual(nameCellTags('<td><div class="name-cell">x</div></td>'), []);
  assert.deepEqual(nameCellTags('<td class="patient-name-cell">x</td>'), []);
  assert.deepEqual(nameCellTags('<td class="name-cell-wide">x</td>'), []);
  assert.deepEqual(nameCellTags('<thead class="name-cell"></thead>'), []);
  assert.deepEqual(nameCellTags('<td title="name-cell">x</td>'), []);
});

test('the guard is not evaded by another way of writing the class (review of #1824)', () => {
  assert.equal(nameCellTags("<td class='name-cell'>x</td>").length, 1);
  assert.equal(nameCellTags(`<td [ngClass]="'name-cell'">x</td>`).length, 1);
  assert.equal(nameCellTags(`<td [ngClass]="{ 'name-cell': wide() }">x</td>`).length, 1);
  assert.equal(nameCellTags(`<td [ngClass]="['bold', 'name-cell']">x</td>`).length, 1);
  assert.equal(nameCellTags(`<td [class]="'name-cell'">x</td>`).length, 1);
  assert.equal(nameCellTags(`<td [className]="wide() ? 'name-cell' : ''">x</td>`).length, 1);
  assert.equal(nameCellTags('<td ngClass="name-cell">x</td>').length, 1);
  // A `>` inside an earlier attribute does not end the tag before its class.
  assert.equal(nameCellTags('<td [title]="a > b ? x : y" class="name-cell">x</td>').length, 1);
  assert.equal(
    nameCellTags(`<td [attr.colspan]="n > 1 ? n : null" [class]="'name-cell'">`).length,
    1,
  );
  // An inline template of a component file.
  assert.equal(
    nameCellTags('template: `<tr><td class="name-cell">{{ name }}</td></tr>`,').length,
    1,
  );
  // The class on an element inside the cell is the idiom, whatever the cell's own attributes.
  assert.deepEqual(
    nameCellTags('<td [title]="a > b ? x : y"><div class="name-cell">x</div></td>'),
    [],
  );
});

test('no <td> or <th> carries the shared flex class name-cell', () => {
  const offenders = [];
  for (const file of sourceFiles(app)) {
    for (const tag of nameCellTags(readFileSync(file, 'utf8'))) {
      offenders.push(`${relative(app, file)}: ${tag.replace(/\s+/g, ' ')}`);
    }
  }
  assert.deepEqual(
    offenders,
    [],
    `name-cell belongs on an element inside the cell:\n${offenders.join('\n')}`,
  );
});
