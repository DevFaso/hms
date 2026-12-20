import { test } from 'node:test';
import assert from 'node:assert/strict';

import { componentSources } from './component-sources.mjs';

/**
 * Cross-browser: a file the portal builds or downloads reaches the reader in
 * every engine only through shared/download-file.ts. Firefox and Safari read
 * a saved blob after `click()` returns (a URL revoked in the same task gave an
 * empty or failed download there), and Safari blocks a tab opened once a
 * document has arrived from the server (the label PDFs, a patient's imaging
 * PDF did nothing there). `saveBlob` keeps the URL to the next task and the
 * link in the document. A blocked tab saves nothing by itself: a patient's
 * document reaches the disk of a shared workstation only when the reader
 * presses "Télécharger le PDF" (shared/blocked-pdf/blocked-pdf.service.ts, the
 * one caller of `openBlob`).
 */
const SHARED = 'src/app/shared/download-file.ts';

test('every file the portal saves or opens from a blob goes through shared/download-file.ts', () => {
  const offenders = [];
  for (const { file, text } of componentSources()) {
    if (file === SHARED) continue;
    if (/\.download\s*=|setAttribute\(\s*['"]download['"]/.test(text))
      offenders.push(`${file}: builds its own download link (use saveBlob)`);
    if (/URL\.createObjectURL\(/.test(text) && /window\.open\(/.test(text))
      offenders.push(`${file}: opens a blob URL in a tab itself (use openBlob)`);
  }
  assert.deepEqual(offenders, []);
});

test('the shared helpers keep the blob URL past the click; a blocked tab saves nothing unasked', async () => {
  const { readFileSync } = await import('node:fs');
  const text = readFileSync(new URL(`../../${SHARED}`, import.meta.url), 'utf8');
  const save = text.slice(
    text.indexOf('export function saveBlob'),
    text.indexOf('export function openBlob'),
  );
  assert.match(save, /document\.body\.appendChild\(a\)/);
  assert.match(save, /setTimeout\(\(\) => URL\.revokeObjectURL\(url\)/);
  assert.doesNotMatch(save, /a\.click\(\);\s*\n\s*URL\.revokeObjectURL/);
  const open = text.slice(text.indexOf('export function openBlob'));
  assert.doesNotMatch(open.slice(0, open.indexOf('export function saveResponse')), /saveBlob\(/);
});

test('every PDF opened in a tab goes through BlockedPdfService, which offers the save when the tab is blocked', () => {
  const callers = componentSources()
    .filter(({ file, text }) => file !== SHARED && /\bopenBlob\(/.test(text))
    .map(({ file }) => file);
  assert.deepEqual(callers, ['src/app/shared/blocked-pdf/blocked-pdf.service.ts']);
});
