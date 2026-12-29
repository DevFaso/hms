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
    () =>
      void workers
        .register(OFFLINE_SHELL_SCRIPT, { scope: '/' })
        .then((registration) => tellWhatIsLoaded(registration, doc.defaultView))
        .catch(() => undefined),
    { once: true },
  );
}

/** The message the worker stores the named files on (public/offline-sw.js). */
export const OFFLINE_SHELL_LOADED = 'offline-shell:loaded';

/**
 * The first visit loaded its files before the worker existed, so the worker never saw them (the
 * sign-in page's own chunk, the first-screen translations). The page names them; the worker keeps
 * its own rule of what may be stored. Without this, the first start with no network had no page.
 */
function tellWhatIsLoaded(
  registration: Partial<ServiceWorkerRegistration> | undefined,
  view: (Window & typeof globalThis) | null | undefined,
): void {
  const worker = registration?.installing ?? registration?.waiting ?? registration?.active;
  const entries = view?.performance?.getEntriesByType?.('resource') ?? [];
  const origin = view?.location?.origin;
  const urls = entries
    .map((entry) => entry.name)
    .filter((name) => !origin || name.startsWith(origin));
  if (worker && urls.length > 0) worker.postMessage({ type: OFFLINE_SHELL_LOADED, urls });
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
