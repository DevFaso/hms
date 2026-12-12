// r96: the control that clears a list's filters was a link « Effacer » on /billing and a button
// « Effacer les filtres » on /admissions. One idiom: a real <button>, never styled as a link, whose
// label names the filters (`COMMON.CLEAR_FILTERS` unless the page has a reason for its own key).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const portal = resolve(fileURLToPath(new URL('../../', import.meta.url)));
const app = resolve(portal, 'src/app');
const fr = JSON.parse(readFileSync(resolve(portal, 'src/assets/i18n/fr.json'), 'utf8'));

function templates(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    if (entry.isDirectory()) return templates(path);
    return entry.name.endsWith('.html') ? [path] : [];
  });
}

const french = (key) => key.split('.').reduce((node, part) => node?.[part], fr);

/** A handler that clears every filter of a list: clearFilters(), resetWardFilters(), … */
const HANDLER = /\(click\)="\s*(?:clear|reset)\w*Filters\(\)\s*"/g;
const LINK_CLASSES = /\b(?:btn-link|link-btn)\b/;

/**
 * The clear-filters controls of a template that break the idiom: `{ line, why }`.
 * `label` gives the French text of a translation key.
 */
export function oddClearControls(html, label = french) {
  const found = [];
  for (const match of html.matchAll(HANDLER)) {
    const open = html.lastIndexOf('<', match.index);
    const tagEnd = html.indexOf('>', match.index);
    const tag = html.slice(open, tagEnd + 1);
    const name = /^<([\w-]+)/.exec(tag)?.[1] ?? '';
    const close = html.indexOf(`</${name}>`, tagEnd);
    const whole = html.slice(open, close < 0 ? tagEnd + 1 : close);
    const line = html.slice(0, open).split('\n').length;
    const classes = /\bclass="([^"]*)"/.exec(tag)?.[1] ?? '';
    // A counter card (« Total — voir tout ») that shows the whole list again is not this control.
    if (/\bsummary-card\b/.test(classes)) continue;
    const keys = [...whole.matchAll(/'([A-Z][A-Z0-9_]*(?:\.[A-Z0-9_]+)+)'\s*\|\s*translate/g)].map(
      (m) => m[1],
    );
    if (name !== 'button') found.push({ line, why: `a <${name}>, not a <button>` });
    if (LINK_CLASSES.test(classes)) found.push({ line, why: `styled as a link (${classes})` });
    if (!keys.some((key) => /filtre/i.test(String(label(key) ?? '')))) {
      found.push({
        line,
        why: `its label does not name the filters (${keys.join(', ') || 'none'})`,
      });
    }
  }
  return found;
}

/**
 * An inline « clear all filters » link inside the sentence of an empty state (« Essayez d’ajuster
 * … Effacer tous les filtres »): part of a sentence, not the filter bar's control. One per legacy
 * list page; the count only goes down.
 */
const SENTENCE_LINKS = {
  'appointments/appointment-list.html': 1,
  'patients/patient-list.html': 1,
  'staff/staff-list.html': 1,
  'users/user-list.html': 1,
};

test('the scan sees a link, a bare « Effacer » and a non-button', () => {
  const label = (key) =>
    ({ 'COMMON.CLEAR': 'Effacer', 'COMMON.CLEAR_FILTERS': 'Effacer les filtres' })[key];
  const link = `<button type="button" class="btn-link" (click)="clearServerFilters()">
      {{ 'COMMON.CLEAR' | translate }}
    </button>`;
  assert.deepEqual(
    oddClearControls(link, label).map((f) => f.why),
    ['styled as a link (btn-link)', 'its label does not name the filters (COMMON.CLEAR)'],
  );
  const anchor = `<a (click)="resetFilters()">{{ 'COMMON.CLEAR_FILTERS' | translate }}</a>`;
  assert.deepEqual(
    oddClearControls(anchor, label).map((f) => f.why),
    ['a <a>, not a <button>'],
  );
});

test('the scan accepts the shared button, and an icon button named by its aria-label', () => {
  const label = (key) => ({ 'COMMON.CLEAR_FILTERS': 'Effacer les filtres' })[key];
  const button = `<button type="button" class="btn-secondary" (click)="clearFilters()">
      {{ 'COMMON.CLEAR_FILTERS' | translate }}
    </button>`;
  assert.deepEqual(oddClearControls(button, label), []);
  const icon = `<button class="icon" [attr.aria-label]="'COMMON.CLEAR_FILTERS' | translate"
      (click)="clearFilters()"><span class="material-symbols-outlined">close</span></button>`;
  assert.deepEqual(oddClearControls(icon, label), []);
  const card = `<button class="summary-card total-card" (click)="resetFilters()">12</button>`;
  assert.deepEqual(oddClearControls(card, label), []);
  // Clearing one field is another control.
  assert.deepEqual(oddClearControls(`<button (click)="clearSearch()">x</button>`, label), []);
});

test('every clear-filters control is a button that names the filters', () => {
  const offenders = [];
  for (const path of templates(app)) {
    const file = relative(app, path).replaceAll('\\', '/');
    const found = oddClearControls(readFileSync(path, 'utf8'));
    const links = found.filter((f) => f.why.startsWith('styled as a link'));
    const allowed = SENTENCE_LINKS[file] ?? 0;
    const kept = links.length <= allowed ? found.filter((f) => !links.includes(f)) : found;
    offenders.push(...kept.map((f) => `${file}:${f.line}: ${f.why}`));
  }
  assert.deepEqual(offenders, []);
});
