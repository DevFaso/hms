#!/usr/bin/env node
/**
 * QA D4315 (r81): counted texts read « 1 membres du personnel », « 0 jours »,
 * « 3 désactivé(s) ». Two rules, checked over the whole portal:
 *
 * 1. A counted text goes through the plural pipe (`'KEY' | plural: n`) or
 *    `pluralKey('KEY', n)`, and then `KEY_ONE` and `KEY_OTHER` exist in the
 *    three locales. The pharmacy convention (`'KEY' | pluralKey: n`, or the
 *    `pluralKey()` of a `plural-key` module) needs `KEY_ONE` and `KEY` instead.
 * 2. No NEW French text carries a parameter beside an optional plural
 *    (« {{count}} ligne(s) »). The ones that exist are pinned in
 *    scripts/i18n-plurals-baseline.json; the list may only shrink.
 *
 * `--write-baseline` rewrites the pins (read the diff).
 */
import { readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const i18nDir = join(root, 'src', 'assets', 'i18n');
const baselinePath = join(root, 'scripts', 'i18n-plurals-baseline.json');
const LOCALES = ['fr', 'en', 'es'];

function walk(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) walk(path, out);
    else if (/\.(html|ts)$/.test(name) && !/\.spec\.ts$/.test(name)) out.push(path);
  }
  return out;
}

function flatten(node, prefix, out) {
  for (const [key, value] of Object.entries(node)) {
    const path = prefix ? `${prefix}.${key}` : key;
    if (value && typeof value === 'object') flatten(value, path, out);
    else out[path] = String(value);
  }
  return out;
}

const locales = Object.fromEntries(
  LOCALES.map((lang) => [
    lang,
    flatten(JSON.parse(readFileSync(join(i18nDir, `${lang}.json`), 'utf8')), '', {}),
  ]),
);

const failures = [];

// Rule 1: every key handed to the plural pipe or pluralKey() has both forms everywhere.
// A key's first segment may be camelCase (`inBasket.unread`, QA D4708).
const KEY = String.raw`([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_-]+)+)`;
const QUOTE = '[\'"\x60]';
// The pharmacy lane (QA D4194) counts with a second convention: `KEY` is the plural and
// `KEY_ONE` the singular, through the `pluralKey` pipe or the `pluralKey()` of a
// `plural-key` module (shared/i18n/plural-key.ts, shared/pipes/plural-key.pipe.ts).
const PLURAL_PIPE = new RegExp(QUOTE + KEY + QUOTE + String.raw`\s*\|\s*plural(?!Key)\b`, 'g');
const PLURAL_KEY_PIPE = new RegExp(QUOTE + KEY + QUOTE + String.raw`\s*\|\s*pluralKey\b`, 'g');
const PLURAL_KEY_CALL = new RegExp(String.raw`pluralKey\(\s*` + QUOTE + KEY + QUOTE, 'g');
// shared/pipes/plural-key.pipe.ts takes the count first: `n | pluralKey: 'KEY'`.
const PLURAL_KEY_PIPE_COUNT_FIRST = new RegExp(
  String.raw`\|\s*pluralKey\s*:\s*` + QUOTE + KEY + QUOTE,
  'g',
);
const IMPORTS_PLURAL_KEY_MODULE = /from\s+['"][^'"]*\/plural-key(?:\.pipe)?['"]/;
const ONE_OTHER = ['_ONE', '_OTHER'];
const KEY_AND_ONE = ['_ONE', ''];
let uses = 0;
for (const file of walk(join(root, 'src', 'app'))) {
  const text = readFileSync(file, 'utf8');
  const callForms =
    IMPORTS_PLURAL_KEY_MODULE.test(text) || /[\\/]plural-key(?:\.pipe)?\.ts$/.test(file)
      ? KEY_AND_ONE
      : ONE_OTHER;
  const checks = [
    [PLURAL_PIPE, ONE_OTHER],
    [PLURAL_KEY_PIPE, KEY_AND_ONE],
    [PLURAL_KEY_PIPE_COUNT_FIRST, KEY_AND_ONE],
    [PLURAL_KEY_CALL, callForms],
  ];
  for (const [pattern, suffixes] of checks) {
    for (const match of text.matchAll(pattern)) {
      uses++;
      for (const lang of LOCALES) {
        for (const suffix of suffixes) {
          if (!(match[1] + suffix in locales[lang])) {
            failures.push(`${lang}: missing ${match[1]}${suffix} (${file.slice(root.length + 1)})`);
          }
        }
      }
    }
  }
}

// Rule 2: optional plurals beside a parameter, pinned.
const OPTIONAL_PLURAL = /\{\{[^}]+\}\}[^.;:!?]*\((?:s|es|e\)s|x)\)/;
const found = Object.entries(locales.fr)
  .filter(([, text]) => OPTIONAL_PLURAL.test(text))
  .map(([key]) => key)
  .sort();

// Rule 3 (QA D4315 / D4708, r82): a count beside a word that agrees with it, written
// WITHOUT the plural pipe. Two shapes, pinned in scripts/i18n-plurals-counted-baseline.json
// (the list may only shrink):
//  a) `'KEY' | translate: { count: n }` or `instant('KEY', { count: n })` whose French text
//     puts a plural word right after {{count}} (« {{count}} non lus » read « 1 non lus »);
//  b) `{{ n }} {{ 'KEY' | translate }}` where n is a count (« 3 Géré », « 0 Actif »).
const COUNT_PARAM = new RegExp(
  QUOTE + KEY + QUOTE + String.raw`\s*(?:\|\s*translate\s*:|,)\s*\{\s*count\s*:`,
  'g',
);
const PLURAL_AFTER_COUNT = /\{\{\s*count\s*\}\}\s+(?:[^\s{.;:!?]+\s+){0,2}?\p{L}+[sx]\b/u;
const COUNT_THEN_LABEL = new RegExp(
  String.raw`\{\{\s*([^{}|]+?)\s*\}\}\s*\{\{\s*` +
    QUOTE +
    KEY +
    QUOTE +
    String.raw`\s*\|\s*translate\s*\}\}`,
  'g',
);
const COUNT_EXPR = /count|length|total|integrations|size/i;
const counted = new Set();
for (const file of walk(join(root, 'src', 'app'))) {
  const text = readFileSync(file, 'utf8');
  const rel = file
    .slice(root.length + 1)
    .split(/[\\/]/)
    .join('/');
  for (const match of text.matchAll(COUNT_PARAM)) {
    // `n | pluralKey: 'KEY' | translate: { count: n }` already picks KEY_ONE or KEY (rule 1).
    if (/pluralKey\s*:\s*$/.test(text.slice(Math.max(0, match.index - 40), match.index))) continue;
    const fr = locales.fr[match[1]];
    if (fr !== undefined && PLURAL_AFTER_COUNT.test(fr)) counted.add(`${rel} ${match[1]}`);
  }
  if (file.endsWith('.html')) {
    for (const match of text.matchAll(COUNT_THEN_LABEL)) {
      if (COUNT_EXPR.test(match[1])) counted.add(`${rel} {{ ${match[1].trim()} }} ${match[2]}`);
    }
  }
}
const countedFound = [...counted].sort();
const countedBaselinePath = join(root, 'scripts', 'i18n-plurals-counted-baseline.json');

if (process.argv.includes('--write-baseline')) {
  writeFileSync(baselinePath, `${JSON.stringify(found, null, 2)}\n`);
  writeFileSync(countedBaselinePath, `${JSON.stringify(countedFound, null, 2)}\n`);
  console.log(`i18n plurals: baseline written (${found.length} pinned).`);
  process.exit(0);
}

const baseline = new Set(JSON.parse(readFileSync(baselinePath, 'utf8')));
for (const key of found) {
  if (!baseline.has(key)) {
    failures.push(
      `fr: ${key} = « ${locales.fr[key]} » writes an optional plural; use KEY_ONE / KEY_OTHER and the plural pipe`,
    );
  }
}
for (const key of baseline) {
  if (!found.includes(key)) {
    failures.push(
      `baseline: ${key} is fixed or gone; remove it from scripts/i18n-plurals-baseline.json`,
    );
  }
}

const countedBaseline = new Set(JSON.parse(readFileSync(countedBaselinePath, 'utf8')));
for (const entry of countedFound) {
  if (!countedBaseline.has(entry)) {
    failures.push(
      `${entry}: a count beside a word that agrees with it; use KEY_ONE / KEY_OTHER and the plural pipe`,
    );
  }
}
for (const entry of countedBaseline) {
  if (!countedFound.includes(entry)) {
    failures.push(
      `counted baseline: ${entry} is fixed or gone; remove it from scripts/i18n-plurals-counted-baseline.json`,
    );
  }
}

if (failures.length > 0) {
  console.error(`i18n plurals: ${failures.length} problem(s)\n` + failures.join('\n'));
  process.exit(1);
}
console.log(`i18n plurals: OK (${uses} counted texts, ${found.length} pinned optional plurals).`);
