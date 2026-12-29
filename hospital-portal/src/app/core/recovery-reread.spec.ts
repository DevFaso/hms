import { RecoveryReread } from './recovery-reread';

describe('RecoveryReread (review of #1941): the re-read at reconnection is bounded', () => {
  beforeEach(() => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date('2026-12-30T08:00:00Z'));
  });
  afterEach(() => jasmine.clock().uninstall());

  it('a connection that comes and goes without end starts one re-read per period, never one per recovery', () => {
    let reads = 0;
    const reread = new RecoveryReread(() => reads++, 1_000);
    for (let flap = 0; flap < 50; flap++) reread.recovered();
    expect(reads).toBe(1);

    jasmine.clock().tick(999);
    reread.recovered();
    expect(reads).toBe(1);

    // No read on its own either: only a recovery past the period reads again.
    jasmine.clock().tick(60_000);
    expect(reads).toBe(1);
    for (let flap = 0; flap < 50; flap++) reread.recovered();
    expect(reads).toBe(2);
  });
});
