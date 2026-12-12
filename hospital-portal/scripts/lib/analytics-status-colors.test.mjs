// r96 (owner finding 10): on /super-admin/analytics « Arrivé(e) » and « En attente » were both
// grey and « Terminé » and « Planifié » both green. One function coloured the appointment, visit
// and invoice legends from a single list, and a status it did not know fell back to the grey that
// « En attente » already used. The colours now live per legend in analytics/status-colors.ts; this
// guard keeps each legend free of a repeated colour and every server status listed.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const read = (path) => readFileSync(fileURLToPath(new URL(path, import.meta.url)), 'utf8');
const source = read('../../src/app/analytics/status-colors.ts');

/** `name: 'value'` pairs of the `hue` palette. */
function palette(text) {
  const body = /const hue = \{([\s\S]*?)\} as const;/.exec(text)?.[1] ?? '';
  return Object.fromEntries(
    [...body.matchAll(/(\w+):\s*'([^']+)'/g)].map((match) => [match[1], match[2]]),
  );
}

/** The `STATUS: hue.name` pairs of one legend, as status → colour value. */
export function legend(text, domain) {
  const hues = palette(text);
  const body = new RegExp(`\\b${domain}: \\{([\\s\\S]*?)\\}`).exec(text)?.[1] ?? '';
  return Object.fromEntries(
    [...body.matchAll(/(\w+):\s*hue\.(\w+)/g)].map((match) => [match[1], hues[match[2]]]),
  );
}

/** Colours given to more than one status of a legend. */
export function repeatedColors(colors) {
  const seen = new Map();
  for (const [status, color] of Object.entries(colors)) {
    seen.set(color, [...(seen.get(color) ?? []), status]);
  }
  return [...seen.values()].filter((statuses) => statuses.length > 1);
}

/** The constants of a Java enum, read from its source. */
function javaEnum(name) {
  const text = read(`../../../hospital-core/src/main/java/com/example/hms/enums/${name}.java`)
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/\/\/.*$/gm, '');
  const body = new RegExp(`enum ${name} \\{([^;]*);`).exec(text)?.[1] ?? '';
  return [...body.matchAll(/\b([A-Z][A-Z0-9_]*)\b/g)].map((match) => match[1]);
}

const LEGENDS = {
  appointment: 'AppointmentStatus',
  encounter: 'EncounterStatus',
  invoice: 'InvoiceStatus',
};

test('the guard sees two statuses that share a colour', () => {
  assert.deepEqual(repeatedColors({ ARRIVED: '#aaa', PENDING: '#aaa', DONE: '#0a0' }), [
    ['ARRIVED', 'PENDING'],
  ]);
  assert.deepEqual(repeatedColors({ ARRIVED: '#aaa', DONE: '#0a0' }), []);
});

test('the palette itself holds no colour twice', () => {
  const hues = palette(source);
  assert.ok(Object.keys(hues).length >= 11, 'the palette must be read');
  assert.deepEqual(repeatedColors(hues), []);
});

for (const [domain, enumName] of Object.entries(LEGENDS)) {
  test(`${domain} legend: one colour per status, every server status listed`, () => {
    const colors = legend(source, domain);
    const statuses = javaEnum(enumName);
    assert.ok(statuses.length >= 5, `${enumName} must be read`);
    assert.equal(Object.values(colors).includes(undefined), false, 'every hue must exist');
    assert.deepEqual(repeatedColors(colors), []);
    assert.deepEqual(Object.keys(colors).sort(), [...statuses].sort());
  });
}

test('the fallback colour belongs to no listed status', () => {
  const fallback = /UNLISTED_STATUS_COLOR = '([^']+)'/.exec(source)?.[1];
  assert.ok(fallback);
  assert.equal(Object.values(palette(source)).includes(fallback), false);
});
