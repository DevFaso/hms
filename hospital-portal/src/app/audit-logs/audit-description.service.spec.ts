import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';

import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import {
  AuditDescriptionService,
  WRITE_ROUTE_KEYS,
  auditRowDetail,
} from './audit-description.service';
import { AUDIT_DESCRIPTION_PATTERNS } from './audit-description-patterns';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA D894: the super-admin audit log in French still showed "Super-admin
 * global-view request…", "Super-admin cross-tenant read…" and "Login failed:
 * bad credentials". Every description the server writes now has a pattern
 * (AuditDescriptionCoverageTest checks that on the server side); this checks
 * the reader's side against the real locale files.
 */
describe('AuditDescriptionService (QA D894)', () => {
  let service: AuditDescriptionService;
  let translate: TranslateService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', en);
    translate.setTranslation('fr', fr);
    translate.setTranslation('es', es);
    service = TestBed.inject(AuditDescriptionService);
  });

  it('names each specimen and correction event in all three languages', () => {
    for (const [lang, messages] of Object.entries({ en, fr, es })) {
      translate.use(lang);
      const names = messages.PORTAL.ENUM.AUDIT_EVENT_TYPE;
      const labels = [
        'LAB_SPECIMEN_COLLECTED',
        'LAB_SPECIMEN_RECOLLECTED',
        'LAB_SPECIMEN_RECEIVED',
        'LAB_SPECIMEN_REJECTED',
        'LAB_RESULT_RETURNED',
        'LAB_RETURN_REASON',
        'LAB_RESULT_CORRECTED',
        'LAB_RESULT_RESUBMITTED',
      ] as const;
      for (const eventType of labels) {
        expect(service.describe({ eventType, eventDescription: 'POST /lab-results' })).toBe(
          names[eventType],
        );
      }
      expect(new Set(labels.map((k) => names[k])).size).toBe(labels.length);
      expect(
        service.describe({
          eventType: 'LAB_RESULT_CORRECTED',
          eventDescription: 'LAB_RESULT_CORRECTED',
          details: JSON.stringify({ oldValue: '35', newValue: '34' }),
        }),
      ).toContain('35 → 34');
      expect(messages.LAB_RELEASE.RETURN_REASON).toContain('500');
      expect(messages.LAB_RELEASE.RETURN).toBeTruthy();
    }
    expect(auditRowDetail(JSON.stringify({ reason: 'Check specimen' }))?.reason).toBe(
      'Check specimen',
    );
  });

  const describeIn = (lang: string, eventDescription: string, entityType?: string) => {
    translate.use(lang);
    return service.describe({ eventDescription, entityType });
  };

  it('uses the ledger direction for outgoing and incoming movements', () => {
    expect(describeIn('en', 'TRANSFER: 5 units — transfer')).toContain('-5 units');
    expect(describeIn('es', 'DISPENSE: 1 units')).toContain('-1 unidad');
    expect(describeIn('fr', 'RECEIPT: 5 units')).toContain('+5 unités');
  });

  it('shows signed adjustment quantities and ledger reasons', () => {
    expect(describeIn('fr', 'ADJUSTMENT: 1.00 units — CYCLE_COUNT_VARIANCE')).toContain(
      '+1 unité (Écart d’inventaire)',
    );
    expect(describeIn('fr', 'ADJUSTMENT: -1 units — EXPIRY_WRITE_OFF')).toContain(
      '-1 unité (Mise au rebut',
    );
    expect(
      describeIn(
        'en',
        'ADJUSTMENT [no second person: no other stock user can confirm at this hospital]: 2 units',
      ),
    ).toContain('+2 units');
  });
  it('review of #1926: only the server’s own statement reads as « recorded by one person »; a typed reason never does', () => {
    const note = '[no second person: nobody else holds a stock role at this hospital]';
    const alone = describeIn('en', `ADJUSTMENT ${note}: -8.00 units — count`);
    expect(alone).toContain('recorded by one person');
    expect(describeIn('en', `ADJUSTMENT ${note}: -8.00 units`)).toContain('recorded by one person');
    expect(describeIn('fr', `ADJUSTMENT ${note}: -8.00 units — count`)).toContain(
      'enregistré par une seule personne',
    );

    // A second person confirmed this one; the reason only quotes the note.
    const typed = describeIn('en', `ADJUSTMENT: -8.00 units — count ${note}`);
    expect(typed).not.toContain('recorded by one person');
    expect(typed).toContain(`count ${note}`);
  });

  it('QA R115: names each imaging write in all three languages, never « created: imaging order »', () => {
    const writes: [string, string][] = [
      ['IMAGING_PATIENT_CHECKED_IN', 'POST /imaging/orders/{orderId}/check-in'],
      ['IMAGING_REPORT_CREATED', 'POST /imaging/results'],
      ['IMAGING_REPORT_UPDATED', 'PUT /imaging/results/{reportId}'],
      ['IMAGING_REPORT_SIGNED', 'POST /imaging/results/{reportId}/sign'],
      ['IMAGING_REPORT_VOIDED', 'PUT /imaging/results/{reportId}/status'],
      ['IMAGING_ORDER_UPDATED', 'PUT /imaging/orders/{orderId}'],
      ['IMAGING_ORDER_SCHEDULED', 'PUT /imaging/orders/{orderId}/status'],
      ['IMAGING_EXAM_STARTED', 'PUT /imaging/orders/{orderId}/status'],
      ['IMAGING_EXAM_COMPLETED', 'PUT /imaging/orders/{orderId}/status'],
      ['IMAGING_ORDER_CANCELLED', 'PUT /imaging/orders/{orderId}/status'],
      ['IMAGING_ORDER_STATUS_UPDATED', 'PUT /imaging/orders/{orderId}/status'],
      ['IMAGING_ORDER_WITHDRAWN', 'POST /imaging/orders/{orderId}/withdrawal'],
      ['IMAGING_ORDER_SIGNED', 'POST /imaging/orders/{orderId}/signature'],
      ['IMAGING_AUTHORIZATION_RECORDED', 'PUT /imaging/orders/{orderId}/authorization'],
      ['IMAGING_CRITICAL_ESCALATION_RUN', 'POST /imaging/results/critical-escalation/run'],
    ];
    for (const [lang, messages] of Object.entries({ en, fr, es })) {
      translate.use(lang);
      const names = messages.PORTAL.ENUM.AUDIT_EVENT_TYPE as Record<string, string>;
      const generic = service.describe({
        eventType: 'DATA_CREATE',
        eventDescription: 'POST /imaging/results',
        entityType: 'IMAGING',
      });
      const read = writes.map(([eventType, eventDescription]) =>
        service.describe({ eventType, eventDescription, entityType: 'IMAGING_ORDER' }),
      );
      writes.forEach(([eventType], i) => {
        expect(read[i]).withContext(`${lang} ${eventType}`).toBe(names[eventType]);
        expect(read[i]).withContext(`${lang} ${eventType}`).not.toBe(generic);
      });
      expect(new Set(read).size).withContext(lang).toBe(writes.length);
    }
    translate.use('fr');
    expect(
      service.describe({
        eventType: 'IMAGING_REPORT_SIGNED',
        eventDescription: 'POST /imaging/results/{reportId}/sign',
      }),
    ).toBe('Compte rendu d’imagerie signé');
    // The acknowledgement keeps its route's sentence, on the rows written before and after it was named.
    for (const eventType of ['IMAGING_RESULT_UPDATED', 'IMAGING_CRITICAL_ACKNOWLEDGED']) {
      expect(
        service.describe({
          eventType,
          eventDescription: 'PUT /imaging/results/{reportId}/acknowledge-critical',
        }),
      ).toBe(fr.AUDIT.WRITE_ROUTE.IMAGING_CRITICAL_ACKNOWLEDGED);
    }
    // A service-written imaging row (a sentence, not a route) is still read from its sentence.
    expect(
      service.describe({
        eventType: 'IMAGING_EXAM_RECORD_UPDATED',
        eventDescription: 'Imaging exam record updated',
      }),
    ).not.toContain('Imaging exam record updated');
  });

  it('S1753-6: reads the counted payment and release rows in every reader language', () => {
    const id = '0b9f1c52-6a1e-4a57-9a55-0d8f6f0f7a10';
    const rows = [
      'Pharmacy counter sale CASH 1500.00 XOF',
      `Pharmacy top-up payment CASH 625.00 XOF for dispense ${id} (the patient's share grew after an earlier payment)`,
      'Autoverification on entry',
      'Laboratory order completed: its results were already released',
    ];
    for (const lang of ['fr', 'es']) {
      for (const row of rows) expect(describeIn(lang, row)).not.toBe(row);
    }
    expect(describeIn('fr', rows[0])).toContain('Vente au comptoir');
    expect(describeIn('fr', rows[2])).toBe('Validation automatique à la saisie du résultat');
  });

  it('distinguishes a recorded repeat charge from an avoided automatic fee', () => {
    const event =
      'Recorded consultation billed on admission adm-1 although visit visit-2 of the episode already carries one';
    for (const lang of ['en', 'fr', 'es']) {
      const result = describeIn(lang, event);
      expect(result).not.toBe(event);
      expect(result).toContain('adm-1');
      expect(result).toContain('visit-2');
      expect(result).not.toContain('AUDIT.');
      expect(result).not.toBe(
        describeIn(
          lang,
          'Consultation fee not repeated on admission adm-1: already billed on visit visit-2',
        ),
      );
    }
  });

  it('shortens billing references after translation without changing the stored description', () => {
    const source = '01234567-89ab-cdef-0123-456789abcdef';
    const target = 'fedcba98-7654-3210-fedc-ba9876543210';
    for (const lang of ['en', 'fr', 'es']) {
      for (const event of [
        `Recorded consultation billed on admission ${source} although visit ${target} of the episode already carries one`,
        `Draft line ${source} of invoice ${target} deleted`,
        `Payer plan ${source} of payer ${target} created`,
        `Payment reversal requested: refund ${source} on invoice ${target}`,
      ]) {
        const result = describeIn(lang, event);
        expect(result).not.toContain(source);
        expect(result).not.toContain(target);
        expect(result).toContain('01234567…');
        expect(result).toContain('fedcba98…');
      }
    }
  });

  it('describes a pending consultation without claiming that it was billed', () => {
    const event = 'Consultation fee not repeated: billing pending on visit ENC-20261216-ABC123';
    for (const [lang, wording] of [
      ['en', 'pending'],
      ['fr', 'en attente'],
      ['es', 'pendiente'],
    ]) {
      const result = describeIn(lang, event);
      expect(result).not.toBe(event);
      expect(result).toContain(wording);
      expect(result).toContain('ENC-20261216-ABC123');
      expect(result.endsWith('.')).toBeTrue();
      const billed = describeIn(
        lang,
        'Consultation fee not repeated: already billed on visit ENC-20261216-ABC123',
      );
      expect(billed).toContain('ENC-20261216-ABC123');
      expect(billed.endsWith('.')).toBeTrue();
      for (const reason of ['billing pending', 'already billed']) {
        const legacy = describeIn(
          lang,
          'Consultation fee not repeated on admission adm-1: ' + reason + ' on visit visit-2',
        );
        expect(legacy).not.toContain('adm-1');
        expect(legacy).not.toContain('visit-2');
        expect(legacy.endsWith('.')).toBeTrue();
      }
    }
  });

  it('reads own contact verification and login choices in every reader language', () => {
    for (const language of ['en', 'fr', 'es']) {
      const verified = describeIn(language, 'Own email address verified');
      expect(verified).not.toContain('AUDIT.');
      expect(verified).not.toContain('?');
      const choices = describeIn(
        language,
        'Own login choices updated: emailEnabled=true, phoneEnabled=false',
      );
      expect(choices).not.toContain('emailEnabled');
      expect(choices).not.toContain('true');
      expect(choices).not.toContain('false');
      expect(choices).not.toContain('AUDIT.');
      expect(choices).not.toContain('?');
      if (language !== 'en') expect(verified).not.toBe('Own email address verified');
    }
  });

  const nationalIuOperations = {
    en: ['created', 'updated', 'cleared', 'shown in full'],
    fr: ['ajouté', 'modifié', 'effacé', 'affiché en entier'],
    es: ['añadido', 'modificado', 'borrado', 'mostrado completo'],
  };
  it('reads the lab duplicate audit in its old and its new wording (r81 D4165)', () => {
    const recent =
      'Duplicate warning not acknowledged: lab order o2 placed while recent order o1 of the same test exists';
    const active =
      'Duplicate warning not acknowledged: lab order o2 placed while active order o1 of the same test is open';
    for (const text of [recent, active]) {
      expect(describeIn('fr', text)).toContain('demande récente o1');
    }
  });

  // QA D4318 (r82): a feature-flag change reads with the flag's name and its state in words.
  it('reads a feature-flag change by the flag name, never the raw key or enabled=true', () => {
    const text = describeIn(
      'fr',
      'Feature flag override updated key=ff.platform.billing enabled=true previousEnabled=false',
    );
    // QA D6309 (r94): the flag is named for what it switches, the integration catalogue entry.
    expect(text).toContain('Intégration externe : facturation');
    expect(text).toContain('activé');
    expect(text).not.toContain('ff.platform.billing');
    expect(text).not.toContain('enabled=');
    expect(text).not.toContain('true');
    const removed = describeIn(
      'fr',
      'Feature flag override deleted key=ff.platform.ehr previousEnabled=true',
    );
    expect(removed).not.toContain('ff.platform.ehr');
    expect(removed).toContain('activé');
  });

  it('reads the duplicate decision audit in all three reader languages', () => {
    const expected = {
      en: 'Possible duplicate kept as a separate patient',
      fr: 'Doublon possible conservé comme patient distinct',
      es: 'Posible duplicado conservado como paciente distinto',
    };
    for (const [language, text] of Object.entries(expected)) {
      expect(describeIn(language, 'Possible duplicate kept as a separate patient')).toBe(text);
    }
  });
  for (const [lang, labels] of Object.entries(nationalIuOperations)) {
    for (const [index, operation] of ['CREATE', 'UPDATE', 'CLEAR', 'SHOW_FULL'].entries()) {
      it(`reads the national health code ${operation} audit in ${lang} without the stored operation code`, () => {
        const prefixes: Record<string, string> = {
          en: 'Patient national health code: ',
          fr: 'Code santé du patient : ',
          es: 'Código de salud del paciente: ',
        };
        expect(describeIn(lang, `Patient national health code: ${operation}`)).toBe(
          prefixes[lang] + labels[index],
        );
      });
    }
  }
  for (const [lang, labels] of Object.entries(nationalIuOperations)) {
    for (const [index, operation] of ['CREATE', 'UPDATE', 'CLEAR', 'SHOW_FULL'].entries()) {
      it(`reads the national IU ${operation} audit in ${lang} without the stored operation code`, () => {
        const prefixes: Record<string, string> = {
          en: 'Patient unique identifier: ',
          fr: 'Identifiant unique du patient : ',
          es: 'Identificador único del paciente: ',
        };
        expect(describeIn(lang, `Patient identity: ${operation}`)).toBe(
          prefixes[lang] + labels[index],
        );
      });
    }
  }

  it('localizes the single ROI export audit with its request and scope in every language', () => {
    const stored =
      'Patient record PDF downloaded for Patient/patient-id at hospital hospital-id (7 chart entries) under ROI request request-id';
    for (const lang of ['en', 'fr', 'es']) {
      const text = describeIn(lang, stored);
      expect(text).not.toBe(stored);
      for (const value of ['patient-id', 'hospital-id', '7', 'request-id'])
        expect(text).toContain(value);
      expect(text).not.toContain('AUDIT.DESC.');
    }
  });

  it('localizes the email-change refusal when sign-in has locked the account', () => {
    const description =
      'Own email change refused: the account is locked after repeated wrong passwords';
    expect(describeIn('en', description)).toBe(
      'Email change refused: the account is locked after repeated wrong passwords',
    );
    expect(describeIn('fr', description)).toBe(
      'Changement d’e-mail refusé : le compte est verrouillé après plusieurs mots de passe incorrects',
    );
    expect(describeIn('es', description)).toBe(
      'Cambio de correo rechazado: la cuenta está bloqueada tras varias contraseñas incorrectas',
    );
  });

  it('reads the three descriptions from the report in French', () => {
    expect(describeIn('fr', 'Super-admin global-view request: GET /audit-logs')).toBe(
      'Requête du super-administrateur sur tous les hôpitaux : GET /audit-logs',
    );
    expect(describeIn('fr', 'Super-admin cross-tenant read: recent-activity (12 rows)')).toBe(
      'Lecture du super-administrateur sur tous les hôpitaux : activité récente (12 lignes)',
    );
    expect(describeIn('fr', 'Login failed: bad credentials')).toBe(
      'Échec de connexion : identifiant ou mot de passe incorrect',
    );
  });

  it('reads them in Spanish too', () => {
    expect(describeIn('es', 'Login failed: bad credentials')).toBe(
      'Error de inicio de sesión: usuario o contraseña incorrectos',
    );
    expect(
      describeIn('es', 'Super-admin cross-tenant read: hospitals/search?q=Wend (2 rows)'),
    ).toBe(
      'Búsqueda de hospitales del superadministrador en todos los hospitales «Wend» (2 filas)',
    );
  });

  it('R116-RT1-M1: reads the allergies seen while dispensing', () => {
    expect(describeIn('fr', 'Cross-hospital allergies read while dispensing')).toBe(
      'Allergies d’un autre hôpital consultées lors d’une dispensation',
    );
  });

  it('reads the performing-lab result read and the low-stock alert (#968)', () => {
    expect(describeIn('fr', 'Cross-hospital lab result read at the performing laboratory')).toBe(
      'Résultat d’analyses d’un autre hôpital consulté par le laboratoire exécutant',
    );
    expect(
      describeIn(
        'fr',
        'Low stock alert: Paracétamol 500 mg at Pharmacie centrale — 3 on hand, reorder threshold 10',
      ),
    ).toBe(
      'Alerte de stock bas : Paracétamol 500 mg à Pharmacie centrale — 3 en stock, seuil de réapprovisionnement 10',
    );
    expect(
      describeIn(
        'es',
        'Low stock alert: Paracétamol 500 mg at Pharmacie centrale — 3 on hand, reorder threshold 10',
      ),
    ).toBe(
      'Alerta de stock bajo: Paracétamol 500 mg en Pharmacie centrale — 3 disponibles, umbral de reposición 10',
    );
  });

  it('keeps the D774 and D869 readings', () => {
    expect(describeIn('fr', 'Hospital scope refused (NOT_PERMITTED)')).toContain(
      'Accès à l’hôpital refusé',
    );
    expect(describeIn('fr', 'Patient record viewed')).toBe('Dossier patient consulté');
  });

  it('reads a phrase the server writes inside a description', () => {
    expect(
      describeIn('fr', 'MFA step-up for emergency broadcast refused: mfa.stepup.notEnrolled'),
    ).toBe(
      'Confirmation à double facteur refusée pour une annonce d’urgence : aucune application d’authentification inscrite',
    );
    expect(describeIn('fr', 'Cross-hospital lab result read on the treatment relationship')).toBe(
      'Consultation d’un autre hôpital au titre de la relation de soins : résultat d’analyses',
    );
  });

  it('tells an allergy acknowledgement given at the signature from one given on edit (r23 residual)', () => {
    expect(describeIn('fr', 'Allergy override recorded at signature')).toBe(
      'Passage outre une allergie : enregistré à la signature de la prescription',
    );
    expect(describeIn('es', 'Allergy override recorded at signature')).toBe(
      'Alerta de alergia ignorada: registrada al firmar la orden',
    );
    expect(describeIn('fr', 'Allergy override recorded on edit')).toBe(
      'Passage outre une allergie : enregistré à la modification de la prescription',
    );
  });

  it('reads a code with no portal-wide label through AUDIT.CODE, and keeps an unknown one', () => {
    expect(describeIn('fr', 'CHW empanelment ended')).toBe(
      'Inscription agent de santé communautaire sur la patientèle terminée',
    );
    expect(describeIn('fr', 'Sensitivity category changed from HIV to ZZ_UNKNOWN')).toBe(
      'Catégorie de sensibilité changée de VIH à ZZ_UNKNOWN',
    );
  });

  it('keeps an optional part out when the row has none, and in when it has one', () => {
    expect(describeIn('fr', 'Purge cancelled')).toBe('Purge annulée');
    expect(describeIn('fr', 'Purge cancelled: erreur de saisie')).toBe(
      'Purge annulée : erreur de saisie',
    );
  });

  it('reads a lab approval step written in English with codes, and a legacy French row', () => {
    expect(
      describeIn(
        'es',
        'Lab test definition GLY: approval step SUBMIT_FOR_QA, new status PENDING_QA_REVIEW.',
      ),
    ).not.toContain('PENDING_QA_REVIEW');
    expect(
      describeIn(
        'en',
        "Examen de laboratoire GLY : étape d'approbation ACTIVATE, nouveau statut Actif.",
      ),
    ).toContain('Lab test definition GLY');
  });

  /**
   * QA D905 replay: HOSPITAL_ADMIN_A in ES, /audit-logs filtered on
   * "Configuración modificada", read "Prueba de laboratorio TDRP-R149285:
   * paso de aprobación Activación, nuevo estado Actif." The row predates
   * #968: French, with the status already a French label.
   */
  it('reads a stored French or Spanish status label as its code in every language (QA D905)', () => {
    const stored =
      "Examen de laboratoire TDRP-R149285 : étape d'approbation ACTIVATE, nouveau statut Actif.";
    const inSpanish = describeIn('es', stored);
    expect(inSpanish).toContain(`nuevo estado ${es.LAB.APPROVAL_STATUS.ACTIVE}.`);
    expect(inSpanish).not.toContain('Actif');
    const inEnglish = describeIn('en', stored);
    expect(inEnglish).toContain(`new status ${en.LAB.APPROVAL_STATUS.ACTIVE}.`);
    expect(inEnglish).not.toContain('Actif');

    const storedEs =
      'Prueba de laboratorio GLY: paso de aprobación SUBMIT_FOR_QA, nuevo estado Pendiente de revisión de calidad.';
    expect(describeIn('fr', storedEs)).toContain(
      `nouveau statut ${fr.LAB.APPROVAL_STATUS.PENDING_QA_REVIEW}.`,
    );
    expect(
      describeIn(
        'es',
        'Lab test definition GLY: approval step APPROVE, new status Awaiting director approval.',
      ),
    ).toContain(`nuevo estado ${es.LAB.APPROVAL_STATUS.PENDING_DIRECTOR_APPROVAL}.`);
  });

  it('keeps a stored single-director suffix out of the status, in French and Spanish rows (QA D905)', () => {
    const storedFr =
      "Examen de laboratoire GLY : étape d'approbation APPROVE, nouveau statut Approuvé (l'approbateur a aussi effectué la revue qualité).";
    const inSpanish = describeIn('es', storedFr);
    expect(inSpanish).toContain(`nuevo estado ${es.LAB.APPROVAL_STATUS.APPROVED}`);
    expect(inSpanish).toContain('(el aprobador también realizó la revisión de calidad)');
    expect(inSpanish).not.toContain('approbateur');

    const storedEs =
      'Prueba de laboratorio GLY: paso de aprobación APPROVE, nuevo estado Aprobado (el aprobador también realizó la revisión de calidad).';
    const inEnglish = describeIn('en', storedEs);
    expect(inEnglish).toMatch(/^Lab test definition GLY: approval step /);
    expect(inEnglish).toContain(
      `, new status ${en.LAB.APPROVAL_STATUS.APPROVED} (the approver also completed the QA review).`,
    );
  });

  it('reads the pre-D638 lab approval shape, and the low-stock rows written in French or Spanish (QA D905 siblings)', () => {
    const legacy = describeIn('fr', 'Lab test definition approval step ACTIVATE -> ACTIVE');
    expect(legacy).toContain('Examen de laboratoire : étape d’approbation');
    expect(legacy).toContain(`nouveau statut ${fr.LAB.APPROVAL_STATUS.ACTIVE}.`);
    expect(
      describeIn(
        'es',
        'Lab test definition approval step APPROVE -> APPROVED (the approver also completed the QA review)',
      ),
    ).toContain('(el aprobador también realizó la revisión de calidad)');

    expect(
      describeIn(
        'es',
        'Alerte de stock bas : Paracétamol 500 mg à Pharmacie centrale — 3 en stock, seuil de réapprovisionnement 10',
      ),
    ).toBe(
      'Alerta de stock bajo: Paracétamol 500 mg en Pharmacie centrale — 3 disponibles, umbral de reposición 10',
    );
    expect(
      describeIn(
        'en',
        'Alerta de stock bajo: Paracétamol 500 mg en Farmacia central — 3 disponibles, umbral de reposición 10',
      ),
    ).toBe(
      'Low stock alert: Paracétamol 500 mg at Farmacia central — 3 on hand, reorder threshold 10',
    );
  });

  /**
   * QA D894, the super-admin rows the round-15 re-test could not replay (the
   * dev super-admin had lost its role, D902): a failed login, a global-view
   * request and a cross-tenant read, in all three languages.
   */
  it('reads the super-admin rows of D894 in Spanish and English too', () => {
    expect(describeIn('es', 'Super-admin global-view request: GET /audit-logs')).toBe(
      es.AUDIT.DESC.GLOBAL_VIEW_REQUEST.replace('{{method}}', 'GET').replace(
        '{{path}}',
        '/audit-logs',
      ),
    );
    expect(describeIn('es', 'Super-admin global-view request: GET /audit-logs')).not.toContain(
      'Super-admin',
    );
    expect(
      describeIn('es', 'Super-admin cross-tenant read: recent-activity (12 rows)'),
    ).not.toContain('cross-tenant');
    expect(describeIn('es', 'Login failed: account not active')).not.toContain('Login failed');
    expect(describeIn('en', 'Login failed: bad credentials')).toBe(
      en.AUDIT.DESC.LOGIN_FAILED_BAD_CREDENTIALS,
    );
    expect(describeIn('en', 'Super-admin cross-tenant read: recent-activity (12 rows)')).toContain(
      '12',
    );
    expect(describeIn('fr', 'Login failed: account not active')).toBe(
      fr.AUDIT.DESC.LOGIN_FAILED_INACTIVE,
    );
  });

  it("R115: a support session ended without its own stop reads in the reader's language, reason included", () => {
    const reasons = [
      'the super admin signed in again',
      'the portal was reloaded',
      'the super admin signed out',
      'the support session was interrupted',
    ];
    for (const reason of reasons) {
      const french = describeIn('fr', `Ended impersonation of amina.kone (${reason})`);
      expect(french).withContext(reason).toContain('Session de support en tant que amina.kone');
      expect(french).withContext(reason).not.toContain(reason);
      expect(french)
        .withContext(reason)
        .not.toMatch(/\b(the|super admin|signed|portal|was)\b/);
      const spanish = describeIn('es', `Ended impersonation of amina.kone (${reason})`);
      expect(spanish).withContext(reason).not.toContain(reason);
    }
    expect(describeIn('fr', 'Ended impersonation of amina.kone (the super admin signed out)')).toBe(
      'Session de support en tant que amina.kone terminée (le super administrateur s’est déconnecté)',
    );
    // The plain stop, and an account name that itself ends with a bracket, still read as before.
    expect(describeIn('fr', 'Ended impersonation of amina.kone')).toBe(
      'Session de support en tant que amina.kone terminée',
    );
    expect(describeIn('en', 'Ended impersonation of amina.kone (the portal was reloaded)')).toBe(
      'Support session as amina.kone ended (the page was reloaded)',
    );
  });

  it('R115: one name for a support session in the French audit log', () => {
    const audit = fr.AUDIT as unknown as Record<string, unknown>;
    const text = JSON.stringify(audit);
    expect(text).not.toMatch(/Emprunt d’identité|Identité empruntée|emprunté l’identité/);
    expect(text).not.toContain('session d’assistance');
    expect(JSON.stringify(fr.IMPERSONATION)).not.toContain('session d’assistance');
  });

  it("R115: a discharge made in the application reads in the reader's language", () => {
    expect(describeIn('fr', 'Stay discharged')).toBe(fr.AUDIT.DESC.ADMISSION_DISCHARGED);
    expect(describeIn('fr', 'Stay discharged')).not.toContain('discharged');
    expect(describeIn('es', 'Stay discharged')).toBe(es.AUDIT.DESC.ADMISSION_DISCHARGED);
    // R117: with urgent alerts still open, confirmed by the physician.
    const open =
      'Stay discharged with urgent alerts not acknowledged (2), confirmed by the discharging physician';
    expect(describeIn('fr', open)).toBe(
      fr.AUDIT.DESC.ADMISSION_DISCHARGED_ALERTS_OPEN.replace('{{count}}', '2'),
    );
  });

  it('every pattern has its text in all three locales, and every phrase group it uses exists', () => {
    const missing: string[] = [];
    for (const [lang, bundle] of Object.entries({ en, fr, es })) {
      const audit = (bundle as unknown as { AUDIT: Record<string, Record<string, string>> }).AUDIT;
      for (const pattern of AUDIT_DESCRIPTION_PATTERNS) {
        const leaf = pattern.key.replace('AUDIT.DESC.', '');
        if (typeof audit['DESC'][leaf] !== 'string') missing.push(`${lang}: ${pattern.key}`);
        for (const domain of Object.values(pattern.localise ?? {})) {
          if (domain.startsWith('phrase:') && !audit[domain.slice('phrase:'.length)]) {
            missing.push(`${lang}: AUDIT.${domain.slice('phrase:'.length)}`);
          }
        }
      }
    }
    expect(missing).toEqual([]);
  });

  it('every placeholder a text uses is a parameter its pattern captures', () => {
    const wrong: string[] = [];
    for (const pattern of AUDIT_DESCRIPTION_PATTERNS) {
      const leaf = pattern.key.replace('AUDIT.DESC.', '');
      for (const [lang, bundle] of Object.entries({ en, fr, es })) {
        const text =
          (bundle as unknown as { AUDIT: { DESC: Record<string, string> } }).AUDIT.DESC[leaf] ?? '';
        for (const [, name] of text.matchAll(/\{\{\s*(\w+)\s*\}\}/g)) {
          if (!(pattern.params ?? []).includes(name))
            wrong.push(`${lang}: ${pattern.key} {{${name}}}`);
        }
      }
    }
    expect(wrong).toEqual([]);
  });

  /**
   * QA D908: in English the approval steps ACTIVATE and APPROVE showed raw,
   * because their labels ("Activate", "Approve") read exactly like the
   * prettified code and label() took that as "no label". SUBMIT_FOR_QA, whose
   * label differs, read correctly.
   */
  it('reads an approval step whose English label looks like its code (QA D908)', () => {
    const activate = describeIn(
      'en',
      'Lab test definition GLY: approval step ACTIVATE, new status ACTIVE.',
    );
    expect(activate).toBe(
      `Lab test definition GLY: approval step ${en.PORTAL.ENUM.LAB_DEFINITION_ACTION.ACTIVATE}, new status ${en.LAB.APPROVAL_STATUS.ACTIVE}.`,
    );
    expect(
      describeIn('en', 'Lab test definition GLY: approval step APPROVE, new status APPROVED.'),
    ).toContain(`approval step ${en.PORTAL.ENUM.LAB_DEFINITION_ACTION.APPROVE},`);
    // A token with no label anywhere is still an identifier, kept as written.
    expect(describeIn('en', 'Sensitivity category changed from HIV to ZZ_UNKNOWN')).toContain(
      'ZZ_UNKNOWN',
    );
  });

  it('reads a staff deactivation that switched a role off (QA D907)', () => {
    const row = "Revoked role 'ROLE_NURSE' from Qa Veilleur: staff record deactivated";
    expect(describeIn('fr', row)).toBe(
      fr.AUDIT.DESC.ROLE_REVOKED_STAFF_DEACTIVATED.replace(
        '{{role}}',
        fr.PORTAL.ENUM.ROLE.NURSE,
      ).replace('{{name}}', 'Qa Veilleur'),
    );
    expect(describeIn('es', row)).not.toContain('ROLE_NURSE');
  });

  it('names the super-admin recent-activity read in French and Spanish (QA D909)', () => {
    translate.use('fr');
    expect(service.entityLabel('RECENT_ACTIVITY_BUNDLE')).toBe(
      fr.PORTAL.ENUM.AUDIT_ENTITY_TYPE.RECENT_ACTIVITY_BUNDLE,
    );
    translate.use('es');
    expect(service.entityLabel('RECENT_ACTIVITY_BUNDLE')).not.toBe('Recent Activity Bundle');
  });

  it('describes the profile activity the same way', () => {
    expect(describeIn('fr', 'Refresh token revoked on logout (jti=abc)')).toBe(
      'Jeton de renouvellement révoqué à la déconnexion (jti=abc)',
    );
  });
});

describe('AuditDescriptionService: adolescent confidentiality age (r66 D2904)', () => {
  let translate: TranslateService;
  let service: AuditDescriptionService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', en);
    translate.setTranslation('fr', fr);
    translate.setTranslation('es', es);
    service = TestBed.inject(AuditDescriptionService);
  });

  const describeIn = (lang: string, age: number) => {
    translate.use(lang);
    return service.describe({ eventDescription: `Adolescent confidentiality age set to ${age}` });
  };

  it('counts 0 and 1 in the singular in French (it read « 0 ans », « 1 ans »)', () => {
    expect(describeIn('fr', 0)).toBe('Âge de confidentialité des adolescents fixé à 0 an');
    expect(describeIn('fr', 1)).toBe('Âge de confidentialité des adolescents fixé à 1 an');
    expect(describeIn('fr', 2)).toBe('Âge de confidentialité des adolescents fixé à 2 ans');
    expect(describeIn('fr', 10)).toBe('Âge de confidentialité des adolescents fixé à 10 ans');
    expect(describeIn('fr', 11)).toBe('Âge de confidentialité des adolescents fixé à 11 ans');
    expect(describeIn('fr', 18)).toBe('Âge de confidentialité des adolescents fixé à 18 ans');
  });

  it('keeps each language’s own plural: Spanish « 0 años », « 1 año »; English has no unit', () => {
    expect(describeIn('es', 0)).toBe(
      'Edad de confidencialidad de los adolescentes fijada en 0 años',
    );
    expect(describeIn('es', 1)).toBe(
      'Edad de confidencialidad de los adolescentes fijada en 1 año',
    );
    expect(describeIn('es', 12)).toBe(
      'Edad de confidencialidad de los adolescentes fijada en 12 años',
    );
    expect(describeIn('en', 1)).toBe('Adolescent confidentiality age set to 1');
    expect(describeIn('en', 12)).toBe('Adolescent confidentiality age set to 12');
  });
});

describe('AUDIT_DESCRIPTION_PATTERNS: emergency blood release', () => {
  const of = (key: string) => AUDIT_DESCRIPTION_PATTERNS.find((p) => p.key === key)!;
  const tail = ', O negative stated not obtainable in time, stock shown a,b,+40';

  it('each sentence the service writes finds its own pattern first', () => {
    const samples: [string, string][] = [
      [
        'Emergency uncrossmatched release of blood unit u against transfusion request r',
        'AUDIT.DESC.EMERGENCY_BLOOD_RELEASED',
      ],
      [
        // QA D3906: the « ajouter une unité » step.
        'Blood unit u added beyond the units requested on transfusion request r: unit 2 of 1 requested',
        'AUDIT.DESC.BLOOD_UNIT_ADDED_BEYOND_REQUEST',
      ],
      [
        'Emergency O positive release decision recorded for blood unit u against transfusion request r',
        'AUDIT.DESC.O_POSITIVE_RELEASE_DECIDED',
      ],
      [
        'Emergency O positive release countersigned: decision d',
        'AUDIT.DESC.O_POSITIVE_RELEASE_COUNTERSIGNED',
      ],
      [
        'Incompatible release decision recorded for blood unit u against transfusion request r',
        'AUDIT.DESC.INCOMPATIBLE_RELEASE_DECIDED',
      ],
      [
        'Incompatible release countersigned: decision d',
        'AUDIT.DESC.INCOMPATIBLE_RELEASE_COUNTERSIGNED',
      ],
      [
        'Incompatible release monitoring recorded: decision d',
        'AUDIT.DESC.INCOMPATIBLE_RELEASE_MONITORING_RECORDED',
      ],
      [
        'Incompatible release countersignature overdue, escalated to the laboratory director: decision d',
        'AUDIT.DESC.INCOMPATIBLE_COUNTERSIGN_OVERDUE',
      ],
      ['Incompatible release fallback setting changed', 'AUDIT.DESC.INCOMPATIBLE_PROTOCOL_CHANGED'],
      [
        'Emergency O positive release countersignature overdue, escalated to the laboratory director: decision d',
        'AUDIT.DESC.O_POSITIVE_COUNTERSIGN_OVERDUE',
      ],
      [
        'Emergency release on a documented O positive decision of blood unit u against transfusion request r',
        'AUDIT.DESC.EMERGENCY_BLOOD_RELEASED_O_POSITIVE',
      ],
      [
        'Emergency release on a documented O positive decision of blood unit u against transfusion request r' +
          tail,
        'AUDIT.DESC.EMERGENCY_BLOOD_RELEASED_O_POSITIVE_STATED',
      ],
      [
        'Emergency release, serologically incompatible, of blood unit u against transfusion request r',
        'AUDIT.DESC.EMERGENCY_BLOOD_RELEASED_INCOMPATIBLE',
      ],
      [
        'Emergency release, serologically incompatible, of blood unit u against transfusion request r' +
          tail,
        'AUDIT.DESC.EMERGENCY_BLOOD_RELEASED_INCOMPATIBLE_STATED',
      ],
    ];
    for (const [sentence, key] of samples) {
      expect(of(key).re.test(sentence)).withContext(key).toBeTrue();
      expect(AUDIT_DESCRIPTION_PATTERNS.find((p) => p.re.test(sentence))?.key).toBe(key);
    }
  });
});

describe('AuditDescriptionService: routes that name their own action (QA D4226, round 81)', () => {
  let translate: TranslateService;
  let service: AuditDescriptionService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', en);
    translate.setTranslation('fr', fr);
    translate.setTranslation('es', es);
    service = TestBed.inject(AuditDescriptionService);
  });

  it('a mailed invoice reads « Envoi de la facture par e-mail », not « Création : Facture »', () => {
    translate.use('fr');
    const row = { eventDescription: 'POST /billing-invoices/{id}/email', entityType: 'INVOICE' };
    expect(service.describe(row)).toBe('Envoi de la facture par e-mail');
    expect(
      service.describe({ ...row, eventDescription: 'POST /api/billing-invoices/{id}/email' }),
    ).toBe('Envoi de la facture par e-mail');
    translate.use('en');
    expect(service.describe(row)).toBe('Invoice sent by e-mail');
  });

  it('guard: every named route has its text in the three locales', () => {
    const read = (bundle: unknown, key: string): unknown =>
      key
        .split('.')
        .reduce<unknown>((node, part) => (node as Record<string, unknown>)?.[part], bundle);
    for (const [route, key] of Object.entries(WRITE_ROUTE_KEYS)) {
      expect(route)
        .withContext(route)
        .toMatch(/^(POST|PUT|PATCH|DELETE) \/\S+$/);
      for (const bundle of [en, fr, es]) {
        expect(typeof read(bundle, key))
          .withContext(`${key}`)
          .toBe('string');
      }
    }
  });

  it('another write on the invoice still reads as a generic write', () => {
    translate.use('fr');
    expect(
      service.describe({ eventDescription: 'POST /billing-invoices/{id}/items', entityType: 'X' }),
    ).not.toBe('Envoi de la facture par e-mail');
  });

  it('reads the masked recipients, their kind and the reason from the row details', () => {
    const detail = auditRowDetail(
      JSON.stringify({
        invoiceEmailRecipients: [
          { recipient: 'r***@wendpanga.test', recipientKind: 'GUARANTOR', guarantorId: 'g-1' },
          { recipient: 'e***@autre-domaine.test', recipientKind: 'OTHER' },
        ],
        attachment: true,
        reason: ' Employeur du patient ',
      }),
    );
    expect(detail).toEqual({
      recipients: [
        { recipient: 'r***@wendpanga.test', recipientKind: 'GUARANTOR' },
        { recipient: 'e***@autre-domaine.test', recipientKind: 'OTHER' },
      ],
      reason: 'Employeur du patient',
      attachment: true,
    });
  });

  // Review of #1411: an acknowledgement given by the author who also ordered the study says so in the journal.
  it('reads whether a critical result was acknowledged by its sender, who also ordered it', () => {
    expect(
      auditRowDetail(JSON.stringify({ criticalAcknowledgement: true, selfAcknowledged: true })),
    ).toEqual({ recipients: [], reason: null, attachment: null, selfAcknowledged: true });
    expect(auditRowDetail(JSON.stringify({ criticalReadBack: true, selfAcknowledged: false })))
      .withContext('a receiving clinician')
      .toEqual({ recipients: [], reason: null, attachment: null, selfAcknowledged: false });
  });

  it('QA D4283: a family-access grant shows who received it and the sections shared', () => {
    const detail = auditRowDetail(
      JSON.stringify({
        beneficiary: 'moussa.aidant',
        relationship: 'PARENT',
        sections: 'MEDICATIONS,LAB_RESULTS',
        expiresAt: null,
      }),
    );
    expect(detail).toEqual({
      recipients: [],
      reason: null,
      attachment: null,
      beneficiary: 'moussa.aidant',
      relationship: 'PARENT',
      sections: 'MEDICATIONS,LAB_RESULTS',
    });
    expect(WRITE_ROUTE_KEYS['POST /me/patient/proxies']).toBe(
      'AUDIT.WRITE_ROUTE.FAMILY_ACCESS_GRANTED',
    );
    expect(WRITE_ROUTE_KEYS['DELETE /me/patient/proxies/{proxyId}']).toBe(
      'AUDIT.WRITE_ROUTE.FAMILY_ACCESS_REVOKED',
    );
  });

  it('a row with no details, broken details or nothing to show has no detail', () => {
    expect(auditRowDetail(null)).toBeNull();
    expect(auditRowDetail('')).toBeNull();
    expect(auditRowDetail('not json')).toBeNull();
    expect(auditRowDetail('{"count":3}')).toBeNull();
    expect(auditRowDetail('[1,2]')).toBeNull();
  });

  it('every recipient kind the server writes has its label in the three locales', () => {
    for (const kind of ['PATIENT', 'GUARANTOR', 'OTHER']) {
      for (const bundle of [en, fr, es]) {
        const kinds = (bundle as { AUDIT: { RECIPIENT_KIND: Record<string, string> } }).AUDIT
          .RECIPIENT_KIND;
        expect(kinds[kind]).withContext(kind).toBeTruthy();
      }
    }
  });
});

describe('AuditDescriptionService: administration writes name their target (QA r111 P3-06/07)', () => {
  let service: AuditDescriptionService;
  let translate: TranslateService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', en);
    translate.setTranslation('fr', fr);
    translate.setTranslation('es', es);
    service = TestBed.inject(AuditDescriptionService);
  });

  const row = (eventDescription: string, details?: object, entityType = 'STAFF') => ({
    eventDescription,
    entityType,
    details: details ? JSON.stringify(details) : null,
  });

  it('reads a staff deactivation as « Désactivation », naming the person, never « Suppression »', () => {
    const r = row('DELETE /staff/{id}', {
      target: 'Essai FICTIF',
      changes: [{ field: 'active', from: 'true', to: 'false' }],
    });
    const expected: Record<string, string> = {
      en: 'Deactivation: Essai FICTIF',
      fr: 'Désactivation : Essai FICTIF',
      es: 'Desactivación: Essai FICTIF',
    };
    for (const lang of ['en', 'fr', 'es']) {
      translate.use(lang);
      expect(service.describe(r)).toBe(expected[lang]);
      expect(service.describe(r)).not.toMatch(/Suppression|Deleted|Eliminad/);
    }
  });

  it('names a template by its day in the reader’s language and its hours', () => {
    const r = row(
      'POST /session-templates',
      { target: 'Essai FICTIF · 08:00–11:00', day: 'SUNDAY' },
      'SESSION_TEMPLATE',
    );
    translate.use('fr');
    expect(service.describe(r)).toBe('Modèle de séance créé : Dimanche Essai FICTIF · 08:00–11:00');
    translate.use('es');
    expect(service.describe(r)).toContain('Domingo');
    translate.use('en');
    expect(service.describe(r)).toContain('Sunday');
  });

  it('says how many slots a generation made, a run that made none included', () => {
    const r = row(
      'POST /slots/generate',
      {
        slotsCreated: 0,
        skippedExisting: 16,
        templatesApplied: 3,
        from: '2026-12-20',
        to: '2026-12-27',
      },
      'SLOT',
    );
    for (const lang of ['en', 'fr', 'es']) {
      translate.use(lang);
      const text = service.describe(r);
      expect(text).toContain('0');
      expect(text).toContain('16');
      expect(text).not.toContain('{{');
      expect(text).not.toContain('AUDIT.');
    }
    // A row written before the counts were kept still reads as the action.
    translate.use('fr');
    expect(service.describe(row('POST /slots/generate', undefined, 'SLOT'))).toBe(
      'Génération de créneaux',
    );
  });

  it('R115-P3-08: says how many slots a generation reopened', () => {
    const r = row(
      'POST /slots/generate',
      {
        slotsCreated: 0,
        skippedExisting: 4,
        slotsReopened: 20,
        templatesApplied: 3,
        from: '2026-12-21',
        to: '2026-12-30',
      },
      'SLOT',
    );
    translate.use('fr');
    expect(service.describe(r)).toContain(
      'Génération de créneaux : 0 créés, 20 rouverts, 4 déjà existants (',
    );
    for (const lang of ['en', 'es']) {
      translate.use(lang);
      const text = service.describe(r);
      expect(text).toContain('20');
      expect(text).toContain('4');
      expect(text).not.toContain('{{');
      expect(text).not.toContain('AUDIT.');
    }
    // A run that reopened none still says so; a row written before the count was kept does not invent one.
    translate.use('fr');
    expect(
      service.describe(
        row(
          'POST /slots/generate',
          { slotsCreated: 2, skippedExisting: 1, slotsReopened: 0 },
          'SLOT',
        ),
      ),
    ).toContain('0 rouverts');
    expect(
      service.describe(
        row('POST /slots/generate', { slotsCreated: 2, skippedExisting: 1 }, 'SLOT'),
      ),
    ).not.toContain('rouvert');
  });

  it('falls back to the entity on a row written before targets were kept', () => {
    translate.use('fr');
    const text = service.describe(row('DELETE /staff/{id}'));
    expect(text.startsWith('Désactivation : ')).toBeTrue();
    expect(text).not.toContain('{{');
  });

  it('shows the field changes, old → new, in the reader’s language', () => {
    const detail = auditRowDetail(
      JSON.stringify({
        target: 'Consultation FICTIF',
        changes: [
          { field: 'active', from: 'true', to: 'false' },
          { field: 'dayOfWeek', from: 'SUNDAY', to: 'MONDAY' },
          { field: 'bedCapacity', from: '4', to: '6' },
        ],
      }),
    );
    expect(detail?.changes?.length).toBe(3);
    translate.use('fr');
    expect(service.fieldLabel('active')).toBe('État');
    expect(service.fieldValue('active', 'false')).toBe('Inactif');
    expect(service.fieldValue('dayOfWeek', 'MONDAY')).toBe('Lundi');
    expect(service.fieldLabel('bedCapacity')).toBe('Lits');
    expect(service.fieldValue('endDate', null)).toBe('—');
    // QA r117 RT-N: an allergy edit's verification status, before and after.
    expect(service.fieldLabel('verificationStatus')).toBe('Vérification');
    expect(service.fieldValue('verificationStatus', 'ENTERED_IN_ERROR')).toBe('Saisie par erreur');
    expect(service.fieldValue('verificationStatus', 'CONFIRMED')).toBe('Confirmée');
    translate.use('es');
    expect(service.fieldValue('active', 'true')).toBe('Activo');
    translate.use('en');
    expect(service.fieldLabel('dayOfWeek')).toBe('Day');
  });

  it('reads a break-glass review outcome as its label, never the raw code (P3-07)', () => {
    const expected: Record<string, string> = {
      en: 'Emergency access reviewed: Justified — test note (FICTIF).',
      fr: 'Accès d’urgence revu : Justifié — test note (FICTIF).',
      es: 'Acceso de emergencia revisado: Justificado — test note (FICTIF).',
    };
    for (const lang of ['en', 'fr', 'es']) {
      translate.use(lang);
      const text = service.describe({
        eventDescription: 'Break-the-glass session reviewed: JUSTIFIED — test note (FICTIF).',
      });
      expect(text).toBe(expected[lang]);
      expect(text).not.toContain('JUSTIFIED');
      expect(
        service.describe({ eventDescription: 'Break-the-glass session reviewed: NOT_JUSTIFIED' }),
      ).not.toContain('NOT_JUSTIFIED');
    }
  });
});
