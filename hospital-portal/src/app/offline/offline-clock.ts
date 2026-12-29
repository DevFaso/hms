import { InjectionToken } from '@angular/core';

/**
 * Offline phase 1: the only place of the offline capture that reads the device's clocks (a guard
 * test holds every other file of it to that).
 *
 * A waiting set is dated by its age, and the age is read from the wall clock, which its user or
 * the network can move in either direction while the set waits. The wall clock is therefore
 * believed only for as long as it keeps step with a clock that nothing can set: the time since
 * this page was opened. Where no such record spans the wait (the page was reloaded, the device
 * slept with that clock stopped), nothing vouches for the age: the set is sent as of an
 * uncertain time, never as a certain one.
 */
export interface DeviceClocks {
  /** The time of day the device shows, in milliseconds: can be set forward or back. */
  wall(): number;
  /** Milliseconds since this page opened: only ever goes forward, at the pace of real time. */
  steady(): number;
}

export const OFFLINE_DEVICE_CLOCKS = new InjectionToken<DeviceClocks>('OfflineDeviceClocks', {
  providedIn: 'root',
  factory: () => ({ wall: () => Date.now(), steady: () => performance.now() }),
});

/** How far the wall clock may stray from real time before an age read from it is not trusted. */
export const CLOCK_TOLERANCE_MS = 120_000;
/**
 * How long a page that did not itself watch a set wait leaves it to a page that did (another tab
 * of this browser, which stamps what it watches). Past it, nothing vouches for the set.
 */
export const HANDOVER_WAIT_MS = 90_000;

/** The times of a waiting set that the clock is judged against. */
export interface WatchedTimes {
  capturedAt: number;
  /** The last wall-clock time a page that vouched for the set saw it waiting. */
  seenAt?: number;
  timeUncertain?: boolean;
}

/**
 * What this page can say of a set's age:
 * - `vouched`: the set was captured, or last seen by a page that vouched for it, while this page
 *   watched the clock, and the clock has kept step since;
 * - `uncertain`: the clock moved, or nothing spans the wait;
 * - `handover`: this page opened after the set was last seen, a moment ago: a page still open may
 *   vouch for it.
 */
export type Vouching = 'vouched' | 'uncertain' | 'handover';

/** Watches the wall clock against real time from the moment this page opened (or last re-anchored). */
export class ClockWatch {
  private origin: { wall: number; steady: number };

  constructor(private readonly clocks: DeviceClocks) {
    this.origin = { wall: clocks.wall(), steady: clocks.steady() };
  }

  now(): number {
    return this.clocks.wall();
  }

  /**
   * The wall clock no longer keeps step with real time since this page began watching: it was
   * moved, forward or back, or the device slept with its steady clock stopped. Stays true until
   * {@link reanchor}.
   */
  moved(): boolean {
    const byWall = this.clocks.wall() - this.origin.wall;
    const really = this.clocks.steady() - this.origin.steady;
    return Math.abs(byWall - really) > CLOCK_TOLERANCE_MS;
  }

  /** Watches again from now: call once every waiting set has been marked uncertain. */
  reanchor(): void {
    this.origin = { wall: this.clocks.wall(), steady: this.clocks.steady() };
  }

  vouching(row: WatchedTimes): Vouching {
    const now = this.clocks.wall();
    const last = Math.max(row.capturedAt, row.seenAt ?? 0);
    if (row.timeUncertain === true || this.moved() || now < last - CLOCK_TOLERANCE_MS) {
      return 'uncertain';
    }
    // Captured or stamped since this page began watching: real time spans the wait from there.
    if (last >= this.origin.wall) return 'vouched';
    return now - last <= HANDOVER_WAIT_MS ? 'handover' : 'uncertain';
  }

  /** The set's age by the wall clock, in whole seconds; never negative. */
  ageSeconds(row: WatchedTimes): number {
    return Math.max(0, Math.round((this.clocks.wall() - row.capturedAt) / 1000));
  }
}
