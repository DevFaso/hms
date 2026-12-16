// Login Low (#1632): the help toggle said aria-controls="login-help-actions"
// while the panel was folded, i.e. not in the page (@if). An aria-controls that
// names an absent id is an error for assistive technology (axe aria-valid-attr-value).
//
// Class: a static aria-controls="X" whose element id="X" is rendered only under
// a control-flow block (@if / @else / @for / @switch / @defer) that does not also
// hold the controlling element. Bind it instead:
//   [attr.aria-controls]="open() ? 'X' : null"
//
// This scans every component template (.html, and inline templates in .ts).
import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const portal = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const appDir = join(portal, 'src/app');

/**
 * Found by the hunt for this class, outside the login page's files: left for
 * their own owners, each to be bound like the login toggle. Remove an entry
 * once fixed; the test fails on an entry that no longer matches.
 */
const ALLOWLIST = new Set([
  // Login Lows follow-up: listbox rendered only while the staff list is open.
  'src/app/reception/waitlist-panel/waitlist-panel.component.html#wl-staff-listbox',
  // Login Lows follow-up: listboxes rendered only while their dropdown is open.
  'src/app/appointments/appointment-form.html#apptPatientListbox',
  'src/app/appointments/appointment-form.html#apptStaffListbox',
  // Login Lows follow-up: panel rendered only while the approvals section is open.
  'src/app/pharmacy/medication-catalog.html#catalog-approvals-panel',
]);

function* files(dir) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) yield* files(path);
    else if (/\.(html|ts)$/.test(name) && !name.endsWith('.spec.ts')) yield path;
  }
}

/** Interpolations and bindings carry braces that are not blocks: blank them, keeping offsets. */
function blankExpressions(template) {
  return template
    .replaceAll(/\{\{[\s\S]*?\}\}/g, (m) => ' '.repeat(m.length))
    .replaceAll(/="[^"]*"/g, (m) => ' '.repeat(m.length));
}

/** For each offset of interest, the control-flow blocks (by start offset) that enclose it. */
export function enclosingBlocks(template, offsets) {
  const text = blankExpressions(template);
  const stack = [];
  const result = new Map();
  const wanted = [...offsets].sort((a, b) => a - b);
  let next = 0;
  const block =
    /@(?:if|else if|else|for|switch|case|default|defer|placeholder|loading|error|empty)\b[^{]*\{/y;
  for (let i = 0; i <= text.length; i++) {
    while (next < wanted.length && wanted[next] === i) {
      result.set(
        wanted[next],
        stack.filter((f) => f.flow).map((f) => f.start),
      );
      next++;
    }
    if (text[i] === '@') {
      block.lastIndex = i;
      const m = block.exec(text);
      if (m) {
        stack.push({ start: i, flow: true });
        i += m[0].length - 1;
        continue;
      }
    }
    if (text[i] === '{') stack.push({ start: i, flow: false });
    else if (text[i] === '}') stack.pop();
  }
  return result;
}

/** Templates of a file: the .html itself, or each inline `template:` of a .ts. */
function templates(path) {
  const source = readFileSync(path, 'utf8');
  if (path.endsWith('.html')) return [source];
  return [...source.matchAll(/template\s*:\s*`([\s\S]*?)`/g)].map((m) => m[1]);
}

export function findViolations(template) {
  const found = [];
  for (const m of template.matchAll(/(?<![[\w.-])aria-controls="([^"]+)"/g)) {
    for (const id of m[1].split(/\s+/)) {
      const target = template.indexOf(`id="${id}"`);
      if (target < 0) continue;
      const blocks = enclosingBlocks(template, [m.index, target]);
      const controller = new Set(blocks.get(m.index));
      if (blocks.get(target).some((start) => !controller.has(start))) found.push(id);
    }
  }
  return found;
}

test('the scanner tells a conditional target from an always-present one', () => {
  assert.deepEqual(
    findViolations(
      '<button aria-controls="p">x</button>@if (open()) { <div id="p">{{ a ? "b" : "c" }}</div> }',
    ),
    ['p'],
  );
  assert.deepEqual(findViolations('<button aria-controls="p">x</button><div id="p"></div>'), []);
  // Same block holds both: the target is there whenever the controller is.
  assert.deepEqual(
    findViolations('@if (x) { <button aria-controls="p">x</button><div id="p"></div> }'),
    [],
  );
  // A closed block before the target does not count.
  assert.deepEqual(
    findViolations(
      '<b aria-controls="p"></b>@if (x) { <i [ngClass]="{a: b}"></i> }<div id="p"></div>',
    ),
    [],
  );
  // Bound conditionally: not a static attribute.
  assert.deepEqual(
    findViolations(
      '<b [attr.aria-controls]="open() ? \'p\' : null"></b>@if (open()) { <div id="p"></div> }',
    ),
    [],
  );
});

test('no static aria-controls names an element that is not always in the page', () => {
  const found = [];
  for (const path of files(appDir)) {
    for (const template of templates(path)) {
      for (const id of findViolations(template))
        found.push(`${relative(portal, path).split(sep).join('/')}#${id}`);
    }
  }
  const unexpected = found.filter((entry) => !ALLOWLIST.has(entry));
  assert.deepEqual(
    unexpected,
    [],
    'bind it: [attr.aria-controls]="open() ? \'id\' : null" (the element is under @if/@for)',
  );
  const stale = [...ALLOWLIST].filter((entry) => !found.includes(entry));
  assert.deepEqual(stale, [], 'fixed: remove from ALLOWLIST');
});
