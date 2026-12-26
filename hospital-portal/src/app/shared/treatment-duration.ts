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

// The course's end comes only from an allowlist (review of #1711), as the server's TreatmentDurations: the whole
// text is "N unit" alone, or "for / pendant / durante N unit", then only when to take it (with meals, in the
// morning, at night, before food), then at most a whole-course stop ("then stop", « puis arrêter »). Anything else
// (a condition, "but", a second count, a frequency, a later phase, treatment said to go on) gives no end: the
// medicine stays active and its duration shows as written. Each step is one bounded alternation read where the
// last one stopped (sticky), so nothing backtracks across steps. Both tests read treatment-duration.cases.json.
// Without "for" a count ends only when a whole-course stop closes the text ("7 days with meals then stop").
const COURSE_HEAD =
  /(?:(for|pendant|durante|during)\s+(?:(?:the|les|los|las)\s+)?)?(\d{1,4})\s*([a-z]{1,10})\b/y;
// One dosing rhythm before a marked course ("every 8 hours for 7 days", « 3 fois par jour pendant 7 jours »,
// "twice daily for 7 days"): every N hours (group 1), or so many times a day. Nothing else may stand before the
// course ("every 2 days", "3 days per week", "quarterly" give no end). An interval must be shorter than the course;
// a times-a-day rhythm is a frequency and is not compared with it (#1711 Low: "twice daily for 1 day" ends).
const DOSING_RHYTHM = new RegExp(
  '(?:' +
    String.raw`(?:every|toutes les|tous les|cada)\s+(\d{1,4})\s*(?:h|hr|hrs|hours?|heures?|horas?)` +
    String.raw`|(?:(?:0?[1-9]|[1-9]\d|one|two|three|four|une|deux|trois|quatre|una|dos|tres|cuatro)\s+(?:times?|fois|veces|vez)` +
    String.raw`|once|twice|thrice)\s+(?:(?:a|per|par|al|por)\s+(?:day|jour|dia)|daily)` +
    String.raw`|daily|par jour|al dia|por dia` +
    String.raw`)\b(?:\s*[,;]\s*|\s+)`,
  'y',
);
// What may stand between two parts: a comma or a space, and "and" / « et » / « y ».
const SEP = String.raw`(?:\s*[,;]\s*|\s+)(?:(?:and|et|y)\s+)?`;
const MEAL = String.raw`(?:meals?|food|eating|breakfast|lunch|dinner|supper|repas|manger|petit dejeuner|dejeuner|diner|comidas?|alimentos?|comer|desayuno|almuerzo|cena)`;
// When to take it: with or before a meal, a time of day, at night. It says nothing of how long.
const WHEN_TO_TAKE = new RegExp(
  SEP +
    '(?:' +
    String.raw`(?:with|during|before|after|avec|pendant|avant|apres|au cours|con|durante|antes|despues)(?:\s+(?:de|del|des|du))?(?:\s+(?:a|an|the|each|every|les|le|la|chaque|las|los|el|cada))?\s+` +
    MEAL +
    String.raw`|(?:(?:in|during) the\s+)?(?:morning|evening)s?` +
    String.raw`|(?:at|before)\s+(?:night|bedtime)` +
    String.raw`|(?:each|every|chaque|cada)\s+(?:morning|evening|night|matin|soir|manana|tarde|noche)` +
    String.raw`|(?:le|au|du)\s+(?:matin|soir|coucher)|la nuit|matin|soir` +
    String.raw`|(?:por|en)\s+la\s+(?:manana|tarde|noche)|al acostarse` +
    String.raw`)\b`,
  'y',
);
// The whole course said to stop at its end: "then stop", « puis arrêter », « y luego suspender el tratamiento ».
const WHOLE_COURSE_STOP = new RegExp(
  SEP +
    String.raw`(?:(?:then|puis|ensuite|luego|despues|afterwards?)\s+)?` +
    String.raw`(?:stop|discontinue|cease|arreter|arret|stopper|cesser|suspendre|detener|parar|suspender|interrumpir)` +
    String.raw`(?:\s+(?:(?:the|le|el)\s+)?(?:treatment|traitement|tratamiento|medication|medicament|medicamento))?` +
    String.raw`(?:\s+(?:thereafter|afterwards?|ensuite|par la suite|despues|luego|posteriormente))?\b`,
  'y',
);
// Nothing after the last part but a full stop.
const END = /\s*[.!]?\s*$/y;

/** The course length of a text of the allowlisted shape, read part by part; null for any other text. */
function allowlistedCourse(folded: string): { count: number; unit: DurationUnit } | null {
  DOSING_RHYTHM.lastIndex = 0;
  const rhythm = DOSING_RHYTHM.exec(folded);
  // "every N hours" is an interval; "twice daily", « 3 fois par jour » is a frequency, no interval (#1711 Low).
  const intervalHours = rhythm && rhythm[1] !== undefined ? Number(rhythm[1]) : null;
  if (intervalHours !== null && intervalHours <= 0) return null;
  COURSE_HEAD.lastIndex = rhythm ? DOSING_RHYTHM.lastIndex : 0;
  const head = COURSE_HEAD.exec(folded);
  const unit = head ? UNIT_WORDS[head[3]] : undefined;
  if (!head || !unit) return null;
  const marked = head[1] !== undefined;
  const count = Number(head[2]);
  // A rhythm stands only before a marked course. An interval must be shorter than that course ("every 48 hours
  // for 2 days" gives no end); so many times a day is not compared with it ("twice daily for 1 day" ends).
  if (rhythm && !marked) return null;
  if (intervalHours !== null && intervalHours >= 24 * count * (UNIT_DAYS[unit] ?? 0)) return null;
  let at = COURSE_HEAD.lastIndex;
  const step = (pattern: RegExp): boolean => {
    pattern.lastIndex = at;
    const m = pattern.exec(folded);
    if (m) at = pattern.lastIndex;
    return !!m;
  };
  let more = true;
  while (more) more = step(WHEN_TO_TAKE);
  const stopped = step(WHOLE_COURSE_STOP);
  return (marked || stopped) && step(END) ? { count, unit } : null;
}

/**
 * How many days a course written as `text` lasts, for its end; null when nothing gives a length (never a guess).
 * The same reading as the server's TreatmentDurations.courseDays, so the chart and the server end a course on the
 * same day: a plain count and unit, else the allowlisted shape above. Anything else gives no end (QA R96-N5).
 * Hours set no end.
 */
export function courseDays(text: string | null | undefined): number | null {
  const parsed = parseTreatmentDuration(text);
  let course: { count: number; unit: DurationUnit } | null = null;
  if (parsed?.kind === 'count') course = { count: parsed.count, unit: parsed.unit };
  else if (parsed?.kind === 'text') course = allowlistedCourse(fold(parsed.text));
  if (!course || course.count <= 0) return null;
  const perUnit = UNIT_DAYS[course.unit];
  return perUnit === null ? null : course.count * perUnit;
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
  translate: Pick<TranslateService, 'instant' | 'getCurrentLang'>,
): string {
  const parsed = parseTreatmentDuration(text);
  if (!parsed) return '';
  if (parsed.kind === 'text') return parsed.text;
  if (parsed.kind === 'bare') {
    return translate.instant('TREATMENT_DURATION.UNIT_MISSING', { value: parsed.count });
  }
  const keys = UNIT_KEYS[parsed.unit];
  const singular = isSingular(parsed.count, translate.getCurrentLang() || currentLocale());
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
