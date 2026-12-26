import { hasPlanOverage, HospitalPlan } from './hospital-plan';

describe('Hospital subscription warnings', () => {
  const plan: HospitalPlan = {
    name: 'Test',
    modules: [],
    retained: [],
    used: 2,
    allowed: 2,
    endsAt: null,
  };

  it('warns about additional staff without affecting an unsubscribed hospital', () => {
    expect(hasPlanOverage(plan)).toBeFalse();
    expect(hasPlanOverage({ ...plan, used: 3 })).toBeTrue();
    expect(hasPlanOverage({ ...plan, name: null, used: 3 })).toBeFalse();
  });

  it('reports use outside the plan including vital modules', () => {
    for (const key of ['emergency', 'maternity', 'admissions', 'blood-bank', 'pharmacy', 'lab']) {
      expect(hasPlanOverage({ ...plan, retained: [key] }))
        .withContext(key)
        .toBeTrue();
    }
  });
});
