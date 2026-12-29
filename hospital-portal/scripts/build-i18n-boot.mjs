// Go-live line O2 / QA D4062 (slow first load): the sign-in page needs a few
// hundred of the 17 000 strings, yet it waited for the whole language file
// (about 280 kB compressed: close to 6 s at 400 kbit/s). This writes, for
// each language, the small part the sign-in page and the always-loaded shell
// code can show: src/assets/i18n/boot/<lang>.json (not committed).
//
// BootFirstTranslateLoader (src/app/shared/i18n/boot-first-translate-loader.ts)
// reads it first on the sign-in page, then merges the whole file; every other
// route waits for the whole file. When the boot file is missing (a bare
// `ng build` without the npm hooks) the loader reads the whole file as before.
//
// Runs before `npm run build`, `npm start` and `npm run watch` (package.json).
// scripts/i18n-boot.test.mjs fails when code that can run before sign-in uses
// a key outside BOOT_KEYS.
import { Buffer } from 'node:buffer';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { argv } from 'node:process';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const LANGS = ['fr', 'en', 'es'];

/**
 * Whole namespaces, or dotted paths inside a large one, that may be shown
 * before the whole language file has arrived.
 */
export const BOOT_KEYS = [
  // The sign-in page itself, its dialogs and its legal links.
  'LOGIN',
  'COMMON',
  'USERS',
  'LEGAL',
  // The role chooser after a successful sign-in (RoleLabelPipe).
  'PORTAL.ENUM.ROLE',
  // The shell around every page: loading, slow link, lost connection, stale bundle.
  'LOADING_SHELL',
  'API_TIMEOUT',
  'CONNECTIVITY',
  'CHUNK_RECOVERY',
  // Offline phase 1: the sign-in page says that vital signs wait on this device.
  'OFFLINE.DEVICE',
  // A PDF tab the browser blocked: the offer to save it (shared/blocked-pdf).
  'BLOCKED_PDF',
  // Helpers that are part of the first bundle and word their own messages.
  'DELIVERY',
  'HOSPITAL_LIFECYCLE',
  'INLINE_FORM',
  'PROVIDER.LIFECYCLE_STATE',
  // A support session that could not go on: the error interceptor words the notice.
  'IMPERSONATION.INTERRUPTED',
  'IMPERSONATION.INTERRUPTED_IDLE',
];

/** The part of `translations` under BOOT_KEYS, same shape; a missing path is skipped. */
export function bootSubset(translations, keys = BOOT_KEYS) {
  const subset = {};
  for (const key of keys) {
    const path = key.split('.');
    let source = translations;
    for (const segment of path) source = source?.[segment];
    if (source === undefined) continue;
    let target = subset;
    for (const segment of path.slice(0, -1)) target = target[segment] ??= {};
    target[path.at(-1)] = source;
  }
  return subset;
}

export function writeBootFiles(i18nDir) {
  const out = resolve(i18nDir, 'boot');
  mkdirSync(out, { recursive: true });
  const sizes = {};
  for (const lang of LANGS) {
    const all = JSON.parse(readFileSync(resolve(i18nDir, `${lang}.json`), 'utf8'));
    const body = JSON.stringify(bootSubset(all));
    writeFileSync(resolve(out, `${lang}.json`), body);
    sizes[lang] = Buffer.byteLength(body);
  }
  return sizes;
}

if (argv[1] && resolve(argv[1]) === fileURLToPath(import.meta.url)) {
  const dir = resolve(dirname(fileURLToPath(import.meta.url)), '../src/assets/i18n');
  const sizes = writeBootFiles(dir);
  console.log(`i18n boot files: ${LANGS.map((lang) => `${lang} ${sizes[lang]} bytes`).join(', ')}`);
}
