import { governanceNameKey, isPlatformGovernanceCode } from './default-names';

describe('governanceNameKey (QA D4318)', () => {
  it('reads a platform-written name through its key', () => {
    expect(governanceNameKey('Default Password Policy')).toBe(
      'ADMIN_GOV.DEFAULT_NAME.PASSWORD_POLICY',
    );
    expect(governanceNameKey(' Session Timeout ')).toBe('ADMIN_GOV.DEFAULT_NAME.SESSION_TIMEOUT');
  });

  it('leaves a name a person typed as it is', () => {
    expect(governanceNameKey('Politique maison')).toBeNull();
    expect(governanceNameKey(null)).toBeNull();
  });

  // QA D4318 (r82): the seeded descriptions read in words, and the seeded codes are not shown.
  it('reads a platform-written description through its key, and knows the platform codes', () => {
    expect(governanceNameKey('Default access control rules for healthcare organizations')).toBe(
      'ADMIN_GOV.DEFAULT_DESCRIPTION.ACCESS_CONTROL',
    );
    expect(isPlatformGovernanceCode('DEFAULT_ACCESS_CONTROL')).toBeTrue();
    expect(isPlatformGovernanceCode('MA_POLITIQUE')).toBeFalse();
  });
});
