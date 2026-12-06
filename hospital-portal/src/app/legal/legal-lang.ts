import { explicitLangChoice } from '../shared/i18n/app-locale';

/** The public legal pages exist in French (the reference text) and English. */
export type LegalLang = 'fr' | 'en';

/**
 * The language a legal page opens in.
 *
 * QA D5008 (r82): the portal's language decides first; a user who chose English
 * read the whole policy in French because the browser's language is French.
 * Spanish reads the English text (Spanish is not required).
 *
 * QA D6400 (r94): without a choice made in the portal, French is the default (the
 * reference version, and the portal's own default); only an English browser opens
 * the English text.
 */
export function initialLegalLang(
  choice: string | null = explicitLangChoice(),
  browserLang: string = typeof navigator === 'undefined' ? '' : navigator.language || '',
): LegalLang {
  if (choice === 'fr') return 'fr';
  if (choice === 'en' || choice === 'es') return 'en';
  return browserLang.toLowerCase().startsWith('en') ? 'en' : 'fr';
}
