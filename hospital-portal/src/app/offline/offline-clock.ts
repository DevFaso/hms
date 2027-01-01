import { InjectionToken } from '@angular/core';

/**
 * Offline phase 1: the only place of the offline capture that reads the device's clocks (a guard
 * test holds every other file of it to that).
 *
 * A waiting set is dated by its age. One rule decides whether an age is trusted:
 *
 *   the page that sends the set is the page that saw it captured, and its steady clock (the time
 *   since the page opened, which nothing can set) has run without interruption since.
 *
 * The age is then read from that steady clock alone, never from a difference of two times of day.
 * Everything else is sent as of an uncertain time: a set that waited through a reload or a
 * reopened page, a set captured by another page, a device that slept with its steady clock
 * stopped, a time of day that was moved. Nothing stored on the device (a time of day written
 * with the set, by this page or another) is ever taken as proof of an age.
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

/**
 * How far the time of day may part from the steady clock before the steady clock is taken to
 * have been interrupted (a device that slept does not always count its sleep). It is the most a
 * trusted age can be short by.
 */
export const CLOCK_TOLERANCE_MS = 30_000;

/** The moment of a capture, on both clocks of the page that saw it. */
export interface CaptureMark {
  /** The time of day: shown to the reader, and the order of the line. Never an age. */
  wall: number;
  /** The steady clock of the page that saw the capture: the only source of a trusted age. */
  steady: number;
  /** Which uninterrupted run of that steady clock the mark was taken in. */
  run: number;
}

/** The captures this page saw, and whether its steady clock has run uninterrupted since. */
export class ClockWatch {
  private origin: CaptureMark;
  /** Counts the interruptions seen: a mark of an earlier run is proof of nothing. */
  private run = 0;
  /** The steady time of each capture this page saw. Gone with the page: a reload witnesses nothing. */
  private readonly witnessed = new Map<string, number>();

  constructor(private readonly clocks: DeviceClocks) {
    this.origin = this.mark();
  }

  /** Now, on both clocks: taken at the moment of a capture. */
  mark(): CaptureMark {
    return { wall: this.clocks.wall(), steady: this.clocks.steady(), run: this.run };
  }

  /**
   * The steady clock can no longer be taken to have run at the pace of real time since this page
   * began watching: the time of day and it have parted, in either direction (the device slept
   * with the steady clock stopped, or the time of day was moved: the two cannot be told apart).
   * Stays true until {@link restart}.
   */
  interrupted(): boolean {
    const byWall = this.clocks.wall() - this.origin.wall;
    const really = this.clocks.steady() - this.origin.steady;
    return Math.abs(byWall - really) > CLOCK_TOLERANCE_MS;
  }

  /** After an interruption: this page vouches for nothing it saw before, and watches from now. */
  restart(): void {
    this.witnessed.clear();
    this.run++;
    this.origin = this.mark();
  }

  /** This page saw the capture `id` at `mark` (one of its own marks, taken since it last restarted). */
  witness(id: string, mark: CaptureMark): void {
    if (this.interrupted() || mark.run !== this.run) return;
    this.witnessed.set(id, mark.steady);
  }

  forget(id: string): void {
    this.witnessed.delete(id);
  }

  witnessedIds(): string[] {
    return [...this.witnessed.keys()];
  }

  /**
   * The age of a capture this page saw, in whole seconds by its steady clock; null when this
   * page cannot vouch for it (it did not see the capture, or its steady clock was interrupted).
   */
  trustedAgeSeconds(id: string): number | null {
    const at = this.witnessed.get(id);
    if (at === undefined || this.interrupted()) return null;
    return Math.max(0, Math.round((this.clocks.steady() - at) / 1000));
  }

  /**
   * An estimate for a set nothing vouches for: the difference of two times of day, never negative.
   * Only ever sent together with the mark of an uncertain time.
   */
  estimatedAgeSeconds(capturedAt: number): number {
    return Math.max(0, Math.round((this.clocks.wall() - capturedAt) / 1000));
  }
}
