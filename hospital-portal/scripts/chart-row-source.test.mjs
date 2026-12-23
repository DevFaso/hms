import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import assert from 'node:assert/strict';

/**
 * QA R116-P5-02: at hospital B the chart review listed hospital A's visits, notes, medications and imaging with
 * no hospital; a TKG visit and a TNM visit read the same. Every row loop of the chart review renders
 * <app-source-hospital-chip> with the row's own hospital, and the chip compares it with the hospital the chart
 * is read at (`c.hospitalId`), so a row from another hospital says where it was recorded.
 */
const read = (rel) => readFileSync(fileURLToPath(new URL(rel, import.meta.url)), 'utf8');
const TEMPLATE = '../src/app/patients/chart-review/chart-review.component.html';

/** The chart review's row sections: every one is a loop over `c.<section>`. */
const SECTIONS = [
  'timeline',
  'encounters',
  'notes',
  'results',
  'medications',
  'imaging',
  'procedures',
];

export function rowLoops(html) {
  const loops = [];
  const re = /@for \((\w+) of c\.(\w+);/g;
  let match;
  while ((match = re.exec(html)) !== null) {
    const next = html.indexOf('@for (', match.index + 1);
    const body = html.slice(match.index, next < 0 ? html.length : next);
    loops.push({ variable: match[1], section: match[2], body });
  }
  return loops;
}

test('every chart-review row names the hospital it was recorded at', () => {
  const loops = rowLoops(read(TEMPLATE));
  assert.deepEqual(
    [...new Set(loops.map((loop) => loop.section))].sort(),
    [...SECTIONS].sort(),
    'the row sections were found',
  );
  const missing = loops
    .filter(
      ({ variable, body }) =>
        !body.includes('<app-source-hospital-chip') ||
        !body.includes(`[hospitalName]="${variable}.hospitalName"`) ||
        !body.includes(`[hospitalId]="${variable}.hospitalId"`) ||
        !body.includes('[readerHospitalId]="c.hospitalId"'),
    )
    .map(({ section }) => section);
  assert.deepEqual(missing, [], 'chart-review sections whose rows do not name their hospital');
});

test('another hospital’s imaging study never opens in this hospital’s imaging workspace', () => {
  const html = read(TEMPLATE);
  // The whole imaging tab: from its row loop to the procedures' (its reports are a nested loop).
  const start = html.indexOf('@for (i of c.imaging;');
  const end = html.indexOf('@for (p of c.procedures;');
  assert.ok(start > 0 && end > start, 'the imaging tab');
  const imaging = { body: html.slice(start, end) };
  assert.match(imaging.body, /isFromAnotherHospital\(i, c\)[\s\S]*sharedImaging\.set\(i\)/);
  assert.match(imaging.body, /\} @else if \(canOpenImaging[\s\S]*openImagingOrder\(i\.id\)/);
  assert.match(imaging.body, /\[readOnly\]="isFromAnotherHospital\(i, c\)"/);
});

test('the scanner sees a row without its hospital', () => {
  const loops = rowLoops('@for (e of c.encounters; track e.id) { <td>{{ e.code }}</td> }');
  assert.equal(loops.length, 1);
  assert.ok(!loops[0].body.includes('<app-source-hospital-chip'));
});
