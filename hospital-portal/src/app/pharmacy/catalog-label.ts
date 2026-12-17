import { Pipe, PipeTransform, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';

/** The dosage forms the catalogue offers, each with a `PHARMACY.FORM_OPTION.<code>` label in every locale. */
export const CATALOG_FORM_CODES: readonly string[] = [
  'TABLET',
  'CAPSULE',
  'SYRUP',
  'INJECTION',
  'CREAM',
  'OINTMENT',
  'DROPS',
  'SUSPENSION',
  'POWDER',
  'INHALER',
  'SUPPOSITORY',
];

/** The routes the catalogue offers, each with a `PHARMACY.ROUTE_OPTION.<code>` label in every locale. */
export const CATALOG_ROUTE_CODES: readonly string[] = [
  'ORAL',
  'INTRAVENOUS',
  'INTRAMUSCULAR',
  'SUBCUTANEOUS',
  'TOPICAL',
  'INHALATION',
  'RECTAL',
  'OPHTHALMIC',
  'OTIC',
  'NASAL',
];

/** « Autre », offered by both lists under the shared word. */
const OTHER = 'OTHER';

/** A catalogue label as the server writes it: the name and strength, then the dosage form's code. */
const FORM_CODE_SUFFIX = /\s*\(([A-Z][A-Z_]*)\)\s*$/;

/**
 * QA D4187 (r81): the approval panel read « R81 Sirop Paracétamol (SYRUP) », « Forme TABLET → CAPSULE »,
 * « Voie d'administration ORAL » in a French interface, while the catalogue table beside it said
 * « Sirop », « Comprimé », « Orale ». The approver judges a change of form on these words.
 *
 * One place gives a dosage form and a route their words, through the keys the catalogue table uses
 * (`PHARMACY.FORM_OPTION.*`, `PHARMACY.ROUTE_OPTION.*`); every stock list that names the form of a
 * product (QA D4184) goes through it too. A form or a route typed as free text before the lists
 * existed is shown as it was stored.
 */
export function catalogFormLabel(
  translate: TranslateService,
  form: string | null | undefined,
): string {
  const code = (form ?? '').trim();
  if (!code) return '—';
  if (code === OTHER) return translate.instant('COMMON.OTHER');
  return CATALOG_FORM_CODES.includes(code)
    ? translate.instant(`PHARMACY.FORM_OPTION.${code}`)
    : code;
}

/** The route of administration of a catalogue entry in the reader's words; a dash for none. */
export function catalogRouteLabel(
  translate: TranslateService,
  route: string | null | undefined,
): string {
  const code = (route ?? '').trim();
  if (!code) return '—';
  if (code === OTHER) return translate.instant('COMMON.OTHER');
  return CATALOG_ROUTE_CODES.includes(code)
    ? translate.instant(`PHARMACY.ROUTE_OPTION.${code}`)
    : code;
}

/**
 * The server names an entry « name strength (FORM_CODE) »: the same label with the form in the
 * reader's words.
 */
export function catalogLabel(
  translate: TranslateService,
  label: string | null | undefined,
): string {
  const text = (label ?? '').trim();
  const code = FORM_CODE_SUFFIX.exec(text);
  if (!code) return text;
  return `${text.slice(0, code.index).trim()} (${catalogFormLabel(translate, code[1])})`;
}

/** `{{ lot.form | catalogForm }}`: a dosage form in the reader's words. */
@Pipe({ name: 'catalogForm', standalone: true })
export class CatalogFormPipe implements PipeTransform {
  private readonly translate = inject(TranslateService);

  transform(form: string | null | undefined): string {
    return catalogFormLabel(this.translate, form);
  }
}

/** A standalone number, and the units a strength or a range endpoint can carry. */
const NUM = '\\d+(?:[.,]\\d+)?';
const UNIT = '(?:ng|mg|g|kg|µg|μg|mcg|ug|ml|l|dl|cl|ui|iu|mui|mmol|meq|%|u)';

/**
 * A number joined to its neighbour by `/` (a ratio, "1 / 2 mg") or by a hyphen, en dash or em dash
 * (a range, "2–5 mg", "2 mg – 5 mg") is one end of a compound figure, never "the strength" on its
 * own. A joiner only counts when both operands are standalone numbers: not glued to letters
 * ("Vitamin D3 - 1000 IU") and not a package count ("500 mg - 30 gélules").
 */
const JOINER_BEFORE = new RegExp(`(?:^|[\\s(\\[])${NUM}\\s*(?:${UNIT})?\\s*[-–—/]\\s*$`, 'iu');
const JOINER_AFTER = new RegExp(
  `^\\s*(?:\\/|[-–—]\\s*(?!\\d+\\s*[×x]\\s*\\d+)${NUM}(?:\\s*${UNIT}(?![\\p{L}\\d])|(?![\\p{L}\\d.,]|\\s+\\p{L})))`,
  'iu',
);

/** Remove a repeated strength/form suffix from a previously saved display label. */
export function medicationDisplayLabel(value: string | null | undefined): string {
  const text = (value ?? '').trim();
  // Only compare whole whitespace-delimited numeric tokens. Starting inside
  // 1500 or 0.5 could hide a genuinely different prescribed strength.
  const starts = Array.from(
    text.matchAll(/(?:^|\s)(?=\d)/gu),
    (match) => match.index + match[0].length,
  ).filter(
    (start) =>
      !/(?:^|[^\p{L}\d])\d+\s+$/u.test(text.slice(0, start)) &&
      !JOINER_BEFORE.test(text.slice(0, start)),
  );
  const parts = (part: string) => /^(\d+(?:[.,]\d+)?)\s*([\p{L}µμ%]+)\s+(.+)$/u.exec(part);
  for (let left = 0; left < starts.length; left++) {
    for (let right = left + 1; right < starts.length; right++) {
      const first = text.slice(starts[left], starts[right]).trim();
      const second = text.slice(starts[right]).trim();
      const a = parts(first);
      const b = parts(second);
      // Unit case can distinguish milli- from mega-; only fold form text.
      if (
        a &&
        b &&
        /^[\p{L}\s-]+$/u.test(a[3]) &&
        /^[\p{L}\s-]+$/u.test(b[3]) &&
        a[1] === b[1] &&
        a[2] === b[2] &&
        a[3].toLocaleLowerCase().replace(/\s+/gu, '') ===
          b[3].toLocaleLowerCase().replace(/\s+/gu, '')
      ) {
        return text.slice(0, starts[right]).trimEnd();
      }
    }
  }
  return text;
}

/** Build one unambiguous catalogue option without repeating details already in its name. */
export function medicationCatalogLabel(
  translate: TranslateService,
  item: { nameFr: string; strength?: string; strengthUnit?: string; form?: string },
): string {
  const name = medicationDisplayLabel(item.nameFr);
  const strength = [item.strength, item.strengthUnit].filter(Boolean).join(' ');
  const escaped = strength
    .trim()
    .split(/\s+/u)
    .map((part) => part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
    .join('\\s*');
  const matches = escaped ? Array.from(name.matchAll(new RegExp(escaped, 'gu'))) : [];
  // Preserve the original whitespace so a form after the unit remains a boundary.
  const hasStrength = matches.some((match) => {
    const start = match.index;
    const end = start + match[0].length;
    const preceding = name.slice(0, start).trimEnd();
    const following = name.slice(end).trimStart();
    return (
      !(start > 0 && /[\d.,]/u.test(name[start - 1])) &&
      !/(?:^|[^\p{L}\d])\d+\s+$/u.test(name.slice(0, start)) &&
      !JOINER_BEFORE.test(preceding) &&
      !JOINER_AFTER.test(following) &&
      !/[\p{L}\d.,/]/u.test(name[end] ?? '')
    );
  });
  const form = item.form ? catalogFormLabel(translate, item.form) : '';
  const words = (s: string) =>
    s
      .toLocaleLowerCase()
      .split(/[^\p{L}\d]+/u)
      .filter(Boolean)
      .join(' ');
  const hasForm = !!form && (' ' + words(name) + ' ').includes(' ' + words(form) + ' ');
  return [name, hasStrength ? '' : strength, hasForm ? '' : form].filter(Boolean).join(' ');
}

/** Display historic prescription labels using the same conservative duplicate handling. */
@Pipe({ name: 'medicationLabel', standalone: true })
export class MedicationLabelPipe implements PipeTransform {
  transform(value: string | null | undefined): string {
    return medicationDisplayLabel(value);
  }
}
