import { isStartableVisit, startSkipsTriage, visitStatusOfWorklist } from './encounter-start';

/** QA r118 (M-4): the visits that can be started, the server's rule. */
describe('core/encounter-start: which visits can be started', () => {
  it('a patient who is here and not yet seen, triaged or not', () => {
    expect(isStartableVisit('ARRIVED')).toBeTrue();
    expect(isStartableVisit('TRIAGE')).toBeTrue();
    expect(isStartableVisit('WAITING_FOR_PHYSICIAN')).toBeTrue();
  });

  it('never a visit whose patient has not arrived, is being seen, or is closed', () => {
    for (const status of [
      'SCHEDULED',
      'IN_PROGRESS',
      'AWAITING_RESULTS',
      'READY_FOR_DISCHARGE',
      'COMPLETED',
      'CANCELLED',
      'LEFT_WITHOUT_BEING_SEEN',
      '',
      null,
      undefined,
    ]) {
      expect(isStartableVisit(status)).withContext(String(status)).toBeFalse();
    }
  });

  it('a start before the triage is done skips it; after it, nothing is skipped', () => {
    expect(startSkipsTriage('ARRIVED')).toBeTrue();
    expect(startSkipsTriage('TRIAGE')).toBeTrue();
    expect(startSkipsTriage('WAITING_FOR_PHYSICIAN')).toBeFalse();
    expect(startSkipsTriage('IN_PROGRESS')).toBeFalse();
    expect(startSkipsTriage(null)).toBeFalse();
  });

  it("reads the doctor worklist's own status words", () => {
    expect(visitStatusOfWorklist('CHECKED_IN')).toBe('ARRIVED');
    expect(visitStatusOfWorklist('TRIAGE')).toBe('TRIAGE');
    expect(visitStatusOfWorklist('WAITING')).toBe('WAITING_FOR_PHYSICIAN');
    expect(visitStatusOfWorklist('IN_PROGRESS')).toBeNull();
    expect(visitStatusOfWorklist('SCHEDULED')).toBeNull();
    expect(visitStatusOfWorklist(undefined)).toBeNull();
  });
});
