import { readFileSync } from 'node:fs';
import { relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { walk } from './lib/walk.mjs';

/**
 * QA D6400 / D6401 (r94, High): the public privacy policy described « MediHub »
 * (the project's former name), dated April 2026, never named e-Keneya, and said
 * the service was for people aged 17 and over, contradicting the minors rule
 * (no own account under 13, read-only at 13–14, a parent approves new access at
 * 15–17, parent links end at 18). A stale copy also sat in public/ as a static
 * file. D6402: no legal notice, no terms of use.
 *
 * The class: a public legal text that names another product, or states an age
 * rule other than 13 / 15 / 18. This guard reads every source and public file of
 * the portal for the former name, and the three legal pages for their required
 * content, in French and in English.
 */
const PORTAL = fileURLToPath(new URL('..', import.meta.url));
const read = (rel) => readFileSync(fileURLToPath(new URL(`../${rel}`, import.meta.url)), 'utf8');

/** The published text of a page: its inline template, not its code comments. */
const template = (rel) => {
  const source = read(rel);
  const start = source.indexOf('template: `');
  assert.ok(start >= 0, `${rel}: inline template`);
  // Whitespace folded: the formatter may rewrap any sentence.
  return source.slice(start, source.indexOf('`,', start)).replace(/\s+/g, ' ');
};

const PAGES = {
  privacy: 'src/app/privacy-policy/privacy-policy.ts',
  notice: 'src/app/legal/mentions-legales.ts',
  terms: 'src/app/legal/cgu.ts',
};

test('no file of the portal names the former product « MediHub »', () => {
  const files = [
    ...walk(`${PORTAL}/src`, ['.ts', '.html', '.json', '.scss']),
    ...walk(`${PORTAL}/public`, ['.html', '.json', '.txt', '.webmanifest']),
  ];
  const offenders = files
    .filter((file) => /medi-?hub/i.test(readFileSync(file, 'utf8')))
    .map((file) => relative(PORTAL, file).split(sep).join('/'));
  assert.deepEqual(offenders, []);
});

test('each legal page names e-Keneya and is marked provisional, in French and in English', () => {
  for (const [name, path] of Object.entries(PAGES)) {
    const text = template(path);
    assert.match(text, /e-Keneya/, `${name}: e-Keneya`);
    assert.match(text, /<app-legal-page/, `${name}: framed by the legal page (provisional notice)`);
    assert.match(text, /@if \(lang\(\) === 'fr'\)/, `${name}: a French text`);
    assert.match(text, /\} @else \{/, `${name}: an English text`);
  }
  const frame = read('src/app/legal/legal-page.ts');
  assert.match(frame, /Version provisoire — en attente de relecture juridique/);
  assert.match(frame, /Provisional version — pending legal review/);
  assert.match(frame, /fr: '6 décembre 2026'/);
});

test('the privacy policy states the minors rule (13 / 15 / 18) and no other age limit', () => {
  const text = template(PAGES.privacy);
  for (const phrase of [
    'Moins de 13 ans',
    '13 et 14 ans',
    'lecture seule',
    '15 à 17 ans',
    "exigent l'accord d'un parent",
    '<strong>18 ans',
    'Under 13',
    'Aged 13 and 14',
    'Aged 15 to 17',
    'At 18',
    'never shown to proxies',
    'jamais montrées aux mandataires',
  ]) {
    assert.ok(text.includes(phrase), `privacy policy: « ${phrase} »`);
  }
  for (const banned of [
    /17 ans et plus/i,
    /aged 17 (?:and|or) (?:over|older)/i,
    /17\+/,
    /under the age of 17/i,
  ]) {
    assert.doesNotMatch(text, banned);
  }
  for (const path of Object.values(PAGES)) {
    assert.doesNotMatch(template(path), /Bitnest Technologies|Face ID|biom[ée]tri/i, path);
  }
});

test('the privacy policy names the Burkinabè law, the authority and the controller / processor split', () => {
  const text = template(PAGES.privacy);
  for (const phrase of [
    'loi n° 037-2026/ALP',
    'ARCOD',
    'responsable du traitement',
    'sous-traitant',
    'BITNEST TECH',
    'privacy&#64;bitnesttechs.com',
  ]) {
    assert.ok(text.includes(phrase), `privacy policy: « ${phrase} »`);
  }
});

test('the legal notice identifies the company by its RCCM and IFU, in French and in English', () => {
  const text = template(PAGES.notice);
  for (const phrase of [
    'BF-OUA-01-2025-B12-13359',
    '00281850N',
    'SARL',
    '09 BP 1555 Ouagadougou 09',
  ]) {
    const count = text.split(phrase).length - 1;
    assert.ok(count >= 2, `legal notice: « ${phrase} » in both languages (found ${count})`);
  }
  assert.doesNotMatch(
    text,
    /seront publiées dans la version définitive|will be published in the final version/,
  );
});
