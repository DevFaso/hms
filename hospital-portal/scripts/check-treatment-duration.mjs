#!/usr/bin/env node
/**
 * Treatment-duration gate (QA R108-03).
 *
 * A portal prescription read « Durée du traitement : 3 »: the order's `duration` is free text and every
 * screen printed it as stored, so a bare count reached the patient without its unit, and « 5 days » stayed
 * English on a French screen. A duration is shown through the shared reading
 * (src/app/shared/treatment-duration.ts): `{{ x.duration | treatmentDuration }}` in a template, or
 * `formatTreatmentDuration(x.duration, translate)` in code.
 *
 * Over every template (`.html`, and the inline templates of `.ts` files) and every `.ts` source of
 * src/app (specs aside), each read of a property named `duration` must be
 *   - in a template: inside an interpolation or a bound attribute that pipes it through
 *     `treatmentDuration`, or in a control-flow header (`@if (rx.duration)`); or
 *   - in code: an argument of the shared reading (formatTreatmentDuration, parseTreatmentDuration,
 *     isUnitlessDuration, durationDays), or listed in ALLOWED with why the raw text is right there.
 * The server half is TreatmentDurationDisplayGuardTest (hospital-core).
 *
 * Usage: node scripts/check-treatment-duration.mjs
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const PORTAL_DIR = resolve(fileURLToPath(new URL('.', import.meta.url)), '..');
const APP_DIR = join(PORTAL_DIR, 'src', 'app');

/** A read of a property named exactly `duration` (not durationMinutes, not durationMs). */
const READ = /\.duration\b(?![\w$])/g;

/** The shared reading's entry points: a read passed straight to one of them is shown with its unit. */
const WRAPPERS =
  /\b(formatTreatmentDuration|parseTreatmentDuration|isUnitlessDuration|durationDays|openDuration)\(\s*$/;

/** `.ts` reads that are not a display, each with why (file -> line snippet -> reason). */
export const ALLOWED = {
  'src/app/prescriptions/prescriptions.ts': {
    'return this.form.duration':
      'the prescribing form sends back the stored text it did not change',
    "duration: p.duration ?? ''":
      'the prescribing form opens on the stored text (openDuration reads it)',
  },
  'src/app/services/patient-portal.service.ts': {
    "duration: p.duration ?? ''":
      'maps the API row to the portal row; the templates show it through the pipe',
  },
  'src/app/shared/treatment-duration.ts': {
    '`{{ rx.duration | treatmentDuration }}`': 'the usage line of the pipe itself',
  },
};

/** Spans of `{{ … }}` interpolations. */
function interpolations(text) {
  const spans = [];
  let at = text.indexOf('{{');
  while (at >= 0) {
    const end = text.indexOf('}}', at + 2);
    if (end < 0) break;
    spans.push([at, end + 2]);
    at = text.indexOf('{{', end + 2);
  }
  return spans;
}

/** The attribute binding (`name="…"`) an offset of a template sits in, or null. */
function attributeAt(html, offset) {
  const quoteStart = html.lastIndexOf('"', offset - 1);
  if (quoteStart < 0) return null;
  const head = /([\w.[\]()-]+)=$/.exec(html.slice(Math.max(0, quoteStart - 80), quoteStart));
  if (!head) return null;
  const quoteEnd = html.indexOf('"', offset);
  if (quoteEnd < 0) return null;
  // The offset must lie between this attribute's own quotes.
  const between = html.slice(quoteStart + 1, quoteEnd);
  if (between.includes('"')) return null;
  return { name: head[1], value: between };
}

/** Whether an offset of a template lies in an `@if (…)` / `@else if (…)` header. */
function inControlHeader(html, offset) {
  const before = html.slice(Math.max(0, offset - 200), offset);
  const header = before.lastIndexOf('@');
  if (header < 0) return false;
  const tail = before.slice(header);
  return /^@(if|else\s+if|switch|case)\s*\([^{}]*$/.test(tail);
}

/** Findings for one template text (an .html file or an inline template). */
export function templateFindings(file, html, lineOffset = 0) {
  const findings = [];
  const spans = interpolations(html);
  for (const m of html.matchAll(READ)) {
    const at = m.index;
    const line = lineOffset + html.slice(0, at).split('\n').length;
    const span = spans.find(([s, e]) => at > s && at < e);
    if (span) {
      if (!/\|\s*treatmentDuration\b/.test(html.slice(span[0], span[1]))) {
        findings.push(`${file}:${line}: a duration is shown without \`| treatmentDuration\``);
      }
      continue;
    }
    if (inControlHeader(html, at)) continue;
    const attr = attributeAt(html, at);
    if (attr) {
      // A form model or an event handler holds the text; it shows nothing.
      if (/^\[\(ngModel\)\]$|^\(/.test(attr.name)) continue;
      if (/\|\s*treatmentDuration\b/.test(attr.value)) continue;
      findings.push(
        `${file}:${line}: a duration is bound to ${attr.name} without \`| treatmentDuration\``,
      );
      continue;
    }
    findings.push(`${file}:${line}: a duration is read here without the shared reading`);
  }
  return findings;
}

/** The inline templates of a component source, each with the line it starts on. */
export function inlineTemplates(source) {
  const out = [];
  const re = /template:\s*`/g;
  let m;
  while ((m = re.exec(source))) {
    const from = m.index + m[0].length;
    const end = source.indexOf('`', from);
    if (end < 0) break;
    out.push({
      text: source.slice(from, end),
      line: source.slice(0, from).split('\n').length - 1,
      from,
      end,
    });
    re.lastIndex = end + 1;
  }
  return out;
}

/** Findings for one `.ts` source: its inline templates, then its code. */
export function sourceFindings(file, source, allowed = ALLOWED) {
  const findings = [];
  const templates = inlineTemplates(source);
  for (const t of templates) findings.push(...templateFindings(file, t.text, t.line));
  const lines = source.split('\n');
  let offset = 0;
  lines.forEach((text, i) => {
    const lineStart = offset;
    offset += text.length + 1;
    for (const m of text.matchAll(READ)) {
      const at = lineStart + m.index;
      if (templates.some((t) => at >= t.from && at < t.end)) continue;
      // The receiver: `rx.duration` -> the text before `rx`.
      const receiver = /[\w$?.!\])]*$/.exec(text.slice(0, m.index))?.[0] ?? '';
      const before = text.slice(0, m.index - receiver.length);
      if (WRAPPERS.test(before)) continue;
      const snippet = Object.keys(allowed[file] ?? {}).find((s) => text.includes(s));
      if (snippet) continue;
      findings.push(
        `${file}:${i + 1}: a duration is read in code without the shared reading (formatTreatmentDuration) or an ALLOWED entry`,
      );
    }
  });
  return findings;
}

function walk(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) walk(path, out);
    else if (/\.(html|ts)$/.test(name) && !/\.spec\.ts$/.test(name)) out.push(path);
  }
  return out;
}

export function treatmentDurationFindings() {
  const findings = [];
  for (const path of walk(APP_DIR)) {
    const file = relative(PORTAL_DIR, path).split('\\').join('/');
    const text = readFileSync(path, 'utf8');
    findings.push(
      ...(path.endsWith('.html') ? templateFindings(file, text) : sourceFindings(file, text)),
    );
  }
  return findings;
}

/** Every ALLOWED entry still names a read that exists. */
export function staleAllowed(read = (rel) => readFileSync(join(PORTAL_DIR, rel), 'utf8')) {
  const stale = [];
  for (const [file, entries] of Object.entries(ALLOWED)) {
    let text;
    try {
      text = read(file);
    } catch {
      text = '';
    }
    for (const snippet of Object.keys(entries)) {
      if (!text.includes(snippet)) stale.push(`${file}: ${snippet}`);
    }
  }
  return stale;
}

/** The gate as check-guards.mjs runs it: prints every finding, returns whether it passed. */
export function checkTreatmentDuration() {
  const findings = [
    ...treatmentDurationFindings(),
    ...staleAllowed().map((s) => `stale ALLOWED entry ${s}`),
  ];
  if (findings.length === 0) {
    console.log('✓ treatment duration: every duration is shown with its unit (QA R108-03)');
    return true;
  }
  console.error('✗ treatment duration (QA R108-03):');
  for (const f of findings) console.error(`  ${f}`);
  return false;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exit(checkTreatmentDuration() ? 0 : 1);
}
