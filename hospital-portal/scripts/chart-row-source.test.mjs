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
        !body.includes('[readerHospitalId]="c.hospitalId"') ||
        // QA r125: in a chart that mixes hospitals, the reader's own rows are named too.
        !body.includes('[mixed]="mixed()"'),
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

test('QA J125-04: the current-medications summary names the hospital of each line', () => {
  // The summary lists the chart review's medications outside the chart-review page; it reads the
  // same rows from every hospital the reader may see.
  const dir = '../src/app/patients/active-medications/';
  const html = read(`${dir}active-medications-summary.component.html`);
  const loop = html.slice(html.indexOf('@for (m of medications();'));
  assert.ok(loop.length > 0 && loop.length < html.length, 'the medication loop');
  assert.ok(loop.includes('<app-source-hospital-chip'), 'the chip');
  assert.ok(loop.includes('[hospitalName]="m.hospitalName"'), 'the line’s hospital name');
  assert.ok(loop.includes('[hospitalId]="m.hospitalId"'), 'the line’s hospital');
  assert.ok(loop.includes('[readerHospitalId]="readerHospitalId()"'), 'the reader’s hospital');
  assert.ok(loop.includes('[mixed]="mixed()"'), 'the mixed-list rule');
  // The reader's hospital is the one the reader acts at, never the one the read was scoped to: a
  // platform administrator with no hospital selected reads with the patient's registration hospital.
  const component = read(`${dir}active-medications-summary.component.ts`);
  assert.match(
    component,
    /readerHospitalId = computed\(\s*\(\) => this\.roleContext\.effectiveHospitalIdForRequest\(\) \?\? null,?\s*\)/,
  );
  assert.doesNotMatch(component, /chart\?\.hospitalId/);
});

test('QA r125: the journey tables (visits, appointments) name the hospital of each row', () => {
  // Owner report: a platform administrator saw visits of three hospitals in one table, none named.
  const html = read('../src/app/patients/patient-detail.html');
  const loops = [
    { variable: 'enc', list: 'encounters()', mixed: 'encountersMixed()' },
    { variable: 'appt', list: 'appointments()', mixed: 'appointmentsMixed()' },
  ];
  for (const { variable, list, mixed } of loops) {
    const start = html.indexOf(`@for (${variable} of ${list};`);
    assert.ok(start > 0, `the ${list} loop`);
    const body = html.slice(start, html.indexOf('</tbody>', start));
    assert.ok(body.includes('<app-source-hospital-chip'), `${list}: the chip`);
    assert.ok(
      body.includes(`[hospitalId]="${variable}.hospitalId"`),
      `${list}: the row’s hospital`,
    );
    assert.ok(body.includes(`[hospitalName]="${variable}.hospitalName"`), `${list}: its name`);
    assert.ok(body.includes('[readerHospitalId]="scopedHospitalId()"'), `${list}: the reader`);
    assert.ok(body.includes(`[mixed]="${mixed}"`), `${list}: the mixed-list rule`);
  }
});

test('QA r125: the chip does not need a reader hospital to name a row', () => {
  // The chip used to require the reader's hospital: read at no single hospital (platform view),
  // no row of any hospital was named. A named row is hidden only for the reader's own hospital.
  const chip = read('../src/app/shared/source-hospital-chip/source-hospital-chip.component.ts');
  assert.match(chip, /return this\.mixed\(\) \|\| !reader \|\| !id \|\| id !== reader;/);
});

test('the scanner sees a row without its hospital', () => {
  const loops = rowLoops('@for (e of c.encounters; track e.id) { <td>{{ e.code }}</td> }');
  assert.equal(loops.length, 1);
  assert.ok(!loops[0].body.includes('<app-source-hospital-chip'));
});
