import type { Page } from '@playwright/test';
import { test, expect } from './fixtures/test-fixtures';
import { signInAs } from './helpers/role-session';
import { fakeToken } from './helpers/tab-session';
import fr from '../src/assets/i18n/fr.json';

test.use({ storageState: { cookies: [], origins: [] } });

const ID = '00000000-0000-0000-0000-00000000cd12';

/** Visible labels, buttons, titles and links that are empty or show a raw key. */
function wordlessControls(page: Page): Promise<string[]> {
  return page.evaluate(() => {
    const shown = (el: Element) => (el as HTMLElement).getClientRects().length > 0;
    return (
      Array.from(
        document.querySelectorAll('app-root label, app-root button, app-root h1, app-root a'),
      )
        .filter(shown)
        .filter((el) => !el.closest('#boot-screen'))
        // An icon-only control is worded by its aria-label.
        .map((el) => (el.getAttribute('aria-label') ?? el.textContent ?? '').trim())
        .filter((text) => text === '' || /^[A-Z_]+(\.[A-Z0-9_]+)+$/.test(text))
    );
  });
}

test('D1636: production shell paints within three seconds while fonts and bundles are stalled', async ({
  page,
  baseURL,
}, info) => {
  await signInAs(page, 'ROLE_RECEPTIONIST', baseURL!);
  await page.clock.install();
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  await page.route('**/*.js', async (route) => {
    await held;
    await route.continue();
  });
  await page.route('https://fonts.googleapis.com/**', async (route) => {
    await held;
    await route.fulfill({ contentType: 'text/css', body: '' });
  });
  const cdp = await page.context().newCDPSession(page);
  await cdp.send('Network.enable');
  await cdp.send('Network.emulateNetworkConditions', {
    offline: false,
    latency: 400,
    downloadThroughput: 50000,
    uploadThroughput: 50000,
    connectionType: 'cellular3g',
  });
  const started = Date.now();
  try {
    await page.goto('/patients', { waitUntil: 'commit' });
    await expect(page.locator('#boot-screen')).toBeVisible({
      timeout: 3000 - Math.min(2500, Date.now() - started),
    });
    expect(Date.now() - started).toBeLessThan(3000);
    await info.attach('startup-timing', {
      contentType: 'application/json',
      body: JSON.stringify({
        shellVisibleMs: Date.now() - started,
        latencyMs: 400,
        downloadBytesPerSecond: 50000,
        delayedAssets: ['application bundles', 'optional remote font stylesheets'],
      }),
    });
    for (const width of [390, 768, 1024, 1440]) {
      await page.setViewportSize({ width, height: 900 });
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),
      ).toBe(true);
      await page.screenshot({ path: info.outputPath(`boot-${width}.png`) });
    }
    await page.clock.fastForward(21000);
    await expect(page.locator('#boot-retry')).toBeVisible();
    await expect(page.locator('#boot-message')).toContainText('connexion');
  } finally {
    release();
    await cdp.send('Network.emulateNetworkConditions', {
      offline: false,
      latency: 0,
      downloadThroughput: -1,
      uploadThroughput: -1,
    });
    await cdp.detach();
  }
  await expect(page.locator('h1')).toBeVisible();
  await expect(page.locator('#boot-screen')).toHaveCount(0);
});

test('lazy navigation keeps the open page and shows a slow-connection state', async ({
  page,
  baseURL,
}) => {
  await signInAs(page, 'ROLE_RECEPTIONIST', baseURL!);
  await page.clock.install();
  await page.goto('/dashboard');
  await expect(page.locator('#main-content h1').first()).toBeVisible();
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  await page.route('**/*.js', async (route) => {
    await held;
    await route.continue();
  });
  try {
    await page.locator('a[href="/patients"]').first().click();
    const loading = page.getByTestId('route-loading');
    await expect(loading).toBeVisible({ timeout: 3000 });
    await expect(loading).not.toHaveClass(/initial/);
    await expect(page.locator('#main-content h1').first()).toBeVisible();
    await page.clock.fastForward(21000);
    await expect(loading).toContainText('connexion');
  } finally {
    release();
  }
  await expect(page).toHaveURL((url) => url.pathname === '/patients');
  await expect(page.getByTestId('route-loading')).toHaveCount(0);
  await expect(page.locator('#main-content h1').first()).toBeVisible();
});

test('D1636: the sign-in form never shows without its words while the language file is late', async ({
  page,
}) => {
  // r44: on Slow 3G the form appeared at 24 s with no label, no button caption
  // and « · · · » placeholders, because fr.json (180 KB) arrived after it.
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  // Every language file: the sign-in page's boot strings and the whole file (go-live O2).
  await page.route(/\/assets\/i18n\/.*\.json/, async (route) => {
    await held;
    await route.continue();
  });
  const wordless = () => wordlessControls(page);
  try {
    await page.goto('/login', { waitUntil: 'load' });
    // Loading feedback stays up for as long as the words are missing.
    for (let sample = 0; sample < 6; sample++) {
      expect(await wordless(), 'no empty or raw-key label, caption or title').toEqual([]);
      await expect(
        page.locator('#boot-screen, [data-testid="route-loading"]').first(),
      ).toBeVisible();
      await page.waitForTimeout(500);
    }
  } finally {
    release();
  }
  await expect(page.locator('label[for="username"]')).toContainText('Nom d’utilisateur');
  await expect(page.locator('#boot-screen')).toHaveCount(0);
  expect(await wordless()).toEqual([]);
});

test('D4062: the sign-in page is usable from its boot strings; any other page waits for the whole language file', async ({
  page,
}) => {
  // Go-live line O2: the whole file (about 280 kB compressed) no longer stands
  // between a slow phone and the sign-in form.
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  const requested: string[] = [];
  page.on('request', (request) => {
    if (request.url().includes('/assets/i18n/')) requested.push(new URL(request.url()).pathname);
  });
  await page.route(/\/assets\/i18n\/(fr|en|es)\.json/, async (route) => {
    await held;
    await route.continue();
  });
  try {
    await page.goto('/login');
    await expect(page.locator('label[for="username"]')).toContainText('Nom d’utilisateur');
    await expect(page.locator('#username')).toBeEditable();
    await expect(page.locator('#boot-screen')).toHaveCount(0);
    expect(await wordlessControls(page)).toEqual([]);
    // The boot strings once (index.html asks for them early, the application reuses that answer).
    expect(requested.filter((path) => path === '/assets/i18n/boot/fr.json')).toHaveLength(1);

    // A page outside the boot strings stays closed, with loading feedback, never raw keys.
    await page.locator('a[href="/privacy-policy"]').first().click();
    await expect(page.getByTestId('route-loading')).toBeVisible();
    await page.waitForTimeout(1000);
    await expect(page).toHaveURL((url) => url.pathname === '/login');
    await expect(page.locator('#username')).toBeVisible();
    expect(await wordlessControls(page)).toEqual([]);
  } finally {
    release();
  }
  await expect(page).toHaveURL((url) => url.pathname === '/privacy-policy');
  await expect(page.getByTestId('route-loading')).toHaveCount(0);
  await expect(page.locator('h1').first()).toBeVisible();
  expect(await wordlessControls(page)).toEqual([]);
  expect(requested.filter((path) => path === '/assets/i18n/fr.json')).toHaveLength(1);
});

test('D4062: when the whole language file cannot be downloaded after sign-in, a worded retry screen stands in for the page', async ({
  page,
  baseURL,
}) => {
  // Review of #1666: the route used to open anyway and the shell showed raw
  // keys (« SHELL.SIGN_OUT », « NAV.SEARCH_LABEL »): they are not boot strings.
  const origin = new URL(baseURL!).origin;
  await page.route('**/*', (route) =>
    new URL(route.request().url()).origin === origin
      ? route.fallback()
      : route.abort('blockedbyclient'),
  );
  let failing = true;
  let wholeFileRequests = 0;
  await page.route(/\/assets\/i18n\/(fr|en|es)\.json/, (route) => {
    wholeFileRequests++;
    return failing ? route.abort('failed') : route.continue();
  });
  await page.route('**/api/auth/bootstrap-status', (route) =>
    route.fulfill({ json: { allowed: false } }),
  );
  const token = fakeToken(
    { sub: 'accueil', uid: ID, roles: ['ROLE_RECEPTIONIST'], exp: 9999999999 },
    'slow-network-signature',
  );
  await page.route('**/api/auth/login', (route) =>
    route.fulfill({
      json: {
        tokenType: 'Bearer',
        accessToken: token,
        refreshToken: token,
        id: ID,
        username: 'accueil',
        email: 'accueil@example.invalid',
        firstName: 'Awa',
        lastName: 'Accueil',
        roles: ['ROLE_RECEPTIONIST'],
        roleName: 'ROLE_RECEPTIONIST',
        active: true,
      },
    }),
  );
  /** Raw translation keys anywhere on screen, covered page included. */
  const rawKeys = async () =>
    (await page.locator('body').innerText()).match(/\b[A-Z][A-Z0-9_]+(\.[A-Z0-9_]+)+\b/g) ?? [];

  await page.goto('/login');
  await expect(page.locator('label[for="username"]')).toContainText('Nom d’utilisateur');
  await page.locator('#username').fill('accueil');
  await page.locator('#password').fill('not-a-real-password');
  await page.locator('button.btn-login').click();

  // Asked for three times (1 s, then 2 s apart), then the route is refused.
  const retry = page.getByTestId('language-retry');
  await expect(retry).toBeVisible({ timeout: 15000 });
  expect(wholeFileRequests).toBeGreaterThanOrEqual(3);
  await expect(retry.locator('h1')).toHaveText(fr.LOADING_SHELL.LANGUAGE_FAILED_TITLE);
  await expect(retry).toContainText(fr.LOADING_SHELL.LANGUAGE_FAILED_MESSAGE);
  const button = page.getByTestId('language-retry-button');
  await expect(button).toHaveText(fr.LOADING_SHELL.LANGUAGE_RETRY);
  await expect(button).toBeFocused();
  // No page opened on the boot strings alone, and nothing reads as a key.
  await expect(page.locator('app-shell')).toHaveCount(0);
  await expect(page).toHaveURL((url) => url.pathname === '/login');
  expect(await rawKeys()).toEqual([]);
  for (const width of [390, 1280]) {
    await page.setViewportSize({ width, height: 800 });
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
  }

  // Still failing: the screen stays, the page stays closed.
  const before = wholeFileRequests;
  await button.click();
  await expect.poll(() => wholeFileRequests, { timeout: 15000 }).toBeGreaterThanOrEqual(before + 3);
  await expect(button).toHaveText(fr.LOADING_SHELL.LANGUAGE_RETRY);
  await expect(retry).toBeVisible();
  await expect(page.locator('app-shell')).toHaveCount(0);

  // The connection is back: one more try opens the page that was asked for, worded.
  failing = false;
  await button.click();
  await expect(retry).toHaveCount(0);
  await expect(page).toHaveURL((url) => url.pathname !== '/login');
  await expect(page.locator('app-shell')).toBeVisible();
  await expect(page.locator('#main-content h1').first()).toBeVisible();
  expect(await rawKeys()).toEqual([]);
  expect(await wordlessControls(page)).toEqual([]);
});

test('#1668 follow-up: a direct visit whose language files both fail is refused, and the retry screen reads without them', async ({
  page,
  baseURL,
}) => {
  // Opened anywhere but /login, the whole file is the only file. When it failed the
  // language still counted as complete: the shell opened on raw keys. And when the
  // boot file is missing too, the retry screen itself showed « LOADING_SHELL.… ».
  await signInAs(page, 'ROLE_RECEPTIONIST', baseURL!);
  let failing = true;
  await page.route(/\/assets\/i18n\/(boot\/)?(fr|en|es)\.json/, (route) =>
    failing ? route.abort('failed') : route.continue(),
  );
  const rawKeys = async () =>
    (await page.getByTestId('language-retry').innerText()).match(
      /\b[A-Z][A-Z0-9_]+(\.[A-Z0-9_]+)+\b/g,
    ) ?? [];

  await page.goto('/patients');
  const retry = page.getByTestId('language-retry');
  await expect(retry).toBeVisible({ timeout: 45000 });
  await expect(retry.locator('h1')).toHaveText(fr.LOADING_SHELL.LANGUAGE_FAILED_TITLE);
  await expect(retry).toContainText(fr.LOADING_SHELL.LANGUAGE_FAILED_MESSAGE);
  await expect(page.getByTestId('language-retry-button')).toHaveText(
    fr.LOADING_SHELL.LANGUAGE_RETRY,
  );
  await expect(page.locator('app-shell')).toHaveCount(0);
  // With no strings at all, what else is on the page (the connectivity banner) cannot be
  // worded either: the screen covers it and takes it out of reach.
  expect(await rawKeys()).toEqual([]);
  expect(
    await page.evaluate(() =>
      Array.from(document.querySelector('app-root')!.children)
        .filter((el) => el.tagName !== 'APP-LANGUAGE-RETRY')
        .every((el) => el.hasAttribute('inert')),
    ),
  ).toBe(true);

  // The connection is back: the retry opens the page that was asked for.
  failing = false;
  await page.getByTestId('language-retry-button').click();
  await expect(retry).toHaveCount(0);
  await expect(page).toHaveURL((url) => url.pathname === '/patients');
  await expect(page.locator('app-shell')).toBeVisible();
});
