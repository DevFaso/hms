import { defineConfig } from '@playwright/test';

// Shared production-SPA server only. Network throttling belongs to individual tests.
export default defineConfig({
  testDir: './e2e',
  workers: 1,
  timeout: 60000,
  use: {
    baseURL: 'http://127.0.0.1:4281',
    headless: true,
    // These suites answer the API themselves (page.route). A request that passes a service worker
    // is not seen by page.route in every engine (WebKit loses it), so the offline shell is kept
    // out of them; scripts/offline-sw.test.mjs and the offline specs cover the worker itself.
    serviceWorkers: 'block',
    ...(process.env.PLAYWRIGHT_CHROME_PATH
      ? { launchOptions: { executablePath: process.env.PLAYWRIGHT_CHROME_PATH } }
      : {}),
  },
  reporter: [['list'], ['html', { open: 'never' }]],
  webServer: {
    command:
      process.env.PLAYWRIGHT_PREBUILT === '1'
        ? 'node scripts/serve-built-portal.mjs'
        : 'npm run build && node scripts/serve-built-portal.mjs',
    url: 'http://127.0.0.1:4281',
    reuseExistingServer: false,
    timeout: 240000,
  },
});
