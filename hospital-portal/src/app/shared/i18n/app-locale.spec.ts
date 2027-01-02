import {
  formatCfa,
  formatDecimal,
  formatFileSize,
  frenchFirst,
  languageReloadTitleKey,
} from './app-locale';

/** QA r129 B-02: « 1 janv. 2027 » on the insurer pages, « vendredi 1 janvier » on the dashboards. */
describe('frenchFirst (QA r129 B-02)', () => {
  const first = new Date(2027, 0, 1, 12);
  const spelled = (day: Date, locale: string, options: Intl.DateTimeFormatOptions) =>
    new Intl.DateTimeFormat(locale, options).format(day);

  it('writes the first of a month "1er" in French, in every spelled shape', () => {
    expect(frenchFirst(spelled(first, 'fr-BF', { dateStyle: 'medium' }), 'fr-BF')).toBe(
      '1er janv. 2027',
    );
    expect(frenchFirst(spelled(first, 'fr', { dateStyle: 'long' }), 'fr')).toBe('1er janvier 2027');
    expect(frenchFirst(spelled(first, 'fr', { day: 'numeric', month: 'short' }), 'fr')).toBe(
      '1er janv.',
    );
    expect(
      frenchFirst(
        spelled(first, 'fr-FR', {
          weekday: 'long',
          day: 'numeric',
          month: 'long',
          year: 'numeric',
        }),
        'fr-FR',
      ),
    ).toBe('vendredi 1er janvier 2027');
  });

  it('touches the first only: not the 11th, the 21st, the 31st, a year or a time', () => {
    for (const day of [11, 21, 31]) {
      const text = spelled(new Date(2027, 0, day, 12), 'fr', { dateStyle: 'medium' });
      expect(frenchFirst(text, 'fr')).toBe(text);
    }
    expect(frenchFirst('2 janv. 2021, 01:01', 'fr')).toBe('2 janv. 2021, 01:01');
    expect(frenchFirst('janvier 2027', 'fr')).toBe('janvier 2027');
    expect(frenchFirst('01/01/2027', 'fr')).toBe('01/01/2027');
    expect(frenchFirst('1er janv. 2027', 'fr')).toBe('1er janv. 2027');
  });

  it('leaves English and Spanish as they came', () => {
    for (const locale of ['en-US', 'es-ES']) {
      const text = spelled(first, locale, { dateStyle: 'medium' });
      expect(frenchFirst(text, locale)).toBe(text);
    }
    expect(frenchFirst('1 ene 2027', 'es')).toBe('1 ene 2027');
  });
});

/** QA D434: the QC chart labels used toFixed and printed "1.235" in French. */
describe('formatDecimal (QA D434)', () => {
  it('writes the decimals with the locale separator', () => {
    expect(formatDecimal(1.2345, 3, 'fr-FR')).toBe('1,235');
    expect(formatDecimal(1.2345, 3, 'es-ES')).toBe('1,235');
    expect(formatDecimal(1.2345, 3, 'en-US')).toBe('1.235');
  });

  it('keeps the requested precision and no grouping', () => {
    expect(formatDecimal(12345.5, 1, 'fr-FR')).toBe('12345,5');
    expect(formatDecimal(2, 2, 'en-US')).toBe('2.00');
  });
});

/** QA D621: "XOF" in Spanish and "F CFA4,000" in English; French read "4 000 F CFA". */
describe('formatCfa (QA D621)', () => {
  const plain = (s: string) => s.replace(/[\u00a0\u202f]/g, ' ');

  it('reads "F CFA" after the amount in every language', () => {
    expect(plain(formatCfa(4000, 'XOF', 'fr-FR'))).toBe('4 000 F CFA');
    expect(plain(formatCfa(4000, 'XOF', 'en-US'))).toBe('4,000 F CFA');
    // QA D1008: four digits are grouped in Spanish too, like five.
    expect(plain(formatCfa(4000, 'XOF', 'es-ES'))).toBe('4.000 F CFA');
    expect(plain(formatCfa(8225, 'XOF', 'es-ES'))).toBe('8.225 F CFA');
    expect(plain(formatCfa(19875, 'XOF', 'es-ES'))).toBe('19.875 F CFA');
    for (const locale of ['fr-FR', 'en-US', 'es-ES']) {
      expect(formatCfa(4000, 'XOF', locale)).not.toContain('XOF');
    }
  });

  it('treats a missing currency as francs CFA and a missing amount as zero', () => {
    expect(plain(formatCfa(null, null, 'en-US'))).toBe('0 F CFA');
    expect(plain(formatCfa(1500, undefined, 'en-US'))).toBe('1,500 F CFA');
  });

  it('QA D4231 (r81): a negative amount takes the minus sign, never a hyphen, in every language', () => {
    for (const locale of ['fr-FR', 'en-US', 'es-ES']) {
      const text = formatCfa(-200, 'XOF', locale);
      expect(text.startsWith('−')).withContext(locale).toBeTrue();
      expect(text).not.toContain('-');
    }
    expect(plain(formatCfa(-3300, 'XOF', 'fr-FR'))).toBe('−3 300 F CFA');
  });

  it('leaves another currency to Intl', () => {
    expect(formatCfa(10, 'EUR', 'en-US')).toContain('€');
  });

  // QA D1008 (was pinned by #970 until fixed): es-ES groups from five digits
  // by default (minimumGroupingDigits 2), so a 4-digit amount read "4000 F
  // CFA" while French read "4 000 F CFA". #973 passes useGrouping (always);
  // the pinned expectation (formatCfa equals Intl's default) is inverted here
  // in the combined branch, as docs/qa/regression-guards.md requires of the
  // fix: four digits are grouped like five, whatever the browser's default.
  it('D1008 (fixed): formatCfa groups a 4-digit Spanish amount like a 5-digit one', () => {
    expect(plain(formatCfa(4000, 'XOF', 'es-ES'))).toMatch(/^4[.\s]000 F CFA$/);
    expect(plain(formatCfa(1500, 'XOF', 'es-ES'))).toMatch(/^1[.\s]500 F CFA$/);
    expect(plain(formatCfa(15000, 'XOF', 'es-ES'))).toMatch(/^15[.\s]000 F CFA$/);
  });
});

/** QA r65 D2501: a hospital may bill in the Central African CFA franc, which reads « F CFA » too. */
describe('formatCfa — the Central African CFA franc (QA r65 D2501)', () => {
  const plain = (s: string) => s.replace(/[\u00a0\u202f]/g, ' ');

  it('reads "F CFA" for XAF exactly as for XOF, in every language', () => {
    for (const locale of ['fr-FR', 'en-US', 'es-ES']) {
      expect(formatCfa(4000, 'XAF', locale)).toBe(formatCfa(4000, 'XOF', locale));
      expect(formatCfa(4000, 'xaf', locale)).not.toContain('XAF');
    }
    expect(plain(formatCfa(4000, 'XAF', 'fr-FR'))).toBe('4 000 F CFA');
  });

  it('another currency still takes its own symbol', () => {
    expect(formatCfa(4000, 'EUR', 'fr-FR')).toContain('€');
  });
});

/** QA D2734 / D4235 (round 81): the thousands separator is wide enough to be seen in bold. */
describe('formatCfa — the thousands separator (QA D2734)', () => {
  it('never uses the narrow no-break space, and never a breakable one', () => {
    for (const locale of ['fr-FR', 'en-US', 'es-ES']) {
      for (const amount of [17500, 639401, 1234567]) {
        const text = formatCfa(amount, 'XOF', locale);
        expect(text).withContext(`${locale} ${amount}`).not.toContain('\u202f');
        expect(text).withContext(`${locale} ${amount}`).not.toContain(' ');
      }
    }
    expect(formatCfa(17500, 'XOF', 'fr-FR')).toBe('17\u00a0500\u00a0F\u00a0CFA');
  });
});

/** QA D4237 (r81): « 0,3 KB » was English inside the French screen. */
describe('formatFileSize (QA D4237)', () => {
  const plain = (s: string) => s.replace(/[\u00a0\u202f]/g, ' ');

  it('writes the units of the reader language', () => {
    expect(plain(formatFileSize(307, 'fr-FR'))).toBe('307 o');
    expect(plain(formatFileSize((300 * 1024) / 1000, 'fr-FR'))).toBe('307 o');
    expect(plain(formatFileSize(1536, 'fr-FR'))).toBe('1,5 Ko');
    expect(plain(formatFileSize(48_211, 'fr-FR'))).toBe('47 Ko');
    expect(plain(formatFileSize(3_600_000, 'fr-FR'))).toBe('3,4 Mo');
    expect(plain(formatFileSize(1536, 'en-US'))).toBe('1.5 KB');
    expect(plain(formatFileSize(3_600_000, 'es-ES'))).toBe('3,4 MB');
    for (const locale of ['fr-FR', 'fr']) {
      expect(formatFileSize(51_200, locale)).not.toContain('KB');
    }
  });
});

describe('language reload warning (D6432)', () => {
  const warning = 'COMMON.LANGUAGE_RELOAD_CONFIRM';
  const readonly = 'COMMON.LANGUAGE_RELOAD_READONLY_CONFIRM';
  const title = (html: string) => {
    const doc = document.implementation.createHTMLDocument();
    doc.body.innerHTML = html;
    return languageReloadTitleKey(doc);
  };
  it('requires explicit read-only opt-in and ignores shell controls outside that view', () => {
    expect(languageReloadTitleKey(null)).toBe(warning);
    expect(title('<main><h1>Dashboard</h1></main>')).toBe(warning);
    expect(
      title(
        '<select><option>FR</option></select><main data-language-reload-readonly><h1>Dashboard</h1></main>',
      ),
    ).toBe(readonly);
  });
  it('retains the warning for every enabled editor and editing dialogs outside the view', () => {
    for (const editor of [
      '<input>',
      '<textarea></textarea>',
      '<select></select>',
      '<p contenteditable></p>',
    ]) {
      expect(title(`<main data-language-reload-readonly>${editor}</main>`))
        .withContext(editor)
        .toBe(warning);
      expect(title(`<main data-language-reload-readonly></main><div role="dialog">${editor}</div>`))
        .withContext(editor)
        .toBe(warning);
    }
  });
  it('does not mistake disabled/read-only fields or action buttons for unsaved editors', () => {
    expect(
      title(
        '<main data-language-reload-readonly><input readonly><textarea disabled></textarea><select disabled></select><input type="button"><input type="hidden"><p contenteditable="false"></p></main>',
      ),
    ).toBe(readonly);
  });
});
