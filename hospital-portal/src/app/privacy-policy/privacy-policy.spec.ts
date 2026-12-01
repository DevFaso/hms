import { initialPolicyLang } from './privacy-policy';

describe('privacy policy language (QA D5008)', () => {
  it('follows the language chosen in the portal before the browser language', () => {
    expect(initialPolicyLang('en', 'fr-FR')).toBe('en');
    expect(initialPolicyLang('fr', 'en-US')).toBe('fr');
    expect(initialPolicyLang('es', 'fr-FR')).toBe('en');
  });

  it('falls back on the browser language when the portal has no choice', () => {
    expect(initialPolicyLang(null, 'fr-BF')).toBe('fr');
    expect(initialPolicyLang(null, 'en-GB')).toBe('en');
    expect(initialPolicyLang(null, '')).toBe('en');
  });
});
