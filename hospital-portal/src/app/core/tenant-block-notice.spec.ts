import { HttpErrorResponse, HttpHeaders } from '@angular/common/http';

import en from '../../assets/i18n/en.json';
import es from '../../assets/i18n/es.json';
import fr from '../../assets/i18n/fr.json';
import { tenantBlockMessage, tenantBlockOf } from './tenant-block-notice';

function refusal(
  status: number,
  body: unknown,
  headers?: Record<string, string>,
): HttpErrorResponse {
  return new HttpErrorResponse({ status, error: body, headers: new HttpHeaders(headers ?? {}) });
}

describe('tenantBlockOf (r123 PC-2)', () => {
  it('reads the suspended facility and its reason', () => {
    expect(
      tenantBlockOf(
        refusal(423, {
          error: 'tenant_blocked',
          code: 'HOSPITAL_SUSPENDED',
          facilityName: ' Centre Test ',
          reason: 'Audit en cours',
        }),
      ),
    ).toEqual({
      code: 'HOSPITAL_SUSPENDED',
      facilityName: 'Centre Test',
      reason: 'Audit en cours',
    });
  });

  it('keeps a suspension without a written reason, and never a reason without a facility', () => {
    expect(
      tenantBlockOf(
        refusal(423, {
          error: 'tenant_blocked',
          code: 'HOSPITAL_SUSPENDED',
          facilityName: 'C',
          reason: ' ',
        }),
      ),
    ).toEqual({ code: 'HOSPITAL_SUSPENDED', facilityName: 'C', reason: null });
    expect(
      tenantBlockOf(
        refusal(423, { error: 'tenant_blocked', code: 'HOSPITAL_SUSPENDED', reason: 'x' }),
      ),
    ).toEqual({ code: 'TENANT_BLOCKED', facilityName: null, reason: null });
  });

  it('reads the general block from the body or, without a body, from the header', () => {
    const general = { code: 'TENANT_BLOCKED' as const, facilityName: null, reason: null };
    expect(
      tenantBlockOf(refusal(423, { error: 'tenant_blocked', code: 'TENANT_BLOCKED' })),
    ).toEqual(general);
    expect(tenantBlockOf(refusal(423, null, { 'X-Block-Reason': 'tenant-lifecycle' }))).toEqual(
      general,
    );
  });

  it('is not any other refusal', () => {
    expect(tenantBlockOf(refusal(423, { message: 'Account locked.' }))).toBeNull();
    expect(tenantBlockOf(refusal(403, { error: 'tenant_blocked' }))).toBeNull();
    expect(tenantBlockOf(new Error('x'))).toBeNull();
  });
});

describe('tenantBlockMessage (r123 PC-2)', () => {
  const login = (bundle: unknown): Record<string, string> =>
    (bundle as { LOGIN: Record<string, string> }).LOGIN;

  it('picks the sentence that fits what is known', () => {
    expect(
      tenantBlockMessage({ code: 'HOSPITAL_SUSPENDED', facilityName: 'C', reason: 'r' }),
    ).toEqual({
      key: 'LOGIN.FACILITY_SUSPENDED_REASON',
      params: { facility: 'C', reason: 'r' },
    });
    expect(
      tenantBlockMessage({ code: 'HOSPITAL_SUSPENDED', facilityName: 'C', reason: null }),
    ).toEqual({
      key: 'LOGIN.FACILITY_SUSPENDED',
      params: { facility: 'C' },
    });
    expect(
      tenantBlockMessage({ code: 'TENANT_BLOCKED', facilityName: null, reason: null }).key,
    ).toBe('LOGIN.TENANT_BLOCKED');
  });

  it('has its three sentences in English, French and Spanish, naming the facility and the reason', () => {
    for (const bundle of [en, fr, es]) {
      const sentences = login(bundle);
      expect(sentences['FACILITY_SUSPENDED']).toContain('{{facility}}');
      expect(sentences['FACILITY_SUSPENDED_REASON']).toContain('{{facility}}');
      expect(sentences['FACILITY_SUSPENDED_REASON']).toContain('{{reason}}');
      expect(sentences['TENANT_BLOCKED']).toBeTruthy();
    }
    expect(login(fr)['FACILITY_SUSPENDED']).not.toBe(login(en)['FACILITY_SUSPENDED']);
    expect(login(es)['FACILITY_SUSPENDED']).not.toBe(login(en)['FACILITY_SUSPENDED']);
  });
});
