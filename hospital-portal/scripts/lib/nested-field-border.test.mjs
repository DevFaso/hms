// r104 (Low): « double border » on the /prescriptions and /audit-logs search boxes. A search box is a
// bordered box holding an icon and a field; the field draws no border, the box draws the one border
// and, on focus, the one ring. The house rule said `outline: none` on the field at zero specificity, so
// the global `input:focus-visible` outline and halo drew a second ring INSIDE the box. The class: a
// field in a bordered search box that draws its own focus ring. Fixed once in styles.scss: a list of
// the search-box classes whose fields never draw a ring. This scan keeps the list whole: every class
// a template puts on an element holding a field as a direct child, named like a search box (« …search »,
// « search-box », « search-bar »), and that some style sheet draws with a border, is on the list.
// The running app is measured by e2e/layout-overflow.spec.ts (`nested-border`, every routed page).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import postcss from 'postcss';

import { compiledStyles } from './css-layout-scan.mjs';
import { loadTemplates } from './template-gate.mjs';
import { tags, classTokens } from './html-tags.mjs';

const SEARCH_BOX = /(^|[-_])search(-box|-bar)?$/;

/** Search-box classes on elements that hold a text field as a direct child. */
export function searchBoxClasses(html) {
  const tokens = tags(html);
  const found = new Set();
  const stack = [];
  for (const tag of tokens) {
    if (tag.type === 'close') {
      const at = stack.map((t) => t.name).lastIndexOf(tag.name);
      if (at >= 0) stack.length = at;
      continue;
    }
    if (tag.type !== 'open') continue;
    const parent = stack.at(-1);
    const type = (tag.attrs.get('type') ?? 'text').toLowerCase();
    if (
      parent &&
      (tag.name === 'input' || tag.name === 'select') &&
      !['checkbox', 'radio', 'range', 'file', 'hidden', 'color'].includes(type)
    ) {
      for (const token of classTokens(parent)) if (SEARCH_BOX.test(token)) found.add(token);
    }
    if (!tag.selfClosing && tag.name !== 'input') stack.push(tag);
  }
  return found;
}

/** Classes some rule draws with a visible border (the class is the rule's subject). */
export function borderedClasses(css) {
  const out = new Set();
  postcss.parse(css).walkDecls(/^border(-width)?$/, (decl) => {
    if (/^(none|0(px)?)(\s|$)/.test(decl.value.trim()) || /hidden/.test(decl.value)) return;
    if (decl.parent.type !== 'rule') return;
    for (const selector of decl.parent.selectors) {
      const subject =
        selector
          .trim()
          .split(/[\s>+~]+/)
          .at(-1) ?? '';
      if (/:(focus|hover|active)/.test(subject)) continue;
      for (const m of subject.matchAll(/\.([\w-]+)/g)) out.add(m[1]);
    }
  });
  return out;
}

/** The search-box classes whose fields styles.scss stops from drawing a focus ring. */
export function ringlessBoxes(css) {
  const out = new Set();
  postcss.parse(css).walkRules((rule) => {
    const decls = rule.nodes.filter((n) => n.type === 'decl');
    const none = (prop) =>
      decls.some((d) => d.prop === prop && /^none$/.test(d.value.trim()) && d.important);
    if (!(none('outline') && none('box-shadow') && /:focus-visible/.test(rule.selector))) return;
    const list = /^:is\(([^)]*)\)/.exec(rule.selector.trim());
    for (const m of (list?.[1] ?? '').matchAll(/\.([\w-]+)/g)) out.add(m[1]);
  });
  return out;
}

test('the scan reads a search box holding its field, and the classes drawn with a border', () => {
  assert.deepEqual(
    [
      ...searchBoxClasses(
        '<div class="search-box"><span class="icon">search</span><input type="text" /></div>',
      ),
    ],
    ['search-box'],
  );
  assert.deepEqual(
    [...searchBoxClasses('<label class="queue-search x"><input [(ngModel)]="q"></label>')],
    ['queue-search'],
  );
  // A field further down, a checkbox, or a box not named like a search box: not read.
  assert.equal(searchBoxClasses('<div class="search-box"><div><input /></div></div>').size, 0);
  assert.equal(searchBoxClasses('<div class="search-box"><input type="checkbox" /></div>').size, 0);
  assert.equal(searchBoxClasses('<div class="research-panel"><input /></div>').size, 0);
  assert.deepEqual(
    [...borderedClasses('.a .search-box { border: 1px solid #ccc } .b { border: none }')],
    ['search-box'],
  );
  assert.deepEqual(
    [
      ...ringlessBoxes(
        ':is(.search-box, .nav-search) :is(input, select):focus-visible { outline: none !important; box-shadow: none !important; }',
      ),
    ],
    ['search-box', 'nav-search'],
  );
  // Without !important a page's own `input:focus-visible` ring wins: not counted.
  assert.equal(
    ringlessBoxes(':is(.search-box) input:focus-visible { outline: none; box-shadow: none; }').size,
    0,
  );
});

test('every bordered search box keeps its field from drawing a second ring', () => {
  const sheets = compiledStyles();
  const global = sheets.find((s) => s.file === 'styles.scss');
  assert.ok(global, 'src/styles.scss compiled');
  const ringless = ringlessBoxes(global.css);
  assert.ok(ringless.has('search-box'), 'the styles.scss rule for search-box fields is there');
  const bordered = new Set(sheets.flatMap(({ css }) => [...borderedClasses(css)]));
  const missing = new Map();
  for (const { rel, text } of loadTemplates()) {
    for (const token of searchBoxClasses(text)) {
      if (bordered.has(token) && !ringless.has(token)) missing.set(token, rel);
    }
  }
  assert.deepEqual(
    [...missing].map(([token, rel]) => `.${token} (${rel})`),
    [],
    'add these classes to the « nested border » :is() list in src/styles.scss',
  );
});
