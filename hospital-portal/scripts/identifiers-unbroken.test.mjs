import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * QA R116 RT2-L2: at 390 px « LAB-000038 » broke at its hyphen in the lab order detail and the
 * notification panel. An order number shown on its own is read in one piece: the element that holds it
 * carries `.id-nowrap` (styles.scss), also in the phone card layout. Out of scope here: a number inside a
 * translated sentence (a `translate:` parameter), an attribute (title, aria-label) and an `<option>`,
 * which never wraps. Running text from the server (a notification) goes through the unbrokenIds pipe.
 */
const ORDER_NUMBER = /shortOrderCode\(|\blabOrderCode\s*(\|\||\}\})/;
/**
 * Sites left out, with the reason. Keyed `path|expression` (path from src/app, forward slashes).
 */
const EXEMPT = new Map([
  [
    'lab/lab.html|shortOrderCode(order.labOrderCode)',
    'the worklist column: at 1024 px with the drawer open the table has no room for it (layout-overflow ' +
      'e2e, hidden Statut column); on a phone the row is a full-width card, and the drawer shows the number whole',
  ],
]);
const VOID = new Set(['input', 'br', 'img', 'hr', 'meta', 'link', 'source', 'col', 'wbr', 'area']);

/** The opening tags still open at `index`, innermost last. */
function openTags(html, index) {
  const stack = [];
  const tag = /<(\/?)([a-zA-Z][\w-]*)((?:"[^"]*"|'[^']*'|[^'">])*)>/g;
  let m;
  while ((m = tag.exec(html)) && m.index < index) {
    const [, closing, rawName, attrs] = m;
    const name = rawName.toLowerCase();
    if (closing) {
      const at = stack.map((t) => t.name).lastIndexOf(name);
      if (at >= 0) stack.length = at;
    } else if (!VOID.has(name) && !attrs.trim().endsWith('/')) {
      stack.push({ name, attrs });
    }
  }
  return stack;
}

function insideATag(html, index) {
  return html.lastIndexOf('<', index) > html.lastIndexOf('>', index);
}

test('an order number shown on its own is never broken at its hyphen', () => {
  const root = fileURLToPath(new URL('../src/app/', import.meta.url));
  const failures = [];
  let checked = 0;
  function walk(dir) {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const file = join(dir, entry.name);
      if (entry.isDirectory()) {
        walk(file);
        continue;
      }
      if (!file.endsWith('.html')) continue;
      const html = readFileSync(file, 'utf8').replace(/<!--[\s\S]*?-->/g, (c) =>
        ' '.repeat(c.length),
      );
      for (const m of html.matchAll(/\{\{([\s\S]*?)\}\}/g)) {
        const expression = m[1];
        if (!ORDER_NUMBER.test(expression + '}}') || /\btranslate\s*:/.test(expression)) continue;
        if (insideATag(html, m.index)) continue;
        const stack = openTags(html, m.index);
        const innermost = stack[stack.length - 1];
        if (!innermost || innermost.name === 'option') continue;
        checked++;
        const site = `${relative(root, file).replaceAll('\\', '/')}|${expression.trim()}`;
        if (EXEMPT.has(site)) continue;
        if (!/\bid-nowrap\b/.test(innermost.attrs)) {
          const line = html.slice(0, m.index).split('\n').length;
          failures.push(
            `${relative(root, file)}:${line} <${innermost.name}> {{${expression.trim()}}}`,
          );
        }
      }
    }
  }
  walk(root);
  assert.ok(checked >= 10, `the scan still finds the order numbers (${checked})`);
  assert.deepEqual(failures, [], 'put the order number in an element with class="id-nowrap"');
});
