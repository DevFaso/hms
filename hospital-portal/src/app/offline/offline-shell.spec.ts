import { FIRST_SCREEN_EVENT } from '../core/first-screen';
import {
  OFFLINE_SHELL_LOADED,
  OFFLINE_SHELL_SCRIPT,
  removeOfflineShell,
  startOfflineShell,
} from './offline-shell';

describe('offline shell registration', () => {
  function fakeDocument(registrations: Partial<ServiceWorkerRegistration>[] = []) {
    const doc = document.implementation.createHTMLDocument('t');
    const serviceWorker = {
      register: jasmine.createSpy('register').and.resolveTo({}),
      getRegistrations: jasmine.createSpy('getRegistrations').and.resolveTo(registrations),
    };
    const caches = {
      keys: jasmine.createSpy('keys').and.resolveTo(['ekeneya-shell-v1', 'other-cache']),
      delete: jasmine.createSpy('delete').and.resolveTo(true),
    };
    Object.defineProperty(doc, 'defaultView', { value: { navigator: { serviceWorker }, caches } });
    return { doc, serviceWorker, caches };
  }

  it('registers the worker once the first screen is up, never before', () => {
    const { doc, serviceWorker } = fakeDocument();

    startOfflineShell(true, doc);
    expect(serviceWorker.register).not.toHaveBeenCalled();

    doc.dispatchEvent(new Event(FIRST_SCREEN_EVENT));
    expect(serviceWorker.register).toHaveBeenCalledOnceWith(OFFLINE_SHELL_SCRIPT, { scope: '/' });
  });

  it('names to the new worker what the first visit had loaded before it existed', async () => {
    const { doc, serviceWorker } = fakeDocument();
    const postMessage = jasmine.createSpy('postMessage');
    serviceWorker.register.and.resolveTo({ installing: { postMessage } });
    const view = doc.defaultView as unknown as Record<string, unknown>;
    view['location'] = { origin: 'https://portal.example' };
    view['performance'] = {
      getEntriesByType: () => [
        { name: 'https://portal.example/chunk-LOGIN1.js' },
        { name: 'https://portal.example/assets/i18n/boot/fr.json' },
        { name: 'https://fonts.example/inter.woff2' },
      ],
    };

    startOfflineShell(true, doc);
    doc.dispatchEvent(new Event(FIRST_SCREEN_EVENT));
    await Promise.resolve();
    await Promise.resolve();

    expect(postMessage).toHaveBeenCalledOnceWith({
      type: OFFLINE_SHELL_LOADED,
      urls: [
        'https://portal.example/chunk-LOGIN1.js',
        'https://portal.example/assets/i18n/boot/fr.json',
      ],
    });
  });

  it('removes a worker left by another build, and what it stored, when the build does not want it', async () => {
    const unregister = jasmine.createSpy('unregister').and.resolveTo(true);
    const foreign = jasmine.createSpy('foreign').and.resolveTo(true);
    const { doc, serviceWorker, caches } = fakeDocument([
      { active: { scriptURL: 'https://x/offline-sw.js' } as ServiceWorker, unregister },
      { active: { scriptURL: 'https://x/other-sw.js' } as ServiceWorker, unregister: foreign },
    ]);

    startOfflineShell(false, doc);
    await removeOfflineShell(serviceWorker, caches as unknown as CacheStorage);

    expect(serviceWorker.register).not.toHaveBeenCalled();
    expect(unregister).toHaveBeenCalled();
    expect(foreign).not.toHaveBeenCalled();
    expect(caches.delete).toHaveBeenCalledWith('ekeneya-shell-v1');
    expect(caches.delete).not.toHaveBeenCalledWith('other-cache');
  });

  it('does nothing in a browser without service workers', () => {
    const doc = document.implementation.createHTMLDocument('t');
    Object.defineProperty(doc, 'defaultView', { value: { navigator: {} } });

    expect(() => startOfflineShell(true, doc)).not.toThrow();
  });
});
