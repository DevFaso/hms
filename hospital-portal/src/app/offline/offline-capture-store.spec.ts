import {
  InMemoryCaptureStore,
  IndexedDbCaptureStore,
  OfflineCaptureStore,
  StoredCapture,
} from './offline-capture-store';

const row = (id: string, attempts = 0): StoredCapture => ({
  id,
  owner: 'owner-a',
  capturedAt: 1,
  status: 'pending',
  attempts,
  iv: new Uint8Array([1]),
  data: new Uint8Array([2]).buffer,
});

/** Both stores keep one rule: a row that was deleted is never written back by an update. */
function behavesAsAStore(name: string, make: () => OfflineCaptureStore): void {
  describe(name, () => {
    let store: OfflineCaptureStore;
    const id = `spec-${name}-${Math.random().toString(36).slice(2)}`;

    beforeEach(() => (store = make()));
    afterEach(() => store.delete(id));

    it('replaces a row that is still there', async () => {
      await store.put(row(id));

      expect(await store.putIfPresent(row(id, 3))).toBeTrue();
      expect((await store.list()).find((r) => r.id === id)?.attempts).toBe(3);
    });

    it('writes nothing for a row that was deleted', async () => {
      await store.put(row(id));
      await store.delete(id);

      expect(await store.putIfPresent(row(id, 3))).toBeFalse();
      expect((await store.list()).some((r) => r.id === id)).toBeFalse();
    });

    it('marks the clock of a row without touching what the row has become meanwhile', async () => {
      await store.put(row(id));
      // The row changed since whoever marks it last read it (a refusal, in another tab).
      await store.putIfPresent({ ...row(id, 2), status: 'rejected' });

      expect(await store.markClock(id, { seenAt: 50, timeUncertain: true })).toBeTrue();

      const held = (await store.list()).find((r) => r.id === id);
      expect(held?.status).toBe('rejected');
      expect(held?.attempts).toBe(2);
      expect(held?.seenAt).toBe(50);
      expect(held?.timeUncertain).toBeTrue();
    });

    it('never moves the clock marks backwards, by a mark or by an update', async () => {
      await store.put(row(id));
      await store.markClock(id, { seenAt: 50, timeUncertain: true });

      await store.markClock(id, { seenAt: 10 });
      await store.putIfPresent(row(id, 1));

      const held = (await store.list()).find((r) => r.id === id);
      expect(held?.seenAt).toBe(50);
      expect(held?.timeUncertain).toBeTrue();
      expect(held?.attempts).toBe(1);
    });

    it('marks nothing on a row that was deleted', async () => {
      await store.put(row(id));
      await store.delete(id);

      expect(await store.markClock(id, { timeUncertain: true })).toBeFalse();
      expect((await store.list()).some((r) => r.id === id)).toBeFalse();
    });
  });
}

behavesAsAStore('InMemoryCaptureStore', () => new InMemoryCaptureStore());
behavesAsAStore('IndexedDbCaptureStore', () => new IndexedDbCaptureStore());
