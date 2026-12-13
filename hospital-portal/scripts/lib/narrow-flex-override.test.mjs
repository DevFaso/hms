// r96 (R96-N3): /admissions at 390 px showed its search field as an empty box about 350 px high.
// The filter bar of a list page (`.filter-bar`: tabs, then `.search-box`) is a column under
// 768 px; the search box was reset to `flex: initial` there, but a rule added later in the file
// gave it `flex: 1 1 22rem` at every width, and in a column that basis is a height. /imaging and
// /prescriptions carried the same rule with no narrow override at all. The class: in a sheet that
// turns `.filter-bar` into a column on narrow screens, the flex-basis `.search-box` ends up with
// there is never a length.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { compiledStyles, lengthBasis, tallSearchBoxes } from './css-layout-scan.mjs';

const COLUMN_BAR = '@media (max-width: 768px) { .filter-bar { flex-direction: column; } }';

test('the scan reads the basis a flex value sets', () => {
  assert.equal(lengthBasis('flex', '1 1 22rem'), '22rem');
  assert.equal(lengthBasis('flex', '0 0 260px'), '260px');
  assert.equal(lengthBasis('flex-basis', '18rem'), '18rem');
  for (const value of [
    '1',
    'initial',
    'none',
    '0 0 auto',
    '1 1 0',
    '1 1 0px',
    '100%',
    '1 1 auto',
  ]) {
    assert.equal(lengthBasis('flex', value), null, value);
  }
});

test('the scan sees a search box left with a length basis in a column filter bar', () => {
  // The /admissions defect: the narrow override is cancelled further down.
  const cancelled = `
    ${COLUMN_BAR}
    @media (max-width: 768px) { .search-box { flex: initial; } }
    .search-box { flex: 1 1 22rem; }`;
  assert.equal(tallSearchBoxes(cancelled).length, 1);
  // The /imaging and /prescriptions defect: no narrow override at all.
  assert.equal(tallSearchBoxes(`${COLUMN_BAR} .search-box { flex: 1 1 22rem; }`).length, 1);
  assert.equal(tallSearchBoxes(`${COLUMN_BAR} .page .search-box { flex-basis: 20rem; }`).length, 1);
});

test('the scan accepts a narrow override that comes last, and a bar that stays a row', () => {
  assert.deepEqual(
    tallSearchBoxes(`
      ${COLUMN_BAR}
      .search-box { flex: 1 1 22rem; }
      @media (max-width: 768px) { .search-box { flex: 0 0 auto; } }`),
    [],
  );
  assert.deepEqual(tallSearchBoxes(`${COLUMN_BAR} .search-box { flex: 1; }`), []);
  // No column bar in the sheet: the basis stays a width.
  assert.deepEqual(tallSearchBoxes('.search-box { flex: 1 1 22rem; }'), []);
  // A wide-screen rule is not what a phone gets.
  assert.deepEqual(
    tallSearchBoxes(`
      ${COLUMN_BAR}
      .search-box { flex: 1; }
      @media (min-width: 1200px) { .search-box { flex: 2 1 30rem; } }`),
    [],
  );
});

test('no search box takes its flex-basis as a height in a column filter bar', () => {
  const offenders = compiledStyles().flatMap(({ file, css }) =>
    tallSearchBoxes(css).map((line) => `${file}: ${line}`),
  );
  assert.deepEqual(
    offenders,
    [],
    "end the sheet's .search-box rules with `@media (max-width: …) { .search-box { flex: 0 0 auto; } }`",
  );
});
