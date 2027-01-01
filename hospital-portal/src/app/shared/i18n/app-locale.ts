import type { TranslateService } from '@ngx-translate/core';
import type { ConfirmService } from '../confirm-dialog/confirm.service';

/**
 * The one place the UI language and the Intl/Angular locale are decided.
 *
 * ngx-translate owns the *strings*; Angular's `LOCALE_ID` and the `Intl` APIs
 * own dates, times, numbers and currency. Until now only the first was set —
 * `defaultLanguage: 'fr'` — while the second was left at Angular's built-in
 * `en-US`, so 304 `| date` pipes and 40 `| number` pipes rendered
 * "Sep 13, 2026" and "1,234.5" on an otherwise French screen.
 *
 * The language is read from storage ONCE and cached: `LOCALE_ID` is fixed at
 * bootstrap anyway, so a language change reloads the page (see
 * {@link switchLanguage}), and nothing else can change the value mid-session.
 */
export const DEFAULT_LANG = 'fr';
export const SUPPORTED_LANGS = ['fr', 'en', 'es'] as const;
export type SupportedLang = (typeof SUPPORTED_LANGS)[number];

const STORAGE_KEY = 'lang';

/** BCP-47 tags for `Intl` and `LOCALE_ID`. French is the Burkina Faso register. */
const BCP47: Record<SupportedLang, string> = { fr: 'fr-FR', en: 'en-US', es: 'es-ES' };

let cached: SupportedLang | undefined;

export function isSupportedLang(value: unknown): value is SupportedLang {
  return typeof value === 'string' && (SUPPORTED_LANGS as readonly string[]).includes(value);
}

function readStored(): SupportedLang {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    return isSupportedLang(raw) ? raw : DEFAULT_LANG;
  } catch {
    return DEFAULT_LANG;
  }
}

/** The language the user picked in this browser, or null when none is stored (or storage throws). */
export function explicitLangChoice(): SupportedLang | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    return isSupportedLang(raw) ? raw : null;
  } catch {
    return null;
  }
}

/** The persisted choice, or the French default when none is stored or storage throws. */
export function storedLang(): SupportedLang {
  cached ??= readStored();
  return cached;
}

/** Locale for a given language code; unknown codes fall back to the default. */
export function localeFor(lang: string | null | undefined): string {
  return BCP47[isSupportedLang(lang) ? lang : DEFAULT_LANG];
}

/** BCP-47 locale for the active language, for `Intl.*` and `toLocale*` calls. */
export function currentLocale(): string {
  return localeFor(storedLang());
}

/**
 * QA r129 B-02: French writes the first day of a month "1er" ("1er janv. 2027", "vendredi
 * 1er janvier"), and only the first; `Intl` and Angular's `formatDate` write "1". THE one place
 * that adds it: the `dateTime` and `dayMonth` pipes and every `Intl` date with a spelled month go
 * through here (scripts/lib/display-dates.test.mjs fails on one that does not). English and
 * Spanish are returned as they came.
 */
export function frenchFirst(text: string, locale: string = currentLocale()): string {
  return /^fr(?:-|$)/i.test(locale) ? text.replace(/\b1(?=[ \u00a0]\p{L})/u, '1er') : text;
}

/**
 * THE hour-and-minute options of a clock time: "08:30" in French and Spanish, "8:30 AM" in English
 * (QA D348). `hour: 'numeric'` alone printed « 2:04 » on a French screen (QA Low 2026-12-16, the
 * results panel); scripts/lib/clock-time-format.test.mjs keeps every formatter on this rule.
 * Pass the result through `inHospitalZone(...)` for an instant.
 */
export function clockTimeOptions(locale: string = currentLocale()): Intl.DateTimeFormatOptions {
  // English keeps its 12-hour "8:30 AM"; French and Spanish read "08:30" on a 24-hour clock.
  return locale.startsWith('en')
    ? { hour: 'numeric', minute: '2-digit', hour12: true }
    : { hour: '2-digit', minute: '2-digit', hour12: false };
}

/**
 * A wall-clock "HH:mm[:ss]" time in the active locale: "08:30" in French and
 * Spanish, "8:30 AM" in English (QA D348). Unparseable input is returned as is.
 */
export function formatClockTime(time: string, locale: string = currentLocale()): string {
  const [h, m] = time.split(':').map(Number);
  if (!Number.isFinite(h) || !Number.isFinite(m)) return time;
  return new Date(2000, 0, 1, h, m).toLocaleTimeString(locale, clockTimeOptions(locale));
}

/**
 * A number with exactly `digits` decimals in the active locale's
 * notation: 1.235 reads "1,235" in French and Spanish, "1.235" in English
 * (QA D434, the QC chart labels used toFixed and always printed a dot).
 */
export function formatDecimal(
  value: number,
  digits: number,
  locale: string = currentLocale(),
): string {
  return value.toLocaleString(locale, {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
    useGrouping: false,
  });
}

/**
 * Decimal numbers inside a display string written with the locale's
 * separator: "37.9" reads "37,9" in French and Spanish (QA D344). Only a dot
 * between two digits is touched, so "mg/dL", dates and ids are left alone.
 */
export function localizeDecimals(text: string, locale: string = currentLocale()): string {
  const separator = (1.5).toLocaleString(locale).charAt(1);
  return separator === '.' ? text : text.replaceAll(/(\d)\.(\d)/g, `$1${separator}$2`);
}

/** A number as typed: an optional comparator, a sign, digits, an optional decimal part. */
const TYPED_NUMBER = /^([<>≤≥]=?\s*)?(-?\d+)(?:[.,](\d+))?$/;

/**
 * QA D1002 / D1106 / D1115 / D1116: THE formatter for a measured value a
 * person reads — a lab value, a reference range, a vital, a growth
 * measurement. Every template goes through it (`| labValue`, `| labRange`,
 * `| localeNumber`, `| measure`), and `scripts/lib/lab-locale-format.test.mjs`
 * fails on a decimal interpolated any other way.
 *
 * A number keeps exactly the precision it was entered with ("0.32" reads
 * "0,32" in French, "0.320" keeps three decimals: a lab value is never
 * rounded for display), and its comparator ("< 0.5" reads "< 0,5"). Text
 * that is not one number ("Positif", "1/64", "3.5 - 5") keeps its words and
 * only takes the reader's decimal separator.
 */
export function formatLabNumber(
  value: string | number | null | undefined,
  locale: string = currentLocale(),
): string {
  if (value === null || value === undefined) return '';
  const raw = String(value).trim();
  const m = TYPED_NUMBER.exec(raw);
  if (!m) return localizeDecimals(raw, locale);
  const [, comparator = '', whole, fraction = ''] = m;
  const formatted = new Intl.NumberFormat(locale, {
    minimumFractionDigits: fraction.length,
    maximumFractionDigits: fraction.length,
  }).format(Number(`${whole}.${fraction || '0'}`));
  return `${comparator}${formatted}`;
}

/**
 * A reference range as the reader writes it: "12 - 15.5 g/dL" reads
 * "12 – 15,5 g/dL" in French (the locale's separator, an en dash between
 * the two limits, QA D1106). Empty for null.
 */
export function formatLabRange(
  range: string | null | undefined,
  locale: string = currentLocale(),
): string {
  if (range === null || range === undefined) return '';
  return localizeDecimals(range.trim(), locale).replaceAll(/(\d)\s*[-–]\s*(\d)/g, '$1 – $2');
}

/**
 * QA D811 / D1115: a measurement followed by its unit ("37,5 °C", "7 000 g"),
 * at most `maxFractionDigits` decimals, and a bare "—" when nothing was
 * measured, never a dash with a unit.
 */
export function formatMeasure(
  value: number | null | undefined,
  unit: string,
  maxFractionDigits = 1,
  locale: string = currentLocale(),
): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  const number = new Intl.NumberFormat(locale, { maximumFractionDigits: maxFractionDigits }).format(
    value,
  );
  if (unit === '%' && locale.startsWith('en')) return `${number}%`;
  // A rate per unit reads "72/min" in every language, never "72 /min".
  return unit.startsWith('/') ? `${number}${unit}` : `${number} ${unit}`;
}

/** Specs that set `localStorage.lang` between cases must drop the cache. */
export function resetStoredLangForTests(): void {
  cached = undefined;
}

/**
 * Persist a language choice and mark the document. Returns true only when the
 * choice is durably stored AND differs from the previous one — the callers
 * reload on true so the `LOCALE_ID`-bound pipes follow. When storage refuses
 * the write (privacy modes), the language is kept for the session in memory
 * and NO reload is asked for: reloading would read the old value back and
 * snap the UI to French on every attempt.
 */
export function applyLanguage(lang: SupportedLang): boolean {
  if (storedLang() === lang) return false;
  let persisted = true;
  try {
    localStorage.setItem(STORAGE_KEY, lang);
  } catch {
    persisted = false;
  }
  cached = lang;
  document.documentElement.lang = lang;
  return persisted;
}

/** Only explicitly read-only views omit the possible-unsaved-changes warning. */
export function languageReloadTitleKey(doc: Document | null): string {
  const warning = 'COMMON.LANGUAGE_RELOAD_CONFIRM';
  const view = doc?.querySelector('[data-language-reload-readonly]');
  if (!doc || !view) return warning;
  const editors =
    'input:not([type="hidden"]):not([type="button"]):not([type="submit"]):not([type="reset"]):not(:disabled):not([readonly]), textarea:not(:disabled):not([readonly]), select:not(:disabled), [contenteditable]:not([contenteditable="false"])';
  const contexts = [view, ...doc.querySelectorAll('[role="dialog"], .modal-backdrop')];
  return contexts.some((context) => context.matches(editors) || context.querySelector(editors))
    ? warning
    : 'COMMON.LANGUAGE_RELOAD_READONLY_CONFIRM';
}

/**
 * The single language-switch sequence, shared by the shell menu and Settings.
 * Reloading discards unsaved forms, so the user is asked first; a refusal
 * leaves everything as it was.
 */
export async function switchLanguage(
  lang: string,
  translate: TranslateService,
  confirmService: ConfirmService,
): Promise<boolean> {
  if (!isSupportedLang(lang) || lang === storedLang()) return false;
  // QA D1229: the in-app confirmation, in the reader's language, never the browser's.
  if (!(await confirmService.ask({ titleKey: languageReloadTitleKey(document), tone: 'primary' })))
    return false;
  translate.use(lang);
  if (applyLanguage(lang)) window.location.reload();
  return true;
}

/**
 * QA D621: an amount in francs CFA, read the same way in every language:
 * "4 000 F CFA" in French, "4,000 F CFA" in English, "4.000 F CFA" in Spanish.
 * `Intl`'s own XOF currency printed "XOF" in Spanish and "F CFA4,000" in
 * English. Another currency keeps `Intl`'s formatting.
 */
export function formatCfa(
  amount: number | null | undefined,
  currency: string | null | undefined = 'XOF',
  locale: string = currentLocale(),
): string {
  const value = Number(amount ?? 0);
  const code = (currency || 'XOF').toUpperCase();
  // QA r65 D2501: XAF is the Central African CFA franc: the same « F CFA »
  // (Intl printed "FCFA 4,000" in English and "XAF" in Spanish).
  if (code !== 'XOF' && code !== 'XAF') {
    return new Intl.NumberFormat(locale, {
      style: 'currency',
      currency: code,
      maximumFractionDigits: 0,
    }).format(value);
  }
  // QA D1008: Spanish groups only from five digits by default ("8225" next to
  // "19.875"); an explicit true means "always" (ECMA-402 NumberFormat v3).
  // QA D2734 / D4235 (round 81): French groups thousands with a NARROW
  // no-break space (U+202F), which all but disappears in bold: « 17 500 » read
  // « 17500 ». The amount keeps a full no-break space (U+00A0) instead.
  const digits = new Intl.NumberFormat(locale, {
    maximumFractionDigits: 0,
    useGrouping: true,
  })
    .format(value)
    .replaceAll('\u202f', '\u00a0')
    // QA D4231 (r81): a negative amount takes the minus sign (U+2212) the totals use, never a hyphen.
    .replace(/^-/, '\u2212');
  return `${digits}\u00a0F\u00a0CFA`;
}

/**
 * QA D4237 (r81): a file size in the reader's units: « 0,3 Ko », « 3,4 Mo », « 512 o » in French (« 0,3 KB » was
 * English inside the French screen), « 0.3 KB » in English, « 0,3 KB » in Spanish. Below 1 024 bytes the bytes,
 * below 1 Mo one decimal under 10 Ko and none above, then megabytes with one decimal.
 */
export function formatFileSize(bytes: number, locale: string = currentLocale()): string {
  const french = locale.toLowerCase().startsWith('fr');
  const units = french ? ['o', 'Ko', 'Mo'] : ['B', 'KB', 'MB'];
  const number = (value: number, digits: number) =>
    new Intl.NumberFormat(locale, { maximumFractionDigits: digits }).format(value);
  if (bytes < 1024) return `${number(bytes, 0)}\u00a0${units[0]}`;
  if (bytes < 1024 * 1024) {
    const kb = bytes / 1024;
    return `${number(kb, kb < 10 ? 1 : 0)}\u00a0${units[1]}`;
  }
  return `${number(bytes / (1024 * 1024), 1)}\u00a0${units[2]}`;
}
