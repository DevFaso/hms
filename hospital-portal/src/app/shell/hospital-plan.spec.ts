import { planAllowsRoute } from './hospital-plan';

describe('Hospital subscription navigation', () => {
  it('preserves emergency care even without subscribed modules', () => {
    for (const path of [
      '/emergency',
      '/triage',
      '/transfers',
      '/admissions',
      '/bed-board',
      '/maternity',
      '/transfusions',
      '/urgent-alerts/incidents',
    ]) {
      expect(planAllowsRoute(path, [])).withContext(path).toBeTrue();
    }
  });

  it('keeps legacy hospitals open and filters excluded modules', () => {
    for (const path of [
      '/pharmacy/inventory',
      '/lab-results',
      '/imaging',
      '/billing',
      '/microbiology',
    ]) {
      expect(planAllowsRoute(path, null)).toBeTrue();
      expect(planAllowsRoute(path, [])).withContext(path).toBeFalse();
    }
    expect(planAllowsRoute('/lab-release-worklist', ['lab'])).toBeTrue();
  });
});
