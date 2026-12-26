import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import fr from '../../assets/i18n/fr.json';
import en from '../../assets/i18n/en.json';
import es from '../../assets/i18n/es.json';
import { EnumLabelService } from './enum-label.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('r94 controlled code display', () => {
  it('labels curated categories and environments in each language while preserving custom text', () => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    const translate = TestBed.inject(TranslateService);
    const labels = TestBed.inject(EnumLabelService);
    for (const [language, resource] of Object.entries({ fr, en, es })) {
      translate.setTranslation(language, resource);
      translate.use(language);
      expect(labels.labelOrAsTyped('REAGENT', 'labInventoryCategory')).toBe(
        resource.PORTAL.ENUM.LAB_INVENTORY_CATEGORY.REAGENT,
      );
      expect(labels.labelOrAsTyped('staging', 'releaseEnvironment')).toBe(
        resource.PORTAL.ENUM.RELEASE_ENVIRONMENT.staging,
      );
      expect(labels.labelOrAsTyped('Réactifs spécialisés', 'labInventoryCategory')).toBe(
        'Réactifs spécialisés',
      );
      expect(labels.labelOrAsTyped('Site de démonstration', 'releaseEnvironment')).toBe(
        'Site de démonstration',
      );
    }
  });
});
