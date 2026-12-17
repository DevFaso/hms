import { defineConfig, devices, type Project } from '@playwright/test';
import base from './playwright.production.config';
import mainJourney from './playwright.main-journey.config';

/**
 * The mocked main-journey, form and accessibility suites in Chromium, Firefox
 * and WebKit, one project per engine and width, against the production bundle.
 *
 *   XB_SCOPE     smoke (default): the main forms and keyboard journeys, for PRs
 *                full: every routed page, the WCAG scope and both form suites
 *   XB_BROWSERS  comma list of chromium, firefox, webkit (default: all three)
 *   XB_WIDTHS    comma list of viewport widths (default: 360,390,768,1440)
 *
 * A test that loops over widths runs, in each project, at that project's width
 * only (helpers/suite-widths.ts); a test with no width of its own runs at it.
 */
const BROWSERS = {
  chromium: devices['Desktop Chrome'],
  firefox: devices['Desktop Firefox'],
  webkit: devices['Desktop Safari'],
} as const;
type Browser = keyof typeof BROWSERS;

function list(name: string, fallback: string): string[] {
  return (process.env[name] || fallback)
    .split(',')
    .map((part) => part.trim())
    .filter(Boolean);
}

const browsers = list('XB_BROWSERS', 'chromium,firefox,webkit');
for (const name of browsers)
  if (!(name in BROWSERS)) throw new Error(`XB_BROWSERS: unknown browser ${name}`);
const widths = list('XB_WIDTHS', '360,390,768,1440').map(Number);
if (widths.some((width) => !Number.isInteger(width) || width < 320))
  throw new Error(`XB_WIDTHS must list whole pixel widths: ${process.env['XB_WIDTHS']}`);
// Width-looping suites read this at load time (helpers/suite-widths.ts).
process.env['E2E_WIDTHS'] = widths.join(',');

const full = process.env['XB_SCOPE'] === 'full';
const SMOKE =
  /main form refusal|public account form|patient registration|checkout:|dispensing:|automatic admissions|cannot read as a number/;

const chromePath = process.env['PLAYWRIGHT_CHROME_PATH'];

const projects: Project[] = browsers.flatMap((browser) =>
  widths.map((width) => ({
    name: `${browser}-${width}`,
    metadata: { width },
    // Titles that name another width belong to that width's project.
    grepInvert: new RegExp(` at (?!${width}px)\\d+px`),
    use: {
      ...BROWSERS[browser as Browser],
      viewport: { width, height: 900 },
      ...(browser === 'chromium' && chromePath
        ? { launchOptions: { executablePath: chromePath } }
        : {}),
    },
  })),
);

export default defineConfig({
  ...base,
  use: { ...base.use, launchOptions: undefined },
  testMatch: full
    ? [
        'a11y.spec.ts',
        'wcag-scope.spec.ts',
        'form-display.spec.ts',
        'clinical-form-display.spec.ts',
        'number-entry.spec.ts',
      ]
    : ['a11y.spec.ts', 'form-display.spec.ts', 'number-entry.spec.ts'],
  grep: full ? undefined : SMOKE,
  timeout: mainJourney.timeout,
  retries: process.env['CI'] ? 1 : 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  projects,
});
