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
  StoredCapture,
} from './offline-capture-store';
import { DeviceClocks, OFFLINE_DEVICE_CLOCKS } from './offline-clock';
import { captureOwner, seal } from './offline-crypto';
import {
  OFFLINE_SIGNED_OUT_WITNESS_MS,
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
  return { key, owner: await captureOwner(userId), userId };
}

/** Waits for something the service does on its own time (a lock, a read of the device). */
async function until(condition: () => boolean): Promise<void> {
  for (let i = 0; i < 200 && !condition(); i++) {
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
  expect(condition()).withContext('waited for the condition').toBeTrue();
}

const HOUR = 3_600_000;

/** The device's two clocks, in the spec's hands. */
class FakeClocks implements DeviceClocks {
  private wallAt = 1_800_000_000_000;
  private steadyAt = 5_000;
  wall(): number {
    return this.wallAt;
  }
  steady(): number {
    return this.steadyAt;
  }
  /** Real time passes: both clocks move. */
  pass(ms: number): void {
    this.wallAt += ms;
    this.steadyAt += ms;
  }
  /** The time of day is changed (or the device slept): only the wall clock moves. */
  set(ms: number): void {
    this.wallAt += ms;
  }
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
  let clock: FakeClocks;

  const content = (patientName: string, hospitalId = 'h1') => ({
    patientId: `id-${patientName}`,
    patientName,
    hospitalId,
    request: { temperatureCelsius: 38.2, heartRateBpm: 110, onOxygen: false },
  });

  /** The device is offline unless a test says otherwise, so nothing is sent behind its back. */
  beforeEach(async () => {
    store = new InMemoryCaptureStore();
    clock = new FakeClocks();
    keys = new FakeKeys();
    hospital = signal<string | null>('h1');
    sent = [];
    answer = () => Promise.resolve({ vitalSignId: 'v1' });
    TestBed.configureTestingModule({
      providers: [
        { provide: OFFLINE_CAPTURE_STORE, useValue: store },
        { provide: OFFLINE_CAPTURE_DURABLE, useValue: true },
        { provide: OFFLINE_DEVICE_CLOCKS, useValue: clock },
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
    // The page has been open for an hour: a set « saved two minutes ago » was saved in it.
    clock.pass(HOUR);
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
      queue.enqueue('c1', content('Awa'), queue.startCapture(), 'someone-else'),
    ).toBeRejected();
    await expectAsync(
      queue.enqueue('c1', content('Awa'), queue.startCapture(), null),
    ).toBeRejected();
    expect(await store.list()).toEqual([]);

    await queue.enqueue('c1', content('Awa'), queue.startCapture(), queue.author());
    expect((await store.list()).length).toBe(1);
  });

  it('refuses to keep a set when the key is not in memory', async () => {
    keys.signOut();

    expect(queue.available()).toBeFalse();
    await expectAsync(queue.enqueue('c1', content('Awa'))).toBeRejected();
    expect(await store.list()).toEqual([]);
  });

  it('sends each waiting set once, oldest first, and removes it only when stored', async () => {
    await queue.enqueue('c1', content('Awa'));
    clock.pass(60_000);
    await queue.enqueue('c2', content('Binta'));
    clock.pass(60_000);
    const told: string[] = [];
    queue.sent$.subscribe((s) => told.push(s.item.id));

    const result = await queue.sync();

    expect(result).toEqual({ sent: 2, rejected: 0, waiting: 0 });
    expect(sent.map((s) => s.item.id)).toEqual(['c1', 'c2']);
    // The age the server dates the set with, by the page's steady clock: never a time of day.
    expect(sent.map((s) => [s.age, s.uncertain])).toEqual([
      [120, false],
      [60, false],
    ]);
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
    await queue.enqueue('c1', content('Awa'));
    clock.pass(1000);
    await queue.enqueue('c2', content('Binta'));
    answer = () => Promise.reject(refused(504));

    expect(await queue.sync()).toEqual({ sent: 0, rejected: 0, waiting: 2 });
    expect(sent.map((s) => s.item.id)).toEqual(['c1']);
    expect(queue.items().map((i) => i.attempts)).toEqual([1, 0]);
  });

  it('keeps a set the server refuses, with its reason, and goes on with the next', async () => {
    await queue.enqueue('c1', content('Awa'));
    clock.pass(1000);
    await queue.enqueue('c2', content('Binta'));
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

  describe('the age of a set: trusted only from the page that saw it captured', () => {
    /** A set saved by a page that is no longer open (a reload, a reopened portal). */
    const rowFromAnEarlierPage = async (at: number): Promise<StoredCapture> => ({
      id: 'c1',
      owner: nurse.owner,
      capturedAt: at,
      status: 'pending',
      attempts: 0,
      ...(await seal(nurse.key, content('Awa'), `c1|${nurse.owner}`)),
    });
    /** Another open tab of this browser that saw `id` captured, until `close` is called. */
    const tabThatSaw = (id: string): Promise<() => void> =>
      new Promise((opened) => {
        void navigator.locks.request(
          `hms-offline-vitals-witness:${id}`,
          () => new Promise<void>((close) => opened(close)),
        );
      });

    it('reads the age from its steady clock, for a set it saw captured', async () => {
      await queue.enqueue('c1', content('Awa'));
      clock.pass(5 * 60_000);

      await queue.sync();

      expect(sent[0].uncertain).toBeFalse();
      expect(sent[0].age).toBe(300);
    });

    it('never trusts a set replayed after the clock was set back and the portal reopened (Rex)', async () => {
      // Captured at 10:00 by a page that is gone. Hours later the clock is set to 09:59 and the
      // portal is opened again: by the time of day the set is « a minute in the future ».
      await store.put(await rowFromAnEarlierPage(clock.wall() + 60_000));
      await queue.refresh();

      expect((await store.list())[0].timeUncertain).toBeTrue();
      expect(queue.items()[0].timeUncertain).toBeTrue();
      await queue.sync();

      // Never « age zero, certain »: the server moves no visit forward from it.
      expect(sent.map((s) => [s.item.id, s.uncertain])).toEqual([['c1', true]]);
    });

    it('never trusts a set that waited through a reload, whatever the time of day says', async () => {
      // The time of day agrees to the second with a set saved ten minutes ago: still not proof.
      await store.put(await rowFromAnEarlierPage(clock.wall() - 10 * 60_000));

      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
      expect(sent[0].age).toBe(600);
    });

    it('marks a set when the clock was moved FORWARD while it waited: never an inflated certain age', async () => {
      await queue.enqueue('c1', content('Awa'));
      clock.pass(60_000);
      // Somebody sets the clock five hours ahead; one more minute really passes.
      clock.set(5 * HOUR);
      clock.pass(60_000);

      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
    });

    it('marks a set when the clock was moved BACK while it waited', async () => {
      await queue.enqueue('c1', content('Awa'));
      clock.pass(10 * 60_000);
      clock.set(-9 * 60_000);
      await queue.refresh();

      expect(queue.items()[0].timeUncertain).toBeTrue();
      expect((await store.list())[0].timeUncertain).toBeTrue();

      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
      // Never a set of the future.
      expect(sent[0].age).toBeGreaterThanOrEqual(0);
    });

    it('does not vouch across a device sleep its steady clock did not count', async () => {
      await queue.enqueue('c1', content('Awa'));
      // The lid closed for two hours: the time of day moved on, the page's own clock stood still.
      clock.set(2 * HOUR);

      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
    });

    it('vouches again for a set captured after the interruption, by the steady clock alone', async () => {
      await queue.enqueue('c1', content('Awa'));
      clock.set(3 * HOUR);
      await queue.refresh();
      await queue.enqueue('c2', content('Binta'));
      clock.pass(60_000);

      await queue.sync();

      expect(sent.map((s) => [s.item.id, s.uncertain])).toEqual([
        ['c1', true],
        ['c2', false],
      ]);
      expect(sent[1].age).toBe(60);
    });

    it('vouches for the first set captured after an earlier sleep, with no reading of the device in between', async () => {
      // Nothing waits. The device sleeps (or its clock is corrected); nothing looks at the clock.
      clock.set(3 * HOUR);

      // The nurse saves a set: the capture itself starts the watch again.
      await queue.enqueue('c1', content('Awa'), queue.startCapture());
      clock.pass(60_000);
      await queue.sync();

      expect(sent.map((s) => [s.age, s.uncertain])).toEqual([[60, false]]);
    });

    it('stops vouching for the sets seen before an interruption that a new capture brings to light', async () => {
      await queue.enqueue('c1', content('Awa'));
      clock.set(3 * HOUR);

      await queue.enqueue('c2', content('Binta'));
      clock.pass(60_000);
      await queue.sync();

      expect(sent.map((s) => [s.item.id, s.uncertain])).toEqual([
        ['c1', true],
        ['c2', false],
      ]);
    });

    it('does not vouch for a capture that began before the interruption', async () => {
      const captured = queue.startCapture();
      clock.set(3 * HOUR);
      await queue.refresh();

      await queue.enqueue('c1', content('Awa'), captured);
      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
    });

    it('tolerates a small correction of the time of day, and the age does not move with it', async () => {
      await queue.enqueue('c1', content('Awa'));
      clock.pass(10 * 60_000);
      clock.set(20_000);

      await queue.sync();

      expect(sent[0].uncertain).toBeFalse();
      expect(sent[0].age).toBe(600);
    });

    it('takes no time of day stored with a set as proof, whoever wrote it', async () => {
      const row = await rowFromAnEarlierPage(clock.wall() - 60_000);
      // A stamp of the kind an earlier version trusted: it changes nothing.
      await store.put({ ...row, seenAt: clock.wall() } as StoredCapture);

      await queue.sync();

      expect(sent[0].uncertain).toBeTrue();
    });

    it('leaves a set to the open tab that saw it captured, and sends the ones behind it', async () => {
      const close = await tabThatSaw('c1');
      try {
        await store.put(await rowFromAnEarlierPage(clock.wall() - 60_000));
        await queue.enqueue('c2', content('Binta'));

        const result = await queue.sync();

        // The other tab sends c1 with an age it can vouch for; nothing is marked here.
        expect(result).toEqual({ sent: 1, rejected: 0, waiting: 1 });
        expect(sent.map((s) => s.item.id)).toEqual(['c2']);
        expect((await store.list()).find((r) => r.id === 'c1')?.timeUncertain).toBeUndefined();
      } finally {
        close();
      }

      // That tab is closed without having sent it: nothing vouches for it any more.
      for (let i = 0; i < 100; i++) {
        const held = (await navigator.locks.query()).held ?? [];
        if (!held.some((lock) => lock.name === 'hms-offline-vitals-witness:c1')) break;
        await new Promise((resolve) => setTimeout(resolve, 5));
      }
      await queue.sync();
      expect(sent.map((s) => [s.item.id, s.uncertain])).toEqual([
        ['c2', false],
        ['c1', true],
      ]);
    });

    it('keeps the mark through a failed attempt and a later one, and for another account’s rows', async () => {
      await queue.enqueue('c1', content('Awa'));
      clock.set(-2 * HOUR);
      answer = () => Promise.reject(refused(0));
      await queue.sync();

      const row = (await store.list())[0];
      expect(row.timeUncertain).toBeTrue();
      expect(row.attempts).toBe(1);

      // Another account's row nothing vouches for is marked too, and stays unreadable.
      await store.put({ ...row, id: 'other', owner: 'someone-else', timeUncertain: undefined });
      await queue.refresh();
      expect((await store.list()).find((r) => r.id === 'other')?.timeUncertain).toBeTrue();
      expect(queue.items().map((i) => i.id)).toEqual(['c1']);

      answer = () => Promise.resolve({ vitalSignId: 'v', timeUncertain: true });
      await queue.sync();
      expect(sent[sent.length - 1].uncertain).toBeTrue();
    });

    it('keeps vouching for a set whose writing is still under way when the device is read (Rex)', async () => {
      // The device is slow to store the set; another tab changes the line meanwhile, and this
      // page reads the device again before the set is there.
      const put = store.put.bind(store);
      let finish!: () => void;
      const delayed = new Promise<void>((resolve) => (finish = resolve));
      spyOn(store, 'put').and.callFake(async (row) => {
        await delayed;
        await put(row);
      });
      const keeping = queue.enqueue('c1', content('Awa'));
      await until(() => (store.put as jasmine.Spy).calls.count() === 1);

      await queue.refresh();
      await queue.refresh();
      finish();
      await keeping;
      clock.pass(5 * 60_000);
      await queue.sync();

      // An uninterrupted reading: certain, with its real age.
      expect(sent.map((s) => [s.item.id, s.age, s.uncertain])).toEqual([['c1', 300, false]]);
    });

    it('does not keep that protection past the session: a capture cut short by its end is not vouched for', async () => {
      const put = store.put.bind(store);
      let finish!: () => void;
      const delayed = new Promise<void>((resolve) => (finish = resolve));
      spyOn(store, 'put').and.callFake(async (row) => {
        await delayed;
        await put(row);
      });
      const keeping = queue.enqueue('c1', content('Awa'));
      await until(() => (store.put as jasmine.Spy).calls.count() === 1);

      keys.signOut();
      TestBed.inject(SessionEndService).end();
      finish();
      await keeping.catch(() => undefined);
      keys.signIn(nurse);
      await queue.refresh();
      await queue.sync();

      // The write was already on its way to the device: the set is there, and never trusted.
      expect(sent.map((s) => s.uncertain)).toEqual([true]);
    });

    describe('a session that ends while sets wait (a long cut: the server ends it for inactivity)', () => {
      const witnessed = async (): Promise<boolean> =>
        ((await navigator.locks.query()).held ?? []).some(
          (lock) => lock.name === 'hms-offline-vitals-witness:c1',
        );
      const letGo = async (): Promise<void> => {
        for (let i = 0; i < 100 && (await witnessed()); i++) {
          await new Promise((resolve) => setTimeout(resolve, 5));
        }
        expect(await witnessed()).toBeFalse();
      };

      it('still vouches for the sets when the same account signs in again on this page', async () => {
        await queue.enqueue('c1', content('Awa'));
        clock.pass(14 * 60_000);
        await queue.enqueue('c2', content('Binta'));
        clock.pass(2 * 60_000);

        keys.signOut();
        TestBed.inject(SessionEndService).end();
        await until(() => queue.othersWaiting() === 2);

        // Nobody is signed in: nothing is readable or sent, and the page says it still vouches.
        expect(queue.items()).toEqual([]);
        expect(queue.vouchedSignedOut()).toBe(2);
        expect(await witnessed()).toBeTrue();
        expect((await store.list()).some((row) => row.timeUncertain)).toBeFalse();
        connectivity.state.set('online');
        await queue.sync();
        expect(sent).toEqual([]);

        // The nurse signs in again, a minute later, without reloading the page.
        clock.pass(60_000);
        keys.signIn(nurse);
        await queue.refresh();
        await queue.sync();

        expect(sent.map((s) => [s.item.id, s.age, s.uncertain])).toEqual([
          ['c1', 17 * 60, false],
          ['c2', 3 * 60, false],
        ]);
        expect(queue.vouchedSignedOut()).toBe(0);
      });

      it('lets the sets go as soon as another account signs in on this page', async () => {
        await queue.enqueue('c1', content('Awa'));
        keys.signOut();
        TestBed.inject(SessionEndService).end();
        await until(() => queue.othersWaiting() === 1);

        keys.signIn(await sessionFor('nurse-2'));
        await queue.refresh();

        // Another tab is not kept waiting for this page, and the set is an estimate for good.
        await letGo();
        await queue.refresh();
        expect((await store.list())[0].timeUncertain).toBeTrue();

        // Its author comes back later: sent, as of an uncertain time.
        keys.signOut();
        TestBed.inject(SessionEndService).end();
        keys.signIn(nurse);
        await queue.refresh();
        connectivity.state.set('online');
        await queue.sync();
        expect(sent.map((s) => s.uncertain)).toEqual([true]);
      });

      it('does not vouch after a sleep of the device while nobody was signed in', async () => {
        await queue.enqueue('c1', content('Awa'));
        keys.signOut();
        TestBed.inject(SessionEndService).end();
        await until(() => queue.othersWaiting() === 1);

        clock.set(3 * HOUR);
        keys.signIn(nurse);
        await queue.refresh();
        connectivity.state.set('online');
        await queue.sync();

        expect(sent.map((s) => s.uncertain)).toEqual([true]);
      });

      it('drops the witness of a capture that was still being stored when the session ended', async () => {
        const put = store.put.bind(store);
        let release: () => void = () => undefined;
        spyOn(store, 'put').and.callFake(async (row: StoredCapture) => {
          await new Promise<void>((resolve) => (release = resolve));
          return put(row);
        });
        const kept = queue.enqueue('c1', content('Awa'));
        kept.catch(() => undefined);
        await new Promise((resolve) => setTimeout(resolve, 20));

        keys.signOut();
        TestBed.inject(SessionEndService).end();
        release();
        await kept.catch(() => undefined);

        await letGo();
      });
    });
  });

  describe('nobody signs in again after a session ended with sets waiting', () => {
    beforeEach(() => {
      TestBed.resetTestingModule();
    });

    it('lets the sets go after the time limit: another tab is not kept waiting', async () => {
      const localStore = new InMemoryCaptureStore();
      const localKeys = new FakeKeys();
      const localClock = new FakeClocks();
      TestBed.configureTestingModule({
        providers: [
          { provide: OFFLINE_CAPTURE_STORE, useValue: localStore },
          { provide: OFFLINE_CAPTURE_DURABLE, useValue: true },
          { provide: OFFLINE_DEVICE_CLOCKS, useValue: localClock },
          { provide: OFFLINE_SIGNED_OUT_WITNESS_MS, useValue: 150 },
          { provide: OfflineCaptureKeyService, useValue: localKeys },
          {
            provide: RoleContextService,
            useValue: { effectiveHospitalIdForRequest: () => 'h1' },
          },
          { provide: OFFLINE_VITALS_SENDER, useValue: () => Promise.resolve({}) },
        ],
      });
      TestBed.inject(ConnectivityService).state.set('offline');
      localKeys.signIn(await sessionFor('nurse-9'));
      const local = TestBed.inject(OfflineVitalsQueueService);
      await local.refresh();
      await local.enqueue('late-1', content('Awa'));

      localKeys.signOut();
      TestBed.inject(SessionEndService).end();
      await until(() => local.othersWaiting() === 1);
      expect(local.vouchedSignedOut()).toBe(1);

      await until(() => local.vouchedSignedOut() === 0);
      const held = ((await navigator.locks.query()).held ?? []).map((lock) => lock.name);
      expect(held).not.toContain('hms-offline-vitals-witness:late-1');
      expect((await localStore.list())[0].timeUncertain).toBeTrue();
    });
  });

  describe('a session that changes while a set is being sent or kept (Rex)', () => {
    it('sends nothing when the account changed during a wait before the sending', async () => {
      // A set this page did not see captured: before sending it, the page asks whether another
      // tab vouches for it, and marks it. Another nurse signs in during that wait.
      await store.put({
        id: 'c1',
        owner: nurse.owner,
        capturedAt: clock.wall() - 60_000,
        status: 'pending',
        attempts: 0,
        ...(await seal(nurse.key, content('Awa'), `c1|${nurse.owner}`)),
      });
      const other = await sessionFor('nurse-2');
      const tab = { name: 'hms-offline-vitals-witness:c1' } as LockInfo;
      let asked = 0;
      spyOn(navigator.locks, 'query').and.callFake(async () => {
        if (!queue.syncing() || ++asked === 1) return { held: [tab], pending: [] };
        if (asked === 2) {
          keys.signOut();
          TestBed.inject(SessionEndService).end();
          keys.signIn(other);
        }
        return { held: [], pending: [] };
      });
      await queue.refresh();

      await queue.sync();

      // The wait was reached, and nothing went out under the new account's name.
      expect(asked).toBeGreaterThanOrEqual(2);
      expect(sent).toEqual([]);
      const rows = await store.list();
      expect(rows.map((r) => [r.id, r.owner])).toEqual([['c1', nurse.owner]]);
    });

    it('names the account that entered the set in what is sent, for the server to hold it to', async () => {
      await queue.enqueue('c1', content('Awa'));

      await queue.sync();

      expect(sent[0].item.authorUserId).toBe('nurse-1');
    });

    it('keeps nothing when the session ends while a set is being encrypted', async () => {
      const keeping = queue.enqueue('c1', content('Awa'));
      keys.signOut();
      TestBed.inject(SessionEndService).end();

      await expectAsync(keeping).toBeRejected();

      expect(await store.list()).toEqual([]);
    });

    it('does not mark a set refused for a session that ended while the answer was awaited', async () => {
      await queue.enqueue('c1', content('Awa'));
      let fail!: () => void;
      answer = () => new Promise((_, reject) => (fail = () => reject(refused(400))));
      const put = store.putIfPresent.bind(store);
      const written = spyOn(store, 'putIfPresent').and.callFake(put);
      const pass = queue.sync();
      await until(() => sent.length === 1);
      keys.signOut();
      TestBed.inject(SessionEndService).end();
      fail();
      await pass;

      expect(written).not.toHaveBeenCalled();
      expect((await store.list())[0].status).toBe('pending');
    });
  });

  it('lets the next account send its own sets when the session changed during a pass', async () => {
    await queue.enqueue('c1', content('Awa'));
    let release!: () => void;
    answer = () => new Promise((resolve) => (release = () => resolve({ vitalSignId: 'v1' })));
    const old = queue.sync();
    await until(() => sent.length === 1);

    // Another nurse signs in while the first one's request is still out.
    keys.signOut();
    TestBed.inject(SessionEndService).end();
    keys.signIn(await sessionFor('nurse-2'));
    await queue.refresh();
    await queue.enqueue('c2', content('Binta'));
    answer = () => Promise.resolve({ vitalSignId: 'v2' });
    connectivity.state.set('online');
    // The new account's pass is its own, not the old one's promise.
    const own = queue.sync();
    expect(own).not.toBe(old);

    release();
    await old;
    await own;
    // Whether its own pass found the lock taken or not, the set is sent without waiting for a retry.
    await until(() => sent.some((s) => s.item.id === 'c2'));
    expect(sent.filter((s) => s.item.id === 'c2').length).toBe(1);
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
    keys.signIn({ ...nurse, owner: other });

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
