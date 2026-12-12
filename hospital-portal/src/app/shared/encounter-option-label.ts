import { serverInstant } from './date-utils';
import { currentLocale } from './i18n/app-locale';
import { inHospitalZone } from './hospital-clock';

/** The fields of a visit an encounter picker reads. */
export interface EncounterOptionSource {
  readonly encounterDate?: string | null;
  readonly departmentName?: string | null;
  readonly staffName?: string | null;
}

/**
 * QA D1309 (round 28): the label of one visit in an encounter picker (lab
 * order, prescription, discharge summary). "02/11/2026 · Médecine générale ·
 * Ambulatoire" was printed four times for a patient with four visits that
 * day, so an order could be attached to the wrong one. Each option now carries
 * the visit's time (HH:mm), after its day and before its department; the
 * template adds the type (and, where the picker shows it, the status) through
 * the `enumLabel` pipe.
 *
 * The time is read like every other server time the portal shows
 * (`serverInstant`, the `serverTime` pipe): a zone-less stored value is UTC
 * and is shown on the reader's clock, which is the hospital's clock at the
 * desk.
 *
 * Every encounter `<option>` of the portal goes through this function
 * (`scripts/lib/encounter-option-label.test.mjs`).
 */
export function encounterOptionLabel(
  e: EncounterOptionSource,
  locale: string = currentLocale(),
): string {
  const when = e.encounterDate ? serverInstant(e.encounterDate) : null;
  const valid = when !== null && !Number.isNaN(when.getTime());
  const day = valid ? when.toLocaleDateString(locale, inHospitalZone()) : '';
  const time = valid
    ? when.toLocaleTimeString(
        locale,
        inHospitalZone({ hour: '2-digit', minute: '2-digit', hour12: false }),
      )
    : '';
  return [day, time, e.departmentName, e.staffName].filter((part) => !!part).join(' · ');
}

/**
 * QA r97 (R97-05): the visit a link asked for (`?encounterId=`), when the patient's open visits offer it.
 * A visit that is closed, or another patient's, is not in the list and is not chosen: the order screen then
 * keeps its own default. Every order screen opened with `?new=1` reads the visit through this function
 * (`scripts/lib/r97-encounter-order-links.test.mjs`).
 */
export function takeRequestedEncounter(
  requested: string | null | undefined,
  offered: readonly { readonly id: string }[],
): string | undefined {
  if (!requested) return undefined;
  return offered.some((e) => e.id === requested) ? requested : undefined;
}
