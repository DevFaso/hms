import { suspensionIsCurrent } from './lifecycle-suspension';

describe('suspensionIsCurrent (QA D6310)', () => {
  it('is current only while the tenant is suspended', () => {
    expect(suspensionIsCurrent('SUSPENDED')).toBeTrue();
    for (const state of ['ACTIVE', 'ARCHIVED', 'PENDING_PURGE', 'PURGED', null, undefined]) {
      expect(suspensionIsCurrent(state)).withContext(String(state)).toBeFalse();
    }
  });
});
