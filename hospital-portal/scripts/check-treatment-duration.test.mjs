import { test } from 'node:test';
import assert from 'node:assert/strict';

import {
  inlineTemplates,
  sourceFindings,
  staleAllowed,
  templateFindings,
  treatmentDurationFindings,
} from './check-treatment-duration.mjs';

test('the portal shows every treatment duration with its unit (QA R108-03)', () => {
  assert.deepEqual(treatmentDurationFindings(), []);
  assert.deepEqual(staleAllowed(), []);
});

test('the R108-03 shape fails: an interpolated duration without the pipe', () => {
  const html = `@if (rx.duration) { <dd>{{ rx.duration }}</dd> }`;
  const findings = templateFindings('x.html', html);
  assert.equal(findings.length, 1);
  assert.match(findings[0], /x\.html:1: a duration is shown without `\| treatmentDuration`/);
});

test('the pipe, a control-flow header and the form model pass', () => {
  const html = `@if (rx.duration) { {{ (rx.duration | treatmentDuration) || '—' }} }
    <input [(ngModel)]="form.duration" (ngModelChange)="set(form.duration)" />
    <span [title]="rx.duration | treatmentDuration"></span>`;
  assert.deepEqual(templateFindings('x.html', html), []);
});

test('a duration bound to an attribute without the pipe fails', () => {
  assert.match(
    templateFindings('x.html', `<span [title]="rx.duration"></span>`)[0],
    /bound to \[title\] without/,
  );
});

test('durationMinutes and other properties are not durations', () => {
  assert.deepEqual(templateFindings('x.html', `{{ r.durationMinutes }} {{ v.durationMs }}`), []);
});

test('code: the shared reading passes, a raw join fails, an inline template is checked', () => {
  const ok = `const s = [rx.dosage, formatTreatmentDuration(rx.duration, this.translate)].join(' ');`;
  assert.deepEqual(sourceFindings('a.ts', ok, {}), []);
  const raw = `const s = [rx.dosage, rx.duration].join(' ');`;
  assert.match(sourceFindings('a.ts', raw, {})[0], /a\.ts:1: a duration is read in code/);
  const inline = '@Component({\n  template: `\n  <p>{{ item.duration }}</p>\n`,\n})';
  assert.equal(inlineTemplates(inline).length, 1);
  assert.match(sourceFindings('c.ts', inline, {})[0], /c\.ts:3: a duration is shown without/);
});

test('an ALLOWED snippet must still exist', () => {
  assert.ok(staleAllowed(() => '').length > 0);
});
