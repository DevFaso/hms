import { TestBed } from '@angular/core/testing';
import { LOCALE_ID } from '@angular/core';
import { registerLocaleData } from '@angular/common';
import frLocale from '@angular/common/locales/fr';
import { TranslateService } from '@ngx-translate/core';
import fr from '../../assets/i18n/fr.json';
import { RuleVersionPipe } from './rule-version.pipe';
import { TranslateTestingModule } from '../testing/translate-testing.module';
registerLocaleData(frLocale, 'fr-FR');
describe('RuleVersionPipe display projection', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [TranslateTestingModule.forRoot()],
      providers: [{ provide: LOCALE_ID, useValue: 'fr-FR' }],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
  });
  it('formats date, revision and provisional qualification without changing the version', () => {
    const pipe = TestBed.runInInjectionContext(() => new RuleVersionPipe());
    const version = '2026-11-20-provisional';
    expect(pipe.transform(version)).toBe('20 nov. 2026 · provisoire');
    expect(version).toBe('2026-11-20-provisional');
    expect(pipe.transform('2026-11-28.2')).toBe('28 nov. 2026 · révision 2');
  });
  it('preserves unrecognised identifiers and invalid calendar dates exactly', () => {
    const pipe = TestBed.runInInjectionContext(() => new RuleVersionPipe());
    for (const value of ['custom.v2', '2026-02-30', '2026-13-01'])
      expect(pipe.transform(value)).toBe(value);
    expect(pipe.transform(null)).toBe('');
  });
});
