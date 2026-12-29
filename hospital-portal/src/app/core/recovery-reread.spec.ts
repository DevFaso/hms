import { RecoveryReread } from './recovery-reread';

describe('RecoveryReread (review of #1941): the automatic re-read at reconnection is bounded', () => {
  let reads: number;
  let wanted: boolean;
  let online: boolean;
  const make = (later: boolean): RecoveryReread =>
    new RecoveryReread({
      read: () => reads++,
      wanted: () => wanted,
      online: () => online,
      firstMs: 1_000,
      maxMs: 4_000,
      later,
    });

  beforeEach(() => {
    reads = 0;
    wanted = true;
    online = true;
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date('2026-12-30T08:00:00Z'));
  });
  afterEach(() => jasmine.clock().uninstall());

  it('a connection that comes and goes without end starts one re-read, then one per growing delay', () => {
    const reread = make(true);
    for (let flap = 0; flap < 50; flap++) reread.recovered();
    expect(reads).toBe(1);

    jasmine.clock().tick(1_000);
    expect(reads).toBe(2);
    for (let flap = 0; flap < 50; flap++) reread.recovered();
    jasmine.clock().tick(1_999);
    expect(reads).toBe(2);
    jasmine.clock().tick(1);
    expect(reads).toBe(3);

    // The delay stops growing at its maximum.
    for (let round = 0; round < 3; round++) {
      reread.recovered();
      jasmine.clock().tick(4_000);
    }
    expect(reads).toBe(6);
    reread.stop();
  });

  it('reads nothing when nothing is unread, and nothing later when the notice is gone or the server is not there', () => {
    const reread = make(true);
    wanted = false;
    reread.recovered();
    expect(reads).toBe(0);

    wanted = true;
    reread.recovered();
    reread.recovered();
    wanted = false;
    jasmine.clock().tick(1_000);
    expect(reads).toBe(1);

    // Past the delay a recovery reads at once (2); one inside the new delay waits for its end,
    // and reads nothing then if the server is not there.
    wanted = true;
    reread.recovered();
    expect(reads).toBe(2);
    reread.recovered();
    online = false;
    jasmine.clock().tick(10_000);
    expect(reads).toBe(2);
    online = true;
    reread.recovered();
    expect(reads).toBe(3);
    reread.stop();
  });

  it('a read that settled lets the next recovery read at once', () => {
    const reread = make(true);
    reread.recovered();
    reread.settled();
    reread.recovered();
    expect(reads).toBe(2);
    reread.stop();
  });

  it('without a later try, a recovery inside the delay starts nothing at all', () => {
    const reread = make(false);
    reread.recovered();
    reread.recovered();
    jasmine.clock().tick(60_000);
    expect(reads).toBe(1);
    reread.recovered();
    expect(reads).toBe(2);
  });
});
