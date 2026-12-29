import { DOCUMENT } from '@angular/common';
import { inject } from '@angular/core';

import { environment } from '../../environments/environment';
import { FIRST_SCREEN_EVENT } from '../core/first-screen';

/** The worker's file, at the root so that it covers every route (nginx serves it `no-cache`). */
export const OFFLINE_SHELL_SCRIPT = '/offline-sw.js';

type WorkerHost = Pick<ServiceWorkerContainer, 'register' | 'getRegistrations'>;

/**
 * Offline phase 1: registers the service worker that lets the application open with no network
 * (public/offline-sw.js), once the first screen is up so it never competes with it for a slow
 * link. Where the build does not want it (`environment.offlineShell` false: `ng serve`), a worker
 * left by another build of this origin is removed, with what it stored: the switch works both ways.
 */
export function startOfflineShell(
  enabled: boolean = environment.offlineShell,
  doc: Document = inject(DOCUMENT),
): void {
  const workers: WorkerHost | undefined = doc.defaultView?.navigator?.serviceWorker;
  if (!workers) return;
  if (!enabled) {
    void removeOfflineShell(workers, doc.defaultView?.caches);
    return;
  }
  doc.addEventListener(
    FIRST_SCREEN_EVENT,
    () => void workers.register(OFFLINE_SHELL_SCRIPT, { scope: '/' }).catch(() => undefined),
    { once: true },
  );
}

/** Unregisters this origin's offline shell and deletes its caches. */
export async function removeOfflineShell(
  workers: WorkerHost,
  storage: CacheStorage | undefined,
): Promise<void> {
  try {
    const registrations = await workers.getRegistrations();
    const ours = registrations.filter((r) =>
      [r.active, r.waiting, r.installing].some((w) => w?.scriptURL.endsWith(OFFLINE_SHELL_SCRIPT)),
    );
    await Promise.all(ours.map((r) => r.unregister()));
    if (!storage) return;
    const names = await storage.keys();
    await Promise.all(names.filter((n) => n.startsWith('ekeneya-')).map((n) => storage.delete(n)));
  } catch {
    /* Nothing to remove, or storage is not available. */
  }
}
