import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { test } from 'node:test';
const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');
test('image availability is caller-visible, nullable metadata, separate from clinical and administrative states', () => {
  const template = read('src/app/imaging/imaging.html');
  assert.match(template, /o.visibleImageCount !== undefined && o.visibleImageCount !== null/);
  assert.match(template, /imaging-row-images/);
  for (const language of ['fr', 'en', 'es']) {
    const text = JSON.parse(read(`src/assets/i18n/${language}.json`));
    assert.match(text.IMAGING.PREAUTH_PENDING.FLAG, /administrativ/i);
    assert.match(text.IMAGING.VISIBLE_IMAGES, /\{\{count\}\}/);
  }
});
test('exam policy keeps instructions and status visible while sources remain expandable', () => {
  const source = read('src/app/imaging/exam-record/imaging-exam-record.component.ts');
  for (const key of ['IMAGING_TECHNICIAN_SCOPE', 'NON_PHYSICIAN_ULTRASOUND']) {
    assert.equal(source.split('ruleKey="' + key + '"').length - 1, 2);
  }
  assert.match(source, /<summary>[\s\S]*CLINICAL_RULES.SURFACE.IMAGING_TECHNICIAN/);
  assert.match(source, /<details class="field-hint exam-record__rule"/);
});
