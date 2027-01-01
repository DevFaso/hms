import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { API_TIMEOUT_OUTCOME_HANDLED } from '../core/api-request-timeout';
import { ApiTimeoutService } from '../core/api-timeout.service';
import {
  DestroyRef,
  Injectable,
  InjectionToken,
  computed,
  effect,
  inject,
  signal,
  untracked,
} from '@angular/core';
import { Subject, firstValueFrom } from 'rxjs';

import { ConnectivityService } from '../core/connectivity.service';
import { targetHospitalRequestOptions } from '../core/request-scope';
import { RoleContextService } from '../core/role-context.service';
import { SessionEndService } from '../core/session-end.service';
import type {
  NurseVitalCaptureRequest,
  NurseVitalCaptureResponse,
} from '../services/nurse-task.service';
import { BACKGROUND_REQUEST } from '../services/ws-transport';
import { CaptureMark, ClockWatch, OFFLINE_DEVICE_CLOCKS } from './offline-clock';
import { CaptureSession, OfflineCaptureKeyService } from './offline-capture-key.service';
import {
  OFFLINE_CAPTURE_DURABLE,
  OFFLINE_CAPTURE_STORE,
  StoredCapture,
} from './offline-capture-store';
import { offlineCryptoAvailable, seal, unseal } from './offline-crypto';

/** The server's refusal of a set, kept with it so its owner reads why. */
export interface CaptureRejection {
  status: number;
  /** The server's own sentence, in the reader's language at the time; null when it gave none. */
  message: string | null;
}

/** What is encrypted: everything that says whose reading it is. */
interface CaptureContent {
  patientId: string;
  patientName: string;
  hospitalId: string;
  request: NurseVitalCaptureRequest;
  rejection?: CaptureRejection | null;
  /** The account that entered the set: the server stores it in that name, or refuses it. */
  authorUserId?: string;
}

/** One waiting set, as its owner sees it. */
export interface QueuedVitals extends CaptureContent {
  id: string;
  capturedAt: number;
  status: 'pending' | 'rejected';
  attempts: number;
  /** The device's clock changed while the set waited: it is sent as a set whose time is uncertain. */
  timeUncertain?: boolean;
}

/** What one pass of sending did. */
export interface SyncResult {
  sent: number;
  rejected: number;
  /** Still waiting: no answer, or captured at a hospital that is not the one on screen. */
  waiting: number;
}

/** A set the server has just stored, with what the server said about it. */
export interface SentVitals {
  item: QueuedVitals;
  response: NurseVitalCaptureResponse & { alreadyRecorded?: boolean; timeUncertain?: boolean };
}

/** Sends one set; an object so a spec can stand in for the network. */
export type VitalsSender = (
  item: QueuedVitals,
  capturedSecondsAgo: number,
  /** The device could not vouch for that age (its clock changed since the save). */
  timeUncertain: boolean,
) => Promise<SentVitals['response']>;

export const OFFLINE_VITALS_SENDER = new InjectionToken<VitalsSender>('OfflineVitalsSender', {
  providedIn: 'root',
  factory: () => {
    const http = inject(HttpClient);
    return (item, capturedSecondsAgo, timeUncertain) => {
      // The hospital the set was captured at, and only while it is still the one on screen.
      const scope = targetHospitalRequestOptions(item.hospitalId);
      return firstValueFrom(
        http.post<SentVitals['response']>(
          `/nurse/patients/${item.patientId}/vitals`,
          {
            ...item.request,
            clientRequestId: item.id,
            capturedSecondsAgo,
            ...(item.authorUserId ? { capturedByUserId: item.authorUserId } : {}),
            ...(timeUncertain ? { timeUncertain: true } : {}),
          },
          {
            headers: scope.headers,
            // Sent in the background: a refusal is shown in the list, not as a page error.
            context: scope.context
              .set(BACKGROUND_REQUEST, true)
              .set(API_TIMEOUT_OUTCOME_HANDLED, true),
          },
        ),
      );
    };
  },
});

/**
 * The server read the set and refused it: sending it again unchanged gets the same answer, so it
 * leaves the line and is shown to its owner. Every other failure (no answer, a gateway, a session
 * to renew, a locked screen, a server error) keeps it waiting.
 */
export const REJECTION_STATUSES: readonly number[] = [400, 404, 409, 410, 422];

/** Whether a failed write never reached a server that could answer it: the set may be kept. */
export function isUnreachable(error: unknown): boolean {
  if (!(error instanceof HttpErrorResponse)) return false;
  if (error.status === 503) return error.headers?.get('X-Readonly-Mode') !== 'true';
  return error.status === 0 || error.status === 502 || error.status === 504;
}

/** How long after a pass that left sets waiting the next one is tried. */
export const SYNC_RETRY_MS = 30_000;
/**
 * Held by a page for each set it saw captured, for as long as it vouches for its age. The browser
 * frees it when that page closes or reloads: held, a page that can vouch is open right now.
 */
const WITNESS_LOCK = 'hms-offline-vitals-witness';
const SYNC_LOCK = 'hms-offline-vitals-sync';
const ITEM_LOCK = 'hms-offline-vitals-item';
/**
 * How long a page goes on vouching for the sets it saw captured once its session has ended (a
 * session the server ended for inactivity during a long cut, above all). Its steady clock has not
 * stopped: the same account signing in again on this very page sends them with the age the page
 * can vouch for. Past this, or as soon as another account signs in here, the page lets them go, so
 * no other tab is kept waiting for a page nobody came back to.
 */
export const SIGNED_OUT_WITNESS_MS = 10 * 60_000;
export const OFFLINE_SIGNED_OUT_WITNESS_MS = new InjectionToken<number>(
  'OfflineSignedOutWitnessMs',
  { providedIn: 'root', factory: () => SIGNED_OUT_WITNESS_MS },
);
/** How long a sign-out waits for a send of one set in flight (a request's own limit is 20 s). */
export const WIPE_WAIT_MS = 25_000;
const CHANNEL = 'hms.offline-capture';

/**
 * Offline phase 1: vital signs captured at the nurse station while the connection is down.
 *
 * - A set is stored on this device encrypted with its owner's key (OfflineCaptureKeyService),
 *   under an identifier of its own.
 * - When the connection returns each set is sent once, oldest first. The server stores a set once
 *   per identifier, so a lost answer or a second tab cannot make two readings of one.
 * - A set leaves the device only when the server has stored it, or when its owner deletes it. A
 *   set the server refuses stays, marked, with the server's reason.
 * - At the end of a session the key leaves memory: nothing here is readable, by anybody, until
 *   the same account signs in again. An explicit sign-out deletes the account's own sets
 *   ({@link wipeOwn}; the shell asks first when some were not sent).
 */
@Injectable({ providedIn: 'root' })
export class OfflineVitalsQueueService {
  private readonly store = inject(OFFLINE_CAPTURE_STORE);
  private readonly durable = inject(OFFLINE_CAPTURE_DURABLE);
  private readonly keys = inject(OfflineCaptureKeyService);
  private readonly connectivity = inject(ConnectivityService);
  private readonly roleContext = inject(RoleContextService);
  private readonly send = inject(OFFLINE_VITALS_SENDER);

  /** The signed-in account's own sets, oldest first. Empty while nobody is signed in. */
  readonly items = signal<QueuedVitals[]>([]);
  readonly pending = computed(() => this.items().filter((item) => item.status === 'pending'));
  readonly rejected = computed(() => this.items().filter((item) => item.status === 'rejected'));
  readonly pendingCount = computed(() => this.pending().length);
  readonly rejectedCount = computed(() => this.rejected().length);
  /** Sets on this device that belong to another account, or to nobody signed in: a number only. */
  readonly othersWaiting = signal(0);
  readonly syncing = signal(false);
  /**
   * With nobody signed in: the waiting sets this page saw captured and still vouches for. Signing
   * in again here, without reloading the page, sends them with their time of measure.
   */
  readonly vouchedSignedOut = signal(0);
  /** Each set the server stored, as it happens (the shell says so, with the server's warnings). */
  readonly sent$ = new Subject<SentVitals>();

  /** The pass under way, of the session that started it: another session never joins it. */
  private inFlight: Promise<SyncResult> | null = null;
  private retryTimer: ReturnType<typeof setTimeout> | null = null;
  private channel: BroadcastChannel | null = null;
  /** The captures this page saw, and its steady clock: the only source of a trusted age. */
  private readonly clock = new ClockWatch(inject(OFFLINE_DEVICE_CLOCKS));
  /** Frees the witness lock of each capture this page vouches for. */
  private readonly witnessLocks = new Map<string, () => void>();
  /**
   * The captures this page no longer vouches for. Only the page that saw a capture ever holds its
   * lock, and the browser frees a lock a moment after it is let go: seen held meanwhile, it is
   * this page's own, not another tab's.
   */
  private readonly noLongerWitnessed = new Set<string>();
  /** The account each witnessed capture was stored for: a witness outlives a session only for it. */
  private readonly witnessOwner = new Map<string, string>();
  private signedOutTimer: ReturnType<typeof setTimeout> | null = null;
  private readonly signedOutWitnessMs = inject(OFFLINE_SIGNED_OUT_WITNESS_MS);
  /** The sets being sent or deleted in this tab, where the browser has no locks. */
  private readonly busy = new Map<string, Promise<unknown>>();
  /** Raised at the end of a session: a pass still running stops writing. */
  private generation = 0;
  /** A sign-out is under way: nothing new is kept. */
  private closing = false;
  /** The sets being stored right now. */
  private readonly storing = new Set<Promise<unknown>>();
  /**
   * The captures being stored right now: witnessed, and not on the device yet. A reading of the
   * device that does not find them has not found a set that left: their witness is kept.
   */
  private readonly capturing = new Set<string>();

  constructor() {
    inject(SessionEndService).identityEnded$.subscribe(() => this.forget());
    void this.refresh();
    // The key arrived (a sign-in): the account's own sets can be read again.
    effect(() => {
      if (this.keys.ready()) untracked(() => void this.refresh());
    });
    // The key is here and the connection is back, a set was added, or the hospital on screen
    // changed (a set is sent only to the hospital it was captured at): send.
    effect(() => {
      const ready = this.keys.ready();
      const online = this.connectivity.state() === 'online';
      const waiting = this.pendingCount();
      this.roleContext.effectiveHospitalIdForRequest();
      if (ready && online && waiting > 0) untracked(() => void this.sync());
    });
    // A reload would lose the time of measure of what waits here: no notice proposes one meanwhile.
    const timeouts = inject(ApiTimeoutService);
    effect(() => {
      const loses = this.pendingCount() > 0 || this.vouchedSignedOut() > 0;
      untracked(() => timeouts.reloadLoses.set(loses));
    });
    if (typeof BroadcastChannel !== 'undefined') {
      this.channel = new BroadcastChannel(CHANNEL);
      // Another tab of this browser changed the line.
      this.channel.onmessage = () => void this.refresh();
    }
    inject(DestroyRef).onDestroy(() => {
      this.dropWitnesses(this.clock.witnessedIds());
      this.clearSignedOutTimer();
      this.clearRetry();
      this.channel?.close();
    });
  }

  /** Whether a set can be kept on this device now: a browser that can, and the key in memory. */
  available(): boolean {
    return this.durable && offlineCryptoAvailable() && this.keys.current() !== null;
  }

  /** The account sets are kept for right now (its opaque name on this device); null with no key. */
  author(): string | null {
    return this.keys.current()?.owner ?? null;
  }

  /**
   * A sign-out is being carried out: no new set is kept until it is released (or the session
   * ends). With {@link settled}, the sets its reader was shown are then all there is to delete.
   */
  holdCaptures(): () => void {
    this.closing = true;
    return () => (this.closing = false);
  }

  /** Resolves when every set that was being stored (encrypted, written) is stored or refused. */
  async settled(): Promise<void> {
    while (this.storing.size > 0) await Promise.allSettled([...this.storing]);
  }

  /** The moment a set is captured: read when the save begins, and handed to {@link enqueue}. */
  startCapture(): CaptureMark {
    // An earlier sleep or correction of the clock, seen only now: the page stops vouching for what
    // it saw before, and watches again from this instant. The set captured now is then vouched
    // for on its own: the steady clock has run uninterrupted since its capture.
    if (this.clock.interrupted()) {
      this.dropWitnesses(this.clock.witnessedIds());
      this.clock.restart();
    }
    return this.clock.mark();
  }

  /** An identifier for a set about to be sent or kept. */
  newId(): string {
    return crypto.randomUUID();
  }

  /**
   * Keeps a set on this device. `id` is the identifier the set was (or would have been) sent
   * with, so a request whose answer was lost and this stored copy are one set for the server.
   * Rejects when it cannot be stored; the caller then keeps the form open.
   */
  async enqueue(
    id: string,
    content: Omit<CaptureContent, 'rejection' | 'authorUserId'>,
    captured: CaptureMark = this.startCapture(),
    author?: string | null,
  ): Promise<QueuedVitals> {
    const session = this.keys.current();
    if (!session || !this.available()) throw new Error('offline capture unavailable');
    // A set is kept only for the account that entered it. A save that began under one account
    // and ends under another (a sign-out and a sign-in while a request waited) is not kept: it
    // would be readable by, and sent in the name of, somebody who did not enter it.
    if (author !== undefined && author !== session.owner) {
      throw new Error('offline capture: the account changed');
    }
    // A sign-out that is deleting what its reader was shown: a set stored now would be one they
    // were never asked about. The caller keeps the form open.
    if (this.closing) throw new Error('offline capture: signing out');
    const item: QueuedVitals = {
      ...content,
      authorUserId: session.userId,
      id,
      capturedAt: captured.wall,
      status: 'pending',
      attempts: 0,
    };
    // This page saw the capture: it vouches for its age for as long as it stays open and its
    // steady clock runs. Said to the other tabs before the set is on the device.
    this.capturing.add(id);
    const stored = this.witness(id, captured, session.owner).then(() => this.write(session, item));
    this.storing.add(stored);
    try {
      await stored;
    } catch (error) {
      this.dropWitnesses([id]);
      throw error;
    } finally {
      this.storing.delete(stored);
      this.capturing.delete(id);
    }
    await this.refresh();
    this.announce();
    // No connection now: the effect above has nothing to react to until it returns, so ask again.
    if (this.connectivity.state() !== 'online') this.retryLater();
    return item;
  }

  /**
   * Sends every waiting set of the signed-in account once, oldest first. Calls made while a pass
   * runs join it; another tab running one makes this a no-op (the browser's lock), tried again
   * later: that tab's pass may have started before a set of this one was saved.
   */
  sync(): Promise<SyncResult> {
    return this.startPass(false);
  }

  /** `afterOwnPass`: the lock is being released by this tab's ended pass, so it is waited for. */
  private startPass(afterOwnPass: boolean): Promise<SyncResult> {
    if (!this.inFlight) {
      const generation = this.generation;
      // Each pass clears only its own reference: one that ends after the session changed must not
      // clear the pass of whoever signed in since.
      const pass: Promise<SyncResult> = this.locked(afterOwnPass).finally(() => {
        if (this.inFlight === pass) this.inFlight = null;
        // The session changed while this pass ran: it sent nothing of the new account, and it may
        // have held the browser's lock when the new account's own pass asked for it.
        if (generation !== this.generation) void this.passAfterEndedSession();
      });
      this.inFlight = pass;
    }
    return this.inFlight;
  }

  /**
   * A pass of a session that has ended is over. The account signed in since may have asked for
   * its own pass while this one still held the browser's lock, and been told to wait: once that
   * one has answered, what still waits is sent now, not at the next retry.
   */
  private async passAfterEndedSession(): Promise<void> {
    await this.inFlight?.catch(() => undefined);
    if (this.keys.current() && this.pendingCount() > 0) void this.startPass(true);
  }

  private async locked(wait: boolean): Promise<SyncResult> {
    const locks = typeof navigator !== 'undefined' ? navigator.locks : undefined;
    if (!locks) return this.pass();
    // The browser frees a lock a moment after its holder ends: asked for at once, it may still
    // read as taken. A pass that follows this tab's own takes its turn instead.
    if (wait) return locks.request(SYNC_LOCK, () => this.pass());
    const result = await locks.request(SYNC_LOCK, { ifAvailable: true }, (lock) =>
      lock ? this.pass() : null,
    );
    if (result) return result;
    const waiting = this.pending().length;
    // Another tab is sending. Nothing says its pass saw what waits here: this tab asks again.
    if (waiting > 0) this.retryLater();
    return { sent: 0, rejected: 0, waiting };
  }

  private async pass(): Promise<SyncResult> {
    const session = this.keys.current();
    const generation = this.generation;
    const result: SyncResult = { sent: 0, rejected: 0, waiting: 0 };
    if (!session) return result;
    this.keepOnlyWitnessesOf(session.owner);
    this.clearRetry();
    this.syncing.set(true);
    let unanswered = false;
    let held = false;
    try {
      // Read again from the device: another tab may have sent or deleted some.
      const queue = (await this.read(session)).filter((item) => item.status === 'pending');
      for (const item of queue) {
        if (generation !== this.generation) break;
        if (unanswered || item.hospitalId !== this.roleContext.effectiveHospitalIdForRequest()) {
          result.waiting++;
          continue;
        }
        const outcome = await this.withItem(item.id, () => this.sendOne(session, item, generation));
        if (outcome === 'stop') break;
        if (outcome === 'sent') result.sent++;
        else if (outcome === 'rejected') result.rejected++;
        else if (outcome === 'held') {
          // Another page vouches for its age and sends it: the sets behind it do not wait for that.
          result.waiting++;
          held = true;
        } else if (outcome === 'unanswered') {
          result.waiting++;
          unanswered = true;
        }
      }
    } finally {
      this.syncing.set(false);
      if (generation === this.generation) {
        await this.refresh();
        this.announce();
        if (unanswered || held) this.retryLater();
      }
    }
    return result;
  }

  /**
   * Sends one set, holding its own lock. The device is read again first: a set its owner deleted
   * (here or in another tab) since the pass began, or one that is no longer waiting, is not sent.
   */
  private async sendOne(
    session: CaptureSession,
    item: QueuedVitals,
    generation: number,
  ): Promise<'sent' | 'rejected' | 'unanswered' | 'held' | 'gone' | 'stop'> {
    // The clock is looked at first: a change seen now marks every waiting set, this one included.
    await this.observeClock().catch(() => undefined);
    const row = (await this.store.list()).find((candidate) => candidate.id === item.id);
    if (!row || row.owner !== session.owner || row.status !== 'pending') return 'gone';
    if (generation !== this.generation) return 'stop';
    if (!row.timeUncertain && this.clock.trustedAgeSeconds(row.id) === null) {
      // This page did not see the capture. A page that did, and is open now, sends it with an
      // age it can vouch for; with none, nothing ever will: it is uncertain for good.
      if ((await this.witnessedElsewhere()).has(row.id)) return 'held';
      await this.store.markClock(row.id, { timeUncertain: true });
    }
    // Read at the last moment, from the steady clock of the page that saw the capture.
    const trusted = row.timeUncertain ? null : this.clock.trustedAgeSeconds(row.id);
    const uncertain = trusted === null;
    item = { ...item, timeUncertain: uncertain };
    const age = trusted ?? this.clock.estimatedAgeSeconds(row.capturedAt);
    try {
      // The request goes out under whoever is signed in at this instant: checked here, with
      // nothing awaited between the check and the sending. The session may have changed during
      // any wait above; the set then stays for its author.
      if (!this.stillOf(session, generation)) return 'stop';
      const response = await this.send(item, age, uncertain);
      // Stored by the server: only now does it leave the device.
      await this.store.delete(item.id);
      if (generation === this.generation) this.sent$.next({ item, response });
      return 'sent';
    } catch (error) {
      if (generation !== this.generation) return 'stop';
      const status = error instanceof HttpErrorResponse ? error.status : -1;
      if (REJECTION_STATUSES.includes(status)) {
        const kept = await this.rewrite(
          session,
          { ...item, status: 'rejected', rejection: { status, message: refusalSentence(error) } },
          generation,
        );
        return kept ? 'rejected' : 'gone';
      }
      // No answer to act on: it keeps its place, and so does everything behind it. A set deleted
      // while its request was out (a sign-out here or in another tab) is not written back.
      const kept = await this.rewrite(
        session,
        { ...item, attempts: item.attempts + 1 },
        generation,
      );
      return kept ? 'unanswered' : 'gone';
    }
  }

  /**
   * Looks at every waiting row of this device (whoever owns it: only whether its age can be
   * vouched for is read). When this page's steady clock is seen to have been interrupted, it
   * vouches for nothing it saw before. A row no open page vouches for (this one or another tab)
   * is marked uncertain for good: nothing can ever vouch for it again.
   */
  private async observeClock(): Promise<void> {
    const rows = await this.store.list();
    if (this.clock.interrupted()) {
      this.dropWitnesses(this.clock.witnessedIds());
      this.clock.restart();
    }
    // A set that left the device (sent, deleted, here or in another tab) needs no witness. One
    // that is still being stored has not left: it is not there yet.
    const waiting = new Set(rows.map((row) => row.id));
    this.dropWitnesses(
      this.clock.witnessedIds().filter((id) => !waiting.has(id) && !this.capturing.has(id)),
    );
    const elsewhere = await this.witnessedElsewhere();
    for (const row of rows) {
      if (row.timeUncertain) {
        this.dropWitnesses([row.id]);
      } else if (this.clock.trustedAgeSeconds(row.id) === null && !elsewhere.has(row.id)) {
        await this.store.markClock(row.id, { timeUncertain: true });
      }
    }
  }

  /** This page saw the capture: it says so to the other tabs for as long as it vouches for it. */
  private async witness(id: string, captured: CaptureMark, owner: string): Promise<void> {
    this.clock.witness(id, captured);
    this.witnessOwner.set(id, owner);
    const locks = typeof navigator !== 'undefined' ? navigator.locks : undefined;
    if (!locks || this.witnessLocks.has(id) || this.clock.trustedAgeSeconds(id) === null) return;
    await new Promise<void>((granted) => {
      void locks.request(
        witnessLockName(id),
        () =>
          new Promise<void>((release) => {
            this.witnessLocks.set(id, release);
            granted();
          }),
      );
    });
  }

  private dropWitnesses(ids: readonly string[]): void {
    for (const id of ids) {
      if (this.witnessLocks.has(id)) this.noLongerWitnessed.add(id);
      this.clock.forget(id);
      this.witnessOwner.delete(id);
      this.witnessLocks.get(id)?.();
      this.witnessLocks.delete(id);
    }
  }

  /**
   * The sets another open page of this browser saw captured and still vouches for. Without the
   * browser's locks nothing says so: every set this page did not see is then uncertain.
   */
  private async witnessedElsewhere(): Promise<Set<string>> {
    const locks = typeof navigator !== 'undefined' ? navigator.locks : undefined;
    const ids = new Set<string>();
    if (!locks?.query) return ids;
    try {
      const prefix = witnessLockName('');
      for (const lock of (await locks.query()).held ?? []) {
        const id = lock.name?.startsWith(prefix) ? lock.name.slice(prefix.length) : null;
        if (id && !this.witnessLocks.has(id) && !this.noLongerWitnessed.has(id)) ids.add(id);
      }
    } catch {
      /* Nothing can be said of the other tabs: nothing is taken as vouched for. */
    }
    return ids;
  }

  /**
   * One set at a time, in every tab of this browser: a set is never deleted while it is being
   * sent, and never sent once deleted. Without the browser's locks the tab's own order holds.
   */
  private withItem<T>(id: string, work: () => Promise<T>, waitMs?: number): Promise<T> {
    const locks = typeof navigator !== 'undefined' ? navigator.locks : undefined;
    if (locks) {
      if (waitMs === undefined) return locks.request(`${ITEM_LOCK}:${id}`, work) as Promise<T>;
      // A bounded wait: past it the work is done without the lock.
      const signal = AbortSignal.timeout(waitMs);
      return (locks.request(`${ITEM_LOCK}:${id}`, { signal }, work) as Promise<T>).catch(
        (error: unknown) => {
          if (signal.aborted && (error as { name?: string } | null)?.name === 'TimeoutError') {
            return work();
          }
          throw error;
        },
      );
    }
    const prior = (this.busy.get(id) ?? Promise.resolve()).catch(() => undefined);
    const waited =
      waitMs === undefined
        ? prior
        : Promise.race([prior, new Promise((resolve) => setTimeout(resolve, waitMs))]);
    const turn = waited.then(work);
    this.busy.set(id, turn);
    return turn.finally(() => {
      if (this.busy.get(id) === turn) this.busy.delete(id);
    });
  }

  /** A refused set goes back in line (its owner corrected what the server refused, or asks again). */
  async retry(id: string): Promise<void> {
    const session = this.keys.current();
    const generation = this.generation;
    const item = this.items().find((candidate) => candidate.id === id);
    if (!session || !item) return;
    await this.withItem(id, () =>
      this.rewrite(session, { ...item, status: 'pending', rejection: null }, generation),
    );
    await this.refresh();
    this.announce();
  }

  /** Its owner deletes a set from this device; it is never sent. */
  async discard(id: string): Promise<void> {
    const session = this.keys.current();
    const generation = this.generation;
    if (!session || !this.items().some((item) => item.id === id)) return;
    // Waits for a send of this very set to end: sent, it is already gone; unsent, it goes now,
    // unless the session ended during that wait: nothing is deleted for somebody who has left.
    await this.withItem(id, async () => {
      if (!this.stillOf(session, generation)) return;
      await this.store.delete(id);
    });
    await this.refresh();
    this.announce();
  }

  /**
   * An explicit sign-out: the sets named, the ones the reader was shown and agreed to lose, are
   * deleted from this device when they are the signed-in account's. Nothing else is: a set that
   * reached the device since (another tab) and the sets of other accounts stay. Call before the
   * session ends (the key names the account).
   */
  async wipeOwn(ids: readonly string[]): Promise<void> {
    const session = this.keys.current();
    if (!session) return;
    const all = await this.store.list();
    try {
      await Promise.all(
        all
          .filter((row) => row.owner === session.owner && ids.includes(row.id))
          // After a send of that very set, here or in another tab, has ended (a request has its own
          // time limit; a tab that never answers is not waited on for ever). A send that fails
          // later cannot write the set back: it only ever replaces a row that is still there.
          .map((row) => this.withItem(row.id, () => this.store.delete(row.id), WIPE_WAIT_MS)),
      );
    } finally {
      // Nothing of it stays on screen, whatever the device's storage answered, and whatever a
      // read of the device that was under way put back meanwhile.
      this.items.update((list) => list.filter((item) => !ids.includes(item.id)));
      this.announce();
    }
  }

  /** Reads the device again: the signed-in account's sets, and how many belong to others. */
  async refresh(): Promise<void> {
    const session = this.keys.current();
    const generation = this.generation;
    try {
      // Somebody is signed in: this page vouches only for the sets stored for that account.
      if (session) this.keepOnlyWitnessesOf(session.owner);
      await this.observeClock();
      const all = await this.store.list();
      const own = session ? await this.open(session, all) : [];
      if (generation !== this.generation) return;
      this.items.set(own);
      this.vouchedSignedOut.set(
        session
          ? 0
          : all.filter((row) => !row.timeUncertain && this.clock.trustedAgeSeconds(row.id) !== null)
              .length,
      );
      this.othersWaiting.set(all.filter((row) => !session || row.owner !== session.owner).length);
    } catch {
      /* The device's storage did not answer: what is on screen stays. */
    }
  }

  private async read(session: CaptureSession): Promise<QueuedVitals[]> {
    return this.open(session, await this.store.list());
  }

  /** The account's own rows, decrypted. A row that does not open is left where it is, unread. */
  private async open(session: CaptureSession, rows: StoredCapture[]): Promise<QueuedVitals[]> {
    const own: QueuedVitals[] = [];
    for (const row of rows.filter((candidate) => candidate.owner === session.owner)) {
      try {
        const content = await unseal<CaptureContent>(session.key, row, bound(row.id, row.owner));
        own.push({
          ...content,
          id: row.id,
          capturedAt: row.capturedAt,
          status: row.status,
          attempts: row.attempts,
          ...(row.timeUncertain ? { timeUncertain: true } : {}),
        });
      } catch {
        /* Not readable with this key: never shown, never sent, never deleted here. */
      }
    }
    return own;
  }

  private async write(session: CaptureSession, item: QueuedVitals): Promise<void> {
    const { id, capturedAt, status, attempts, timeUncertain, ...content } = item;
    const sealed = await seal(session.key, content, bound(id, session.owner));
    // The session ended while the set was being encrypted: nothing is kept after it.
    if (this.keys.current() !== session) throw new Error('offline capture: the session ended');
    await this.store.put({
      id,
      owner: session.owner,
      capturedAt,
      status,
      attempts,
      ...(timeUncertain ? { timeUncertain: true } : {}),
      ...sealed,
    });
  }

  /** Replaces a row that is still on the device; answers false, and writes nothing, when it is gone. */
  private async rewrite(
    session: CaptureSession,
    item: QueuedVitals,
    generation: number,
  ): Promise<boolean> {
    const { id, capturedAt, status, attempts, timeUncertain, ...content } = item;
    const sealed = await seal(session.key, content, bound(id, session.owner));
    // Written only for the session that asked: one that ended meanwhile changes nothing here.
    // The mark of an uncertain time, when the row has one, is kept by the store.
    if (!this.stillOf(session, generation)) return false;
    return this.store.putIfPresent({
      id,
      owner: session.owner,
      capturedAt,
      status,
      attempts,
      ...(timeUncertain ? { timeUncertain: true } : {}),
      ...sealed,
    });
  }

  /**
   * Whether `session` is still the one signed in, with no session ended since `generation` was
   * read. Asked with nothing awaited before the sending or the writing it allows.
   */
  private stillOf(session: CaptureSession, generation: number): boolean {
    return generation === this.generation && this.keys.current() === session;
  }

  /**
   * The end of the session: nothing readable stays in memory; the device keeps what it has.
   *
   * A witness says when a set was captured, not who may send it: this page's steady clock goes on
   * running whoever is signed in. So the page keeps vouching for the sets it saw stored, for a
   * bounded time ({@link SIGNED_OUT_WITNESS_MS}): a session the server ended for inactivity during
   * a long cut does not turn every waiting set into an estimate when the same account signs in
   * again here. Nothing is sent meanwhile (a pass needs the account's key, and every request and
   * write is checked against the session at the last instant). Another account signing in here
   * ends it at once ({@link keepOnlyWitnessesOf}), and so does the time limit: another tab is then
   * no longer kept waiting for this page.
   */
  private forget(): void {
    this.generation++;
    // A capture still being stored is not kept: its witness goes with the session.
    this.dropWitnesses([...this.capturing]);
    this.capturing.clear();
    this.clearSignedOutTimer();
    if (this.clock.witnessedIds().length > 0) {
      this.signedOutTimer = setTimeout(() => {
        this.signedOutTimer = null;
        // Nobody came back: the reading below marks them uncertain, here or in another tab.
        if (this.keys.current()) return;
        this.dropWitnesses(this.clock.witnessedIds());
        void this.refresh();
      }, this.signedOutWitnessMs);
    }
    // The pass under way is the ended session's: whoever signs in next starts their own.
    this.inFlight = null;
    this.closing = false;
    this.clearRetry();
    this.items.set([]);
    void this.refresh();
  }

  /**
   * An account is signed in with its key: this page goes on vouching only for the sets stored for
   * that account. The sets of anybody else it saw captured are let go, for another tab or a later
   * session of their own to send as estimates.
   */
  private keepOnlyWitnessesOf(owner: string | null): void {
    this.clearSignedOutTimer();
    this.dropWitnesses(
      this.clock.witnessedIds().filter((id) => this.witnessOwner.get(id) !== owner),
    );
  }

  private clearSignedOutTimer(): void {
    if (this.signedOutTimer) clearTimeout(this.signedOutTimer);
    this.signedOutTimer = null;
  }

  private retryLater(): void {
    this.clearRetry();
    this.retryTimer = setTimeout(() => {
      this.retryTimer = null;
      if (this.pendingCount() === 0) return;
      // The device itself says it has no network: its `online` event starts the next pass. The
      // clock is looked at meanwhile, so a change made while the sets wait is seen when it happens.
      if (this.connectivity.state() === 'offline') {
        void this.observeClock().catch(() => undefined);
        this.retryLater();
      } else void this.sync();
    }, SYNC_RETRY_MS);
  }

  private clearRetry(): void {
    if (this.retryTimer) clearTimeout(this.retryTimer);
    this.retryTimer = null;
  }

  private announce(): void {
    try {
      this.channel?.postMessage('changed');
    } catch {
      /* The channel is closed. */
    }
  }
}

/** The name of the lock held by the page that saw the capture `id`. */
function witnessLockName(id: string): string {
  return `${WITNESS_LOCK}:${id}`;
}

function bound(id: string, owner: string): string {
  return `${id}|${owner}`;
}

/** The server's own sentence for a refusal, when it gave one. */
function refusalSentence(error: unknown): string | null {
  if (!(error instanceof HttpErrorResponse)) return null;
  const body = error.error as { message?: unknown; fieldErrors?: Record<string, unknown> } | null;
  const field = Object.values(body?.fieldErrors ?? {}).find((value) => typeof value === 'string');
  if (typeof field === 'string' && field.trim()) return field.trim();
  return typeof body?.message === 'string' && body.message.trim() ? body.message.trim() : null;
}
