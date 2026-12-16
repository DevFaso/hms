// r100 (R100-1): a time shown in the BROWSER's zone. Every instant the portal displays is read in
// the hospital's zone (shared/hospital-clock.ts, shared/pipes/date-time.pipe.ts); a stray
// `toLocaleTimeString(locale)` or `getHours()` on a server time shows 20:15 for 01:15 to a reader
// whose PC is set to New York.

/** The text of the call whose `(` is at `open`, up to its matching `)`. */
function callArguments(source, open) {
  let depth = 0;
  for (let i = open; i < source.length; i++) {
    if (source[i] === '(') depth++;
    else if (source[i] === ')' && --depth === 0) return source.slice(open + 1, i);
  }
  return source.slice(open + 1);
}

const LOCALE_CALL = /\.toLocale(?:Date|Time)?String\s*\(/g;
const INTL_FORMAT = /new\s+Intl\.DateTimeFormat\s*\(/g;
const CLOCK_PARTS = /\.get(?:Hours|Minutes|Seconds)\s*\(\s*\)/g;
const ANGULAR_FORMAT = /(?<![.\w])formatDate\s*\(/g;
// A call that names the zone is a deliberate one: the hospital's (`inHospitalZone`, `displayTimeZone`)
// or one the caller passes (`timeZone`, `timezone`, `zone`).
const NAMES_ZONE = /inHospitalZone|displayTimeZone|timeZone|timezone|\bzone\b/;

function lineOf(source, index) {
  return source.slice(0, index).split('\n').length;
}

/** The source with its comments blanked (same length, same lines), so prose never matches. */
function blankComments(source) {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '))
    .replace(/(^|[^:'"`])\/\/[^\n]*/g, (m, lead) => lead + ' '.repeat(m.length - lead.length));
}

/**
 * Browser-zone display sites of one source file (a `.ts`, not a spec).
 * @returns {{ line: number, rule: string, text: string }[]}
 */
export function browserZoneFindings(rawSource) {
  const source = blankComments(rawSource);
  const out = [];
  for (const m of source.matchAll(LOCALE_CALL)) {
    const args = callArguments(source, m.index + m[0].length - 1);
    if (!NAMES_ZONE.test(args))
      out.push({ line: lineOf(source, m.index), rule: 'toLocale', text: m[0] });
  }
  // Angular's `formatDate` only: a component's own `formatDate(...)` method is not one.
  const angularFormat = /import\s*\{[^}]*\bformatDate\b[^}]*\}\s*from\s*'@angular\/common'/.test(
    source,
  );
  for (const m of angularFormat ? source.matchAll(ANGULAR_FORMAT) : []) {
    const args = callArguments(source, m.index + m[0].length - 1);
    // formatDate(value, format, locale, timezone?): a 4th argument names the zone.
    if (!NAMES_ZONE.test(args) && args.split(',').length < 4)
      out.push({ line: lineOf(source, m.index), rule: 'formatDate', text: m[0] });
  }
  for (const m of source.matchAll(INTL_FORMAT)) {
    const args = callArguments(source, m.index + m[0].length - 1);
    if (!NAMES_ZONE.test(args))
      out.push({ line: lineOf(source, m.index), rule: 'intl-format', text: m[0] });
  }
  for (const m of source.matchAll(CLOCK_PARTS))
    out.push({ line: lineOf(source, m.index), rule: 'clock-part', text: m[0] });
  return out;
}
