import { medicationCatalogLabel, medicationDisplayLabel } from './catalog-label';
import { TranslateService } from '@ngx-translate/core';

describe('medication display labels', () => {
  const translate = { instant: () => 'Comprim\u00e9' } as unknown as TranslateService;

  it('distinguishes form words, name digits, packs and range endpoints', () => {
    const label = (nameFr: string, strength: string, strengthUnit: string, form?: string) =>
      medicationCatalogLabel(translate, { nameFr, strength, strengthUnit, form });
    expect(label('AndroGel', '', '', 'Gel')).toBe('AndroGel Gel');
    expect(label('Vitamine B12 comprimé 500 µg', '500', 'µg', 'TABLET')).toBe(
      'Vitamine B12 comprimé 500 µg',
    );
    expect(label('D3 25 µg', '25', 'µg')).toBe('D3 25 µg');
    expect(label('Drug [2 ng – 5 ng]', '5', 'ng')).toBe('Drug [2 ng – 5 ng] 5 ng');
    expect(label('Drug / 5 mg - 2 × 15 gélules', '5', 'mg')).toBe('Drug / 5 mg - 2 × 15 gélules');
  });

  it('does not repeat a strength and form already in the name', () => {
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Parac\u00e9tamol 500 mg comprim\u00e9',
        strength: '500',
        strengthUnit: 'mg',
        form: 'TABLET',
      }),
    ).toBe('Parac\u00e9tamol 500 mg comprim\u00e9');
  });

  it('does not confuse 1500 mg with 500 mg', () => {
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Drug 1500 mg',
        strength: '500',
        strengthUnit: 'mg',
        form: 'TABLET',
      }),
    ).toBe('Drug 1500 mg 500 mg Comprim\u00e9');
  });

  it('does not suppress a strength that only matches a decimal or fraction fragment', () => {
    for (const nameFr of ['Drug 0.5 mg', 'Drug 0,5 mg', 'Drug 1/5 mg']) {
      expect(
        medicationCatalogLabel(translate, {
          nameFr,
          strength: '5',
          strengthUnit: 'mg',
          form: 'TABLET',
        }),
      ).toBe(`${nameFr} 5 mg Comprim\u00e9`);
    }
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Drug 0.5 mg 5 mg',
        strength: '5',
        strengthUnit: 'mg',
      }),
    ).toBe('Drug 0.5 mg 5 mg');
  });

  it('does not hide a strength that is only part of a concentration', () => {
    for (const nameFr of ['Drug 1 / 5 mg', 'Drug 5 mg / mL']) {
      expect(medicationCatalogLabel(translate, { nameFr, strength: '5', strengthUnit: 'mg' })).toBe(
        `${nameFr} 5 mg`,
      );
    }
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Drug 5 mg/mL',
        strength: '5',
        strengthUnit: 'mg',
      }),
    ).toBe('Drug 5 mg/mL 5 mg');
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Drug 5 mg/mL 5 mg',
        strength: '5',
        strengthUnit: 'mg',
      }),
    ).toBe('Drug 5 mg/mL 5 mg');
  });

  it('keeps distinct numeric strengths at whole-token boundaries', () => {
    expect(medicationDisplayLabel('Drug 1500 mg tablet 500 mg tablet')).toBe(
      'Drug 1500 mg tablet 500 mg tablet',
    );
    expect(medicationDisplayLabel('Drug 0.5 mg tablet 5 mg tablet')).toBe(
      'Drug 0.5 mg tablet 5 mg tablet',
    );
  });

  it('preserves strengths following French grouping spaces', () => {
    for (const separator of [' ', '\u00a0', '\u202f']) {
      const label = `Drug 1${separator}500 mg comprimé 500 mg comprimé`;
      expect(medicationDisplayLabel(label)).toBe(label);
      expect(
        medicationCatalogLabel(translate, {
          nameFr: `Drug 1${separator}500 mg`,
          strength: '500',
          strengthUnit: 'mg',
        }),
      ).toBe(`Drug 1${separator}500 mg 500 mg`);
    }
  });

  it('distinguishes case-sensitive units and unit prefixes of longer words', () => {
    const combined = 'Drug 5 mg + 1 mIU vial 5 mg + 1 MIU vial';
    expect(medicationDisplayLabel(combined)).toBe(combined);
    expect(medicationDisplayLabel('Drug 1 mIU vial 1 MIU vial')).toBe('Drug 1 mIU vial 1 MIU vial');
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Drug 1 mIU',
        strength: '1',
        strengthUnit: 'MIU',
      }),
    ).toBe('Drug 1 mIU 1 MIU');
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Drug 5 gouttes',
        strength: '5',
        strengthUnit: 'g',
      }),
    ).toBe('Drug 5 gouttes 5 g');
  });

  it('deduplicates matching suffixes across forms and spaces', () => {
    expect(medicationDisplayLabel('Drug 25 µg suppositoire 25µg SUPPOSITOIRE')).toBe(
      'Drug 25 µg suppositoire',
    );
    expect(medicationDisplayLabel('Drug 2 % crème 2 % CRÈME')).toBe('Drug 2 % crème');
    expect(medicationDisplayLabel('Drug 1 mg collyre 1 mg COLLYRE')).toBe('Drug 1 mg collyre');
  });

  it('preserves distinct strengths and removes only identical repeated suffixes', () => {
    expect(
      medicationDisplayLabel('Parac\u00e9tamol 500 mg comprim\u00e9 500 mg Comprim\u00e9'),
    ).toBe('Parac\u00e9tamol 500 mg comprim\u00e9');
    expect(
      medicationDisplayLabel('Parac\u00e9tamol 500 mg comprim\u00e9 250 mg comprim\u00e9'),
    ).toBe('Parac\u00e9tamol 500 mg comprim\u00e9 250 mg comprim\u00e9');
  });

  it('never treats a ratio denominator as the strength already present', () => {
    expect(medicationDisplayLabel('Drug 1 / 2 mg tablet 2 mg tablet')).toBe(
      'Drug 1 / 2 mg tablet 2 mg tablet',
    );
    expect(medicationDisplayLabel('Drug 1/2 mg tablet 2 mg tablet')).toBe(
      'Drug 1/2 mg tablet 2 mg tablet',
    );
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Drug 1 / 2 mg',
        strength: '2',
        strengthUnit: 'mg',
      }),
    ).toBe('Drug 1 / 2 mg 2 mg');
  });

  it('never treats a range endpoint as the strength already present', () => {
    for (const dash of ['-', '\u2013', '\u2014']) {
      expect(
        medicationCatalogLabel(translate, {
          nameFr: `Drug 2${dash}5 mg`,
          strength: '5',
          strengthUnit: 'mg',
        }),
      ).toBe(`Drug 2${dash}5 mg 5 mg`);
      expect(
        medicationCatalogLabel(translate, {
          nameFr: `Drug 2 mg ${dash} 5 mg`,
          strength: '2',
          strengthUnit: 'mg',
        }),
      ).toBe(`Drug 2 mg ${dash} 5 mg 2 mg`);
      expect(medicationDisplayLabel(`Drug 2${dash}5 mg tablet 5 mg tablet`)).toBe(
        `Drug 2${dash}5 mg tablet 5 mg tablet`,
      );
    }
  });

  it('treats a range with a unit on its lower end as a range', () => {
    for (const dash of ['-', '\u2013', '\u2014']) {
      expect(
        medicationCatalogLabel(translate, {
          nameFr: `Drug 2 mg ${dash} 5 mg`,
          strength: '5',
          strengthUnit: 'mg',
        }),
      ).toBe(`Drug 2 mg ${dash} 5 mg 5 mg`);
      expect(medicationDisplayLabel(`Drug 2 mg ${dash} 5 mg tablet 5 mg tablet`)).toBe(
        `Drug 2 mg ${dash} 5 mg tablet 5 mg tablet`,
      );
    }
  });

  it('does not mistake a name digit or a package count for a range', () => {
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Vitamin D3 - 1000 IU',
        strength: '1000',
        strengthUnit: 'IU',
      }),
    ).toBe('Vitamin D3 - 1000 IU');
    expect(
      medicationCatalogLabel(translate, {
        nameFr: 'Amoxicilline 500 mg - 30 g\u00e9lules',
        strength: '500',
        strengthUnit: 'mg',
      }),
    ).toBe('Amoxicilline 500 mg - 30 g\u00e9lules');
  });
});
