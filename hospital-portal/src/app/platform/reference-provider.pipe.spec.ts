import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import fr from '../../assets/i18n/fr.json';
import { ReferenceProviderPipe } from './reference-provider.pipe';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('r94 reference provider display', () => {
  it('labels legacy simulators while leaving a configured real provider name untouched', () => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const pipe = TestBed.runInInjectionContext(() => new ReferenceProviderPipe());
    expect(pipe.transform('InventoryBridge Stub')).toBe('Simulateur de gestion des stocks');
    expect(pipe.transform('RevenueCycle Stub')).toBe('Simulateur de facturation');
    expect(pipe.transform('FHIR Reference Sandbox')).toBe('Simulateur de dossier patient');
    expect(pipe.transform('Fournisseur local')).toBe('Fournisseur local');
    expect(pipe.transform(null)).toBe('—');
  });
});
