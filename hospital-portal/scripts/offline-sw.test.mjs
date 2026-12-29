// Offline phase 1: the service worker that lets the application open with no
// network (public/offline-sw.js), and the nginx rule that keeps it up to date.
//
// The worker may store exactly three kinds of answer: the application's own
// page, the build's content-hashed files and the translation files. Anything
// under /api/ (every read and write of patient data) must never reach it: this
// test fails for a route that starts handling one.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { clearTimeout, setTimeout } from 'node:timers';
import vm from 'node:vm';

import { cacheControlFor } from './measure-first-load.mjs';

const ORIGIN = 'https://portal.example';
const source = readFileSync('public/offline-sw.js', 'utf8');

/** Loads the worker with a recording `self`, as a browser would on install. */
function loadWorker({
  network = () => Promise.reject(new TypeError('offline')),
  stored = {},
  fullStorage = false,
} = {}) {
  const listeners = {};
  const cachesByName = new Map(
    Object.entries(stored).map(([n, e]) => [n, new Map(Object.entries(e))]),
  );
  const open = async (name) => {
    if (!cachesByName.has(name)) cachesByName.set(name, new Map());
    const entries = cachesByName.get(name);
    return {
      match: async (key) => entries.get(typeof key === 'string' ? key : new URL(key.url).pathname),
      put: async (key, value) => {
        if (fullStorage) throw new Error('QuotaExceededError');
        entries.set(typeof key === 'string' ? key : new URL(key.url).pathname, value);
      },
      keys: async () => [...entries.keys()],
      delete: async (key) => entries.delete(key),
    };
  };
  const self = {
    location: { origin: ORIGIN },
    addEventListener: (type, listener) => (listeners[type] = listener),
    skipWaiting: async () => undefined,
    clients: { claim: async () => undefined },
  };
  const context = vm.createContext({
    self,
    URL,
    Promise,
    Set,
    setTimeout,
    clearTimeout,
    caches: {
      open,
      keys: async () => [...cachesByName.keys()],
      delete: async (n) => cachesByName.delete(n),
    },
    fetch: (request, init) => network(request, init),
  });
  vm.runInContext(source, context);
  return { listeners, api: self.__offlineShell, cachesByName };
}

const request = (path, { method = 'GET', mode = 'cors' } = {}) => ({
  method,
  mode,
  url: path.startsWith('http') ? path : ORIGIN + path,
});

const html = (body) => ({
  status: 200,
  type: 'basic',
  headers: { get: () => 'text/html' },
  clone() {
    return this;
  },
  text: async () => body,
});

test('patient data never reaches the worker: /api/ is left to the browser, whatever the method', () => {
  const { api } = loadWorker();
  for (const path of [
    '/api/patients/1',
    '/api/nurse/vitals/due',
    '/api/auth/token/refresh',
    '/api/uploads/photo.jpg',
    '/api/ws-chat/info',
  ]) {
    assert.equal(api.routeOf(request(path)), null, path);
    assert.equal(api.routeOf(request(path, { mode: 'navigate' })), null, path);
  }
  assert.equal(api.routeOf(request('/main-ABC123.js', { method: 'POST' })), null);
  assert.equal(api.routeOf(request('/health')), null);
});

test('other origins (fonts, the identity provider, monitoring) are left to the browser', () => {
  const { api } = loadWorker();
  assert.equal(api.routeOf(request('https://fonts.googleapis.com/css2?family=Inter')), null);
  assert.equal(
    api.routeOf(request('https://keycloak.example/realms/hms', { mode: 'navigate' })),
    null,
  );
});

test('only the page, the hashed build files and the translations are handled', () => {
  const { api } = loadWorker();
  assert.equal(api.routeOf(request('/nurse-station', { mode: 'navigate' })), 'shell');
  assert.equal(api.routeOf(request('/', { mode: 'navigate' })), 'shell');
  assert.equal(api.routeOf(request('/main-QETTMGEE.js')), 'asset');
  assert.equal(api.routeOf(request('/chunk--elvUHzl.js')), 'asset');
  assert.equal(api.routeOf(request('/chunk-Ca6yKLl2.js')), 'asset');
  assert.equal(api.routeOf(request('/styles-ADFTURDV.css')), 'asset');
  assert.equal(api.routeOf(request('/polyfills-TU3PBRBO.js')), 'asset');
  assert.equal(api.routeOf(request('/media/inter-latin.woff2')), 'asset');
  assert.equal(api.routeOf(request('/assets/i18n/fr.json')), 'text');
  assert.equal(api.routeOf(request('/assets/i18n/boot/fr.json')), 'text');
  // Stable names that are not content-hashed are never served from a cache.
  assert.equal(api.routeOf(request('/favicon.svg?v=2')), null);
  assert.equal(api.routeOf(request('/offline-sw.js')), null);
  assert.equal(api.routeOf(request('/index.html')), null);
  assert.equal(api.routeOf(request('/main.js')), null);
});

test('the build files named by index.html are the ones stored with it', () => {
  const { api } = loadWorker();
  const files = api.shellFilesOf(
    '<link rel="stylesheet" href="styles-ADFTURDV.css"><script src="polyfills-TU3PBRBO.js" type="module"></script>' +
      '<script src="main-QETTMGEE.js" type="module"></script><link rel="modulepreload" href="chunk-AB12cd_-.js">' +
      '<link rel="icon" href="favicon.svg?v=2"><script src="/cdn-cgi/challenge-platform/scripts/jsd/main.js"></script>' +
      '<link href="https://fonts.googleapis.com/css2?family=Inter" rel="stylesheet">',
  );
  // (Array.from: the worker runs in its own realm.)
  assert.deepEqual(Array.from(files).sort(), [
    '/chunk-AB12cd_-.js',
    '/main-QETTMGEE.js',
    '/polyfills-TU3PBRBO.js',
    '/styles-ADFTURDV.css',
  ]);
});

test('an error page, a redirect or another origin’s answer is never stored', () => {
  const { api } = loadWorker();
  assert.equal(api.storable({ status: 200, type: 'basic' }), true);
  assert.equal(api.storable({ status: 404, type: 'basic' }), false);
  assert.equal(api.storable({ status: 0, type: 'opaqueredirect' }), false);
  assert.equal(api.storable({ status: 200, type: 'cors' }), false);
  assert.equal(api.storable(null), false);
});

/** Runs the fetch listener and returns what it answered with (undefined: left to the browser). */
async function answer(worker, req) {
  let answered;
  const pending = [];
  worker.listeners.fetch({
    request: req,
    respondWith: (promise) => (answered = promise),
    waitUntil: (promise) => pending.push(promise),
  });
  const response = answered === undefined ? undefined : await answered;
  await Promise.all(pending);
  return response;
}

test('with no network a page navigation gets the stored application page', async () => {
  const page = html('<script src="main-A1.js"></script>');
  const worker = loadWorker({ stored: { 'ekeneya-shell-v1': { '/index.html': page } } });

  assert.equal(await answer(worker, request('/nurse-station', { mode: 'navigate' })), page);
});

test('with the network a page navigation gets the network’s page, and it is stored for later', async () => {
  const fresh = html('<script src="main-B2.js"></script>');
  const old = html('<script src="main-A1.js"></script>');
  const script = {
    status: 200,
    type: 'basic',
    clone() {
      return this;
    },
  };
  const worker = loadWorker({
    stored: { 'ekeneya-shell-v1': { '/index.html': old } },
    network: async (req) => (typeof req === 'string' ? script : fresh),
  });

  assert.equal(await answer(worker, request('/login', { mode: 'navigate' })), fresh);
  assert.equal(worker.cachesByName.get('ekeneya-shell-v1').get('/index.html'), fresh);
  assert.equal(worker.cachesByName.get('ekeneya-assets-v1').get('/main-B2.js'), script);
});

test('with no network and nothing stored the navigation fails as it would without the worker', async () => {
  const worker = loadWorker();
  await assert.rejects(answer(worker, request('/login', { mode: 'navigate' })));
});

test('a hashed file is fetched once and then served from the device', async () => {
  let calls = 0;
  const file = {
    status: 200,
    type: 'basic',
    clone() {
      return this;
    },
  };
  const worker = loadWorker({ network: async () => (calls++, file) });

  assert.equal(await answer(worker, request('/chunk-Ca6yKLl2.js')), file);
  assert.equal(await answer(worker, request('/chunk-Ca6yKLl2.js')), file);
  assert.equal(calls, 1);
});

test('a translation file always asks the network first, and the stored copy only stands in', async () => {
  let online = true;
  let version = 1;
  const worker = loadWorker({
    network: async () => {
      if (!online) throw new TypeError('offline');
      return {
        status: 200,
        type: 'basic',
        version: version++,
        clone() {
          return this;
        },
      };
    },
  });

  assert.equal((await answer(worker, request('/assets/i18n/fr.json'))).version, 1);
  assert.equal((await answer(worker, request('/assets/i18n/fr.json'))).version, 2);
  online = false;
  assert.equal((await answer(worker, request('/assets/i18n/fr.json'))).version, 2);
});

test('an API request is not answered by the worker at all', async () => {
  const worker = loadWorker();
  assert.equal(await answer(worker, request('/api/patients/1')), undefined);
});

test('activation removes what an earlier version stored, and nothing that is not its own', async () => {
  const worker = loadWorker({
    stored: { 'ekeneya-shell-v0': {}, 'ekeneya-shell-v1': {}, 'someone-else': {} },
  });
  let done;
  worker.listeners.activate({ waitUntil: (promise) => (done = promise) });
  await done;

  assert.deepEqual([...worker.cachesByName.keys()].sort(), ['ekeneya-shell-v1', 'someone-else']);
});

test('nginx never serves the worker as an immutable file', () => {
  const nginx = readFileSync('nginx.conf', 'utf8').replace(/#.*$/gm, '');
  const block = nginx.match(/location\s+=\s+\/offline-sw\.js\s*\{([^}]*)\}/);
  assert.ok(
    block,
    'nginx.conf must declare `location = /offline-sw.js` (an exact match beats the hashed-asset regex)',
  );
  assert.match(block[1], /add_header\s+Cache-Control\s+"no-cache"/);
  assert.doesNotMatch(block[1], /immutable|expires/);
  // The measurement script mirrors nginx.
  assert.equal(cacheControlFor('/offline-sw.js'), 'no-cache');
});

const file = (body = 'x') => ({
  status: 200,
  type: 'basic',
  body,
  headers: { get: () => 'text/javascript' },
  clone() {
    return this;
  },
});

test('a device with no room left still gets every file the network gave (review F4)', async () => {
  const script = file('main');
  const words = file('fr');
  const page = html('<script src="main-A1.js"></script>');
  const worker = loadWorker({
    fullStorage: true,
    network: async (req) => {
      const path = typeof req === 'string' ? req : new URL(req.url).pathname;
      if (path === '/main-A1.js') return script;
      if (path === '/assets/i18n/fr.json') return words;
      return page;
    },
  });

  assert.equal(await answer(worker, request('/main-A1.js')), script);
  assert.equal(await answer(worker, request('/assets/i18n/fr.json')), words);
  assert.equal(await answer(worker, request('/login', { mode: 'navigate' })), page);
  // And the install does not fail on it either.
  let installed;
  worker.listeners.install({ waitUntil: (promise) => (installed = promise) });
  await installed;
});

test('the files the first visit had loaded are stored when the page names them (review F5)', async () => {
  const asked = [];
  const worker = loadWorker({
    network: async (req) => {
      asked.push(typeof req === 'string' ? req : new URL(req.url).pathname);
      return file();
    },
  });
  let stored;
  worker.listeners.message({
    data: {
      type: 'offline-shell:loaded',
      urls: [
        ORIGIN + '/chunk-LOGIN1.js',
        ORIGIN + '/chunk-LOGIN1.js',
        ORIGIN + '/assets/i18n/boot/fr.json',
        ORIGIN + '/assets/i18n/fr.json',
        ORIGIN + '/api/auth/me',
        ORIGIN + '/favicon.svg',
        'https://fonts.example/inter.woff2',
        'not a url at all://',
      ],
    },
    waitUntil: (promise) => (stored = promise),
  });
  await stored;

  assert.deepEqual(asked.sort(), [
    '/assets/i18n/boot/fr.json',
    '/assets/i18n/fr.json',
    '/chunk-LOGIN1.js',
  ]);
  assert.deepEqual([...worker.cachesByName.get('ekeneya-assets-v1').keys()], ['/chunk-LOGIN1.js']);
  assert.deepEqual([...worker.cachesByName.get('ekeneya-i18n-v1').keys()].sort(), [
    '/assets/i18n/boot/fr.json',
    '/assets/i18n/fr.json',
  ]);

  // With no network, the sign-in page's chunk and its words are now answered from the device.
  const offline = loadWorker({
    stored: {
      'ekeneya-assets-v1': { '/chunk-LOGIN1.js': 'chunk' },
      'ekeneya-i18n-v1': { '/assets/i18n/boot/fr.json': 'words' },
    },
  });
  assert.equal(await answer(offline, request('/chunk-LOGIN1.js')), 'chunk');
  assert.equal(await answer(offline, request('/assets/i18n/boot/fr.json')), 'words');
});

test('a message that is not the page’s list stores nothing', async () => {
  const worker = loadWorker({ network: async () => file() });
  let waited = false;
  worker.listeners.message({
    data: { type: 'other', urls: [ORIGIN + '/chunk-A.js'] },
    waitUntil: () => (waited = true),
  });
  worker.listeners.message({ data: null, waitUntil: () => (waited = true) });
  assert.equal(waited, false);
  assert.deepEqual(Array.from(worker.api.loadedFilesOf('nope')), []);
});
