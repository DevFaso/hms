import { TestBed } from '@angular/core/testing';
import {
  provideTranslateParser,
  provideTranslateService,
  TranslateService,
} from '@ngx-translate/core';
import fr from '../../../assets/i18n/fr.json';
import { useTestLanguage } from '../../testing/test-language';
import { FrenchPhrasePipe } from '../pipes/french-phrase.pipe';
import { FrenchTranslateParser } from './french-translate-parser';

describe('French name grammar at interpolation', () => {
  let restore: () => void;
  beforeEach(() => {
    restore = useTestLanguage('fr');
  });
  afterEach(() => restore());

  it('uses one pipe for personal names, articles and place prefixes', () => {
    const pipe = new FrenchPhrasePipe();
    for (const [name, preposition, expected] of [
      ['Issa', 'de', 'd’Issa'],
      ['Aminata', 'de', 'd’Aminata'],
      ['Élodie', 'de', 'd’Élodie'],
      ['Boureima', 'de', 'de Boureima'],
      ['Laetitia', 'de', 'de Laetitia'],
      ['Legrand', 'de', 'de Legrand'],
      ['Le Goff', 'de', 'de Le Goff'],
      ['La Fontaine', 'de', 'de La Fontaine'],
      ['Henri', 'de', 'd’Henri'],
      ['Hassan', 'de', 'de Hassan'],
      ['Yacouba', 'de', 'de Yacouba'],
      ['Yves', 'de', 'd’Yves'],
    ] as const)
      expect(pipe.transform(name, preposition)).withContext(name).toBe(expected);
    for (const [name, preposition, expected] of [
      ['Centre Test B', 'à', 'au Centre Test B'],
      ['Centre Test B', 'de', 'du Centre Test B'],
      ['Centre Test B', 'auprès de', 'auprès du Centre Test B'],
      ['Hôpital Test', 'à', 'à l’Hôpital Test'],
      ['Clinique Test', 'de', 'de la Clinique Test'],
      ['Le Centre Test', 'de', 'du Centre Test'],
      ['Les Oliviers', 'à', 'aux Oliviers'],
      ['L’Unité Test', 'de', 'de l’Unité Test'],
      ['Unité Test', 'de', 'de l’Unité Test'],
    ] as const)
      expect(pipe.transform(name, preposition, true))
        .withContext(name)
        .toBe(expected);
  });

  it('formats repeated and nested parameters in one pass and leaves missing values intact', () => {
    const parser = new FrenchTranslateParser();
    expect(
      parser.interpolate('Dossier de {{person.name}} à {{hospital}} : {{person.name}}', {
        person: { name: 'Issa' },
        hospital: 'Centre Test B',
      }),
    ).toBe('Dossier d’Issa au Centre Test B : Issa');
    expect(
      parser.interpolate('Dossier de {{name}} à {{hospital}}', {
        name: 'Le Goff',
        hospital: 'Les Oliviers',
      }),
    ).toBe('Dossier de Le Goff aux Oliviers');
    expect(parser.interpolate('Dossier de {{name}}', { name: 'La Fontaine' })).toBe(
      'Dossier de La Fontaine',
    );
    expect(parser.interpolate('Dossier de {{missing}}', {})).toBe('Dossier de {{missing}}');
    expect(parser.interpolate('Dossier de {{name}}', { name: '{{other}}', other: 'Issa' })).toBe(
      'Dossier de {{other}}',
    );
    expect(
      parser.interpolate('Code de {{code}}, moins de {{years}} ans', { code: 'A7', years: 13 }),
    ).toBe('Code d’A7, moins de 13 ans');
  });

  it('is the parser used by translated templates', () => {
    TestBed.configureTestingModule({
      providers: [
        provideTranslateService({
          lang: 'fr',
          parser: provideTranslateParser(FrenchTranslateParser),
        }),
      ],
    });
    const translations = TestBed.inject(TranslateService);
    translations.setTranslation('fr', { RULE: 'Dossier de {{name}} auprès de {{hospital}}' });
    expect(translations.instant('RULE', { name: 'Issa', hospital: 'Centre Test B' })).toBe(
      'Dossier d’Issa auprès du Centre Test B',
    );
  });

  it('does not apply French grammar in English or Spanish', () => {
    for (const language of ['en', 'es'] as const) {
      restore();
      restore = useTestLanguage(language);
      expect(
        new FrenchTranslateParser().interpolate('de {{name}} à {{hospital}}', {
          name: 'Issa',
          hospital: 'Centre Test B',
        }),
      ).toBe('de Issa à Centre Test B');
    }
  });

  it('covers every existing de/à interpolation pattern in the French resource', () => {
    const parser = new FrenchTranslateParser();
    const guarded: string[] = [];
    function visit(object: object, prefix = '') {
      for (const [name, value] of Object.entries(object)) {
        const key = prefix ? `${prefix}.${name}` : name;
        if (value && typeof value === 'object') visit(value, key);
        else if (typeof value === 'string' && /(?<![\p{L}\p{N}_])(?:de |à )\{\{/u.test(value)) {
          guarded.push(key);
          const params = Object.fromEntries(
            [...value.matchAll(/{{\s?([^{}\s]+)\s?}}/g)].map((match) => [match[1], 'Issa']),
          );
          const text = parser.interpolate(value, params);
          expect(text)
            .withContext(key)
            .not.toMatch(/(?<![\p{L}\p{N}_])de Issa/u);
        }
      }
    }
    visit(fr);
    expect(guarded.length).toBeGreaterThan(100);
  });
});
