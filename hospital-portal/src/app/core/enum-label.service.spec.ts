import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';

import { EnumLabelService } from './enum-label.service';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The three-tier lookup itself is covered by the pipe's own spec, which has
 * exercised it in all three locales since PR #261. What is new — and what this
 * covers — is that the vocabulary is now one injectable object, so a component
 * that needs a label in TypeScript gets the SAME answer as the template beside
 * it instead of standing up a private pipe instance with its own memo.
 */
describe('EnumLabelService', () => {
  let service: EnumLabelService;
  let translate: TranslateService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('en');
    translate.use('en');
    service = TestBed.inject(EnumLabelService);
  });

  it('reads PORTAL.ENUM.<GROUP>.<VALUE> for the current language', () => {
    translate.setTranslation('fr', { PORTAL: { ENUM: { ROLE: { DOCTOR: 'Médecin' } } } }, true);
    translate.use('fr');
    expect(service.transform('DOCTOR', 'role')).toBe('Médecin');
  });

  it('QA D1062: labels a comma-joined code list code by code, in the page language', () => {
    translate.setTranslation(
      'fr',
      {
        PORTAL: {
          ENUM: {
            PERMISSIONS: {
              VIEW_APPOINTMENTS: 'Rendez-vous',
              VIEW_LAB_RESULTS: 'Résultats de laboratoire',
            },
          },
        },
      },
      true,
    );
    translate.use('fr');
    expect(service.transform('VIEW_LAB_RESULTS,VIEW_APPOINTMENTS', 'permissions')).toBe(
      'Résultats de laboratoire, Rendez-vous',
    );
    // Free text with a comma is not a code list, and is shown as typed.
    expect(service.transform('Père, tuteur', 'relationship')).toBe('Père, tuteur');
  });

  it('is the same instance the pipe delegates to', () => {
    translate.setTranslation('en', { PORTAL: { ENUM: { ROLE: { NURSE: 'Charge Nurse' } } } }, true);
    const pipe = TestBed.runInInjectionContext(() => new EnumLabelPipe());
    try {
      // The reference, not the answer: comparing two equal strings would pass
      // just as happily against a private per-pipe copy of the vocabulary,
      // which is the shape this extraction exists to remove.
      expect((pipe as unknown as { labels: EnumLabelService }).labels).toBe(service);
      expect(pipe.transform('NURSE', 'role')).toBe('Charge Nurse');
    } finally {
      pipe.ngOnDestroy();
    }
  });

  it('never returns a cached label from another language', () => {
    translate.setTranslation('en', { PORTAL: { ENUM: { ROLE: { MIDWIFE: 'Midwife' } } } }, true);
    translate.setTranslation('fr', { PORTAL: { ENUM: { ROLE: { MIDWIFE: 'Sage-femme' } } } }, true);

    expect(service.transform('MIDWIFE', 'role')).toBe('Midwife');
    translate.use('fr');
    expect(service.transform('MIDWIFE', 'role')).toBe('Sage-femme');
    translate.use('en');
    expect(service.transform('MIDWIFE', 'role')).toBe('Midwife');
  });

  it('drops a cached label when the bundle changes under it', () => {
    // A bundle merged after first paint fires onTranslationChange, not
    // onLangChange, and the memo key does not change. Under the old per-pipe
    // memo the Title-Cased English cached before the bundle arrived died with
    // that pipe instance; the singleton would serve it to the whole app.
    expect(service.transform('MIDWIFE', 'role')).toBe('Midwife');

    translate.setTranslation(
      'en',
      { PORTAL: { ENUM: { ROLE: { MIDWIFE: 'Nurse-Midwife' } } } },
      true,
    );

    expect(service.transform('MIDWIFE', 'role')).toBe('Nurse-Midwife');
  });

  it('falls through to Title Case, which is the reason the enum gate exists', () => {
    // No key, no LABELS entry: a French page reads English and nothing warns.
    expect(service.transform('BLOOD_BANK_OFFICER', 'role')).toBe('Blood Bank Officer');
  });

  it('an unported key in a #663 domain gets the curated English, not the prettifier', () => {
    // No bundle loaded: tier 1 misses, so this is the LABELS net. Without a
    // procedureOrderStatus group the value fell to Title Case — "Pre Op
    // Clearance Pending", hyphen lost.
    expect(service.transform('PRE_OP_CLEARANCE_PENDING', 'procedureOrderStatus')).toBe(
      'Pre-Op Clearance Pending',
    );
    expect(service.transform('ENTERED_IN_ERROR', 'immunizationStatus')).toBe('Entered in Error');
  });

  it('a domain with no locale group reads the value from another group, not English (D121)', () => {
    translate.setTranslation('fr', { PORTAL: { ENUM: { STATUS: { DRAFT: 'Brouillon' } } } }, true);
    translate.use('fr');
    expect(service.transform('DRAFT', 'noteStatus')).toBe('Brouillon');
    expect(service.transform('DRAFT')).toBe('Brouillon');
  });

  it("returns '' for a blank value so a template fallback can take over", () => {
    expect(service.transform(null, 'role')).toBe('');
    expect(service.transform(undefined, 'role')).toBe('');
    expect(service.transform('', 'role')).toBe('');
  });

  describe('knownLabel (QA D908)', () => {
    it('answers a defined label even when it reads like the prettified code', () => {
      translate.setTranslation(
        'en',
        { PORTAL: { ENUM: { LAB_DEFINITION_ACTION: { ACTIVATE: 'Activate' } } } },
        true,
      );
      expect(service.knownLabel('ACTIVATE', 'labDefinitionAction')).toBe('Activate');
    });

    it('answers null where transform would only prettify, and for a blank value', () => {
      expect(service.knownLabel('ZZ_NOT_A_CODE', 'labDefinitionAction')).toBeNull();
      expect(service.transform('ZZ_NOT_A_CODE', 'labDefinitionAction')).toBe('Zz Not A Code');
      expect(service.knownLabel('')).toBeNull();
      expect(service.knownLabel(null)).toBeNull();
    });

    it('reads the curated English map too, and remembers a miss per language', () => {
      expect(service.knownLabel('ACTIVE', 'status')).toBe('Active');
      expect(service.knownLabel('ZZ_NOT_A_CODE')).toBeNull();
      expect(service.knownLabel('ZZ_NOT_A_CODE')).toBeNull();
    });
  });
});
