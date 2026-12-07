import { test } from 'node:test';
import assert from 'node:assert/strict';
import { componentSources } from './component-sources.mjs';
import { loadTemplates } from './template-gate.mjs';

test('r94: patient histories never offer the retired in-memory scratchpad writers', () => {
  const source = componentSources().filter((s) => s.file.startsWith('src/app/patient-portal/'));
  const writers = source.filter((s) =>
    /\b(?:readPatientNote|writePatientNote|toggleNoteEdit)\b/.test(s.text),
  );
  assert.deepEqual(
    writers.map((s) => s.file),
    [],
  );
  const editors = loadTemplates(source)
    .filter((t) => t.rel.startsWith('src/app/patient-portal/'))
    .filter((t) => /(?:notes-textarea|notes-add-btn|personal-notes)/.test(t.text));
  assert.deepEqual(
    editors.map((t) => t.rel),
    [],
  );
});
