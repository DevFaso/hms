import { ChangeDetectorRef, OnDestroy, Pipe, PipeTransform, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { Subscription } from 'rxjs';

import { isSingular } from './i18n/plural-key';
import { currentLocale } from './i18n/app-locale';

/**
 * QA R108-03: a treatment duration is shown with its unit, in the reader's language. A portal prescription read
 * « Durée du traitement : 3 »: the order's `duration` is free text, the prescriber had typed a bare count, and
 * every screen showed it as stored. This is the one reading and the one display of that text in the portal; the
 * server's twin is `com.example.hms.service.support.TreatmentDurations` (same unit words).
 *
 * - « 5 jours », "2 weeks", « 1 mes », « 10 j »: a count and a unit, shown as « 5 jours » / "5 days" / « 5 días ».
 * - A bare count (« 3 »): nothing says which unit was meant, so it reads « 3 (unité non précisée) », never a guess.
 *   The prescribing form no longer writes one (count + unit), and the server refuses it.
 * - Anything else (« en continu ») is the prescriber's own wording, shown as written.
 *
 * `npm run guards` (check-treatment-duration) fails when a duration is rendered without this.
 */

export const DURATION_UNITS = ['HOUR', 'DAY', 'WEEK', 'MONTH', 'YEAR'] as const;
export type DurationUnit = (typeof DURATION_UNITS)[number];

/** The units the prescribing form offers. */
export const PRESCRIBED_DURATION_UNITS: readonly DurationUnit[] = ['DAY', 'WEEK', 'MONTH'];

/** Every unit word read, folded (lower case, no accents), in EN, FR and ES (TreatmentDurations.UNIT_WORDS). */
export const UNIT_WORDS: Readonly<Record<string, DurationUnit>> = {
  h: 'HOUR',
  hr: 'HOUR',
  hrs: 'HOUR',
  hour: 'HOUR',
  hours: 'HOUR',
  heure: 'HOUR',
  heures: 'HOUR',
  hora: 'HOUR',
  horas: 'HOUR',
  d: 'DAY',
  j: 'DAY',
  jr: 'DAY',
  jrs: 'DAY',
  day: 'DAY',
  days: 'DAY',
  jour: 'DAY',
  jours: 'DAY',
  dia: 'DAY',
  dias: 'DAY',
  w: 'WEEK',
  wk: 'WEEK',
  wks: 'WEEK',
  week: 'WEEK',
  weeks: 'WEEK',
  sem: 'WEEK',
  semaine: 'WEEK',
  semaines: 'WEEK',
  semana: 'WEEK',
  semanas: 'WEEK',
  mo: 'MONTH',
  month: 'MONTH',
  months: 'MONTH',
  mois: 'MONTH',
  mes: 'MONTH',
  meses: 'MONTH',
  y: 'YEAR',
  yr: 'YEAR',
  yrs: 'YEAR',
  year: 'YEAR',
  years: 'YEAR',
  an: 'YEAR',
  ans: 'YEAR',
  annee: 'YEAR',
  annees: 'YEAR',
  ano: 'YEAR',
  anos: 'YEAR',
};

/** How many days each unit counts, for a course's end; hours count none (QA R96-N5 `durationDays`). */
export const UNIT_DAYS: Readonly<Record<DurationUnit, number | null>> = {
  HOUR: null,
  DAY: 1,
  WEEK: 7,
  MONTH: 30,
  YEAR: 365,
};

/** The singular and plural key of each unit: `{{count}} jour` / `{{count}} jours`. */
const UNIT_KEYS: Readonly<Record<DurationUnit, { one: string; other: string }>> = {
  HOUR: { one: 'TREATMENT_DURATION.HOUR_ONE', other: 'TREATMENT_DURATION.HOUR_OTHER' },
  DAY: { one: 'TREATMENT_DURATION.DAY_ONE', other: 'TREATMENT_DURATION.DAY_OTHER' },
  WEEK: { one: 'TREATMENT_DURATION.WEEK_ONE', other: 'TREATMENT_DURATION.WEEK_OTHER' },
  MONTH: { one: 'TREATMENT_DURATION.MONTH_ONE', other: 'TREATMENT_DURATION.MONTH_OTHER' },
  YEAR: { one: 'TREATMENT_DURATION.YEAR_ONE', other: 'TREATMENT_DURATION.YEAR_OTHER' },
};

/** What the stored text is. */
export type ParsedDuration =
  | { kind: 'count'; count: number; unit: DurationUnit }
  | { kind: 'bare'; count: string }
  | { kind: 'text'; text: string };

const COUNT_AND_UNIT = /^(\d{1,4})\s*([a-z]{1,10})\.?$/;
// A count with no unit: whole or decimal, any length, a leading zero optional (« 3 », « 2.5 », « .5 », « 1.0000 »).
const BARE_COUNT = /^(?:\d+(?:[.,]\d+)?|[.,]\d+)$/;

/** Every Unicode space (non-breaking, narrow, zero-width) as a plain one, trimmed: as the server's spaced(). */
function spaced(text: string): string {
  // Any run of spaces reads as one (« every  other month »).
  return text.replace(/[\p{Z}\s\u0085\u200B\uFEFF]+/gu, ' ').trim();
}

function fold(text: string): string {
  return spaced(text)
    .toLowerCase()
    .normalize('NFD')
    .replace(/\p{M}+/gu, '');
}

/** The stored duration read: a count and unit, a bare count, other wording, or null for none. */
export function parseTreatmentDuration(text: string | null | undefined): ParsedDuration | null {
  const written = spaced(text ?? '');
  if (!written) return null;
  const match = COUNT_AND_UNIT.exec(fold(written));
  const unit = match ? UNIT_WORDS[match[2]] : undefined;
  if (match && unit) return { kind: 'count', count: Number(match[1]), unit };
  if (BARE_COUNT.test(written)) return { kind: 'bare', count: written };
  return { kind: 'text', text: written };
}

// The course's length said inside other wording (« pendant 3 mois », « for 7 days »): a whole count only.
const COURSE_MARKER =
  /(?:^|\s)(?:pendant|for|durante|during)\s+(?:les\s+|the\s+|los\s+|las\s+)?(\d{1,4})(?![.,]\d)\s*([a-z]{1,10})\b/;

// The same candidates and rhythms as the server's TreatmentDurations.courseLengths.
const ANY_COUNT = /(\d{1,4})\s*([a-z]{1,10})\b/g;
// The slash stands alone: « 2 jours / semaine » has no word boundary after it.
// « 2 jours par semaine », "3 days per week": a frequency of the count, not a length.
const FREQUENCY_AFTER = /^\s*(?:\/|(?:par|per|a|por|x)\b)/;
// "every week" after a count: a frequency of the count only when that period is longer than its unit.
const RECURRENCE_AFTER = /^\s*(?:each|every|chaque|cada)\s+(?:la\s+|le\s+|the\s+)?([a-z]{1,10})\b/;
const INTERVAL_BEFORE = /(?:\bevery|\beach|\btoutes les|\btous les|\bcada|\bq)\s*$/;
// A later phase or a recurring course (« répéter », « renouveler », « cure »): as the server's CONTINUATION.
// A course that goes on past its first length: what comes next, a repeat, an alternation, or treatment
// said to continue (« continuer au long cours », "ongoing", « de por vida »).
const CONTINUATION =
  /\b(?:puis|ensuite|(?:apres|after|despues)(?!\s+(?:(?:the|a|an|les|le|la|un|une|los|las|una|de|del|each|every|chaque|cada)\s+){0,3}(?:repas|meals?|food|eating|manger|comidas?|alimentos?|comer|desayuno|breakfast|lunch|dinner|supper|petit dejeuner|dejeuner|diner|cena|almuerzo|tetee?s?|feeds?|feeding)\b)|then|followed|thereafter|afterwards?|subsequently|par la suite|posteriormente|a continuacion|luego|seguido|repeter|repeat|repeated|renouveler|renouvelable|renew|renewable|repetir|renovar|cycles?|ciclos?|cures?|altern\w*|sur (?:deux|trois|quatre|\d+)|uno? de cada|de cada (?:dos|tres|\d+)|(?:continu|poursui)\w*(?!\s+(?:pendant|for|durante|during)\s+\d)|long cours|a vie|for life|de por vida|lifelong|indefini\w*|chroni\w*|cronic\w*|ongoing|maintenance|entretien|mantenimiento|long[- ]term|largo plazo|until further notice|nouvel ordre|nuevo aviso|permanent\w*|sine die|stop|stopping|discontinue|discontinued|cease|arreter|arret|stopper|cesser|suspendre|detener|parar|suspender|interrumpir)\b/;

// The whole course said to stop, at the end of a clause (« puis arrêter. », "stop thereafter", « luego suspender
// el tratamiento »): no later phase, so its words are set aside before looking for one. "then stop the morning
// dose" stops part of it, and is not set aside. As the server's CESSATION.
const CESSATION =
  /\b(?:(?:then|puis|ensuite|and|et|y|afterwards?|thereafter|luego|despues|a continuacion|posteriormente|par la suite)\s+)?(?:stop|stopping|discontinue|discontinued|cease|arreter|arret|stopper|cesser|suspendre|detener|parar|suspender|interrumpir)\b(?:\s+(?:the\s+|le\s+|el\s+)?(?:treatment|traitement|tratamiento|medication|medicament|medicamento))?(?:\s+(?:thereafter|afterwards?|ensuite|par la suite|despues|luego|posteriormente))?(?=\s*(?:[.,;:!?)]|$))|\b(?:stop|stopping|discontinue|discontinued|cease|arreter|stopper|cesser|suspendre|detener|parar|suspender|interrumpir)\b(?:\s+(?:sooner|earlier|early|plus tot|antes))?\s+(?:if|si|en cas|en caso|in case|when|quand|lorsque|cuando|as soon as|des que)\b(?:(?!\b(?:otherwise|else|sinon|autrement|de lo contrario|si no|sino|then|puis|ensuite|luego|despues)\b)[^.,;()])*/g;

// An interval without a count (« tous les mois », « every month ») or in one word (« mensuel », « monthly »).
const UNIT_INTERVAL =
  /\b(?:tous les|toutes les|chaque|every|each|cada|todos los|todas las)\s+([a-z]{1,10})\b/g;
// A rate per period anywhere (« par mois », « per month », « /semaine »), as the server's PER_PERIOD.
const PER_PERIOD =
  /(?:\b(?:par|per|por|al|a)\s+(?:la\s+|le\s+|el\s+|the\s+)?|\/\s*)([a-z]{1,10})\b/g;
// What follows a recurrence word; a time of day or a meal there is a dosing time, not an interval.
const RECURRENCE =
  /\b(?:tous les|toutes les|chaque|every|each|cada|todos los|todas las)\s+(\S+)(?:\s+(\S+))?/g;
const DOSING_TIMES = new Set([
  'matin',
  'matins',
  'soir',
  'soirs',
  'midi',
  'nuit',
  'nuits',
  'repas',
  'morning',
  'mornings',
  'evening',
  'evenings',
  'night',
  'nights',
  'noon',
  'meal',
  'meals',
  'manana',
  'tarde',
  'noche',
  'noches',
  'comida',
  'comidas',
]);

/** A recurrence whose interval cannot be resolved (« toutes les deux semaines »): no end, as on the server. */
function unresolvedRecurrence(folded: string): boolean {
  for (const m of folded.matchAll(RECURRENCE)) {
    const first = m[1].replace(/[^a-z0-9]/g, '');
    const second = (m[2] ?? '').replace(/[^a-z0-9]/g, '');
    const resolved =
      isPeriod(first) ||
      DOSING_TIMES.has(first) ||
      (first === 'other' && isPeriod(second)) ||
      (/^\d{1,4}$/.test(first) && isPeriod(second)) ||
      /^\d{1,4}[a-z]{1,3}$/.test(first);
    if (!resolved) return true;
  }
  // A rate whose period we do not know (« une fois par saison »): no end either.
  for (const m of folded.matchAll(RATE_PERIOD)) {
    if (!isPeriod(m[1]) && !DOSING_TIMES.has(m[1])) return true;
  }
  return false;
}

// « N fois par X », « N times a/per X », « N vez(es) al/por X »: X must be a period we can measure.
const RATE_PERIOD =
  /\b(?:fois|times?|vez|veces)\s+(?:par|per|a|al|por|each|every)\s+(?:la\s+|le\s+|el\s+|the\s+)?([a-z]+)/g;
// Periods longer than a unit word names, in days (the server's PERIOD_WORDS).
const PERIOD_WORDS: Readonly<Record<string, number>> = {
  quinzaine: 14,
  quinzaines: 14,
  fortnight: 14,
  fortnights: 14,
  quincena: 15,
  quincenas: 15,
  bimestre: 60,
  bimestres: 60,
  trimestre: 90,
  trimestres: 90,
  quarter: 90,
  quarters: 90,
  semestre: 180,
  semestres: 180,
  semester: 180,
  semesters: 180,
};

/** A word naming a period: a unit word (hours included) or a longer period (« trimestre »). */
function isPeriod(word: string): boolean {
  return !!UNIT_WORDS[word] || word in PERIOD_WORDS;
}

/** The days a period word covers: a unit word or a longer period (« trimestre »); 0 otherwise. */
function periodDays(word: string): number {
  const unit = UNIT_WORDS[word];
  return unit ? (UNIT_DAYS[unit] ?? 0) : (PERIOD_WORDS[word] ?? 0);
}

const INTERVAL_WORDS: Readonly<Record<string, number>> = {
  daily: 1,
  quotidien: 1,
  quotidienne: 1,
  diario: 1,
  diaria: 1,
  weekly: 7,
  hebdomadaire: 7,
  semanal: 7,
  monthly: 30,
  mensuel: 30,
  mensuelle: 30,
  mensual: 30,
  yearly: 365,
  annual: 365,
  annuel: 365,
  annuelle: 365,
  anual: 365,
  // Longer or shorter periods said as one word (« trimestriel », "quarterly", « quincenal »).
  fortnightly: 14,
  biweekly: 14,
  quincenal: 15,
  quincenales: 15,
  bimensuel: 15,
  bimensuelle: 15,
  bimensuels: 15,
  bimensuelles: 15,
  bimensual: 15,
  bimensuales: 15,
  bimonthly: 60,
  bimestriel: 60,
  bimestrielle: 60,
  bimestriels: 60,
  bimestrielles: 60,
  bimestral: 60,
  bimestrales: 60,
  quarterly: 90,
  trimestriel: 90,
  trimestrielle: 90,
  trimestriels: 90,
  trimestrielles: 90,
  trimestral: 90,
  trimestrales: 90,
  semiannual: 180,
  semiannually: 180,
  biannual: 180,
  biannually: 180,
  semestriel: 180,
  semestrielle: 180,
  semestriels: 180,
  semestrielles: 180,
  semestral: 180,
  semestrales: 180,
  annually: 365,
};

/**
 * The longest dosing rhythm said without a count, in hours: « tous les jours », "daily", « par semaine ». It may
 * equal the course ("twice daily for 1 day"): a course is not repeated by its own dosing. As the server's
 * TreatmentDurations.longestRhythmHours.
 */
function longestRhythmHours(folded: string): number {
  let longest = 0;
  for (const m of folded.matchAll(UNIT_INTERVAL))
    longest = Math.max(longest, 24 * periodDays(m[1]));
  for (const m of folded.matchAll(PER_PERIOD)) longest = Math.max(longest, 24 * periodDays(m[1]));
  for (const w of folded.match(/[a-z]+/g) ?? []) {
    longest = Math.max(longest, 24 * (INTERVAL_WORDS[w] ?? 0));
  }
  return longest;
}

/**
 * The longest counted interval, in hours: "every 72 hours", « toutes les 4 semaines », "every other week". It must
 * be shorter than the course: as long or longer, it repeats the course. As the server's longestRepeatHours.
 */
function longestRepeatHours(folded: string): number {
  let longest = 0;
  // "every other day" is every two days, "every other week" every two weeks.
  for (const m of folded.matchAll(/\bevery other ([a-z]{1,10})\b/g)) {
    longest = Math.max(longest, 2 * (UNIT_WORDS[m[1]] === 'HOUR' ? 1 : 24 * periodDays(m[1])));
  }
  for (const m of folded.matchAll(ANY_COUNT)) {
    // Counted in hours: "every 72 hours" is three days, longer than a two-day course.
    const hours = UNIT_WORDS[m[2]] === 'HOUR' ? 1 : 24 * periodDays(m[2]);
    if (hours > 0 && INTERVAL_BEFORE.test(folded.slice(0, m.index ?? 0))) {
      longest = Math.max(longest, Number(m[1]) * hours);
    }
  }
  return longest;
}

/**
 * « 3 jours chaque semaine », "3 days every week": a frequency, since a week is longer than a day. "every day",
 * "every morning", "every other day" or "every 8 hours" after a course is its dosing, not a frequency of it.
 */
function frequencyOf(after: string, unit: DurationUnit): boolean {
  const m = RECURRENCE_AFTER.exec(after);
  return !!m && periodDays(m[1]) > (UNIT_DAYS[unit] ?? 0);
}

/** The hours a matched course length (« 5 jours ») lasts. */
function courseHours(length: RegExpMatchArray): number {
  return 24 * Number(length[1]) * (UNIT_DAYS[UNIT_WORDS[length[2]]] ?? 0);
}

/** Where the counts that read as a length start (not hours, not a frequency, not an interval). */
function courseLengths(folded: string): number[] {
  const starts: number[] = [];
  for (const m of folded.matchAll(ANY_COUNT)) {
    const unit = UNIT_WORDS[m[2]];
    const start = m.index ?? 0;
    const after = folded.slice(start + m[0].length);
    const rhythm =
      unit === 'HOUR' ||
      FREQUENCY_AFTER.test(after) ||
      (!!unit && frequencyOf(after, unit)) ||
      INTERVAL_BEFORE.test(folded.slice(0, start));
    if (unit && !rhythm) starts.push(start);
  }
  return starts;
}

/**
 * How many days a course written as `text` lasts, for its end; null when nothing gives a length (never a guess).
 * The same two steps as the server's TreatmentDurations.courseDays, so the chart and the server end a course on
 * the same day: a plain count and unit, else an explicit course length in the wording (« pendant 3 mois »).
 * Other wording around a count (« 5 jours puis réévaluer ») gives no end (QA R96-N5). Hours set no end.
 */
export function courseDays(text: string | null | undefined): number | null {
  const parsed = parseTreatmentDuration(text);
  let count: number | null = null;
  let unit: DurationUnit | undefined;
  if (parsed?.kind === 'count') {
    count = parsed.count;
    unit = parsed.unit;
  } else if (parsed?.kind === 'text') {
    // One explicit length and nothing that could be another phase (a taper, « puis 7 jours », a second length).
    const folded = fold(parsed.text);
    const lengths = [...folded.matchAll(new RegExp(COURSE_MARKER.source, 'g'))].filter(
      (m) => UNIT_WORDS[m[2]],
    );
    // The marked length must itself be that one length (« for 2 days per week over 6 weeks » marks a frequency).
    const counts = courseLengths(folded);
    const markedAt =
      lengths.length === 1 ? (lengths[0].index ?? 0) + lengths[0][0].indexOf(lengths[0][1]) : -1;
    if (
      lengths.length === 1 &&
      counts.length === 1 &&
      counts[0] === markedAt &&
      !CONTINUATION.test(folded.replace(CESSATION, ' ')) &&
      !unresolvedRecurrence(folded) &&
      // An interval at least as long as the course repeats it (« pendant 5 jours, toutes les 4 semaines »).
      longestRhythmHours(folded) <= courseHours(lengths[0]) &&
      longestRepeatHours(folded) < courseHours(lengths[0])
    ) {
      count = Number(lengths[0][1]);
      unit = UNIT_WORDS[lengths[0][2]];
    }
  }
  if (count === null || !unit || count <= 0) return null;
  const perUnit = UNIT_DAYS[unit];
  return perUnit === null ? null : count * perUnit;
}

/** A duration written as a bare count (« 3 »): which unit was meant is not said. */
export function isUnitlessDuration(text: string | null | undefined): boolean {
  return parseTreatmentDuration(text)?.kind === 'bare';
}

/**
 * The text the prescribing form stores for a count and unit: English words every server reading takes
 * (MedicationCourseStatus, PrescribedQuantityEstimate, the refill reminder, the CDS rules), « 1 day », « 3 days ».
 */
export function composeTreatmentDuration(count: number, unit: DurationUnit): string {
  const word = { HOUR: 'hour', DAY: 'day', WEEK: 'week', MONTH: 'month', YEAR: 'year' }[unit];
  return `${count} ${word}${count === 1 ? '' : 's'}`;
}

/** The duration as the reader reads it, in the translate service's language; '' for none. */
export function formatTreatmentDuration(
  text: string | null | undefined,
  translate: Pick<TranslateService, 'instant' | 'currentLang'>,
): string {
  const parsed = parseTreatmentDuration(text);
  if (!parsed) return '';
  if (parsed.kind === 'text') return parsed.text;
  if (parsed.kind === 'bare') {
    return translate.instant('TREATMENT_DURATION.UNIT_MISSING', { value: parsed.count });
  }
  const keys = UNIT_KEYS[parsed.unit];
  const singular = isSingular(parsed.count, translate.currentLang || currentLocale());
  return translate.instant(singular ? keys.one : keys.other, { count: parsed.count });
}

/**
 * `{{ rx.duration | treatmentDuration }}`: the duration with its unit in the reader's language.
 */
@Pipe({ name: 'treatmentDuration', standalone: true, pure: false })
export class TreatmentDurationPipe implements PipeTransform, OnDestroy {
  private readonly translate = inject(TranslateService);
  private readonly cdr = inject(ChangeDetectorRef, { optional: true });
  private readonly langSub: Subscription;

  constructor() {
    this.langSub = this.translate.onLangChange.subscribe(() => this.cdr?.markForCheck());
  }

  transform(text: string | null | undefined): string {
    return formatTreatmentDuration(text, this.translate);
  }

  ngOnDestroy(): void {
    this.langSub.unsubscribe();
  }
}
