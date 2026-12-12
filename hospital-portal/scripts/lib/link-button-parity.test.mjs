// r96 (owner finding 9): on /staff « Réactiver » was underlined and larger than « Désactiver » next
// to it. Both carry the same class, but one is an <a> (it navigates) and the other a <button>: the
// class set neither `text-decoration` nor a font, so the link kept the browser's underline and the
// table's font size while the button kept the browser's button font. A class a component's own
// stylesheet gives to both an <a> and a <button> must therefore set `text-decoration` in its rule.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const app = resolve(fileURLToPath(new URL('../../src/app/', import.meta.url)));

function templates(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name);
    if (entry.isDirectory()) return templates(path);
    return entry.name.endsWith('.html') ? [path] : [];
  });
}

function classesOn(html, tag) {
  const found = new Set();
  for (const match of html.matchAll(new RegExp(`<${tag}\\b[^>]*?\\bclass="([^"]+)"`, 'gs'))) {
    for (const name of match[1].split(/\s+/)) if (name) found.add(name);
  }
  return found;
}

/** The body of the first top-level `.name {` rule, braces balanced; null when there is none. */
function ruleBody(scss, name) {
  const start = new RegExp(`(?:^|[\\n,])\\.${name}\\s*(?:,[^{]*)?\\{`).exec(scss);
  if (!start) return null;
  let depth = 1;
  let i = start.index + start[0].length;
  const from = i;
  while (i < scss.length && depth > 0) {
    if (scss[i] === '{') depth += 1;
    else if (scss[i] === '}') depth -= 1;
    i += 1;
  }
  return scss.slice(from, i);
}

/** Classes one template puts on both an <a> and a <button> whose own rule leaves the underline. */
export function underlinedLinkButtons(html, scss) {
  const buttons = classesOn(html, 'button');
  return [...classesOn(html, 'a')]
    .filter((name) => buttons.has(name))
    .filter((name) => {
      const body = ruleBody(scss, name);
      return body !== null && !/\btext-decoration\s*:/.test(body);
    })
    .sort();
}

/**
 * Templates seen with the defect when the guard was written, left to their owners. The list only
 * shrinks: a new entry means a link and a button that no longer look alike.
 */
const KNOWN = new Set([
  'nurse-station/nurse-station.html: .action-btn',
  'reception/recalls-panel/recalls-panel.component.html: .btn-sm',
  'shell/shell.html: .icon-btn',
]);

test('the guard sees a shared class that leaves the link underlined', () => {
  const html = '<button class="act">Off</button><a class="act" href="/x">On</a>';
  assert.deepEqual(underlinedLinkButtons(html, '.act {\n  padding: 4px;\n}'), ['act']);
  assert.deepEqual(
    underlinedLinkButtons(html, '.act {\n  padding: 4px;\n  text-decoration: none;\n}'),
    [],
  );
  // A class the component does not style itself is a global button class with its own rule.
  assert.deepEqual(underlinedLinkButtons(html, '.other {\n  padding: 4px;\n}'), []);
});

test('a class shared by a link and a button draws both the same', () => {
  const bad = templates(app).flatMap((file) => {
    const stylesheet = file.replace(/\.html$/, '.scss');
    if (!existsSync(stylesheet)) return [];
    const path = relative(app, file).replaceAll('\\', '/');
    return underlinedLinkButtons(readFileSync(file, 'utf8'), readFileSync(stylesheet, 'utf8'))
      .map((name) => `${path}: .${name}`)
      .filter((entry) => !KNOWN.has(entry));
  });
  assert.deepEqual(bad, []);
});
