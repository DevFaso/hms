/**
 * Review of #1941: a page that reads itself again when the connection returns must not do so
 * without end. On a partial connection one request of the re-read fails (the connection is said
 * gone) and a sibling is answered (it is said back): each « back » started a new re-read, whose
 * own requests did the same again.
 *
 * So the automatic re-read is bounded: one at a recovery, and no other before a delay that
 * doubles each time (up to `maxMs`) until a read {@link settled} with nothing left unread. A
 * recovery that comes inside the delay (the answers of the re-read itself, among others) starts
 * nothing; with `later`, one re-read is tried when the delay is over, if still wanted.
 */
export class RecoveryReread {
  private notBefore = 0;
  private delay: number;
  private timer: ReturnType<typeof setTimeout> | null = null;

  constructor(
    private readonly options: {
      /** The re-read: a background read, which keeps what is on screen. */
      read: () => void;
      /** Whether there is still something to read again (a failure notice on screen). */
      wanted: () => boolean;
      /** Whether the server can be reached now. */
      online: () => boolean;
      firstMs: number;
      maxMs: number;
      /** Try once more when the delay is over (a page with no periodic read of its own). */
      later: boolean;
    },
  ) {
    this.delay = options.firstMs;
  }

  /** The connection just came back. */
  recovered(): void {
    if (!this.options.wanted()) return;
    const now = Date.now();
    if (now >= this.notBefore) {
      this.run(now);
      return;
    }
    if (!this.options.later || this.timer) return;
    this.timer = setTimeout(() => {
      this.timer = null;
      if (this.options.online() && this.options.wanted()) this.run(Date.now());
    }, this.notBefore - now);
  }

  /** A read ended with nothing left unread: the next recovery reads at once again. */
  settled(): void {
    this.delay = this.options.firstMs;
    this.notBefore = 0;
    this.stop();
  }

  stop(): void {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
  }

  private run(now: number): void {
    this.notBefore = now + this.delay;
    this.delay = Math.min(this.delay * 2, this.options.maxMs);
    this.options.read();
  }
}
