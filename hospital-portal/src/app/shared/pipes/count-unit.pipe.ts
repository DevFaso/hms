import { Pipe, PipeTransform } from '@angular/core';
import { currentLocale } from '../i18n/app-locale';

/** Measured units and abbreviations never take a plural « s » (« 20 mg », « 2 UI »). */
const INVARIABLE = new Set([
  'mg',
  'g',
  'kg',
  'µg',
  'mcg',
  'ml',
  'l',
  'cl',
  'dl',
  'ui',
  'iu',
  'u',
  'mmol',
  'meq',
  'cp',
  'gtt',
  'unit',
]);

/**
 * QA D2317 (r70): a counted pharmacy unit read « 20 comprimé » next to « 10 comprimés ».
 * `{{ quantity | countUnit: unit }}` gives the quantity and its unit, the unit in the plural
 * when the count asks for it (French: 2 and more; English and Spanish: anything but 1). A
 * measured unit (mg, mL, UI), an abbreviation, a unit holding a digit or a slash, or one already
 * in the plural (ending in s, x or z, or « (s) ») is shown as stored. Each word of a compound
 * unit takes the plural (« comprimés pelliculés »); of a pack named with its content only the
 * pack's name does (« 2 boîtes de 12 gélules », QA D4194).
 * Whether a count is plural is the language's own rule (`Intl.PluralRules`), not a threshold
 * written here.
 */
export function countUnit(
  quantity: number | string | null | undefined,
  unit: string | null | undefined,
  locale: string = currentLocale(),
): string {
  const shown =
    quantity === null || quantity === undefined || quantity === '' ? '' : String(quantity);
  return `${shown} ${unitForCount(quantity, unit, locale)}`.trim();
}

/**
 * QA r127 A-16: the unit alone, in the number its count asks for, for a figure a page formats
 * itself (`{{ quantity | number }} {{ quantity | unitForCount: unit }}`). A page that wrote the
 * stored unit after its figure read « 5 comprimé » beside « 5 comprimés » on the same card.
 * Empty when there is no unit to show.
 */
export function unitForCount(
  quantity: number | string | null | undefined,
  unit: string | null | undefined,
  locale: string = currentLocale(),
): string {
  const word = (unit ?? '').trim();
  if (!word || word === 'UNIT') return '';
  const n = Number(quantity);
  const plural = Number.isFinite(n) && new Intl.PluralRules(locale).select(Math.abs(n)) !== 'one';
  return plural ? pluralUnit(word) : word;
}

/** A pack named with what it holds: « boîte de 12 gélules », « plaquette de 10 comprimés », "box of 12". */
const PACK_OF = /^(\p{L}[\p{L}\s-]*?)(\s+(?:(?:de|du|des|of)\s+|d[’']).+)$/u;

function pluralUnit(unit: string): string {
  // QA D4194 (r81, D3551 class): the counter sale read « 198 boîte de 12 gélules ». Of a pack unit only the
  // pack's own name takes the plural (« 198 boîtes de 12 gélules »); what it holds is shown as stored.
  const pack = PACK_OF.exec(unit);
  if (pack) {
    const head = pluralUnit(pack[1]);
    return `${head}${pack[2]}`;
  }
  if (/[\d/%()]/.test(unit)) return unit;
  return pluralWords(unit);
}

function pluralWords(unit: string): string {
  const words = unit.split(/\s+/);
  if (words.some((w) => INVARIABLE.has(w.toLowerCase()) || w.length < 3 || w === w.toUpperCase())) {
    return unit;
  }
  return words.map((w) => (/[sxz]$/i.test(w) ? w : `${w}s`)).join(' ');
}

@Pipe({ name: 'unitForCount', standalone: true })
export class UnitForCountPipe implements PipeTransform {
  transform(quantity: number | string | null | undefined, unit: string | null | undefined): string {
    return unitForCount(quantity, unit);
  }
}

@Pipe({ name: 'countUnit', standalone: true })
export class CountUnitPipe implements PipeTransform {
  transform(quantity: number | string | null | undefined, unit: string | null | undefined): string {
    return countUnit(quantity, unit);
  }
}
