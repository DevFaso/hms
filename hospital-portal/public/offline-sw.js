/*
 * e-Keneya offline shell (offline phase 1).
 *
 * What it does, and nothing more:
 *  - a page navigation asks the network first, as before; when the network does not answer, the
 *    last index.html this browser received is served, so the application opens with no connection;
 *  - the build's own files (main-*.js, chunk-*.js, styles-*.css, /media/*) carry a content hash in
 *    their name and never change: once received they are served from this cache;
 *  - the translation files keep the network-first rule nginx gives them (a deploy is seen at
 *    once); the last copy is served only when the network does not answer.
 *
 * What it never touches: anything under /api/ (every read and write of patient data goes to the
 * network exactly as before, and nothing of it is ever stored here), other origins (fonts, the
 * identity provider, monitoring), and every request that is not a GET.
 *
 * Served with `Cache-Control: no-cache` (nginx.conf), so a new version of this file is seen at the
 * browser's next check. Raise VERSION to throw away everything an earlier version stored.
 */
const VERSION = 'v1';
const SHELL_CACHE = `ekeneya-shell-${VERSION}`;
const ASSET_CACHE = `ekeneya-assets-${VERSION}`;
const TEXT_CACHE = `ekeneya-i18n-${VERSION}`;
const KEPT = [SHELL_CACHE, ASSET_CACHE, TEXT_CACHE];
const INDEX = '/index.html';
/** How long a page navigation waits for the network before the stored shell is served. */
const NAVIGATION_WAIT_MS = 6000;
/** Hashed files accumulate deploy after deploy; the oldest go once there are this many. */
const MAX_ASSETS = 700;

const HASHED_ASSET = /^\/(?:(?:main|polyfills|styles|chunk)-[\w-]+\.(?:js|css)|media\/[^?#]+)$/;
const TRANSLATION = /^\/assets\/i18n\/[\w/-]+\.json$/;

/** `shell` (page navigation), `asset`, `text`, or null when the request is left to the browser. */
function routeOf(request) {
  if (request.method !== 'GET') return null;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return null;
  if (url.pathname.startsWith('/api/') || url.pathname.startsWith('/cdn-cgi/')) return null;
  if (url.pathname === '/health' || url.searchParams.has('sw-bypass')) return null;
  if (request.mode === 'navigate') return 'shell';
  if (HASHED_ASSET.test(url.pathname)) return 'asset';
  if (TRANSLATION.test(url.pathname)) return 'text';
  return null;
}

/** A complete answer of this origin: the only kind that is ever stored. */
function storable(response) {
  return !!response && response.status === 200 && response.type === 'basic';
}

/** The build files index.html names (same origin, hashed), so the shell can start with no network. */
function shellFilesOf(html) {
  const files = new Set();
  const attribute = /(?:src|href)="([^"]+)"/g;
  let match;
  while ((match = attribute.exec(html))) {
    const path = '/' + match[1].replace(/^\//, '');
    if (HASHED_ASSET.test(path)) files.add(path);
  }
  return [...files];
}

/** Storing is best-effort: a device with no room left still gets every answer the network gave. */
async function keep(cacheName, key, response) {
  try {
    const cache = await caches.open(cacheName);
    await cache.put(key, response);
  } catch {
    /* No room, or storage is not available: nothing is kept this time. */
  }
}

/** What this cache holds for the request, or undefined when storage does not answer. */
async function kept(cacheName, key, options) {
  try {
    const cache = await caches.open(cacheName);
    return await cache.match(key, options);
  } catch {
    return undefined;
  }
}

/** Fetches and stores one of the application's own files, unless it is already here. */
async function storeFile(path) {
  const hashed = HASHED_ASSET.test(path);
  if (!hashed && !TRANSLATION.test(path)) return;
  if (hashed && (await kept(ASSET_CACHE, path))) return;
  try {
    const file = await fetch(path);
    if (storable(file)) await keep(hashed ? ASSET_CACHE : TEXT_CACHE, path, file);
  } catch {
    /* The network did not answer: the file is stored the next time it is read. */
  }
}

async function storeShell(response) {
  const html = await response.clone().text();
  await keep(SHELL_CACHE, INDEX, response.clone());
  await Promise.all(shellFilesOf(html).map(storeFile));
  try {
    const assets = await caches.open(ASSET_CACHE);
    const keys = await assets.keys();
    await Promise.all(
      keys.slice(0, Math.max(0, keys.length - MAX_ASSETS)).map((k) => assets.delete(k)),
    );
  } catch {
    /* Storage is not available: nothing to trim. */
  }
}

/**
 * The page names what it had already loaded before this worker existed (the first visit: the
 * sign-in page's own chunk, the first-screen translations). They are stored now, so that the very
 * next start works with no network. Only this origin's build files and translations are taken.
 */
const LOADED_MESSAGE = 'offline-shell:loaded';
const MAX_LOADED = 300;
function loadedFilesOf(urls) {
  const files = new Set();
  for (const value of Array.isArray(urls) ? urls.slice(0, MAX_LOADED) : []) {
    let url;
    try {
      url = new URL(String(value), self.location.origin);
    } catch {
      continue;
    }
    if (url.origin !== self.location.origin) continue;
    if (HASHED_ASSET.test(url.pathname) || TRANSLATION.test(url.pathname)) files.add(url.pathname);
  }
  return [...files];
}

function isShell(response) {
  return storable(response) && (response.headers.get('content-type') || '').includes('text/html');
}

async function storedShell() {
  return kept(SHELL_CACHE, INDEX);
}

/** Network first; the stored shell when the network fails or takes too long. */
async function navigate(event) {
  let timer;
  const network = fetch(event.request).then((response) => {
    // Kept alive past the answer: the shell's files are stored for the next start.
    if (isShell(response)) event.waitUntil(storeShell(response.clone()).catch(() => undefined));
    return response;
  });
  // The stored shell may answer first: a later failure of the network is then nobody's to handle.
  network.catch(() => undefined);
  const waited = new Promise((resolve) => {
    timer = setTimeout(() => resolve(null), NAVIGATION_WAIT_MS);
  });
  try {
    const first = await Promise.race([network, waited]);
    if (first) return first;
    // Slow, not down: the stored shell now if there is one, otherwise keep waiting.
    return (await storedShell()) || (await network);
  } catch (error) {
    const stored = await storedShell();
    if (stored) return stored;
    throw error;
  } finally {
    clearTimeout(timer);
  }
}

async function cacheFirst(request) {
  const stored = await kept(ASSET_CACHE, request, { ignoreSearch: true });
  if (stored) return stored;
  const response = await fetch(request);
  if (storable(response)) await keep(ASSET_CACHE, new URL(request.url).pathname, response.clone());
  return response;
}

async function networkFirst(request) {
  const path = new URL(request.url).pathname;
  try {
    const response = await fetch(request);
    if (storable(response)) await keep(TEXT_CACHE, path, response.clone());
    return response;
  } catch (error) {
    const stored = await kept(TEXT_CACHE, path);
    if (stored) return stored;
    throw error;
  }
}

self.addEventListener('install', (event) => {
  // The shell is stored at once, so the very next start works with no network.
  event.waitUntil(
    fetch(INDEX, { cache: 'no-store' })
      .then((response) => (isShell(response) ? storeShell(response) : undefined))
      .catch(() => undefined)
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((names) =>
        Promise.all(
          names
            .filter((name) => name.startsWith('ekeneya-') && !KEPT.includes(name))
            .map((name) => caches.delete(name)),
        ),
      )
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const route = routeOf(event.request);
  if (route === 'shell') event.respondWith(navigate(event));
  else if (route === 'asset') event.respondWith(cacheFirst(event.request));
  else if (route === 'text') event.respondWith(networkFirst(event.request));
});

self.addEventListener('message', (event) => {
  const data = event.data;
  if (!data || data.type !== LOADED_MESSAGE) return;
  event.waitUntil(Promise.all(loadedFilesOf(data.urls).map(storeFile)));
});

// For scripts/offline-sw.test.mjs (a service worker has no module exports).
self.__offlineShell = {
  routeOf,
  shellFilesOf,
  loadedFilesOf,
  storable,
  HASHED_ASSET,
  TRANSLATION,
};
