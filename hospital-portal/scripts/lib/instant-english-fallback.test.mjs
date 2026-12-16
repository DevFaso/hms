// QA Low 2026-12-16 (in-basket « Accuser réception »): an English sentence written as the
// fallback of a translation, `this.translate.instant('inBasket.error.acknowledge') || 'Failed
// to acknowledge'`. ts-literal-scan does not count that shape (instant returns the key when a
// translation is missing, so the literal looks unreachable), and server-refusal-shown did not
// see the write handler behind it (its rule stops at the `||`): the mark-as-read handler of the
// in-basket hid the server's reason behind it.
//
// Rule: no `.ts` source (specs excluded) gives a translation an English fallback. The text to show
// is the translation; a write's refusal is `refusalReason(err) ?? this.translate.instant('KEY')`.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** `instant('KEY'…) || 'text'` / `?? 'text'`, the arguments holding at most one level of parentheses. */
const FALLBACK =
  /\binstant\((?:[^()]|\([^()]*\))*\)(?:\s+as\s+string)?\s*(?:\|\||\?\?)\s*(['"`])((?:(?!\1)[^\\]|\\.)*)\1/g;
/** Prose: two words of letters, as ts-literal-scan reads it. */
const PROSE = /[A-Za-zÀ-ÿ]{2,}\s+[A-Za-zÀ-ÿ]{2,}/;

export function englishFallbacks(source) {
  const out = [];
  for (const m of source.matchAll(FALLBACK)) {
    if (PROSE.test(m[2])) out.push(source.slice(0, m.index).split('\n').length);
  }
  return out;
}

test('the scan sees an English fallback of a translation, and accepts the translation alone', () => {
  assert.deepEqual(
    englishFallbacks(
      "x(this.translate.instant('inBasket.error.acknowledge') || 'Failed to acknowledge')",
    ),
    [1],
  );
  assert.deepEqual(
    englishFallbacks(
      'y(\n  this.translate.instant(\'checkout.error\', { n: f(1) }) ?? "Check-out failed")',
    ),
    [2],
  );
  assert.deepEqual(
    englishFallbacks("refusalReason(err) ?? this.translate.instant('inBasket.error.acknowledge')"),
    [],
  );
  // An empty or key-shaped fallback is no sentence.
  assert.deepEqual(englishFallbacks("this.translate.instant(k) ?? ''"), []);
});

test('no translation in the portal falls back to an English sentence', () => {
  const problems = [];
  for (const file of walk(appDir, ['.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    const rel = relative(appDir, file).replaceAll('\\', '/');
    for (const line of englishFallbacks(readFileSync(file, 'utf8'))) {
      problems.push(`${rel}:${line}: an English fallback after translate.instant(…)`);
    }
  }
  assert.deepEqual(problems, []);
});
