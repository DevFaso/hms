// QA R109-05 guard: a link that opens a page on one of its tabs (`?tab=…`) must bring that tab into
// view and focus it. The reception desk's « Nouveau-nés à enregistrer », opened from the in-basket
// task at 390 px, was selected but sat off-screen at the end of a tab strip that scrolls sideways.
// Every page that reads the `tab` query parameter puts `appRevealOnArrival`
// (shared/a11y/reveal-on-arrival.directive.ts) on its tab buttons, in its own template.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** Whether a component's source reads the `tab` query parameter of the URL it was opened with. */
export function readsTabQuery(source) {
  return (
    /\.get\(\s*['"`]tab['"`]\s*\)/.test(source) ||
    /queryParams?\s*\[\s*['"`]tab['"`]\s*\]/.test(source)
  );
}

/** The template a component renders: its templateUrl file, or its inline template. */
export function templateOf(file, source) {
  const url = /templateUrl\s*:\s*['"`]([^'"`]+)['"`]/.exec(source);
  if (url) {
    const path = join(dirname(file), url[1]);
    return existsSync(path) ? readFileSync(path, 'utf8') : '';
  }
  return source;
}

/** Whether a template reveals the tab the link chose. */
export function revealsArrivalTab(template) {
  return /\[appRevealOnArrival\]\s*=/.test(template);
}

test('QA R109-05: the scan finds a ?tab= reader and a template that reveals its tab', () => {
  assert.ok(readsTabQuery("this.route.snapshot.queryParamMap.get('tab')"));
  assert.ok(readsTabQuery("new URLSearchParams(location.search).get('tab')"));
  assert.ok(!readsTabQuery("params.get('tabIndex')"));
  assert.ok(revealsArrivalTab('<button [appRevealOnArrival]="arrivalTab() === \'x\'">'));
  assert.ok(!revealsArrivalTab('<button (click)="setTab(\'x\')">'));
});

test('QA R109-05: every page opened on a tab by a link brings that tab into view and focuses it', () => {
  const offenders = [];
  let readers = 0;
  for (const file of walk(appDir, ['.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    const source = readFileSync(file, 'utf8');
    if (!readsTabQuery(source) || !/@Component\(/.test(source)) continue;
    readers++;
    if (!revealsArrivalTab(templateOf(file, source))) {
      offenders.push(relative(appDir, file).split(sep).join('/'));
    }
  }
  assert.ok(readers >= 5, `expected the known ?tab= pages, found ${readers}`);
  assert.deepEqual(
    offenders,
    [],
    'put [appRevealOnArrival] on the tab buttons these pages select from the URL',
  );
});
