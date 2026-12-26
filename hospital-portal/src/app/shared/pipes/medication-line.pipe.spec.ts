import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { MedicationLinePipe, medicationFromTitle } from './medication-line.pipe';
import en from '../../../assets/i18n/en.json';
import fr from '../../../assets/i18n/fr.json';
import es from '../../../assets/i18n/es.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('medication line (QA R96-N6)', () => {
  let translate: TranslateService;
  let pipe: MedicationLinePipe;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', en);
    translate.setTranslation('fr', fr);
    translate.setTranslation('es', es);
    translate.use('fr');
    pipe = TestBed.runInInjectionContext(() => new MedicationLinePipe());
  });

  it('names the dose after the product, so strength and dose are never two bare figures', () => {
    expect(pipe.transform({ medicationName: 'Céfixime 200 mg', dosage: '400 mg' })).toBe(
      'Céfixime 200 mg — dose : 400 mg',
    );
  });

  it('still names the dose when it equals the strength', () => {
    const line = pipe.transform({ medicationName: 'Métronidazole 250 mg', dosage: '250 mg' });
    expect(line).toBe('Métronidazole 250 mg — dose : 250 mg');
    expect(line).not.toContain('250 mg — 250 mg');
  });

  it('writes the product alone when no dose is recorded, and the dose alone for a table cell', () => {
    expect(pipe.transform({ medicationName: 'Paracétamol 500 mg', dosage: ' ' })).toBe(
      'Paracétamol 500 mg',
    );
    expect(pipe.transform({ medicationName: 'Paracétamol 500 mg', dosage: '1 g' }, 'dose')).toBe(
      'dose : 1 g',
    );
    expect(pipe.transform({ medicationName: 'Paracétamol 500 mg' }, 'dose')).toBe('');
    expect(pipe.transform(null)).toBe('');
  });

  it('is worded in the three languages', () => {
    translate.use('en');
    expect(pipe.transform({ medicationName: 'Cefixime 200 mg', dosage: '400 mg' })).toBe(
      'Cefixime 200 mg — dose: 400 mg',
    );
    translate.use('es');
    expect(pipe.transform({ medicationName: 'Cefixima 200 mg', dosage: '400 mg' })).toBe(
      'Cefixima 200 mg — dosis: 400 mg',
    );
  });

  it('reads the product and the dose back from a chronology title', () => {
    expect(medicationFromTitle('Céfixime 200 mg — 400 mg')).toEqual({
      medicationName: 'Céfixime 200 mg',
      dosage: '400 mg',
    });
    expect(medicationFromTitle('Céfixime 200 mg')).toEqual({ medicationName: 'Céfixime 200 mg' });
    expect(medicationFromTitle(null)).toEqual({ medicationName: '' });
  });
});
