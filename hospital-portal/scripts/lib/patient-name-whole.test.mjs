// QA Low 2026-12-16 (« Résultats à examiner »): the results panel cut the patient's name with
// « … » (`white-space: nowrap; overflow: hidden; text-overflow: ellipsis`). A cut name can hide
// the part that tells two patients apart. The same rule sat on the dashboard's schedule and
// patient rows, the doctor's patient flow and every patient picker's options.
//
// Rule: an element that shows a patient's name (`{{ … | personName }}`, `{{ x.patientName }}`,
// `{{ x.patientDisplayName }}`) is never styled with `text-overflow: ellipsis` by the style sheets
// of its own folder (compiled: partials and nesting resolved). The name wraps instead.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import postcss from 'postcss';

import { compiledStyles } from './css-layout-scan.mjs';
import { walk } from './walk.mjs';

const src = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src');
const app = join(src, 'app');

const NAME = /\|\s*personName\b|\.patient(?:Display)?Name\s*(?:\}\}|\|)/;
const ELEMENT = /<[\w-]+\b[^<>]*?\bclass="([^"]+)"[^<>]*>\s*\{\{([^}]*\}\})/g;

/** The classes of elements whose whole text is a patient's name, in one template. */
export function nameClasses(template) {
  const out = new Set();
  for (const m of template.matchAll(ELEMENT)) {
    if (NAME.test(m[2])) for (const c of m[1].split(/\s+/)) if (c) out.add(c);
  }
  return out;
}

/** Selectors of `css` that cut one of `classes` with an ellipsis (the rule's subject compound). */
export function ellipsisSelectors(css, classes) {
  const out = [];
  postcss.parse(css).walkRules((rule) => {
    let cut = false;
    rule.walkDecls('text-overflow', (d) => {
      if (/ellipsis/.test(d.value)) cut = true;
    });
    if (!cut) return;
    for (const selector of rule.selectors) {
      const subject =
        selector
          .trim()
          .split(/[\s>+~]+/)
          .pop() ?? '';
      const hit = [...subject.matchAll(/\.([\w-]+)/g)].map((x) => x[1]).find((c) => classes.has(c));
      if (hit) out.push(selector.trim());
    }
  });
  return out;
}

test('the scan reads a name element and an ellipsis on its class', () => {
  const classes = nameClasses(
    '<span class="rp-patient-name">{{ r.patientName }}</span><span class="opt-name">{{ p | personName }}</span><span class="rp-test-name">{{ r.testName }}</span>',
  );
  assert.deepEqual([...classes].sort(), ['opt-name', 'rp-patient-name']);
  assert.deepEqual(
    ellipsisSelectors(
      '.rp-patient-name { white-space: nowrap; text-overflow: ellipsis; }',
      classes,
    ),
    ['.rp-patient-name'],
  );
  assert.deepEqual(
    ellipsisSelectors(
      '.rp-patient-name { white-space: normal; overflow-wrap: anywhere; }',
      classes,
    ),
    [],
  );
});

test('a patient name is shown whole: no ellipsis on the element that shows it', () => {
  const classesByDir = new Map();
  for (const file of walk(app, ['.html', '.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    const classes = nameClasses(readFileSync(file, 'utf8'));
    if (classes.size === 0) continue;
    const dir = dirname(file);
    classesByDir.set(dir, new Set([...(classesByDir.get(dir) ?? []), ...classes]));
  }
  const problems = [];
  for (const { file, css } of compiledStyles()) {
    const classes = classesByDir.get(dirname(join(src, file)));
    if (!classes) continue;
    for (const selector of ellipsisSelectors(css, classes)) {
      problems.push(
        `${relative(src, join(src, file))}: ${selector} cuts a patient's name with « … »`,
      );
    }
  }
  assert.deepEqual(problems, []);
});
