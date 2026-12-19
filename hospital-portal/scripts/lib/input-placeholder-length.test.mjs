// QA R108-04: at 390 px the pharmacy inventory's price-change reason and the nurse-station search
// showed their hint cut off (« Rechercher un patient ou un médicame »). A placeholder never wraps:
// what does not fit the field is simply not shown. The rendered check (e2e/helpers/layout-audit.ts,
// `clipped-hint`) measures every placeholder and hint on the pages the layout suite opens; this scan
// holds the rest to a length a full-width field on a phone shows whole, in every language: a
// one-line `<input>`'s placeholder is at most MAX_PLACEHOLDER characters. A longer explanation is a
// hint below the field (`<small class="field-hint">`, tied by aria-describedby), which wraps.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

import { loadTemplates, PORTAL_DIR } from './template-gate.mjs';

/** About 300 px of a 14 px font, with room for a wider phone font: a full-width field at 390 px. */
export const MAX_PLACEHOLDER = 44;

/** Input types that show no placeholder, or whose own control replaces the text. */
const NO_TEXT =
  /\btype="(?:checkbox|radio|hidden|date|time|datetime-local|month|week|file|range|color)"/;

/** Every translation, flattened: `{ 'NURSE.SEARCH_TASKS': '…' }`. */
function flatten(node, prefix = '', out = {}) {
  for (const [key, value] of Object.entries(node)) {
    if (value && typeof value === 'object') flatten(value, `${prefix}${key}.`, out);
    else out[`${prefix}${key}`] = String(value);
  }
  return out;
}

/** Each placeholder of a one-line `<input>` in `html`: its line and its keys or literal text. */
export function inputPlaceholders(html) {
  const found = [];
  for (const m of html.matchAll(/<input\b(?:[^>"']|"[^"]*"|'[^']*')*>/g)) {
    const tag = m[0];
    if (NO_TEXT.test(tag)) continue;
    const attr = tag.match(/\[(?:attr\.)?placeholder\]="([^"]*)"|(?<![\w.-])placeholder="([^"]*)"/);
    if (!attr) continue;
    const expr = attr[1] ?? attr[2];
    const line = html.slice(0, m.index).split('\n').length;
    const keys = [...expr.matchAll(/'([A-Z][A-Z0-9_]*(?:\.[A-Z0-9_]+)+)'/g)].map((k) => k[1]);
    if (keys.length) found.push({ line, keys });
    else if (attr[2] !== undefined && !expr.includes('{{')) found.push({ line, literal: expr });
  }
  return found;
}

/** Each `file:line` whose placeholder, in some language, is longer than MAX_PLACEHOLDER. */
export function longPlaceholders(templates, locales) {
  const problems = [];
  for (const { rel, text, lineOffset } of templates) {
    for (const { line, keys, literal } of inputPlaceholders(text)) {
      const where = `${rel}:${line + lineOffset}`;
      if (literal !== undefined) {
        if (literal.length > MAX_PLACEHOLDER) problems.push(`${where}: « ${literal} »`);
        continue;
      }
      for (const key of keys) {
        for (const [lang, strings] of Object.entries(locales)) {
          const value = strings[key];
          if (value !== undefined && value.length > MAX_PLACEHOLDER) {
            problems.push(`${where}: ${key} (${lang}) « ${value} » is ${value.length} characters`);
          }
        }
      }
    }
  }
  return problems;
}

test('QA R108-04: a one-line field’s placeholder is short enough to be read whole on a phone', () => {
  const templates = loadTemplates();
  const locales = Object.fromEntries(
    ['fr', 'en', 'es'].map((lang) => [
      lang,
      flatten(
        JSON.parse(readFileSync(join(PORTAL_DIR, 'src', 'assets', 'i18n', `${lang}.json`), 'utf8')),
      ),
    ]),
  );
  const placeholders = templates.reduce((n, t) => n + inputPlaceholders(t.text).length, 0);
  assert.ok(placeholders > 200, `every placeholder must be read, saw ${placeholders}`);
  assert.deepEqual(
    longPlaceholders(templates, locales),
    [],
    `shorten the placeholder to ${MAX_PLACEHOLDER} characters, or move the explanation to a hint under the field`,
  );
});

test('the scan reads every way a placeholder is written, and only on one-line inputs', () => {
  const html = [
    '<input type="search" [placeholder]="\'A.SEARCH\' | translate" />',
    '<input\n  type="text"\n  [placeholder]="(network ? \'A.NET\' : \'A.ONE\') | translate"\n/>',
    '<input placeholder="{{ \'A.INTERP\' | translate }}" />',
    '<input [attr.placeholder]="\'A.ATTR\' | translate" />',
    '<input placeholder="https://pacs.example.org/ohif/viewer?StudyInstanceUIDs={studyInstanceUid}" />',
    '<input (keydown.enter)="a > b && save()" [placeholder]="\'A.AFTER_ARROW\' | translate" />',
    '<textarea [placeholder]="\'A.AREA\' | translate"></textarea>',
    '<input type="checkbox" [placeholder]="\'A.BOX\' | translate" />',
    '<input [attr.data-placeholder]="\'A.DATA\' | translate" />',
  ].join('\n');
  const found = inputPlaceholders(html);
  assert.deepEqual(
    found.map((f) => f.keys ?? [f.literal]),
    [
      ['A.SEARCH'],
      ['A.NET', 'A.ONE'],
      ['A.INTERP'],
      ['A.ATTR'],
      ['https://pacs.example.org/ohif/viewer?StudyInstanceUIDs={studyInstanceUid}'],
      ['A.AFTER_ARROW'],
    ],
  );
  const long = 'Rechercher un patient, un n° de dossier ou un médicament';
  const problems = longPlaceholders([{ rel: 'x.html', text: html, lineOffset: 0 }], {
    fr: { 'A.SEARCH': long, 'A.NET': 'Hôpital, unité', 'A.ONE': 'Unité', 'A.AREA': long },
    en: { 'A.SEARCH': 'Patient, MRN or medication', 'A.ATTR': long },
  });
  const url = 'https://pacs.example.org/ohif/viewer?StudyInstanceUIDs={studyInstanceUid}';
  assert.deepEqual(problems, [
    `x.html:1: A.SEARCH (fr) « ${long} » is ${long.length} characters`,
    `x.html:7: A.ATTR (en) « ${long} » is ${long.length} characters`,
    `x.html:8: « ${url} »`,
  ]);
});
