// Go-live line O2 / QA D4062: how long the sign-in page takes on a slow link.
//
// Serves the BUILT portal the way the image's nginx does (gzip level 6, the
// same cache headers), opens /login in a cold Chromium under a throttled
// network and reports, per profile, the median of:
//   - firstFeedbackMs: first contentful paint (the boot screen of index.html);
//   - loginUsableMs:   the user-name field is on screen, enabled, and its
//                      label carries real words (not empty, not a raw key);
//   - the bytes on the wire up to that moment, by kind.
//
//   npm run build            (not a bare `ng build`: the npm hook writes the boot strings)
//   node scripts/measure-first-load.mjs                 # both profiles, 3 runs
//   node scripts/measure-first-load.mjs --runs 5 --profile slow --json out.json
//   node scripts/measure-first-load.mjs --lang en --no-remote-fonts
//
// The throttle is Chromium's own (CDP Network.emulateNetworkConditions): a
// bandwidth cap and a fixed delay per request. It does not model packet loss
// or TCP slow start, so read the numbers as a comparison between two builds
// on the same machine, not as a promise for a given phone.
//
// Google's font hosts are reached for real (throttled like everything else)
// unless --no-remote-fonts is given, which answers them with an empty
// stylesheet: use it offline or when the result must not depend on them.
// The functions handed to Playwright run in the page.
/* global document, window, localStorage, performance, MutationObserver */
import { createServer } from 'node:http';
import { existsSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { extname, resolve, sep } from 'node:path';
import { gzipSync } from 'node:zlib';
import { argv, exit } from 'node:process';
import { fileURLToPath } from 'node:url';

export const PROFILES = {
  // QA r79: 400 kbit/s, 400 ms.
  slow: { label: '400 kbit/s, 400 ms', bytesPerSecond: 50_000, latencyMs: 400 },
  // Chrome DevTools "Fast 3G": 1.6 Mbit/s down, 150 ms.
  '3g-fast': { label: '1.6 Mbit/s, 150 ms', bytesPerSecond: 200_000, latencyMs: 150 },
};

/** Proposed targets (owner to agree), in milliseconds. */
export const TARGETS = {
  slow: { firstFeedbackMs: 3000, loginUsableMs: 10_000 },
  '3g-fast': { firstFeedbackMs: 3000, loginUsableMs: 5000 },
};

const TYPES = {
  '.html': 'text/html',
  '.js': 'text/javascript',
  '.css': 'text/css',
  '.json': 'application/json',
  '.svg': 'image/svg+xml',
  '.woff2': 'font/woff2',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
};
// nginx.conf `gzip_types` (text/html is always compressed by nginx).
const GZIP = new Set(['.html', '.js', '.css', '.json', '.svg']);

/** The Cache-Control nginx.conf sends for a path of the built portal. */
export function cacheControlFor(pathname) {
  if (pathname.startsWith('/assets/i18n/')) return 'no-cache';
  if (pathname === '/offline-sw.js') return 'no-cache';
  if (/^\/favicon\.(ico|svg)$/i.test(pathname)) return 'public, max-age=3600, must-revalidate';
  if (/\.(js|css|png|jpg|jpeg|gif|ico|svg|woff|woff2|ttf|eot)$/i.test(pathname))
    return 'public, immutable';
  return 'no-cache, no-store, must-revalidate';
}

export function median(values) {
  const sorted = [...values].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 ? sorted[mid] : Math.round((sorted[mid - 1] + sorted[mid]) / 2);
}

export function parseArgs(args) {
  const options = { runs: 3, profiles: Object.keys(PROFILES), lang: 'fr', remoteFonts: true };
  for (let i = 0; i < args.length; i++) {
    const arg = args[i];
    if (arg === '--runs') options.runs = Math.max(1, Number.parseInt(args[++i], 10) || 3);
    else if (arg === '--profile') {
      const name = args[++i];
      if (!PROFILES[name]) throw new Error(`Unknown profile "${name}".`);
      options.profiles = [name];
    } else if (arg === '--lang') options.lang = args[++i];
    else if (arg === '--json') options.json = args[++i];
    else if (arg === '--dist') options.dist = args[++i];
    else if (arg === '--no-remote-fonts') options.remoteFonts = false;
    else throw new Error(`Unknown option "${arg}".`);
  }
  return options;
}

function startServer(root) {
  const compressed = new Map();
  const server = createServer((req, res) => {
    const pathname = decodeURIComponent(new URL(req.url, 'http://localhost').pathname);
    if (pathname.startsWith('/api/')) {
      // No backend: the sign-in page only needs its CSRF bootstrap to answer.
      res.writeHead(pathname.endsWith('/auth/csrf-token') ? 204 : 404).end();
      return;
    }
    let file = resolve(root, `.${pathname}`);
    if (!file.startsWith(root + sep) && file !== root) {
      res.writeHead(403).end();
      return;
    }
    const spaFallback = !extname(pathname);
    if (spaFallback) file = resolve(root, 'index.html');
    if (!existsSync(file) || !statSync(file).isFile()) {
      res.writeHead(404).end();
      return;
    }
    const ext = extname(file);
    const headers = {
      'Content-Type': TYPES[ext] || 'application/octet-stream',
      'Cache-Control': cacheControlFor(spaFallback ? '/' : pathname),
    };
    let body = readFileSync(file);
    if (GZIP.has(ext) && /\bgzip\b/.test(req.headers['accept-encoding'] ?? '')) {
      if (!compressed.has(file)) compressed.set(file, gzipSync(body, { level: 6 }));
      body = compressed.get(file);
      headers['Content-Encoding'] = 'gzip';
      headers.Vary = 'Accept-Encoding';
    }
    headers['Content-Length'] = body.length;
    res.writeHead(200, headers).end(body);
  });
  return new Promise((done) => server.listen(0, '127.0.0.1', () => done(server)));
}

function kindOf(url, mimeType) {
  if (/fonts\.(googleapis|gstatic)\.com/.test(url))
    return /\.woff2?(\?|$)/.test(url) || /font/.test(mimeType) ? 'fontFiles' : 'fontCss';
  if (/\/assets\/i18n\//.test(url)) return 'translations';
  if (/\.js(\?|$)/.test(url)) return 'script';
  if (/\.css(\?|$)/.test(url)) return 'style';
  if (/html/.test(mimeType)) return 'document';
  return 'other';
}

async function measureOnce(browser, origin, profile, options) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } });
  const page = await context.newPage();
  await context.addInitScript((lang) => {
    try {
      if (lang !== 'fr') localStorage.setItem('lang', lang);
    } catch {
      /* storage refused: the default language is measured */
    }
    const usable = () => {
      const field = document.querySelector('#username');
      const label = document.querySelector('label[for="username"]');
      const text = (label?.textContent ?? '').trim();
      return (
        !!field &&
        !field.disabled &&
        field.getClientRects().length > 0 &&
        text !== '' &&
        !/^[A-Z_]+(\.[A-Z0-9_]+)+$/.test(text) &&
        !document.querySelector('#boot-screen')
      );
    };
    const check = () => {
      if (window.__loginUsableMs === undefined && usable()) {
        window.__loginUsableMs = Math.round(performance.now());
        observer.disconnect();
      }
    };
    const observer = new MutationObserver(check);
    observer.observe(document, { childList: true, subtree: true, characterData: true });
  }, options.lang);
  if (!options.remoteFonts) {
    await page.route(/https:\/\/fonts\.(googleapis|gstatic)\.com\//, (route) =>
      route.fulfill({ contentType: 'text/css', body: '' }),
    );
  }
  // Nothing but the local server and the font hosts is reached: a production
  // build would otherwise send its monitoring data to the real collector.
  await page.route(
    (url) =>
      url.hostname !== '127.0.0.1' && !/^fonts\.(googleapis|gstatic)\.com$/.test(url.hostname),
    (route) => route.abort(),
  );
  const cdp = await context.newCDPSession(page);
  await cdp.send('Network.enable');
  await cdp.send('Network.emulateNetworkConditions', {
    offline: false,
    latency: profile.latencyMs,
    downloadThroughput: profile.bytesPerSecond,
    uploadThroughput: profile.bytesPerSecond,
  });
  const requests = new Map();
  cdp.on('Network.responseReceived', ({ requestId, response }) =>
    requests.set(requestId, { url: response.url, mimeType: response.mimeType, bytes: 0 }),
  );
  cdp.on('Network.loadingFinished', ({ requestId, encodedDataLength }) => {
    const entry = requests.get(requestId);
    if (entry) {
      entry.bytes = encodedDataLength;
      entry.finishedAt = Date.now();
    }
  });
  try {
    await page.goto(`${origin}/login`, { waitUntil: 'commit', timeout: 120_000 });
    await page.waitForFunction(() => window.__loginUsableMs !== undefined, null, {
      timeout: 120_000,
      polling: 100,
    });
    const usableWallClock = Date.now();
    const timing = await page.evaluate(() => ({
      firstFeedbackMs: Math.round(
        performance.getEntriesByType('paint').find((p) => p.name === 'first-contentful-paint')
          ?.startTime ?? -1,
      ),
      loginUsableMs: window.__loginUsableMs,
    }));
    const bytes = {};
    const files = [];
    for (const entry of requests.values()) {
      if (!entry.finishedAt || entry.finishedAt > usableWallClock) continue;
      const kind = kindOf(entry.url, entry.mimeType);
      bytes[kind] = (bytes[kind] ?? 0) + entry.bytes;
      files.push({ kind, bytes: entry.bytes, url: entry.url.replace(origin, '') });
    }
    bytes.total = Object.values(bytes).reduce((sum, value) => sum + value, 0);
    return { ...timing, bytes, files };
  } finally {
    await context.close();
  }
}

export async function measure(options) {
  const root = resolve(options.dist ?? 'dist/hospital-portal/browser');
  if (!existsSync(resolve(root, 'index.html')))
    throw new Error(`No built portal in ${root}: run "npm run build".`);
  const { chromium } = await import('@playwright/test');
  const server = await startServer(root);
  const origin = `http://127.0.0.1:${server.address().port}`;
  const browser = await chromium.launch({
    headless: true,
    ...(process.env.PLAYWRIGHT_CHROME_PATH
      ? { executablePath: process.env.PLAYWRIGHT_CHROME_PATH }
      : {}),
  });
  const results = {};
  try {
    for (const name of options.profiles) {
      const runs = [];
      for (let run = 0; run < options.runs; run++)
        runs.push(await measureOnce(browser, origin, PROFILES[name], options));
      results[name] = {
        profile: PROFILES[name],
        targets: TARGETS[name],
        firstFeedbackMs: median(runs.map((r) => r.firstFeedbackMs)),
        loginUsableMs: median(runs.map((r) => r.loginUsableMs)),
        bytesToUsable: runs[0].bytes,
        files: runs[0].files,
        runs: runs.map(({ firstFeedbackMs, loginUsableMs }) => ({
          firstFeedbackMs,
          loginUsableMs,
        })),
      };
    }
  } finally {
    await browser.close();
    server.close();
  }
  return results;
}

function report(results, options) {
  for (const [name, result] of Object.entries(results)) {
    const verdict = (value, target) =>
      `${value} ms (target ${target} ms: ${value <= target ? 'met' : 'MISSED'})`;
    console.log(
      `\n${name} (${result.profile.label}), ${options.runs} cold run(s), language ${options.lang}`,
    );
    console.log(
      `  first feedback : ${verdict(result.firstFeedbackMs, result.targets.firstFeedbackMs)}`,
    );
    console.log(
      `  sign-in usable : ${verdict(result.loginUsableMs, result.targets.loginUsableMs)}`,
    );
    console.log(
      `  bytes on the wire before the form is usable: ${JSON.stringify(result.bytesToUsable)}`,
    );
    for (const file of result.files)
      console.log(`    ${String(file.bytes).padStart(8)}  ${file.kind.padEnd(12)} ${file.url}`);
  }
}

if (argv[1] && resolve(argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const options = parseArgs(argv.slice(2));
    const results = await measure(options);
    report(results, options);
    if (options.json) writeFileSync(options.json, `${JSON.stringify(results, null, 2)}\n`);
  } catch (error) {
    console.error(error.message);
    exit(1);
  }
}
