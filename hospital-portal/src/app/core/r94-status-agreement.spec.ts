import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import fr from '../../assets/i18n/fr.json';
import { EnumLabelService } from './enum-label.service';
import { PluralPipe } from '../shared/i18n/plural';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('r94 French status agreement', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
  });

  it('renders each status with its entity noun, including the shared completed code', () => {
    const labels = TestBed.inject(EnumLabelService);
    expect(labels.transform('COMPLETED', 'encounterStatus')).toBe('Terminée');
    expect(labels.transform('COMPLETED', 'appointmentStatus')).toBe('Terminé');
    expect(labels.transform('COMPLETED', 'dispenseStatus')).toBe('Délivrée');
    expect(labels.transform('PARTIAL', 'dispenseStatus')).toBe('Partiellement délivrée');
    expect(labels.transform('STAT', 'labOrderPriority')).toBe('Immédiate (STAT)');
    expect(labels.transform('STAT', 'imagingOrderPriority')).toBe('Immédiate (STAT)');
    expect(labels.transform('ARRIVED', 'encounterStatus')).toBe('Arrivé(e)');
  });

  it('uses actual French plural rules for signed and revoked summary counts', () => {
    const pipe = TestBed.runInInjectionContext(() => new PluralPipe());
    for (const [count, signed, revoked] of [
      [0, '0 signée', '0 révoquée'],
      [1, '1 signée', '1 révoquée'],
      [2, '2 signées', '2 révoquées'],
    ] as const) {
      expect(pipe.transform('SIGNATURES.SIGNED_COUNT', count)).toBe(signed);
      expect(pipe.transform('SIGNATURES.REVOKED_COUNT', count)).toBe(revoked);
    }
  });
});
