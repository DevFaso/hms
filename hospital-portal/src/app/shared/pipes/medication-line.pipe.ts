import { Pipe, PipeTransform, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';

/** What a medication line is written from: the product (name with its strength) and the dose per intake. */
export interface MedicationLineSource {
  medicationName?: string | null;
  dosage?: string | null;
}

const TITLE_SEPARATOR = ' — ';

/**
 * The chart review's chronology receives a medication as one title, the product and the dose
 * joined by a dash. This reads the two parts back so the row is written like every other
 * medication line; a title with no dash is the product alone.
 */
export function medicationFromTitle(title: string | null | undefined): MedicationLineSource {
  const text = (title ?? '').trim();
  const at = text.lastIndexOf(TITLE_SEPARATOR);
  if (at <= 0) return { medicationName: text };
  return {
    medicationName: text.slice(0, at).trim(),
    dosage: text.slice(at + TITLE_SEPARATOR.length).trim(),
  };
}

/**
 * QA R96-N6: one way to write a medication in the patient record. The product name already
 * carries its strength (« Céfixime 200 mg »); the dose per intake follows, always named as the
 * dose (« dose : 400 mg »), so two figures side by side are never left unexplained, also when
 * the dose equals the strength.
 *
 * `'line'` (default) writes product and dose; `'dose'` writes the named dose alone, for a table
 * that has the product in its own column.
 */
@Pipe({ name: 'medicationLine', standalone: true })
export class MedicationLinePipe implements PipeTransform {
  private readonly translate = inject(TranslateService);

  transform(
    medication: MedicationLineSource | null | undefined,
    part: 'line' | 'dose' = 'line',
  ): string {
    const dosage = (medication?.dosage ?? '').trim();
    const dose = dosage ? this.translate.instant('PATIENTS.MEDICATION_DOSE', { dose: dosage }) : '';
    if (part === 'dose') return dose;
    const name = (medication?.medicationName ?? '').trim();
    if (!name) return dose;
    return dose ? `${name}${TITLE_SEPARATOR}${dose}` : name;
  }
}
