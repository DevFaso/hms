/**
 * Review of #1941: a page that reads itself again when the connection returns must not do so
 * without end. On a partial connection one request of the re-read fails (the connection is said
 * gone) and a sibling is answered (it is said back): each « back » started a new re-read, whose
 * own requests did the same again.
 *
 * So the re-read is bounded: one at a recovery, and no other before `everyMs` has passed. A
 * recovery inside that time (the answers of the re-read itself, among others) starts nothing;
 * the page's periodic refresh covers it.
 */
export class RecoveryReread {
  private notBefore = 0;

  constructor(
    /** The re-read: a background read, which keeps what is on screen. */
    private readonly read: () => void,
    private readonly everyMs: number,
  ) {}

  /** The connection just came back. */
  recovered(): void {
    const now = Date.now();
    if (now < this.notBefore) return;
    this.notBefore = now + this.everyMs;
    this.read();
  }
}
