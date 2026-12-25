import { Pipe, PipeTransform } from '@angular/core';

const NBSP = '\u00a0';
const ZWSP = '\u200b';

/** A unit that follows a number in a strength or a dose (« 500 mg », « 5 mL », « 2 % », « 1 000 UI »). */
const UNIT = '(?:mg|g|kg|µg|μg|mcg|ng|mL|ml|L|l|cL|dL|UI|MUI|IU|U|%|mmol|mEq|mol|ppm|cp|gttes?)';
const NUMBER_THEN_UNIT = new RegExp(`(\\d)[ \\u202f](?=${UNIT}(?![\\p{L}\\d]))`, 'gu');
/** « 1 000 mg »: a group of three digits belongs to the number before it. */
const THOUSANDS = /(\d)[ \u202f](?=\d{3}(?!\d))/g;
/** « Amoxicilline/acide », « mg/kg », « fer+acide »: a line may end after the sign, never inside a word. */
const JOINED_WORDS = /(?<=\p{L})([/+])(?=[\p{L}\d])/gu;

/**
 * QA r117 (dev, 1440 px): the prescriptions list showed « Paracétamo / l 500 mg »: a lone « l »
 * before a strength reads as a 1. A medicine's name and strength, written for a list cell: a
 * number never leaves its unit (« 500 mg », « 1 g », « 1 000 mg » keep a no-break space), and
 * two words joined by « / » or « + » may part after the sign (a zero-width break opportunity),
 * so the cell wraps at spaces and signs and never has to cut a word. A hyphen between two words
 * already lets the line end after it; « 20/120 » stays whole.
 */
export function medicineWrap(value: string | null | undefined): string {
  if (!value) return '';
  return value
    .replace(THOUSANDS, `$1${NBSP}`)
    .replace(NUMBER_THEN_UNIT, `$1${NBSP}`)
    .replace(JOINED_WORDS, `$1${ZWSP}`);
}

/** `{{ p.medicationName | medicineWrap }}` — see {@link medicineWrap}. */
@Pipe({ name: 'medicineWrap', standalone: true })
export class MedicineWrapPipe implements PipeTransform {
  transform(value: string | null | undefined): string {
    return medicineWrap(value);
  }
}
