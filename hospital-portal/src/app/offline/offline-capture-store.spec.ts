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
  });
}

behavesAsAStore('InMemoryCaptureStore', () => new InMemoryCaptureStore());
behavesAsAStore('IndexedDbCaptureStore', () => new IndexedDbCaptureStore());
