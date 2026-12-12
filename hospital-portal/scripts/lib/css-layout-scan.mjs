// r96: two layout rules read from the COMPILED styles (nesting and partials resolved), shared by
// scroll-row-overflow.test.mjs and narrow-flex-override.test.mjs.
import { compile } from 'sass';
import postcss from 'postcss';
import { readdirSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const portal = resolve(fileURLToPath(new URL('../../', import.meta.url)));
const src = resolve(portal, 'src');

function styleSheets(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    if (entry.isDirectory()) return styleSheets(path);
    // A partial (_name.scss) is read through the sheets that use it.
    return entry.name.endsWith('.scss') && !entry.name.startsWith('_') ? [path] : [];
  });
}

/** Every style sheet of the portal, compiled: `{ file, css }`, `file` relative to src/. */
export function compiledStyles() {
  const options = {
    loadPaths: [src, resolve(portal, 'node_modules')],
    quietDeps: true,
    logger: { warn() {}, debug() {} },
  };
  return styleSheets(src).map((path) => ({
    file: relative(src, path).replaceAll('\\', '/'),
    css: compile(path, options).css,
  }));
}

/** The last compound of a selector: what the rule styles (`.a > .b:hover` gives `.b:hover`). */
function subject(selector) {
  let depth = 0;
  let start = 0;
  for (let i = 0; i < selector.length; i += 1) {
    const ch = selector[i];
    if (ch === '(' || ch === '[') depth += 1;
    else if (ch === ')' || ch === ']') depth -= 1;
    else if (depth === 0 && /[\s>+~]/.test(ch)) start = i + 1;
  }
  return selector.slice(start);
}

const ROW_WORDS = new Set([
  'tab',
  'tabs',
  'tablist',
  'chip',
  'chips',
  'pill',
  'pills',
  'filter',
  'filters',
]);
// What a tab SHOWS (a panel with a table in it) is not a row of tabs.
const CONTENT_WORDS = new Set(['panel', 'panels', 'content', 'body', 'pane', 'table', 'list']);

/** Whether a selector styles a row of tabs, chips or filters (by its class or ARIA role). */
export function isControlRow(selector) {
  const target = subject(selector);
  if (/role=['"]?tablist/.test(target)) return true;
  const classes = [...target.matchAll(/\.([\w-]+)/g)].map((m) => m[1].toLowerCase().split(/[-_]+/));
  return classes.some(
    (words) => words.some((w) => ROW_WORDS.has(w)) && !words.some((w) => CONTENT_WORDS.has(w)),
  );
}

/**
 * R96-N4: rows of tabs, chips or filters that scroll sideways and may also scroll up and down.
 * `overflow-x: auto` alone computes overflow-y to `auto`: a row whose content is 2 px taller than
 * its box (a tab underline drawn over the bar's border) then shows a vertical scrollbar. Such a
 * rule says `overflow-y: hidden` (or `clip`) itself.
 */
export function verticalScrollRows(css) {
  const found = [];
  postcss.parse(css).walkRules((rule) => {
    let x = null;
    let y = null;
    rule.each((node) => {
      if (node.type !== 'decl') return;
      if (node.prop === 'overflow') {
        const [first, second = first] = node.value.trim().split(/\s+/);
        x = first;
        y = second;
      } else if (node.prop === 'overflow-x') x = node.value.trim();
      else if (node.prop === 'overflow-y') y = node.value.trim();
    });
    if (!/^(auto|scroll)\b/.test(x ?? '') || /^(hidden|clip)\b/.test(y ?? '')) return;
    for (const selector of rule.selectors ?? []) {
      if (isControlRow(selector)) found.push(selector.replaceAll(/\s+/g, ' '));
    }
  });
  return found;
}

/** true inside a top-level `@media (max-width …)`, false at the top level, null anywhere else. */
function isNarrowMedia(rule) {
  const parent = rule.parent;
  if (parent?.type === 'root') return false;
  const narrow =
    parent?.type === 'atrule' &&
    parent.name === 'media' &&
    /max-width/.test(parent.params) &&
    parent.parent?.type === 'root';
  return narrow ? true : null;
}

/** The flex-basis a `flex` / `flex-basis` value sets, when it is a length other than zero. */
export function lengthBasis(prop, value) {
  const parts = value.trim().split(/\s+/);
  const basis = prop === 'flex-basis' ? parts[0] : parts.find((part) => /[a-z%]/i.test(part));
  if (!basis) return null;
  return /^(?!0(?:\.0+)?[a-z])\d*\.?\d+(px|rem|em|ch|vw)$/.test(basis) ? basis : null;
}

/**
 * R96-N3: the list pages' filter bar (`.filter-bar`: tabs, then `.search-box`) is a row on a
 * desktop and a column on a phone. A flex-basis that is a length is a width in the row and a
 * HEIGHT in the column: /admissions reset its search box to `flex: initial` under 768 px, then a
 * rule added further down gave it `flex: 1 1 22rem` at every width, and the field became an empty
 * box 352 px high. Where a sheet turns `.filter-bar` into a column on narrow screens, the last
 * `flex` / `flex-basis` its `.search-box` gets there must not be a length.
 */
export function tallSearchBoxes(css) {
  let columnBar = false;
  const last = new Map();
  postcss.parse(css).walkDecls(/^flex(-basis|-direction)?$/, (decl) => {
    const rule = decl.parent;
    if (rule.type !== 'rule') return;
    const narrow = isNarrowMedia(rule);
    if (narrow === null) return; // min-width, print, supports: not what a phone gets
    for (const selector of rule.selectors) {
      const target = subject(selector);
      if (decl.prop === 'flex-direction') {
        if (narrow && target === '.filter-bar' && /column/.test(decl.value)) columnBar = true;
      } else if (target === '.search-box') {
        last.set(selector.replaceAll(/\s+/g, ' '), { prop: decl.prop, value: decl.value });
      }
    }
  });
  if (!columnBar) return [];
  return [...last]
    .filter(([, { prop, value }]) => lengthBasis(prop, value))
    .map(
      ([selector, { prop, value }]) => `${selector} { ${prop}: ${value} } in a column filter bar`,
    );
}
