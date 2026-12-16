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
const RAW_NAME = new RegExp(
  String.raw`\(?\s*(${NAME_FIELD})\s*(?:\?\?\s*(?:''|"")\s*\))?\s*[?!]?\.toLowerCase\(\)\s*[?!]?\.includes\(`,
  'g',
);
const MEDICINE_FIELD = String.raw`[\w$.?!]*?(?:[mM]edication\w*|[dD]rug\w*Name|[lL]otNumber|[sS]upplier|[pP]roductName|[lL]abTestName|[tT]estName|[tT]estCode)`;
const RAW_MEDICINE = new RegExp(
  String.raw`\(?\s*(${MEDICINE_FIELD})\s*(?:\?\?\s*(?:''|"")\s*\))?\s*[?!]?\.(?:toLowerCase|toLocaleLowerCase)\(\)\s*[?!]?\.includes\(`,
  'g',
);
// `[a.medicationName, a.medicationCode].some((v) => v?.toLocaleLowerCase().includes(q))`: the field
// is named in the list, the compare is on its loop variable.
const RAW_MEDICINE_LIST = new RegExp(
  String.raw`\[[^\]]*?(${MEDICINE_FIELD})\b[^\]]*\]\s*\.some\(\(\s*(\w+)\s*\)\s*=>\s*\2\s*[?!]?\.(?:toLowerCase|toLocaleLowerCase)\(\)\s*[?!]?\.includes\(`,
  'g',
);
// R103-01: a staff / practitioner picker compared on `s.name`, `s.jobTitle`, `s.departmentName`…
// ("medecin" never finds "Médecin"); the loop variable is `s` / `staff` / `practitioner` / `provider`.
const PICKER_FIELD = String.raw`\b(?:s|st|staff|doc|doctor|practitioner|provider)\??\.(?:name|jobTitle|specialization|specialty|roleName|departmentName|hospitalName|email)`;
const RAW_PICKER = new RegExp(
  String.raw`\(?\s*(${PICKER_FIELD})\s*(?:\?\?\s*(?:''|"")\s*\))?\s*[?!]?\.(?:toLowerCase|toLocaleLowerCase)\(\)\s*[?!]?\.includes\(`,
  'g',
);
const RAW_PHONE = new RegExp(String.raw`([\w$.?!]*?[pP]hone\w*)\s*[?!]?\.includes\(`, 'g');

/**
 * @param {string} text a component source
 * @returns {{ line: number, rule: string, anchor: string, message: string }[]}
 */
export function personSearchFindings(text) {
  const out = [];
  for (const m of text.matchAll(RAW_NAME)) {
    out.push({
      line: lineOf(text, m.index),
      rule: 'raw-name',
      anchor: m[1],
      message: `${m[1]} compared with .toLowerCase().includes(): accents and full names are missed — use textMatches / personNameMatches (shared/person-search)`,
    });
  }
  for (const m of text.matchAll(RAW_MEDICINE)) {
    out.push({
      line: lineOf(text, m.index),
      rule: 'raw-medicine',
      anchor: m[1],
      message: `${m[1]} compared with .toLowerCase().includes(): "paracet" never finds "Paracétamol" — use textMatches (shared/person-search)`,
    });
  }
  for (const m of text.matchAll(RAW_MEDICINE_LIST)) {
    out.push({
      line: lineOf(text, m.index),
      rule: 'raw-medicine',
      anchor: m[1],
      message: `${m[1]} listed and compared with .toLowerCase().includes(): "paracet" never finds "Paracétamol" — use textMatches (shared/person-search)`,
    });
  }
  for (const m of text.matchAll(RAW_PICKER)) {
    out.push({
      line: lineOf(text, m.index),
      rule: 'raw-picker',
      anchor: m[1],
      message: `${m[1]} compared with .toLowerCase().includes(): "medecin" never finds "Médecin" — use textMatches (shared/person-search)`,
    });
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
