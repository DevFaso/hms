// QA r117 RT-G defect 5 / RT-H Low 5: at 1280 px the pinned « Actions » column sat over
// « Statut » on the admissions, invoice and prescription lists. One class, two causes
// (src/app/shared/styles/_desktop-fit.scss):
//
// 1. the desktop-fit rules (compact cells, each page's own squeeze) were written
//    `@media (max-width: 1279px)`, one pixel short of the 1280 px laptop, whose lists get
//    the same room. They now go through `desktop-fit.compact` (up to 1439 px) or, for what
//    only a 1024 laptop gives up, `desktop-fit.tight`;
// 2. a list kept a floor (`table { min-width: 980px }`) at every width, wider than the room
//    a laptop leaves. A floor belongs to the widths where the list scrolls in place:
//    `desktop-fit.scroll-floor(…)`, or a rule already inside a narrow-screen media query.
//
// Rule: no portal stylesheet writes those breakpoints itself, and no table has a floor of
// 700 px or more at a desktop width. Behaviour: the *-list-layout.spec.ts specs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const SRC = fileURLToPath(new URL('../../src/', import.meta.url));
const SHARED = 'app/shared/styles/_desktop-fit.scss';
/** Below this a list scrolls in place under its pinned last column (styles.scss, r65). */
const DESKTOP = 1024;
/** A 1024 laptop leaves ~714 px beside the sidebar: a floor under it never forces a scroll. */
const FLOOR = 700;

function sheets(dir = SRC) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return sheets(path);
    return entry.name.endsWith('.scss') ? [path] : [];
  });
}

const rel = (path) => relative(SRC, path).replaceAll('\\', '/');
const bare = (scss) => scss.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|[^:])\/\/.*$/gm, '$1');

/** `@media` lines that state the desktop-fit breakpoints themselves. */
export function ownBreakpoints(scss) {
  return [...bare(scss).matchAll(/@media[^{]*max-width:\s*(1279|1439)px[^{]*/g)].map((m) =>
    m[0].trim(),
  );
}

const isTable = (selector) =>
  selector
    .split(',')
    .some((part) =>
      /(^|[\s>+~])table\b|table$/.test(part.trim().replace(/:[\w-]+(\([^)]*\))?$/, '')),
    );

/** Table rules with a floor of 700 px or more that is not kept to the widths where a list scrolls. */
export function desktopFloors(scss) {
  const found = [];
  const stack = [];
  let header = '';
  for (const token of bare(scss).split(/([{};])/)) {
    if (token === '{') {
      stack.push(header.trim());
      header = '';
    } else if (token === '}') {
      stack.pop();
      header = '';
    } else if (token === ';') {
      const floor = /^\s*min-width:\s*(\d+)px\s*$/.exec(header);
      header = '';
      if (!floor || Number(floor[1]) < FLOOR) continue;
      const narrow = stack.some((h) => {
        const max = /@media[^{]*max-width:\s*(\d+)px/.exec(h);
        return max !== null && Number(max[1]) < DESKTOP;
      });
      const selectors = stack.filter((h) => !h.startsWith('@'));
      const own = selectors.at(-1) ?? '';
      if (!narrow && isTable(own))
        found.push(`${selectors.join(' ')} { min-width: ${floor[1]}px }`);
    } else {
      header += token;
    }
  }
  return found;
}

test('QA r117: the scan sees a breakpoint written by hand and a floor kept at a desktop width', () => {
  assert.deepEqual(ownBreakpoints('@media (max-width: 1279px) { td { padding: 0; } }'), [
    '@media (max-width: 1279px)',
  ]);
  assert.deepEqual(
    ownBreakpoints('@media screen and (max-width: 1439px) { a { b: c; } }').length,
    1,
  );
  assert.deepEqual(
    ownBreakpoints('// @media (max-width: 1279px)\n@media (max-width: 768px) {}'),
    [],
  );
  assert.deepEqual(desktopFloors('.list .data-table { table { min-width: 980px; } }'), [
    '.list .data-table table { min-width: 980px }',
  ]);
  assert.equal(desktopFloors('.encounter-table { min-width: 980px; }').length, 1);
  assert.equal(
    desktopFloors('@media (max-width: 1100px) { table { min-width: 850px; } }').length,
    1,
  );
  assert.equal(desktopFloors('.x { .queue-table:not(.y) { min-width: 800px; } }').length, 1);
});

test('QA r117: the scan accepts a floor kept to the widths where a list scrolls', () => {
  assert.deepEqual(desktopFloors('@media (max-width: 768px) { table { min-width: 850px; } }'), []);
  assert.deepEqual(desktopFloors('table { @include desktop-fit.scroll-floor(980px); }'), []);
  // Under what a 1024 laptop leaves, and boxes that are not tables.
  assert.deepEqual(desktopFloors('table { min-width: 650px; }'), []);
  assert.deepEqual(desktopFloors('.board { min-width: 900px; } .graph { min-width: 760px; }'), []);
  assert.deepEqual(desktopFloors('/* table { min-width: 980px; } */'), []);
});

test('QA r117: no stylesheet states the desktop-fit breakpoints itself', () => {
  const offenders = sheets()
    .filter((path) => rel(path) !== SHARED)
    .flatMap((path) => ownBreakpoints(readFileSync(path, 'utf8')).map((m) => `${rel(path)}: ${m}`));
  assert.deepEqual(
    offenders,
    [],
    'use @include desktop-fit.compact (or .tight) from shared/styles/_desktop-fit.scss',
  );
});

test('QA r117: no table keeps a floor of 700 px or more at a desktop width', () => {
  const offenders = sheets()
    .filter((path) => rel(path) !== SHARED)
    .flatMap((path) => desktopFloors(readFileSync(path, 'utf8')).map((m) => `${rel(path)}: ${m}`));
  assert.deepEqual(
    offenders,
    [],
    'use @include desktop-fit.scroll-floor(<width>) from shared/styles/_desktop-fit.scss',
  );
});

test('QA r117: the shared rule runs past the 1280 px laptop, and the portal-wide compact rule uses it', () => {
  const shared = readFileSync(join(SRC, SHARED), 'utf8');
  const max = Number(/\$compact-max:\s*(\d+)px/.exec(shared)?.[1]);
  assert.ok(max >= 1366 && max < 1440, `compact up to ${max}px covers 1280 and 1366, not 1440`);
  assert.match(shared, /@mixin scroll-floor\(\$width\)\s*\{\s*@media \(max-width: \$scroll-max\)/);
  assert.equal(Number(/\$scroll-max:\s*(\d+)px/.exec(shared)?.[1]), DESKTOP - 1);
  const global = bare(readFileSync(join(SRC, 'styles.scss'), 'utf8'));
  assert.match(
    global,
    /@include desktop-fit\.compact\s*\{\s*table:not\(\.fc table, \.fc\) > :is\(thead, tbody, tfoot\) > tr > :is\(th, td\)\s*\{\s*padding-left: 0\.375rem !important;/,
    'the compact cell padding of every table',
  );
});

// Review of the admissions list (r117): a row of buttons capped to three to a line, in a group
// its page had set to `nowrap`, pushed the fourth and fifth button out of the cell, over
// « Statut ». The cap and the wrap go together, in `desktop-fit.action-rows(n)`: a list opts in.
// It is NOT a rule for every table: the prescriptions keep one line of icons on purpose (r94,
// e2e/layout-overflow.spec.ts « prescription row actions fit their cell »).
// Review of #1824 (owner's decision): a word of that list is never cut any more, so with real
// medicine and people's names one line of six buttons covered « Statut » at 1280 px. On a
// laptop only (a max-width query), the strip may be two ordered rows of three: a fixed grid of
// three 32 px columns, never `flex-wrap: wrap`, whose last line would be ragged. Nothing else.
// Re-check of #1824: the every-hospital view, one column more, keeps the grid up to 1759 px;
// stopped at 1599 px it needed 1310 of the 1217 px a 1600 px screen leaves.
test('QA r117: a cap on a row of buttons comes with the wrap, and no blanket rule undoes a one-line strip', () => {
  const shared = readFileSync(join(SRC, SHARED), 'utf8');
  assert.match(
    shared,
    /@mixin action-rows\(\$per-line\)\s*\{\s*flex-wrap: wrap;\s*width: max-content;\s*max-width: calc\(/,
  );
  const global = bare(readFileSync(join(SRC, 'styles.scss'), 'utf8'));
  assert.doesNotMatch(global, /flex-wrap:\s*wrap\s*!important/);
  const prescriptions = bare(
    readFileSync(join(SRC, 'app/prescriptions/prescriptions.scss'), 'utf8'),
  );
  assert.match(prescriptions, /\n\.action-group \{\s*flex-direction: row;\s*flex-wrap: nowrap;/);
  // The one other layout of the strip: the grid, defined once and used under a max-width only.
  assert.match(
    prescriptions,
    /@mixin rx-strip-grid \{\s*display: grid;\s*grid-template-columns: repeat\(3, 32px\);\s*gap: 2px;\s*\}/,
  );
  const uses = [
    ...prescriptions.matchAll(
      /\.action-group:not\(:has\(> \.btn-primary\)\) \{\s*@include rx-strip-grid;\s*\}/g,
    ),
  ];
  assert.equal(uses.length, 2, 'the laptop strip, and the every-hospital view up to 1759 px');
  assert.equal(
    [...prescriptions.matchAll(/@include rx-strip-grid/g)].length,
    uses.length,
    'the grid is for the strip of buttons only',
  );
  for (const use of uses) {
    const before = prescriptions.slice(0, use.index);
    const query = before.slice(
      Math.max(before.lastIndexOf('@include desktop-fit.compact'), before.lastIndexOf('@media')),
    );
    assert.match(query, /^(@include desktop-fit\.compact|@media \(max-width: 1759px\))/);
  }
  // No wrapping strip: `wrap` is for the inline confirmation alone.
  const wraps = [...prescriptions.matchAll(/\.action-group[^{]*\{[^}]*flex-wrap:\s*wrap/g)];
  assert.deepEqual(
    wraps.map((wrap) => wrap[0].split('{')[0].trim()),
    ['.action-group:has(> .btn-primary)'],
  );
});

// CI of #1808: the invoice list fitted a 1024 laptop by 4 px on Windows and not in the Linux
// fallback font, so a column that gives way has a floor in pixels (`desktop-fit.absorb`) and the
// layout specs run each case in a wider font too. QA r117 (dev): the floor no longer cuts a
// word (« Paracétamo / l 500 mg »): the mixin wraps at spaces (`break-word`), never `anywhere`.
test('QA r117: a column that gives way has a pixel floor, and the layout specs run in a wider font', () => {
  const shared = readFileSync(join(SRC, SHARED), 'utf8');
  const absorb = /@mixin absorb\(\$floor\)\s*\{[\s\S]*?\n\}/.exec(shared)?.[0] ?? '';
  for (const rule of [
    'box-sizing: content-box;',
    'min-width: $floor;',
    'overflow-wrap: break-word;',
  ])
    assert.ok(absorb.includes(rule), rule);
  const billing = bare(readFileSync(join(SRC, 'app/billing/billing.scss'), 'utf8'));
  const floors = [...billing.matchAll(/@include desktop-fit\.absorb\((\d+)px\)/g)];
  assert.ok(floors.length >= 6, 'every column of the invoice list gives way down to a floor');
  const helper = readFileSync(join(SRC, 'app/testing/list-layout.ts'), 'utf8');
  assert.match(helper, /letter-spacing: 0\.2em !important/);
  for (const list of ['admissions/admissions', 'billing/billing', 'prescriptions/prescriptions']) {
    const spec = readFileSync(join(SRC, `app/${list}-list-layout.spec.ts`), 'utf8');
    assert.match(spec, /for \(const font of FONTS\)/, `${list}: each width in both fonts`);
    assert.match(spec, /useFont\(await showInScreen\(host, \w+\), font\)/, list);
  }
});
