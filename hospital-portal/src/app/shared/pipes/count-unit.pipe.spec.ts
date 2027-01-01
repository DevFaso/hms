import { countUnit, unitForCount } from './count-unit.pipe';
import en from '../../../assets/i18n/en.json';
import fr from '../../../assets/i18n/fr.json';
import es from '../../../assets/i18n/es.json';

describe('unitForCount (QA r127 A-16)', () => {
  it('gives the unit alone, in the number its count asks for', () => {
    expect(unitForCount(5, 'comprimé', 'fr-FR')).toBe('comprimés');
    expect(unitForCount(1, 'comprimé', 'fr-FR')).toBe('comprimé');
    expect(unitForCount(2, 'tablet', 'en-GB')).toBe('tablets');
    expect(unitForCount(0, 'tablet', 'en-GB')).toBe('tablets');
    expect(unitForCount(3, 'comprimido', 'es-ES')).toBe('comprimidos');
    expect(unitForCount(5, 'mL', 'fr-FR')).toBe('mL');
    expect(unitForCount(2, 'boîte de 12 gélules', 'fr-FR')).toBe('boîtes de 12 gélules');
  });

  it('is empty when there is no unit to show', () => {
    expect(unitForCount(5, null, 'fr-FR')).toBe('');
    expect(unitForCount(5, ' ', 'fr-FR')).toBe('');
    expect(unitForCount(5, 'UNIT', 'fr-FR')).toBe('');
  });

  it('agrees with countUnit for every figure', () => {
    for (const quantity of [0, 1, 1.5, 2, 20]) {
      expect(countUnit(quantity, 'ampoule', 'fr-FR')).toBe(
        `${quantity} ${unitForCount(quantity, 'ampoule', 'fr-FR')}`,
      );
    }
  });
});

describe('countUnit (QA D2317)', () => {
  it('puts a counted French unit in the plural from 2', () => {
    expect(countUnit(20, 'comprimé', 'fr-FR')).toBe('20 comprimés');
    expect(countUnit(1, 'comprimé', 'fr-FR')).toBe('1 comprimé');
    expect(countUnit(1.5, 'comprimé', 'fr-FR')).toBe('1.5 comprimé');
    expect(countUnit(2, 'ampoule', 'fr-FR')).toBe('2 ampoules');
    expect(countUnit(3, 'comprimé pelliculé', 'fr-FR')).toBe('3 comprimés pelliculés');
  });

  it('leaves measured units, abbreviations and plurals as stored', () => {
    expect(countUnit(20, 'mg', 'fr-FR')).toBe('20 mg');
    expect(countUnit(5, 'mL', 'fr-FR')).toBe('5 mL');
    expect(countUnit(2, 'UI', 'fr-FR')).toBe('2 UI');
    expect(countUnit(4, 'comprimés', 'fr-FR')).toBe('4 comprimés');
    expect(countUnit(4, 'comprimé(s)', 'fr-FR')).toBe('4 comprimé(s)');
    expect(countUnit(2, '10 mg/mL', 'fr-FR')).toBe('2 10 mg/mL');
  });

  it('QA D4194: of a pack named with its content, the pack takes the plural and the content stays as stored', () => {
    expect(countUnit(198, 'boîte de 12 gélules', 'fr-FR')).toBe('198 boîtes de 12 gélules');
    expect(countUnit(396, 'plaquette de 10 comprimés', 'fr-FR')).toBe(
      '396 plaquettes de 10 comprimés',
    );
    expect(countUnit(1, 'boîte de 12 gélules', 'fr-FR')).toBe('1 boîte de 12 gélules');
    expect(countUnit(0, 'boîte de 12 gélules', 'fr-FR')).toBe('0 boîte de 12 gélules');
    expect(countUnit(2, 'boîte de 10', 'fr-FR')).toBe('2 boîtes de 10');
    expect(countUnit(3, 'pack of 10 tablets', 'en-US')).toBe('3 packs of 10 tablets');
    expect(countUnit(5, "flacon d'un litre", 'fr-FR')).toBe("5 flacons d'un litre");
    expect(countUnit(2, "flacon d'un litre", 'fr-FR')).toBe("2 flacons d'un litre");
    expect(countUnit(3, 'bottle of 100 mL', 'en-US')).toBe('3 bottles of 100 mL');
    // « de » inside a word is not the pack's « de ».
    expect(countUnit(2, 'comprimé demi', 'fr-FR')).toBe('2 comprimés demis');
    expect(countUnit(3, 'pack of 10', 'en-US')).toBe('3 packs of 10');
    // An abbreviation or a measured head still stays as stored.
    expect(countUnit(3, 'mL de sirop', 'fr-FR')).toBe('3 mL de sirop');
  });

  it('follows English counting and shows nothing for no unit', () => {
    expect(countUnit(0, 'tablet', 'en-US')).toBe('0 tablets');
    expect(countUnit(1, 'tablet', 'en-US')).toBe('1 tablet');
    expect(countUnit(12, '', 'fr-FR')).toBe('12');
    expect(countUnit(12, 'UNIT', 'fr-FR')).toBe('12');
  });
});

/**
 * QA D3551 (r71): the counter sale read « 192 gélule · 16 boîte + 0 gélule »: its strings wrote
 * the count and the unit as two placeholders side by side, so the D2317 plural never reached
 * them. The class guard: no string writes a count placeholder straight before a unit
 * placeholder; the screen passes `quantity | countUnit: unit` as one value instead. The audit
 * descriptions are exempt: they read back the unit word the server recorded in its English
 * audit text (audit-description-patterns.ts), not a count the portal formats.
 */
describe('count and unit written as one value (QA D3551)', () => {
  const COUNT_THEN_UNIT = /\{\{\s*\w+\s*\}\}\s*\{\{\s*(unit|packUnit|uom|quantityUnit)\s*\}\}/;
  const EXEMPT = /^AUDIT\./;

  function offenders(node: unknown, path: string, out: string[]): string[] {
    if (typeof node === 'string') {
      if (COUNT_THEN_UNIT.test(node) && !EXEMPT.test(path)) out.push(`${path}: ${node}`);
    } else if (node && typeof node === 'object') {
      for (const [key, value] of Object.entries(node)) {
        offenders(value, path ? `${path}.${key}` : key, out);
      }
    }
    return out;
  }

  for (const [language, bundle] of Object.entries({ en, fr, es })) {
    it(`${language}: no string puts a unit placeholder after a count placeholder`, () => {
      expect(offenders(bundle, '', [])).toEqual([]);
    });
  }
});
