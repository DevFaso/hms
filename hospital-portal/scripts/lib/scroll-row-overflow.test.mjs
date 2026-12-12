// r96 (R96-N4): /billing's tab row showed a vertical scrollbar: 35 px of content in a 33 px box
// that scrolls sideways, and `overflow-x: auto` alone makes overflow-y `auto` as well. The class:
// a row of tabs, chips or filters that scrolls sideways never scrolls up and down, in the global
// tab-bar rule and in every component sheet.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { compiledStyles, isControlRow, verticalScrollRows } from './css-layout-scan.mjs';

test('the scan sees a sideways-scrolling tab row with no vertical lock', () => {
  assert.deepEqual(verticalScrollRows('.tabs { display: flex; overflow-x: auto; }'), ['.tabs']);
  assert.deepEqual(verticalScrollRows('.filter-chips { overflow: auto; }'), ['.filter-chips']);
  assert.deepEqual(verticalScrollRows('.page .tab-nav { overflow-x: scroll; overflow-y: auto; }'), [
    '.page .tab-nav',
  ]);
  assert.deepEqual(
    verticalScrollRows(":where([role='tablist'], :has(> .tab-btn)) { overflow-x: auto; }"),
    [":where([role='tablist'], :has(> .tab-btn))"],
  );
  assert.equal(
    verticalScrollRows('@media (max-width: 768px) { .tabs { overflow-x: auto; } }').length,
    1,
  );
});

test('the scan accepts a locked row and leaves other scrollers alone', () => {
  assert.deepEqual(verticalScrollRows('.tabs { overflow-x: auto; overflow-y: hidden; }'), []);
  assert.deepEqual(verticalScrollRows('.chip-row { overflow: auto hidden; }'), []);
  assert.deepEqual(verticalScrollRows('.tabs { overflow-x: auto; overflow-y: clip; }'), []);
  // A table wrapper, a tab's panel and a board are not rows of controls.
  assert.deepEqual(verticalScrollRows('.data-table { overflow-x: auto; }'), []);
  assert.deepEqual(verticalScrollRows('.tab-panel { overflow-x: auto; }'), []);
  assert.deepEqual(verticalScrollRows('.tracker-board { overflow-x: auto; }'), []);
  // A row that does not scroll sideways is not concerned.
  assert.deepEqual(verticalScrollRows('.tabs { overflow: hidden; }'), []);
  assert.equal(isControlRow('.tabs .data-table'), false);
  assert.equal(isControlRow('.card > .filter-bar'), true);
});

/** Selectors named like a row that are not one, with why. */
const NOT_A_ROW = new Set([
  // The CONTENT of the cockpit's « flow » tab: a board wider than a phone, as tall as its cards.
  'app/reception/reception-cockpit/reception-cockpit.component.scss: .flow-tab',
]);

test('no row of tabs, chips or filters scrolls both ways', () => {
  const offenders = compiledStyles().flatMap(({ file, css }) =>
    verticalScrollRows(css).map((selector) => `${file}: ${selector}`),
  );
  assert.deepEqual(
    [...new Set(offenders)].filter((line) => !NOT_A_ROW.has(line)),
    [],
    'add `overflow-y: hidden` beside `overflow-x: auto` on these rows',
  );
});
