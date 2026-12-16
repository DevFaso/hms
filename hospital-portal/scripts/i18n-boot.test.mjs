// Go-live line O2 / QA D4062: the sign-in page renders from a small part of
// the language file (scripts/build-i18n-boot.mjs). These tests hold the two
// ways that could go wrong: code that runs before sign-in using a string
// outside that part (a raw key on screen), and a build that no longer writes
// the boot files (the page silently waits for the whole file again).
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, relative, resolve } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

import { BOOT_KEYS, LANGS, bootSubset, writeBootFiles } from './build-i18n-boot.mjs';

const portal = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const read = (path) => readFileSync(resolve(portal, path), 'utf8');
const fr = JSON.parse(read('src/assets/i18n/fr.json'));

/**
 * Part of the first bundle, but their strings are only shown on routes that
 * wait for the whole language file (fullTranslationsGuard, app.config.ts).
 */
const SHOWN_AFTER_SIGN_IN_ONLY = {
  // Route titles and data of the routes themselves.
  'src/app/app.routes.ts': true,
  // Every enum label of the product. The only one shown at sign-in is the role
  // (RoleLabelPipe in the role chooser): PORTAL.ENUM.ROLE is a boot key.
  'src/app/core/enum-label.service.ts': true,
};

/** Every file the browser has loaded when the sign-in page is on screen: static imports only. */
function signInClosure() {
  const seen = new Map();
  const visit = (file) => {
    if (seen.has(file)) return;
    const source = readFileSync(file, 'utf8');
    // Usage examples in doc comments name keys of other pages.
    let text = source.replaceAll(/\/\*[\s\S]*?\*\//g, '');
    for (const match of source.matchAll(/templateUrl\s*:\s*['"]([^'"]+)['"]/g)) {
      const template = resolve(dirname(file), match[1]);
      if (existsSync(template)) text += readFileSync(template, 'utf8');
    }
    seen.set(file, text);
    const imports = /^\s*(?:import|export)\s+(?!type\b)(?:[^;'"]*?from\s+)?['"](\.[^'"]+)['"]/gm;
    for (const match of source.matchAll(imports)) {
      const base = resolve(dirname(file), match[1]);
      const target = [`${base}.ts`, resolve(base, 'index.ts')].find((path) => existsSync(path));
      if (target) visit(target);
    }
  };
  visit(resolve(portal, 'src/main.ts'));
  visit(resolve(portal, 'src/app/login/login.ts'));
  return seen;
}

const covered = (key) => BOOT_KEYS.some((boot) => key === boot || key.startsWith(`${boot}.`));

test('bootSubset keeps whole namespaces and dotted paths, in the same shape', () => {
  const all = { A: { X: '1' }, B: { C: { D: '2', E: '3' }, F: '4' }, G: { H: '5' } };
  assert.deepEqual(bootSubset(all, ['A', 'B.C', 'MISSING', 'G.NONE']), {
    A: { X: '1' },
    B: { C: { D: '2', E: '3' } },
  });
});

test('every boot key exists in every language, and the boot file stays small', () => {
  const dir = mkdtempSync(resolve(tmpdir(), 'i18n-boot-'));
  for (const lang of LANGS) {
    const all = JSON.parse(read(`src/assets/i18n/${lang}.json`));
    for (const key of BOOT_KEYS) {
      let node = all;
      for (const segment of key.split('.')) node = node?.[segment];
      assert.notEqual(node, undefined, `${lang}.json has no ${key}`);
    }
    writeFileSync(resolve(dir, `${lang}.json`), JSON.stringify(all));
  }
  const sizes = writeBootFiles(dir);
  for (const lang of LANGS) {
    // About 23 kB today (8 kB compressed). Far above that, the sign-in page is
    // paying for strings it does not show: move them, do not raise the limit.
    assert.ok(sizes[lang] < 40_000, `boot/${lang}.json is ${sizes[lang]} bytes`);
    assert.deepEqual(
      JSON.parse(readFileSync(resolve(dir, 'boot', `${lang}.json`), 'utf8')),
      bootSubset(JSON.parse(read(`src/assets/i18n/${lang}.json`))),
    );
  }
});

test('code loaded with the sign-in page only uses boot strings', () => {
  const namespaces = new Set(Object.keys(fr));
  const outside = [];
  for (const [file, text] of signInClosure()) {
    const name = relative(portal, file).replaceAll('\\', '/');
    if (SHOWN_AFTER_SIGN_IN_ONLY[name]) continue;
    for (const match of text.matchAll(/['"`]([A-Z][A-Z0-9_]*\.[A-Z0-9_.]*)/g)) {
      const key = match[1];
      if (namespaces.has(key.split('.')[0]) && !covered(key.replace(/\.$/, '')))
        outside.push(`${name}: ${key}`);
    }
  }
  assert.deepEqual(
    [...new Set(outside)],
    [],
    'These strings can be shown before the whole language file has arrived. Add their ' +
      'namespace (or path) to BOOT_KEYS in scripts/build-i18n-boot.mjs, or load the code lazily.',
  );
});

test('the closure really is the sign-in page (the scan is not empty-handed)', () => {
  const files = [...signInClosure().keys()].map((file) =>
    relative(portal, file).replaceAll('\\', '/'),
  );
  for (const expected of [
    'src/app/app.component.ts',
    'src/app/app.config.ts',
    'src/app/login/login.ts',
    'src/app/legal/legal-links.ts',
    'src/app/shared/route-loading.component.ts',
  ])
    assert.ok(files.includes(expected), `${expected} is not in the scanned closure`);
});

test('the retry screen shown when the whole file fails is worded from the boot strings', () => {
  // It is what stands between a failed download and a page of raw keys: it
  // must be loaded with the sign-in page and need nothing but the boot file.
  const name = 'src/app/shared/i18n/language-retry.component.ts';
  const text = signInClosure().get(resolve(portal, name));
  assert.ok(text, `${name} is not loaded with the sign-in page`);
  const keys = [...text.matchAll(/'([A-Z][A-Z0-9_]*(?:\.[A-Z0-9_]+)+)'/g)].map((match) => match[1]);
  assert.ok(keys.length >= 4, 'the retry screen names its title, message and button');
  for (const lang of LANGS) {
    const boot = bootSubset(JSON.parse(read(`src/assets/i18n/${lang}.json`)));
    for (const key of keys) {
      let node = boot;
      for (const segment of key.split('.')) node = node?.[segment];
      assert.equal(typeof node, 'string', `boot/${lang}.json has no ${key}`);
      assert.notEqual(node.trim(), '');
    }
  }
});

test('every way the portal is built or served writes the boot files first', () => {
  const { scripts } = JSON.parse(read('package.json'));
  for (const hook of ['prebuild', 'prestart', 'prewatch'])
    assert.match(scripts[hook] ?? '', /i18n:boot/, `package.json "${hook}" must run i18n:boot`);
  assert.match(scripts['i18n:boot'], /build-i18n-boot\.mjs/);
  // The image is built with the npm script, so the hook runs (a bare `ng build` would skip it).
  assert.match(read('Dockerfile'), /npm run build -- --configuration/);
});

test('index.html and the loader agree on what the sign-in page is', () => {
  const pattern = String.raw`/^\/(login\/?)?$/`;
  assert.ok(read('src/index.html').includes(`${pattern}.test(location.pathname)`));
  assert.ok(read('src/app/shared/i18n/boot-first-translate-loader.ts').includes(pattern));
  // Only the sign-in route is left without the whole-file guard.
  assert.match(read('src/app/app.config.ts'), /route\.path === 'login' \|\| route\.redirectTo/);
});
