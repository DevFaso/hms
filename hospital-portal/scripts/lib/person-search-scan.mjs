/**
 * People filtered by hand (QA D1019, D1020; D942/D943 as the list saw them).
 *
 * A page that filters the people it already holds with
 * `name.toLowerCase().includes(term)` misses accents ("Kiemde" never finds
 * "Kiemdé"), full names ("Pélagie Kiemdé" matches neither part) and every
 * written phone format ("65 11 22 33" never finds "+22665112233"). The
 * server's patient search folds all three (PatientMatchKeys); the pages must
 * fold the same way, through src/app/shared/person-search.ts.
 *
 *  raw-name   — a person-name field (`patientName`, `patientFullName`,
 *               `firstName`, `lastName`, `staffName`, …) compared with
 *               `.toLowerCase().includes(`, directly, through `?.`, or as
 *               `(x ?? '').toLowerCase().includes(`.
 *  raw-picker — R103-01: a staff / practitioner picker (`s.name`, `s.jobTitle`,
 *               `s.departmentName`…) compared the same way.
 *  raw-phone  — a phone field compared with `.includes(` on its raw text.
 *  raw-medicine — R102-01: a medicine / lot / supplier / lab-test field compared
 *               with `.toLowerCase()` or `.toLocaleLowerCase()` then `.includes(`;
 *               "paracet" never finds "Paracétamol". Use textMatches.
 */
import { lineOf } from './html-tags.mjs';

const NAME_FIELD = String.raw`[\w$.?!]*?(?:[pP]atient\w*Name|\w*(?:[fF]irst|[lL]ast|[mM]iddle|[fF]ull|[sS]taff|[pP]erson|[cC]onsultant|[sS]ignedBy|[uU]ser|[pP]rescriber|[dD]octor|[nN]urse|[pP]rovider|[cC]linician|[aA]uthor|[gG]uardian)\w*Name)`;
const MEDICINE_FIELD = String.raw`[\w$.?!]*?(?:[mM]edication\w*|[dD]rug\w*Name|[lL]otNumber|[sS]upplier|[pP]roductName|[lL]abTestName|[tT]estName|[tT]estCode)`;
// R103-01: a staff / practitioner picker compared on `s.name`, `s.jobTitle`, `s.departmentName`…
// ("medecin" never finds "Médecin"); the loop variable is `s` / `staff` / `practitioner` / `provider`.
const PICKER_FIELD = String.raw`\b(?:s|st|staff|doc|doctor|practitioner|provider)\??\.(?:name|jobTitle|specialization|specialty|roleName|departmentName|hospitalName|email)`;

/** Each field rule: what one operand of a compare must look like to be that rule's field. */
const FIELD_RULES = [
  { rule: 'raw-name', field: new RegExp(String.raw`^${NAME_FIELD}$`) },
  { rule: 'raw-medicine', field: new RegExp(String.raw`^${MEDICINE_FIELD}$`) },
  { rule: 'raw-picker', field: new RegExp(String.raw`${PICKER_FIELD}$`) },
];

const LOWER_INCLUDES = String.raw`\s*[?!]?\.(?:toLowerCase|toLocaleLowerCase)\(\)\s*[?!]?\.includes\(`;
const OPERAND = String.raw`(?:[\w$.?!]+|''|""|\`\`)`;
// What is lower-cased: a bare field (`p.firstName`, `s.signedByName?`), or a parenthesised
// fallback chain of fields (`(a.patientName ?? a.fullName ?? '')`, `(x.staffName || x.name)`).
// Any operand of the chain being a rule's field is that rule's finding.
const RAW_COMPARE = new RegExp(
  String.raw`(?:\(\s*(${OPERAND}(?:\s*(?:\?\?|\|\|)\s*${OPERAND})*)\s*\)|([\w$.?!]+))${LOWER_INCLUDES}`,
  'g',
);
// `[a.medicationName, a.medicationCode].some((v) => v?.toLocaleLowerCase().includes(q))`: the field
// is named in the list, the compare is on its loop variable.
const RAW_LIST = new RegExp(
  String.raw`\[([^\]]*)\]\s*\.some\(\(\s*(\w+)\s*\)\s*=>\s*\2${LOWER_INCLUDES}`,
  'g',
);
const RAW_PHONE = new RegExp(String.raw`([\w$.?!]*?[pP]hone\w*)\s*[?!]?\.includes\(`, 'g');

const MESSAGES = {
  'raw-name':
    'accents and full names are missed — use textMatches / personNameMatches (shared/person-search)',
  'raw-medicine': '"paracet" never finds "Paracétamol" — use textMatches (shared/person-search)',
  'raw-picker': '"medecin" never finds "Médecin" — use textMatches (shared/person-search)',
};

/** An operand as written, without its trailing `?` / `!` (`s.signedByName?` → `s.signedByName`). */
function operandsOf(chain) {
  return chain
    .split(/\?\?|\|\||,/)
    .map((o) => o.trim().replace(/[?!]+$/, ''))
    .filter((o) => o !== '');
}

/** Per rule, the first operand that is that rule's field. */
function fieldHits(operands) {
  const hits = [];
  for (const { rule, field } of FIELD_RULES) {
    const anchor = operands.find((o) => field.test(o));
    if (anchor) hits.push({ rule, anchor });
  }
  return hits;
}

/**
 * @param {string} text a component source
 * @returns {{ line: number, rule: string, anchor: string, message: string }[]}
 */
export function personSearchFindings(text) {
  const out = [];
  const compares = [];
  for (const m of text.matchAll(RAW_COMPARE)) {
    const operands = m[1] !== undefined ? operandsOf(m[1]) : operandsOf(m[2]);
    for (const hit of fieldHits(operands))
      compares.push({ ...hit, index: m.index, how: 'compared' });
  }
  for (const m of text.matchAll(RAW_LIST)) {
    for (const hit of fieldHits(operandsOf(m[1])))
      compares.push({ ...hit, index: m.index, how: 'listed and compared' });
  }
  for (const rule of ['raw-name', 'raw-medicine', 'raw-picker']) {
    for (const c of compares.filter((h) => h.rule === rule)) {
      out.push({
        line: lineOf(text, c.index),
        rule,
        anchor: c.anchor,
        message: `${c.anchor} ${c.how} with .toLowerCase().includes(): ${MESSAGES[rule]}`,
      });
    }
  }
  for (const m of text.matchAll(RAW_PHONE)) {
    out.push({
      line: lineOf(text, m.index),
      rule: 'raw-phone',
      anchor: m[1],
      message: `${m[1]}.includes(): a written number ("65 11 22 33") is missed — use phoneMatches (shared/person-search)`,
    });
  }
  return out;
}
