// r96 (QC3): the Levey-Jennings chart was drawn twice (QC dashboard, approval queue), each copy
// with a fixed 520 × 200 viewBox, a ±3.5 SD window that cut any run beyond it, a legend drawn over
// the plot and a 600 px width cap. There is one chart now (lab/shared/levey-jennings*.ts): no
// template draws its own, and the shared one has no fixed viewBox and no clipping window.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const lab = resolve(fileURLToPath(new URL('../../src/app/lab/', import.meta.url)));

function sources(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    if (entry.isDirectory()) return sources(path);
    return /\.(?:ts|html)$/.test(entry.name) && !entry.name.endsWith('.spec.ts') ? [path] : [];
  });
}

/** Whether a source draws a Levey-Jennings plot of its own. */
export function drawsOwnChart(text) {
  return /class="lj-chart"|\bYSPAN\b|\bbuildChartGroups\b/.test(text);
}

test('the scan sees a hand-drawn chart and accepts the shared element', () => {
  assert.equal(drawsOwnChart('<svg class="lj-chart" [attr.viewBox]="\'0 0 520 200\'">'), true);
  assert.equal(drawsOwnChart('private readonly YSPAN = 3.5;'), true);
  assert.equal(drawsOwnChart('<app-levey-jennings-chart [group]="group" />'), false);
});

test('only the shared component draws the Levey-Jennings chart', () => {
  const shared = 'shared/levey-jennings-chart.component.ts';
  const offenders = sources(lab)
    .map((path) => ({
      file: relative(lab, path).replaceAll('\\', '/'),
      text: readFileSync(path, 'utf8'),
    }))
    .filter(({ file, text }) => file !== shared && drawsOwnChart(text))
    .map(({ file }) => file);
  assert.deepEqual(offenders, [], 'use <app-levey-jennings-chart> and buildLeveyJenningsGroups');
});

test('the shared chart scales with its card and clips nothing', () => {
  const component = readFileSync(resolve(lab, 'shared/levey-jennings-chart.component.ts'), 'utf8');
  assert.doesNotMatch(component, /viewBox\]?=/, 'a fixed viewBox scales the text with the card');
  assert.doesNotMatch(component, /max-width:\s*\d/, 'the chart takes the full width of its card');
  assert.doesNotMatch(component, /<text\b/, 'labels and legend are HTML around the plot');
  const geometry = readFileSync(resolve(lab, 'shared/levey-jennings.ts'), 'utf8');
  assert.match(
    geometry,
    /Math\.max\(mean \+ 3 \* sd, \.\.\.values\)/,
    'the Y domain covers the runs',
  );
  assert.match(
    geometry,
    /Math\.min\(mean - 3 \* sd, \.\.\.values\)/,
    'the Y domain covers the runs',
  );
});
