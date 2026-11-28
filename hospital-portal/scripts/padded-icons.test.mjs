import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * QA D4112 (r81, r82): the discharge tiles' icons were cut in half at 390 px. An icon span is `width: 1em;
 * overflow: hidden` (index.html, so a ligature never shows as text), and every element is `border-box`: a padding
 * given to the icon itself eats into that 1em and hides half the glyph. A class set on a Material icon that pads it
 * must say how wide the box is: `box-sizing: content-box` (the padding goes outside the glyph) or a `width` of its own.
 * The icon classes are those named « …icon » set beside `material-symbols-outlined` in a template.
 */
const ICON = /class="material-symbols-outlined ([a-z][a-z0-9-]*-icon)(?![\w-])/g;

function walk(dir, out = []) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) walk(path, out);
    else out.push(path);
  }
  return out;
}

/** The declarations directly inside each `.cls {` block of a stylesheet (nested blocks left out). */
function blocksOf(scss, cls) {
  const blocks = [];
  const opener = new RegExp(String.raw`\.${cls}(?![\w-])[^{};,]*\{`, 'g');
  for (const match of scss.matchAll(opener)) {
    let depth = 1;
    let own = '';
    for (let i = match.index + match[0].length; i < scss.length && depth > 0; i++) {
      const c = scss[i];
      if (c === '{') depth++;
      else if (c === '}') depth--;
      else if (depth === 1) own += c;
    }
    blocks.push(own);
  }
  return blocks;
}

test('a padded Material icon is never cut by its own padding', () => {
  const root = fileURLToPath(new URL('../src/app/', import.meta.url));
  const files = walk(root);
  // The icon itself, styled through its own class (« .x > .material-symbols-outlined »), and the classes set on it.
  const iconClasses = new Set(['material-symbols-outlined', 'material-icons']);
  for (const file of files.filter((f) => /\.(html|ts)$/.test(f) && !f.endsWith('.spec.ts'))) {
    for (const [, cls] of readFileSync(file, 'utf8').matchAll(ICON)) iconClasses.add(cls);
  }
  const failures = [];
  for (const file of files.filter((f) => f.endsWith('.scss'))) {
    const scss = readFileSync(file, 'utf8');
    for (const cls of iconClasses) {
      for (const own of blocksOf(scss, cls)) {
        const padded = /(^|[;\s])padding(-left|-right)?\s*:\s*(?!0[;\s])/.test(own);
        const sized = /box-sizing\s*:\s*content-box|(^|[;\s])(min-)?width\s*:/.test(own);
        if (padded && !sized) failures.push(`${relative(root, file)}: .${cls}`);
      }
    }
  }
  assert.deepEqual([...new Set(failures)], [], 'icon classes padded inside a 1em border-box');
});
