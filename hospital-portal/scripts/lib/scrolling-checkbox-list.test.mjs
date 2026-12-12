// r96: in the user-registration dialog the « Rôles » list cut a row of checkboxes in half. The
// list scrolled inside a fixed `max-height: 160px` that was no multiple of its rows. A checkbox
// list that scrolls on its own must take its height from its rows (a `calc()` on a row custom
// property) and keep a `scroll-padding`, so a row is whole when the list is at rest.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const app = resolve(fileURLToPath(new URL('../../src/app/', import.meta.url)));

function stylesheets(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    if (entry.isDirectory()) return stylesheets(path);
    return entry.name.endsWith('.scss') ? [path] : [];
  });
}

/** Rules whose selector names a checkbox list, with their own declarations (nested rules cut). */
function checkboxListRules(scss) {
  const rules = [];
  for (const match of scss.matchAll(
    /(^|\n)\s*(\.[\w-]*(?:checkbox|check)[\w-]*(?:group|list|grid))\s*\{/g,
  )) {
    const from = match.index + match[0].length;
    let depth = 1;
    let i = from;
    let own = '';
    while (i < scss.length && depth > 0) {
      if (scss[i] === '{') depth += 1;
      else if (scss[i] === '}') depth -= 1;
      else if (depth === 1) own += scss[i];
      i += 1;
    }
    rules.push({ selector: match[2], body: own });
  }
  return rules;
}

/** Checkbox lists that scroll in a height unrelated to their rows. */
export function clippingCheckboxLists(scss) {
  return checkboxListRules(scss)
    .filter(({ body }) => /overflow(?:-y)?\s*:\s*(?:auto|scroll)/.test(body))
    .filter(
      ({ body }) =>
        !/max-height\s*:\s*calc\([^;]*var\(--[\w-]*row\)/.test(body) ||
        !/scroll-padding(?:-block)?\s*:/.test(body),
    )
    .map(({ selector }) => selector);
}

test('the guard sees a checkbox list that scrolls in a fixed height', () => {
  assert.deepEqual(
    clippingCheckboxLists('.role-checkbox-group {\n  max-height: 160px;\n  overflow-y: auto;\n}'),
    ['.role-checkbox-group'],
  );
  assert.deepEqual(
    clippingCheckboxLists(
      '.role-checkbox-group {\n  --r-row: 2rem;\n  max-height: calc(16px + var(--r-row) * 5);\n' +
        '  overflow-y: auto;\n  scroll-padding-block: 8px;\n}',
    ),
    [],
  );
  // A list that does not scroll on its own cannot cut a row.
  assert.deepEqual(clippingCheckboxLists('.checkbox-group {\n  display: flex;\n}'), []);
});

test('no scrolling checkbox list cuts a row', () => {
  const bad = stylesheets(app).flatMap((file) =>
    clippingCheckboxLists(readFileSync(file, 'utf8')).map(
      (selector) => `${relative(app, file).replaceAll('\\', '/')}: ${selector}`,
    ),
  );
  assert.deepEqual(bad, []);
});
