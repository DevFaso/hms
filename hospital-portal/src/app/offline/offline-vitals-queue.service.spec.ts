import { HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { ConnectivityService } from '../core/connectivity.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionEndService } from '../core/session-end.service';
import { CaptureSession, OfflineCaptureKeyService } from './offline-capture-key.service';
import {
  InMemoryCaptureStore,
  OFFLINE_CAPTURE_DURABLE,
  OFFLINE_CAPTURE_STORE,
} from './offline-capture-store';
import { captureOwner } from './offline-crypto';
import {
  OFFLINE_VITALS_SENDER,
  OfflineVitalsQueueService,
  QueuedVitals,
  SYNC_RETRY_MS,
  SentVitals,
  isUnreachable,
} from './offline-vitals-queue.service';

/** The key service, with the sign-in and the sign-out in the spec's hands. */
class FakeKeys {
  readonly ready = signal(false);
  private session: CaptureSession | null = null;
  current(): CaptureSession | null {
    return this.session;
  }
  eligible(): boolean {
    return true;
  }
  ensure(): Promise<CaptureSession | null> {
    return Promise.resolve(this.session);
  }
  signIn(session: CaptureSession): void {
    this.session = session;
    this.ready.set(true);
  }
  signOut(): void {
    this.session = null;
    this.ready.set(false);
  }
}

async function sessionFor(userId: string): Promise<CaptureSession> {
  const key = await crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, [
    'encrypt',
    'decrypt',
  ]);
  return { key, owner: await captureOwner(userId) };
}

/** Waits for something the service does on its own time (a lock, a read of the device). */
async function until(condition: () => boolean): Promise<void> {
  for (let i = 0; i < 200 && !condition(); i++) {
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
  expect(condition()).withContext('waited for the condition').toBeTrue();
}

const refused = (status: number, body: unknown = null): HttpErrorResponse =>
  new HttpErrorResponse({ status, error: body });

describe('OfflineVitalsQueueService', () => {
  let store: InMemoryCaptureStore;
  let keys: FakeKeys;
  let hospital: ReturnType<typeof signal<string | null>>;
  let sent: { item: QueuedVitals; age: number; uncertain: boolean }[];
  let answer: (item: QueuedVitals) => Promise<SentVitals['response']>;
  let queue: OfflineVitalsQueueService;
  let connectivity: ConnectivityService;
  let nurse: CaptureSession;

  const content = (patientName: string, hospitalId = 'h1') => ({
    patientId: `id-${patientName}`,
    patientName,
    hospitalId,
    request: { temperatureCelsius: 38.2, heartRateBpm: 110, onOxygen: false },
  });

  /** The device is offline unless a test says otherwise, so nothing is sent behind its back. */
  beforeEach(async () => {
    store = new InMemoryCaptureStore();
    keys = new FakeKeys();
    hospital = signal<string | null>('h1');
    sent = [];
    answer = () => Promise.resolve({ vitalSignId: 'v1' });
    TestBed.configureTestingModule({
      providers: [
        { provide: OFFLINE_CAPTURE_STORE, useValue: store },
        { provide: OFFLINE_CAPTURE_DURABLE, useValue: true },
        { provide: OfflineCaptureKeyService, useValue: keys },
        { provide: RoleContextService, useValue: { effectiveHospitalIdForRequest: hospital } },
        {
          provide: OFFLINE_VITALS_SENDER,
          useValue: (item: QueuedVitals, age: number, uncertain: boolean) => {
            sent.push({ item, age, uncertain });
            return answer(item);
          },
        },
      ],
    });
    connectivity = TestBed.inject(ConnectivityService);
    connectivity.state.set('offline');
    nurse = await sessionFor('nurse-1');
    keys.signIn(nurse);
    queue = TestBed.inject(OfflineVitalsQueueService);
    await queue.refresh();
  });

  it('keeps a set on the device, encrypted, and shows it to its owner', async () => {
    await queue.enqueue('c1', content('Awa Traoré'));

    expect(queue.pendingCount()).toBe(1);
    expect(queue.items()[0].patientName).toBe('Awa Traoré');
    const [row] = await store.list();
    expect(row.owner).toBe(nurse.owner);
    // Nothing that names the patient or the readings is stored in the clear.
    const clear = JSON.stringify({ ...row, data: undefined, iv: undefined });
    expect(clear).not.toContain('Awa');
    expect(clear).not.toContain('id-Awa');
    expect(new TextDecoder().decode(row.data)).not.toContain('Awa');
  });

  it('keeps a set only for the account that entered it', async () => {
    // The save began under another account (a sign-out and a sign-in while its request waited).
    await expectAsync(
      queue.enqueue('c1', content('Awa'), Date.now(), 'someone-else'),
    ).toBeRejected();
    await expectAsync(queue.enqueue('c1', content('Awa'), Date.now(), null)).toBeRejected();
    expect(await store.list()).toEqual([]);

    await queue.enqueue('c1', content('Awa'), Date.now(), queue.author());
    expect((await store.list()).length).toBe(1);
  });

  it('refuses to keep a set when the key is not in memory', async () => {
    keys.signOut();

    expect(queue.available()).toBeFalse();
    await expectAsync(queue.enqueue('c1', content('Awa'))).toBeRejected();
    expect(await store.list()).toEqual([]);
  });

  it('sends each waiting set once, oldest first, and removes it only when stored', async () => {
    await queue.enqueue('c1', content('Awa'), Date.now() - 120_000);
    await queue.enqueue('c2', content('Binta'), Date.now() - 60_000);
    const told: string[] = [];
    queue.sent$.subscribe((s) => told.push(s.item.id));

    const result = await queue.sync();

    expect(result).toEqual({ sent: 2, rejected: 0, waiting: 0 });
    expect(sent.map((s) => s.item.id)).toEqual(['c1', 'c2']);
    // The age the server dates the set with: about two minutes, never a time of day.
    expect(sent[0].age).toBeGreaterThanOrEqual(119);
    expect(sent[0].age).toBeLessThan(180);
    expect(told).toEqual(['c1', 'c2']);
    expect(queue.items()).toEqual([]);
    expect(await store.list()).toEqual([]);

    // Nothing is left to send a second time.
    await queue.sync();
    expect(sent.length).toBe(2);
  });

  it('joins a pass already running instead of sending the same set twice', async () => {
    await queue.enqueue('c1', content('Awa'));
    let release!: () => void;
    answer = () => new Promise((resolve) => (release = () => resolve({ vitalSignId: 'v1' })));

    const first = queue.sync();
    const second = queue.sync();
    await until(() => sent.length === 1);
    release();
    await Promise.all([first, second]);

    expect(sent.length).toBe(1);
    expect(await store.list()).toEqual([]);
  });

  it('asks again by itself when another tab was sending (the sync lock was taken)', async () => {
    if (!navigator.locks) return pending('this browser has no Web Locks');
    await queue.enqueue('c1', content('Awa'));
    let release!: () => void;
    const held = new Promise<void>((resolve) => (release = resolve));
    let taken!: () => void;
    const got = new Promise<void>((resolve) => (taken = resolve));
    void navigator.locks.request('hms-offline-vitals-sync', () => {
      taken();
      return held;
    });
    await got;
    jasmine.clock().install();
    try {
      // The other tab's pass may have listed its sets before this one was saved: nothing is sent here.
      expect(await queue.sync()).toEqual({ sent: 0, rejected: 0, waiting: 1 });
      expect(sent).toEqual([]);

      release();
      // The lock is free once this request for it is served.
      await navigator.locks.request('hms-offline-vitals-sync', () => undefined);
      jasmine.clock().tick(SYNC_RETRY_MS);
      await queue.sync();

      expect(sent.map((s) => s.item.id)).toEqual(['c1']);
      expect(await store.list()).toEqual([]);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('sends a set again under the same identifier when the answer was lost', async () => {
    await queue.enqueue('c1', content('Awa'));
    answer = () => Promise.reject(refused(0));

    expect(await queue.sync()).toEqual({ sent: 0, rejected: 0, waiting: 1 });
    expect(queue.items()[0].attempts).toBe(1);
    expect(queue.items()[0].status).toBe('pending');

    // The server had stored it: the second attempt, same identifier, is answered « already recorded ».
    answer = () => Promise.resolve({ vitalSignId: 'v1', alreadyRecorded: true });
    expect(await queue.sync()).toEqual({ sent: 1, rejected: 0, waiting: 0 });
    expect(sent.map((s) => s.item.id)).toEqual(['c1', 'c1']);
    expect(await store.list()).toEqual([]);
  });

  it('stops at the first set that gets no answer and keeps the order', async () => {
    await queue.enqueue('c1', content('Awa'), 1000);
    await queue.enqueue('c2', content('Binta'), 2000);
    answer = () => Promise.reject(refused(504));

    expect(await queue.sync()).toEqual({ sent: 0, rejected: 0, waiting: 2 });
    expect(sent.map((s) => s.item.id)).toEqual(['c1']);
    expect(queue.items().map((i) => i.attempts)).toEqual([1, 0]);
  });

  it('keeps a set the server refuses, with its reason, and goes on with the next', async () => {
    await queue.enqueue('c1', content('Awa'), 1000);
    await queue.enqueue('c2', content('Binta'), 2000);
    answer = (item) =>
      item.id === 'c1'
        ? Promise.reject(refused(400, { fieldErrors: { recordedAt: 'Patient décédé.' } }))
        : Promise.resolve({ vitalSignId: 'v2' });

    expect(await queue.sync()).toEqual({ sent: 1, rejected: 1, waiting: 0 });

    expect(queue.rejectedCount()).toBe(1);
    const [kept] = queue.items();
    expect(kept.id).toBe('c1');
    expect(kept.status).toBe('rejected');
    expect(kept.rejection).toEqual({ status: 400, message: 'Patient décédé.' });
    expect(kept.request.temperatureCelsius).toBe(38.2);
    // A refused set is never sent again by itself.
    await queue.sync();
    expect(sent.map((s) => s.item.id)).toEqual(['c1', 'c2']);
  });

  it('never sends a set its owner deleted while an earlier one was being sent', async () => {
    await queue.enqueue('c1', content('Awa'));
    await queue.enqueue('c2', content('Binta'));
    await queue.enqueue('c3', content('Coumba'));
    let release!: () => void;
    answer = (item) =>
      item.id === 'c1'
        ? new Promise((resolve) => (release = () => resolve({ vitalSignId: 'v1' })))
        : Promise.resolve({ vitalSignId: 'v' });

    const pass = queue.sync();
    await until(() => sent.length === 1);
    // The pass read the three sets; the nurse now deletes the second, in this tab or another
    // (another tab writes to the same device storage).
    await store.delete('c2');
    release();
    const result = await pass;

    expect(sent.map((s) => s.item.id)).toEqual(['c1', 'c3']);
    expect(result).toEqual({ sent: 2, rejected: 0, waiting: 0 });
    expect(await store.list()).toEqual([]);
  });

  it('does not send a set that another tab already saw refused', async () => {
    await queue.enqueue('c1', content('Awa'));
    await queue.enqueue('c2', content('Binta'));
    let release!: () => void;
    answer = (item) =>
      item.id === 'c1'
        ? new Promise((resolve) => (release = () => resolve({ vitalSignId: 'v1' })))
        : Promise.resolve({ vitalSignId: 'v' });

    const pass = queue.sync();
    await until(() => sent.length === 1);
    const row = (await store.list()).find((r) => r.id === 'c2')!;
    await store.put({ ...row, status: 'rejected' });
    release();
    await pass;

    expect(sent.map((s) => s.item.id)).toEqual(['c1']);
    expect((await store.list()).map((r) => r.id)).toEqual(['c2']);
  });

  it('waits for a send in flight before deleting that very set, so it is never both', async () => {
    await queue.enqueue('c1', content('Awa'));
    let fail!: () => void;
    answer = () => new Promise((_, reject) => (fail = () => reject(refused(0))));

    const pass = queue.sync();
    await until(() => sent.length === 1);
    let deleted = false;
    const deletion = queue.discard('c1').then(() => (deleted = true));
    await new Promise((resolve) => setTimeout(resolve, 30));
    // The request is out: the set stays on the device until its fate is known.
    expect(deleted).toBeFalse();
    expect((await store.list()).length).toBe(1);

    fail();
    await pass;
    await deletion;

    expect(await store.list()).toEqual([]);
    expect(sent.length).toBe(1);
  });

  it('does not write back a set deleted while its request was out and then failed (review round 2)', async () => {
    await queue.enqueue('c1', content('Awa'));
    let fail!: (status: number) => void;
    answer = () => new Promise((_, reject) => (fail = (status) => reject(refused(status))));

    // No answer at all: the attempt would be counted on the row.
    let pass = queue.sync();
    await until(() => sent.length === 1);
    // Another tab's confirmed sign-out deleted it (that tab does not hold this tab's key).
    await store.delete('c1');
    fail(0);
    expect((await pass).waiting).toBe(0);
    expect(await store.list()).toEqual([]);

    // A refusal: the row would be rewritten as refused.
    await queue.enqueue('c2', content('Binta'));
    pass = queue.sync();
    await until(() => sent.length === 2);
    await store.delete('c2');
    fail(422);
    expect((await pass).rejected).toBe(0);
    expect(await store.list()).toEqual([]);

    // Nothing is left to send later.
    answer = () => Promise.resolve({ vitalSignId: 'v' });
    await queue.sync();
    expect(sent.length).toBe(2);
  });

  it('waits at a sign-out for a send in flight, and the set is then gone for good', async () => {
    await queue.enqueue('c1', content('Awa'));
    let fail!: () => void;
    answer = () => new Promise((_, reject) => (fail = () => reject(refused(0))));

    const pass = queue.sync();
    await until(() => sent.length === 1);
    let wiped = false;
    const wipe = queue.wipeOwn(['c1']).then(() => (wiped = true));
    await new Promise((resolve) => setTimeout(resolve, 30));
    // The request is out: the deletion takes its turn after it.
    expect(wiped).toBeFalse();

    fail();
    await pass;
    await wipe;

    expect(await store.list()).toEqual([]);
    expect(queue.items()).toEqual([]);
  });

  it('does not put back in line a refused set that was deleted meanwhile', async () => {
    await queue.enqueue('c1', content('Awa'));
    answer = () => Promise.reject(refused(422));
    await queue.sync();
    expect(queue.items()[0].status).toBe('rejected');

    await store.delete('c1');
    await queue.retry('c1');

    expect(await store.list()).toEqual([]);
    expect(queue.items()).toEqual([]);
  });

  describe('a device clock that changes while a set waits (review round 3)', () => {
    const HOUR = 3_600_000;

    it('sends a set as of a certain time when the clock only went forward', async () => {
      await queue.enqueue('c1', content('Awa'), Date.now() - 5 * 60_000);

      await queue.sync();

      expect(sent[0].uncertain).toBeFalse();
      expect(sent[0].age).toBeGreaterThanOrEqual(299);
    });

    it('marks a set whose save is in the clock’s future: the clock was set back since', async () => {
      // Saved when the clock read two hours ahead of what it reads now.
      await queue.enqueue('c1', content('Awa'), Date.now() + 2 * HOUR);
      await queue.refresh();

      expect(queue.items()[0].timeUncertain).toBeTrue();
      expect((await store.list())[0].timeUncertain).toBeTrue();

      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
      // Never a set of the future, and never made to look newer than the device can vouch for.
      expect(sent[0].age).toBeGreaterThanOrEqual(0);
    });

    it('marks a set that was seen waiting at a time later than the clock now reads', async () => {
      await queue.enqueue('c1', content('Awa'), Date.now() - 10 * 60_000);
      const row = (await store.list())[0];
      // The row was last seen when the clock read three hours ahead: it was set back since.
      await store.put({ ...row, seenAt: Date.now() + 3 * HOUR });

      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
    });

    it('trusts the time that really passed in this page over a clock that says less', async () => {
      await queue.enqueue('c1', content('Awa'));
      // Ten minutes really pass; the clock is set back by nine of them meanwhile.
      const real = performance.now();
      spyOn(performance, 'now').and.returnValue(real + 10 * 60_000);
      const wall = Date.now();
      spyOn(Date, 'now').and.returnValue(wall + 60_000);

      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
      expect(sent[0].age).toBeGreaterThanOrEqual(599);
    });

    it('keeps the mark through a failed attempt and a later one, and for another account’s rows', async () => {
      await queue.enqueue('c1', content('Awa'), Date.now() + 2 * HOUR);
      answer = () => Promise.reject(refused(0));
      await queue.sync();

      const row = (await store.list())[0];
      expect(row.timeUncertain).toBeTrue();
      expect(row.attempts).toBe(1);

      // Another account's row is marked too (only its times are read), and stays unreadable.
      await store.put({ ...row, id: 'other', owner: 'someone-else', timeUncertain: undefined });
      await queue.refresh();
      expect((await store.list()).find((r) => r.id === 'other')?.timeUncertain).toBeTrue();
      expect(queue.items().map((i) => i.id)).toEqual(['c1']);

      answer = () => Promise.resolve({ vitalSignId: 'v', timeUncertain: true });
      await queue.sync();
      expect(sent[sent.length - 1].uncertain).toBeTrue();
    });
  });

  it('clears the screen at a sign-out even when the device refuses the deletion', async () => {
    await queue.enqueue('c1', content('Awa'));
    spyOn(store, 'delete').and.rejectWith(new Error('storage refused'));

    await expectAsync(queue.wipeOwn(['c1'])).toBeRejected();

    expect(queue.items()).toEqual([]);
  });

  it('puts a refused set back in line when its owner asks, and deletes one only when asked', async () => {
    await queue.enqueue('c1', content('Awa'));
    answer = () => Promise.reject(refused(422, { message: 'Refusé.' }));
    await queue.sync();

    await queue.retry('c1');
    expect(queue.items()[0].status).toBe('pending');
    expect(queue.items()[0].rejection).toBeNull();

    await queue.discard('c1');
    expect(queue.items()).toEqual([]);
    expect(await store.list()).toEqual([]);
  });

  it('keeps waiting on a session to renew, a locked screen or a server error', async () => {
    for (const status of [401, 403, 423, 500, 503]) {
      await queue.enqueue(`c${status}`, content('Awa'));
      answer = () => Promise.reject(refused(status));
      await queue.sync();
      expect(queue.items()[0].status).withContext(String(status)).toBe('pending');
      await queue.discard(`c${status}`);
    }
  });

  it('holds a set entered at another hospital until that hospital is on screen again', async () => {
    await queue.enqueue('c1', content('Awa', 'h2'));

    expect(await queue.sync()).toEqual({ sent: 0, rejected: 0, waiting: 1 });
    expect(sent).toEqual([]);

    hospital.set('h2');
    expect(await queue.sync()).toEqual({ sent: 1, rejected: 0, waiting: 0 });
  });

  it('sends by itself when the connection returns', async () => {
    await queue.enqueue('c1', content('Awa'));
    expect(sent).toEqual([]);

    connectivity.state.set('online');
    TestBed.tick();
    // No call to sync() here: the service starts the pass by itself.
    await until(() => sent.length === 1 && queue.items().length === 0);

    expect(sent.map((s) => s.item.id)).toEqual(['c1']);
    expect(await store.list()).toEqual([]);
  });

  it('leaves nothing readable at the end of the session, and gives it back to the same account', async () => {
    await queue.enqueue('c1', content('Awa'));

    keys.signOut();
    TestBed.inject(SessionEndService).end();
    await queue.refresh();

    // The session ended without a sign-out (the server ended it): the set stays, unreadable.
    expect(queue.items()).toEqual([]);
    expect(queue.othersWaiting()).toBe(1);
    expect((await store.list()).length).toBe(1);
    expect(await queue.sync()).toEqual({ sent: 0, rejected: 0, waiting: 0 });
    expect(sent).toEqual([]);

    keys.signIn(nurse);
    await queue.refresh();
    expect(queue.items().map((i) => i.patientName)).toEqual(['Awa']);
    expect(queue.othersWaiting()).toBe(0);
  });

  it('never shows or sends one account’s sets to another account on the same device', async () => {
    await queue.enqueue('c1', content('Awa'));
    keys.signOut();
    TestBed.inject(SessionEndService).end();

    keys.signIn(await sessionFor('nurse-2'));
    await queue.refresh();

    expect(queue.items()).toEqual([]);
    expect(queue.othersWaiting()).toBe(1);
    await queue.sync();
    expect(sent).toEqual([]);
    // The other account can neither delete it by its identifier nor wipe it by signing out.
    await queue.discard('c1');
    await queue.wipeOwn(['c1']);
    expect((await store.list()).map((r) => r.id)).toEqual(['c1']);

    // The second nurse's own set is theirs alone.
    await queue.enqueue('c2', content('Binta'));
    expect(queue.items().map((i) => i.id)).toEqual(['c2']);
  });

  it('does not open a set moved under another account’s name, even with the right key', async () => {
    await queue.enqueue('c1', content('Awa'));
    const [row] = await store.list();
    const other = await captureOwner('nurse-2');
    await store.put({ ...row, owner: other });
    keys.signIn({ key: nurse.key, owner: other });

    await queue.refresh();

    expect(queue.items()).toEqual([]);
  });

  it('deletes the account’s own sets at an explicit sign-out, and only those', async () => {
    await queue.enqueue('c1', content('Awa'));
    keys.signOut();
    TestBed.inject(SessionEndService).end();
    keys.signIn(await sessionFor('nurse-2'));
    await queue.refresh();
    await queue.enqueue('c2', content('Binta'));

    await queue.wipeOwn(['c1', 'c2']);

    expect(queue.items()).toEqual([]);
    expect((await store.list()).map((r) => r.id)).toEqual(['c1']);
  });

  it('deletes at a sign-out only the sets named: one the reader was not shown stays', async () => {
    await queue.enqueue('c1', content('Awa'));
    await queue.enqueue('c2', content('Binta'));

    await queue.wipeOwn(['c1']);

    expect(queue.items().map((i) => i.id)).toEqual(['c2']);
    expect((await store.list()).map((r) => r.id)).toEqual(['c2']);
  });

  it('keeps no new set while a sign-out holds captures, and waits for one being stored', async () => {
    const storing = queue.enqueue('c1', content('Awa'));
    const release = queue.holdCaptures();
    // The set that was being stored is there once `settled` answers.
    await queue.settled();
    expect((await store.list()).map((r) => r.id)).toEqual(['c1']);
    await storing;

    await expectAsync(queue.enqueue('c2', content('Binta'))).toBeRejected();
    expect((await store.list()).map((r) => r.id)).toEqual(['c1']);

    release();
    await queue.enqueue('c3', content('Binta'));
    expect((await store.list()).map((r) => r.id).sort()).toEqual(['c1', 'c3']);
  });

  it('stops writing when the session ends while a set is being sent', async () => {
    await queue.enqueue('c1', content('Awa'));
    let fail!: () => void;
    answer = () => new Promise((_, reject) => (fail = () => reject(refused(400))));

    const pass = queue.sync();
    await until(() => sent.length === 1);
    keys.signOut();
    TestBed.inject(SessionEndService).end();
    fail();
    await pass;

    // Not marked refused on behalf of somebody who is no longer there.
    expect((await store.list())[0].status).toBe('pending');
  });
});

describe('isUnreachable', () => {
  it('is true only when no server answered the write', () => {
    expect(isUnreachable(refused(0))).toBeTrue();
    expect(isUnreachable(refused(502))).toBeTrue();
    expect(isUnreachable(refused(504))).toBeTrue();
    expect(isUnreachable(refused(503))).toBeTrue();
    expect(isUnreachable(refused(400))).toBeFalse();
    expect(isUnreachable(refused(500))).toBeFalse();
    expect(isUnreachable(new Error('x'))).toBeFalse();
  });

  it('is false for the read-only mode, which refuses writes on purpose', () => {
    const readOnly = new HttpErrorResponse({
      status: 503,
      headers: new HttpHeaders({ 'X-Readonly-Mode': 'true' }),
    });
    expect(isUnreachable(readOnly)).toBeFalse();
  });
});
