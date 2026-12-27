#!/usr/bin/env node
/**
 * Leave-cancellation-kind gate (review of #1870).
 *
 * Cancelling a leave is one of three acts: cancel a pending request, cancel an approved leave whole, or
 * end an approved leave under way the day before. Which one depends on today's date, and the server acts
 * on ITS date. The planning page chose the act from the browser's date, so on a PC with a wrong clock, or
 * around midnight, a person confirmed « end early » and the whole leave was cancelled (or the reverse).
 *
 * The server now names the act with each leave (`cancellationKind`), the page shows that one and sends it
 * back, and the server refuses when it is no longer the act it would do. This gate keeps the page from
 * choosing again: over every `.ts` and `.html` of src/app (specs aside), with comments removed, no code
 * may PRODUCE one of the three kinds as a value (`? 'END_EARLY' : 'CANCEL_APPROVED'`, `return '…'`,
 * `x = '…'`, an argument `('…'` / `, '…'`). Comparing with a kind (`=== 'END_EARLY'`) and naming it in a
 * type (`'CANCEL_APPROVED' | 'END_EARLY'`) are fine: they read the server's answer, they do not replace it.
 * The server half is StaffSchedulingServiceImplTest.cancellingALeaveAsAnotherActThanTheServersIsRefused.
 *
 * Usage: node scripts/check-leave-cancel-kind.mjs
 */
import { readFileSync } from 'node:fs';
import { join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './lib/walk.mjs';

const PORTAL_DIR = resolve(fileURLToPath(new URL('.', import.meta.url)), '..');
const APP_DIR = join(PORTAL_DIR, 'src', 'app');

/** A kind written where a value is produced: after `?`, `:`, `return`, a lone `=`, `(` or `,`. */
const PRODUCED =
  /(\?|:|\breturn\b|(?<![=!<>])=|\(|,)\s*(['"`])(CANCEL_REQUEST|CANCEL_APPROVED|END_EARLY)\2(\s*\|(?!\|))?/g;

/** The text without its comments (strings kept: the kinds are string literals). */
export function withoutComments(text) {
  let out = '';
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (ch === '/' && text[i + 1] === '/' && text[i - 1] !== ':') {
      const end = text.indexOf('\n', i);
      i = (end < 0 ? text.length : end) - 1;
    } else if (ch === '/' && text[i + 1] === '*') {
      const end = text.indexOf('*/', i + 2);
      const stop = end < 0 ? text.length : end + 2;
      // Line numbers stay those of the file.
      out += text.slice(i, stop).replace(/[^\n]/g, ' ');
      i = stop - 1;
    } else if (ch === '<' && text.startsWith('<!--', i)) {
      const end = text.indexOf('-->', i + 4);
      const stop = end < 0 ? text.length : end + 3;
      out += text.slice(i, stop).replace(/[^\n]/g, ' ');
      i = stop - 1;
    } else if (ch === "'" || ch === '"' || ch === '`') {
      const start = i;
      for (i++; i < text.length && text[i] !== ch; i++) if (text[i] === '\\') i++;
      out += text.slice(start, i + 1);
    } else {
      out += ch;
    }
  }
  return out;
}

/** Each place of one source that produces a cancellation kind itself. */
export function findings(file, text) {
  const found = [];
  const code = withoutComments(text);
  for (const match of code.matchAll(PRODUCED)) {
    // `= 'CANCEL_REQUEST' | …`: the first member of a type, not a value.
    if (match[4]) continue;
    const line = code.slice(0, match.index).split('\n').length;
    found.push({ file, line, kind: match[3] });
  }
  return found;
}

export function checkLeaveCancelKind() {
  const found = [];
  for (const path of walk(APP_DIR, ['.ts', '.html'])) {
    if (path.endsWith('.spec.ts')) continue;
    const file = relative(PORTAL_DIR, path).replaceAll('\\', '/');
    found.push(...findings(file, readFileSync(path, 'utf8')));
  }
  if (found.length === 0) {
    console.log('✓ leave-cancellation kind: the portal shows and sends the kind the server named.');
    return true;
  }
  console.error(
    `✗ leave-cancellation kind: ${found.length} place(s) choose what cancelling a leave does.\n` +
      "  The server names it on its own date (`leave.cancellationKind`); the PC's date may differ.\n" +
      '  Read that field and send it back with the confirmation.',
  );
  for (const { file, line, kind } of found) console.error(`  ${file}:${line}  '${kind}'`);
  return false;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exit(checkLeaveCancelKind() ? 0 : 1);
}
