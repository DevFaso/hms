import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { FrequencyLabelPipe } from './frequency-label.pipe';
import en from '../../../assets/i18n/en.json';
import fr from '../../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';
describe('frequency display labels', () => {
  it('translates exact picker phrases and preserves every qualified or unknown clinical instruction', () => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', en);
    translate.setTranslation('fr', fr);
    translate.use('en');
    const pipe = TestBed.runInInjectionContext(() => new FrequencyLabelPipe());
    expect(pipe.transform('3 fois par jour')).toBe('3 times a day');
    translate.use('fr');
    expect(pipe.transform('twice a day')).toBe('2 fois par jour');
    for (const original of [
      '3 fois par jour après les repas',
      'BID',
      'toutes les 3 heures, pendant 3 jours',
      'si besoin uniquement après avis médical',
      '  texte libre  ',
    ])
      expect(pipe.transform(original)).withContext(original).toBe(original);
  });
});
