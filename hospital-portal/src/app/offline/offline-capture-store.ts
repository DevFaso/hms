import { InjectionToken } from '@angular/core';

/**
 * One set of vital signs waiting on this device, as the device keeps it.
 *
 * Everything that says whose reading it is (the patient, the hospital, the readings, a refusal's
 * sentence) is inside `data`, encrypted with a key the device never stores. The fields left in the
 * clear are what the device needs while nobody is signed in: which account may read it, since when
 * it waits, and whether the server refused it.
 */
export interface StoredCapture {
  /** The identifier this device gave the set; the server stores a set once per identifier. */
  id: string;
  /** An opaque digest of the account that captured it. */
  owner: string;
  /** When it was captured (this device's clock, ms since epoch). */
  capturedAt: number;
  /** `pending`: waiting to be sent. `rejected`: the server refused it; kept until its owner decides. */
  status: 'pending' | 'rejected';
  /** Attempts to send it that did not get an answer. */
  attempts: number;
  /**
   * The latest time (this device's clock) at which the row was seen waiting. A clock that reads
   * earlier than this was set back since.
   */
  seenAt?: number;
  /**
   * The device's clock was seen to change while the set waited: its age cannot be trusted. Never
   * cleared once set. Says nothing of the patient or the readings.
   */
  timeUncertain?: boolean;
  /** AES-GCM nonce of `data`. */
  iv: Uint8Array;
  /** The encrypted content. */
  data: ArrayBuffer;
}

/** Durable storage of the waiting sets. */
export interface OfflineCaptureStore {
  put(item: StoredCapture): Promise<void>;
  /**
   * Replaces a row only if it is still there, in one step: a row deleted meanwhile (a sign-out,
   * its owner, another tab) is never written back. Answers whether it was written. The mark of an
   * uncertain time and the latest time seen never go backwards: what the row holds is kept.
   */
  putIfPresent(item: StoredCapture): Promise<boolean>;
  /**
   * Sets the clock marks of a row that is still there, and nothing else of it, in one step: its
   * status, its attempts and its content stay what they are at that moment. The marks never go
   * backwards. Answers whether the row was there.
   */
  markClock(id: string, marks: ClockMarks): Promise<boolean>;
  delete(id: string): Promise<void>;
  list(): Promise<StoredCapture[]>;
}

const IDB_NAME = 'hms-offline-capture';
const IDB_STORE = 'vitals';
const IDB_VERSION = 1;

/** Oldest first: the order the sets are sent in. */
function oldestFirst(items: StoredCapture[]): StoredCapture[] {
  return items.sort((a, b) => a.capturedAt - b.capturedAt || a.id.localeCompare(b.id));
}

/** What the device noticed of its own clock while a row waited. */
export interface ClockMarks {
  seenAt?: number;
  timeUncertain?: boolean;
}

/** `item`, with the clock marks of the row it replaces carried over when they say more. */
function keepingClockMarks(item: StoredCapture, held: ClockMarks): StoredCapture {
  const seenAt = Math.max(item.seenAt ?? 0, held.seenAt ?? 0);
  return {
    ...item,
    ...(seenAt > 0 ? { seenAt } : {}),
    ...(item.timeUncertain || held.timeUncertain ? { timeUncertain: true } : {}),
  };
}

/** The browser's IndexedDB: survives a reload, a closed tab and a restart. */
export class IndexedDbCaptureStore implements OfflineCaptureStore {
  private db: Promise<IDBDatabase> | null = null;

  private open(): Promise<IDBDatabase> {
    this.db ??= new Promise<IDBDatabase>((resolve, reject) => {
      const request = indexedDB.open(IDB_NAME, IDB_VERSION);
      request.onupgradeneeded = () => {
        if (!request.result.objectStoreNames.contains(IDB_STORE)) {
          request.result.createObjectStore(IDB_STORE, { keyPath: 'id' });
        }
      };
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error ?? new Error('IndexedDB unavailable'));
    });
    // A failed open is tried again by the next call.
    this.db.catch(() => (this.db = null));
    return this.db;
  }

  private async write(change: (store: IDBObjectStore) => void): Promise<void> {
    const db = await this.open();
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(IDB_STORE, 'readwrite');
      change(tx.objectStore(IDB_STORE));
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error ?? new Error('IndexedDB write failed'));
      tx.onabort = () => reject(tx.error ?? new Error('IndexedDB write aborted'));
    });
  }

  put(item: StoredCapture): Promise<void> {
    return this.write((store) => store.put(item));
  }

  async putIfPresent(item: StoredCapture): Promise<boolean> {
    let written = false;
    // One transaction: nothing can delete the row between the read and the write.
    await this.write((store) => {
      const existing = store.get(item.id);
      existing.onsuccess = () => {
        const held = existing.result as StoredCapture | undefined;
        if (held === undefined) return;
        store.put(keepingClockMarks(item, held));
        written = true;
      };
    });
    return written;
  }

  async markClock(id: string, marks: ClockMarks): Promise<boolean> {
    let written = false;
    // One transaction: the row written back is the row as it is now, never an older copy of it.
    await this.write((store) => {
      const existing = store.get(id);
      existing.onsuccess = () => {
        const held = existing.result as StoredCapture | undefined;
        if (held === undefined) return;
        store.put(keepingClockMarks(held, marks));
        written = true;
      };
    });
    return written;
  }

  delete(id: string): Promise<void> {
    return this.write((store) => store.delete(id));
  }

  async list(): Promise<StoredCapture[]> {
    const db = await this.open();
    return new Promise<StoredCapture[]>((resolve, reject) => {
      const request = db.transaction(IDB_STORE, 'readonly').objectStore(IDB_STORE).getAll();
      request.onsuccess = () => resolve(oldestFirst((request.result as StoredCapture[]) ?? []));
      request.onerror = () => reject(request.error ?? new Error('IndexedDB read failed'));
    });
  }
}

/** For the specs, and for a browser without IndexedDB (nothing then survives a reload). */
export class InMemoryCaptureStore implements OfflineCaptureStore {
  private readonly rows = new Map<string, StoredCapture>();

  async put(item: StoredCapture): Promise<void> {
    this.rows.set(item.id, { ...item });
  }

  async putIfPresent(item: StoredCapture): Promise<boolean> {
    const held = this.rows.get(item.id);
    if (!held) return false;
    this.rows.set(item.id, keepingClockMarks(item, held));
    return true;
  }

  async markClock(id: string, marks: ClockMarks): Promise<boolean> {
    const held = this.rows.get(id);
    if (!held) return false;
    this.rows.set(id, keepingClockMarks(held, marks));
    return true;
  }

  async delete(id: string): Promise<void> {
    this.rows.delete(id);
  }

  async list(): Promise<StoredCapture[]> {
    return oldestFirst([...this.rows.values()].map((row) => ({ ...row })));
  }
}

/** Whether what this store keeps survives a reload: offline capture is offered only when it does. */
export const OFFLINE_CAPTURE_DURABLE = new InjectionToken<boolean>('OfflineCaptureDurable', {
  providedIn: 'root',
  factory: () => typeof indexedDB !== 'undefined',
});

export const OFFLINE_CAPTURE_STORE = new InjectionToken<OfflineCaptureStore>(
  'OfflineCaptureStore',
  {
    providedIn: 'root',
    factory: () =>
      typeof indexedDB !== 'undefined' ? new IndexedDbCaptureStore() : new InMemoryCaptureStore(),
  },
);
