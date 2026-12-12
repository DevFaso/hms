import { medicationCatalogLabel, medicationDisplayLabel } from './catalog-label';
import { TranslateService } from '@ngx-translate/core';

describe('medication display labels', () => {
  const translate = { instant: () => 'Comprim\u00e9' } as unknown as TranslateService;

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
    ).toContain('500 mg Comprim\u00e9');
  });

  it('preserves distinct strengths and removes only identical repeated suffixes', () => {
    expect(
      medicationDisplayLabel('Parac\u00e9tamol 500 mg comprim\u00e9 500 mg Comprim\u00e9'),
    ).toBe('Parac\u00e9tamol 500 mg comprim\u00e9');
    expect(
      medicationDisplayLabel('Parac\u00e9tamol 500 mg comprim\u00e9 250 mg comprim\u00e9'),
    ).toBe('Parac\u00e9tamol 500 mg comprim\u00e9 250 mg comprim\u00e9');
  });
});
