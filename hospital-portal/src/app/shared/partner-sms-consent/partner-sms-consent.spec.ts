import {
  emptyPartnerSmsConsent,
  partnerSmsConsentComplete,
  partnerSmsConsentPayload,
} from './partner-sms-consent';

describe('partner SMS consent (K4-M3 rule (a))', () => {
  it('is incomplete until both statements are read and the agreement is attested', () => {
    const form = emptyPartnerSmsConsent();
    expect(partnerSmsConsentComplete(form)).toBeFalse();
    form.freeChoiceStatementRead = true;
    form.smsRiskStatementRead = true;
    expect(partnerSmsConsentComplete(form)).toBeFalse();
    form.patientAgreed = true;
    expect(partnerSmsConsentComplete(form)).toBeTrue();
  });

  it('needs the relationship when someone else consents for the patient', () => {
    const form = {
      ...emptyPartnerSmsConsent(),
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
      patientAgreed: true,
      representativeName: 'Awa Ouédraogo',
    };
    expect(partnerSmsConsentComplete(form)).toBeFalse();
    form.representativeRelationship = 'Mère';
    expect(partnerSmsConsentComplete(form)).toBeTrue();
  });

  it('sends a verbal attestation and never the on-screen agreement tick', () => {
    const payload = partnerSmsConsentPayload({
      ...emptyPartnerSmsConsent(),
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
      patientAgreed: true,
      language: 'MOORE',
      interpreterUsed: true,
    });
    expect(payload).toEqual({
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
      method: 'VERBAL_ATTESTED',
      language: 'MOORE',
      interpreterUsed: true,
    });
    expect('patientAgreed' in payload).toBeFalse();
  });
});
