import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join } from 'node:path';

/**
 * Owner decision 2026-12-26: three things that did nothing are hidden until they do something.
 * Each has ONE switch in `src/app/core`, off, and every control that reaches the hidden thing
 * sits behind it. This guard reads the sources, so a new button, link or route to a hidden
 * thing fails here until it is put behind the switch (or the switch is deliberately turned on,
 * which fails the first test and has to be owned).
 */
const APP = 'src/app';

function files(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name).replaceAll('\\', '/');
    if (statSync(path).isDirectory()) files(path, out);
    else if (/\.(ts|html)$/.test(name) && !/\.spec\.ts$/.test(name)) out.push(path);
  }
  return out;
}
const SOURCES = files(APP).map((path) => ({ path, text: readFileSync(path, 'utf8') }));
const read = (path) => readFileSync(path, 'utf8');

/** Every `@if (...) {` block of a template that tests `flag`, as [start, end) ranges. */
function gatedRanges(template, flag) {
  const ranges = [];
  const tested = new RegExp(`(^|[^!\\w])${flag}(?!\\w)`);
  for (let at = template.indexOf('@if ('); at >= 0; at = template.indexOf('@if (', at + 1)) {
    // The condition runs to the parenthesis that closes it (it may hold calls of its own).
    let i = at + '@if ('.length;
    for (let depth = 1; i < template.length && depth > 0; i++) {
      if (template[i] === '(') depth++;
      else if (template[i] === ')') depth--;
    }
    if (!tested.test(template.slice(at + '@if ('.length, i - 1))) continue;
    const open = template.indexOf('{', i);
    if (open < 0) continue;
    // The block runs to the brace that closes it; `{{ }}` of an interpolation is not a block.
    i = open + 1;
    for (let depth = 1; i < template.length && depth > 0; i++) {
      if (template[i] === '{' && template[i + 1] !== '{' && template[i - 1] !== '{') depth++;
      else if (template[i] === '}' && template[i + 1] !== '}' && template[i - 1] !== '}') depth--;
    }
    ranges.push([at, i]);
  }
  return ranges;
}

/** The occurrences of `needle` in `template` that are not inside a block gated on `flag`. */
function ungated(template, needle, flag) {
  const ranges = gatedRanges(template, flag);
  return [...template.matchAll(needle)]
    .filter((m) => !ranges.some(([from, to]) => m.index >= from && m.index < to))
    .map((m) => template.slice(0, m.index).split('\n').length);
}

test('the three switches are off', () => {
  for (const [file, name] of [
    ['platform-registry-ui.ts', 'PLATFORM_REGISTRY_UI_AVAILABLE'],
    ['purge-scheduling-ui.ts', 'PURGE_SCHEDULING_UI_AVAILABLE'],
    ['education-questions-ui.ts', 'EDUCATION_QUESTIONS_UI_AVAILABLE'],
  ]) {
    assert.match(
      read(`${APP}/core/${file}`),
      new RegExp(`export const ${name} = false;`),
      `${name} must stay false until the feature really works (owner decision 2026-12-26)`,
    );
  }
});

test('the gate reader sees a gated block and an ungated one', () => {
  const sample =
    '@if (flag) {\n<a href="x">{{ a }}</a>\n}\n<a href="x">b</a>\n@if (!flag) {\n<a href="x"></a>\n}';
  assert.deepEqual(ungated(sample, /href="x"/g, 'flag'), [4, 6]);
});

test('no link reaches the hidden platform page outside the switch', () => {
  // The page's own folder, the route table and the sidebar (both tested in their specs) aside,
  // a link or a navigation to the page must sit behind PLATFORM_REGISTRY_UI.
  const link = /['"]\/(?:super-admin\/)?platform['"?]/g;
  const allowed = new Set([`${APP}/app.routes.ts`, `${APP}/shell/nav-groups.ts`]);
  const offenders = [];
  for (const { path, text } of SOURCES) {
    if (path.startsWith(`${APP}/platform/`) || allowed.has(path)) continue;
    if (path.endsWith('.html')) {
      for (const line of ungated(text, link, 'platformRegistryUi'))
        offenders.push(`${path}:${line}`);
    } else if (link.test(text) && !/platformRegistryUi|PLATFORM_REGISTRY_UI/.test(text)) {
      offenders.push(path);
    }
    link.lastIndex = 0;
  }
  assert.deepEqual(
    offenders,
    [],
    'a link to the hidden services register is not behind its switch',
  );
});

test('both platform routes start with the switch guard, and the sidebar entry is behind it', () => {
  const routes = read(`${APP}/app.routes.ts`);
  const loads = [...routes.matchAll(/import\('\.\/platform\/platform'\)/g)];
  assert.equal(loads.length, 2, 'the platform page is loaded by exactly its two known routes');
  for (const load of loads) {
    const route = routes.slice(routes.lastIndexOf('path:', load.index), load.index);
    assert.match(route, /canActivate: \[\s*platformRegistryUiGuard,/);
  }
  const shell = read(`${APP}/shell/shell.ts`);
  const entry = shell.indexOf("route: '/super-admin/platform'");
  assert.ok(entry > 0);
  assert.match(shell.slice(entry - 400, entry), /\.\.\.\(this\.platformRegistryUi\s*\?/);
});

test('the register counts and the Integrations card are read only behind the switch', () => {
  const tower = read(`${APP}/super-admin/super-admin.html`);
  assert.deepEqual(ungated(tower, /platform-strip|platformActions\(\)/g, 'platformRegistryUi'), []);
  const towerCode = read(`${APP}/super-admin/super-admin.ts`);
  const call = towerCode.indexOf('this.platform\n        .getSummary()');
  const callCrlf = towerCode.indexOf('this.platform\r\n        .getSummary()');
  const at = Math.max(call, callCrlf);
  assert.ok(at > 0, 'the register summary call is expected inside the switch block');
  assert.match(towerCode.slice(at - 60, at), /if \(this\.platformRegistryUi\) \{\s*$/);
  assert.equal(
    [...towerCode.matchAll(/this\.platform\s*\.getSummary\(\)/g)].length,
    1,
    'one register summary call, the gated one',
  );
  assert.match(
    read(`${APP}/dashboard/dashboard.ts`),
    /integrations = computed<IntegrationStatusRow\[\]>\(\(\) => \{\s*if \(!this\.platformRegistryUi\) return \[\];/,
  );
});

test('« Schedule purge » is offered nowhere outside the switch', () => {
  const offenders = [];
  for (const { path, text } of SOURCES) {
    if (!path.endsWith('.html')) continue;
    const opens = /\((?:click)\)="open(?:Action|Dialog)\('schedule-purge'\)"/g;
    if (!opens.test(text)) continue;
    opens.lastIndex = 0;
    for (const line of ungated(text, opens, '(?:purgeSchedulingUi|canSchedulePurge\\(\\))')) {
      offenders.push(`${path}:${line}`);
    }
  }
  assert.deepEqual(offenders, [], 'a « Schedule purge » button is not behind its switch');
  // The hospital page gates on its own computed, which must read the switch.
  assert.match(
    read(`${APP}/hospitals/hospital-detail.ts`),
    /readonly canSchedulePurge = computed\(\s*\(\) =>\s*this\.purgeSchedulingUi &&/,
  );
  // Cancelling a purge already scheduled is never behind the switch.
  for (const page of ['hospitals/hospital-detail.html', 'organizations/organization-detail.html']) {
    assert.match(read(`${APP}/${page}`), /data-test="action-cancel-purge"/);
  }
});

test('no text promises a deletion that a scheduled purge does not do', () => {
  const promise = {
    en: /exported then deleted|or schedule a purge|schedule a purge for this/i,
    fr: /export[ée]es puis supprim[ée]es|ou planifier une purge|planifier une purge pour/i,
    es: /se exportan y luego se eliminan|o programar una purga|programar una purga para/i,
  };
  for (const [lang, pattern] of Object.entries(promise)) {
    const text = read(`src/assets/i18n/${lang}.json`);
    assert.doesNotMatch(text, pattern, `${lang}.json still promises a purge that deletes`);
  }
});

test('a patient can ask an education question nowhere outside the switch', () => {
  const offenders = [];
  for (const { path, text } of SOURCES) {
    if (path.endsWith('.html')) {
      // The ask dialog is opened only by openAsk(): every control that calls it is gated.
      for (const line of ungated(text, /openAsk\(/g, 'questionsUi'))
        offenders.push(`${path}:${line}`);
    } else if (
      /submitMyEducationQuestion\(/.test(text) &&
      !path.endsWith('patient-portal.service.ts')
    ) {
      if (!/if \(!this\.questionsUi\) return;/.test(text)) offenders.push(path);
    }
  }
  assert.deepEqual(offenders, [], 'an « Ask a question » control is not behind its switch');
  const page = read(`${APP}/patient-portal/my-education/my-education.component.ts`);
  for (const method of [
    'openAsk(item: PatientEducationItem | null): void',
    'submitQuestion(): void',
  ]) {
    const at = page.indexOf(method);
    assert.ok(at > 0, `${method} is expected on the education page`);
    assert.match(page.slice(at, at + 120), /\{\s*if \(!this\.questionsUi\) return;/);
  }
});

test('the patient is told what to do instead, in three languages, with no phone number', () => {
  for (const lang of ['en', 'fr', 'es']) {
    const education = JSON.parse(read(`src/assets/i18n/${lang}.json`)).PORTAL.EDUCATION;
    for (const key of ['QUESTIONS_CLOSED', 'QUESTION_NOT_DELIVERED']) {
      assert.ok(education[key], `${lang}: PORTAL.EDUCATION.${key}`);
      assert.doesNotMatch(education[key], /\d/, `${lang}: ${key} names no country-specific number`);
    }
    assert.match(education.QUESTIONS_CLOSED, /emergenc|urgence|emergencia/i);
  }
});
