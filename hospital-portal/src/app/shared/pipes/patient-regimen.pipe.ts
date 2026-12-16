import { Pipe, PipeTransform } from '@angular/core';
import { FrequencyLabelPipe } from './frequency-label.pipe';

interface Regimen {
  dosage?: string | null;
  frequency?: string | null;
}

/** PatientDose on the server owns strength per intake. Never derive it from dispense quantity. */
@Pipe({ name: 'patientRegimen', standalone: true })
export class PatientRegimenPipe implements PipeTransform {
  private readonly labels = new FrequencyLabelPipe();

  transform(row: Regimen, part?: 'dose' | 'frequency'): string {
    const dose = row.dosage?.trim() ?? '';
    if (part === 'dose') return dose;
    const frequency = this.labels.transform(row.frequency?.trim());
    if (part === 'frequency') return frequency;
    return [dose, frequency].filter(Boolean).join(' · ');
  }
}

/**
 * Text as a reader compares strengths: accents and case ignored, a decimal
 * comma read as a point, and no space between a number and its unit
 * ("0,5 mg" and "0.5mg" are the same).
 */
function strengthText(value: string): string {
  return value
    .normalize('NFD')
    .replace(/\p{M}/gu, '')
    .toLowerCase()
    .replace(/(\d),(\d)/g, '$1.$2')
    .replace(/(\d)\s+(?=[^\d\s])/g, '$1')
    .replace(/\s*\/\s*/g, '/')
    .replace(/\s+/g, ' ')
    .trim();
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/** The dose, unless the drug's name already carries it ("Paracétamol 500 mg" + "500 mg"). */
export function visitDose(m: Regimen & { name: string }): string | null {
  const dose = m.dosage?.trim();
  if (!dose) return null;
  // Rex P2 on #1145: the dose must be a whole strength of the name, never part of one:
  // "50 mg" is not in "250 mg", "5 mg" not in "0,5 mg", and a concentration's
  // numerator or denominator ("125 mg" or "5 ml" of "125 mg / 5 ml") is not
  // the dose either, so it stays shown, regardless of spacing around the slash.
  const name = strengthText(m.name);
  const wanted = new RegExp(
    `(?:^|[^\\d./])${escapeRegExp(strengthText(dose))}(?![\\d.\\p{L}/])`,
    'u',
  );
  return wanted.test(name) ? null : dose;
}
