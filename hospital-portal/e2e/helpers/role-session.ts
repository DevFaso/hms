import type { Page } from '@playwright/test';

import { fakeToken, seedTabSession } from './tab-session';

export const TEST_ID = '00000000-0000-0000-0000-00000000cd12';

/**
 * Sign the SPA in as one role against the mocked backend (same token and
 * session-bootstrap shape the routed a11y inventory uses), and block every
 * request that leaves the dev server so no test reaches a real provider.
 */
export async function signInAs(page: Page, role: string, baseURL: string): Promise<void> {
  const origin = new URL(baseURL).origin;
  await page.route('**/*', (route) => {
    const url = new URL(route.request().url());
    return url.origin === origin ? route.fallback() : route.abort('blockedbyclient');
  });
  const profile = {
    id: TEST_ID,
    username: 'layout-guard',
    email: 'layout@example.invalid',
    active: true,
    roles: [role],
    primaryHospitalId: TEST_ID,
    primaryHospitalName: 'Centre Hospitalier Wend-Panga',
    hospitalIds: [TEST_ID],
  };
  await seedTabSession(
    page,
    fakeToken(
      { sub: profile.username, uid: profile.id, roles: profile.roles, exp: 9999999999 },
      'layout-signature',
    ),
  );
  // GET /me/hospital carries the write capabilities the portal gates actions on (lane K-W12).
  // A member of the hospital may write; a platform administrator holding no role there reads only,
  // as the server decides. Registered first, so a test routing /me/hospital itself still wins.
  const canWrite = role !== 'ROLE_SUPER_ADMIN';
  await page.route('**/api/me/hospital', (route) =>
    route.fulfill({
      json: {
        id: TEST_ID,
        name: profile.primaryHospitalName,
        capabilities: {
          clinicalWrite: canWrite,
          moneyWrite: canWrite,
          dispensingWrite: canWrite,
          stockWrite: canWrite,
          recordReleaseDecide: canWrite,
          appointmentWrite: canWrite,
          patientRecordWrite: canWrite,
        },
      },
    }),
  );
  await page.route('**/api/auth/session/bootstrap', (route) =>
    route.fulfill({
      json: {
        ...profile,
        userId: TEST_ID,
        authSource: 'internal',
        superAdmin: role === 'ROLE_SUPER_ADMIN',
        hospitalAdmin: role === 'ROLE_HOSPITAL_ADMIN',
        primaryHospitalId: TEST_ID,
        permittedHospitalIds: [TEST_ID],
        staffId: TEST_ID,
        patientId: TEST_ID,
      },
    }),
  );
  // Synthetic capabilities for this one-role fixture. The production portal
  // reads these flags from the server; tests must model that response too.
  const clinical = [
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_SURGEON',
    'ROLE_RADIOLOGIST',
    'ROLE_ANESTHESIOLOGIST',
    'ROLE_PHYSIOTHERAPIST',
    'ROLE_IMAGING_TECHNICIAN',
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_TECHNICIAN',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_DIRECTOR',
    'ROLE_PHARMACIST',
    'ROLE_PHARMACY_VERIFIER',
  ].includes(role);
  await page.route('**/api/me/hospital', (route) =>
    route.fulfill({
      json: {
        id: route.request().headers()['x-hospital-id'] || TEST_ID,
        name: 'Centre Hospitalier Wend-Panga',
        capabilities: {
          clinicalWrite: clinical,
          moneyWrite: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_ACCOUNTANT',
            'ROLE_CLAIMS_REVIEWER',
            'ROLE_RECEPTIONIST',
            'ROLE_PHARMACIST',
          ].includes(role),
          dispensingWrite: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
          ].includes(role),
          stockWrite: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
            'ROLE_INVENTORY_CLERK',
            'ROLE_STORE_MANAGER',
          ].includes(role),
          recordReleaseDecide: ['ROLE_DOCTOR', 'ROLE_HOSPITAL_ADMIN'].includes(role),
          appointmentWrite: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_STAFF',
            'ROLE_RECEPTIONIST',
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
          ].includes(role),
          patientRecordWrite: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_RECEPTIONIST',
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_BILLING_SPECIALIST',
          ].includes(role),
        },
      },
    }),
  );
}
