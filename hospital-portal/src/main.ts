import { provideZoneChangeDetection } from '@angular/core';
import { bootstrapApplication } from '@angular/platform-browser';
import { AppComponent } from './app/app.component';
import { appConfig } from './app/app.config';
import { environment } from './environments/environment';
import { sanitizeTelemetryItem } from './app/shared/telemetry/telemetry-sanitizer';
import { FIRST_SCREEN_EVENT } from './app/core/first-screen';
import { openedOnSignInPage } from './app/shared/i18n/boot-first-translate-loader';

/** The monitoring SDK starts at the first screen, and no later than this after the page opened. */
const FARO_LATEST_START_MS = 15_000;
/** Errors raised before the SDK is there, kept for it: the first few say what went wrong. */
const EARLY_ERRORS_KEPT = 20;

/**
 * Detects an environment/host mismatch and returns the effective env name.
 *
 * The Railway frontend services build with `--configuration=$BUILD_CONFIG`. If that
 * variable is missing on a per-env service, the image silently ships
 * `environment.prod.ts` — which points Faro at the prod RUM collector and tags every
 * event as `production`. The prod Faro app's allowed-origin list does not include
 * `dev.e-keneya.com`, so the browser then sees a CORS preflight failure on
 * every event, which surfaces as red noise in DevTools.
 *
 * Rather than ship telemetry to the wrong app and pollute prod dashboards with dev
 * traffic, we refuse to initialise Faro when the configured environment doesn't match
 * the hostname we're served from.
 */
function resolveFaroEnvironment(): { url: string; envName: string } | null {
  const configuredUrl = environment.faroCollectorUrl;
  if (!configuredUrl) return null;

  const host = typeof globalThis !== 'undefined' ? (globalThis.location?.hostname ?? '') : '';
  const inferred = inferEnvFromHost(host);

  if (inferred && inferred !== environment.name) {
    // Build/host mismatch — the bundle was built for `environment.name` but is being
    // served from a host that looks like `inferred`. Skip Faro entirely; logging it to
    // the console gives operators a quick signal without breaking the page.
    console.warn(
      `[faro] Disabled: built for "${environment.name}" but served from "${host}" (looks like "${inferred}"). ` +
        `Set BUILD_CONFIG=${inferred} on the Railway frontend service for this environment.`,
    );
    return null;
  }

  return { url: configuredUrl, envName: environment.name };
}

function inferEnvFromHost(host: string): 'dev' | 'production' | null {
  if (!host) return null;
  if (host.includes('.dev.') || host.startsWith('dev.')) return 'dev';
  if (host === 'localhost' || host === '127.0.0.1') return null; // local builds are always fine
  return 'production';
}

const faro = resolveFaroEnvironment();
if (faro) {
  // Go-live line O2 / QA D4062: the monitoring SDK (about 70 kB compressed)
  // was downloaded while the sign-in page was still waiting for its own code:
  // 1.4 s of a 400 kbit/s link. It now starts once the first screen is up
  // (core/first-screen.ts), or after FARO_LATEST_START_MS when no screen came.
  // Errors raised before that are kept and handed to it, so none is lost; its
  // page-load measurements come from the browser's buffered entries.
  const early: unknown[] = [];
  const keep = (reason: unknown) => {
    if (early.length < EARLY_ERRORS_KEPT) early.push(reason);
  };
  const keepError = (event: ErrorEvent) => keep(event.error ?? event.message);
  const keepRejection = (event: PromiseRejectionEvent) => keep(event.reason);
  const stopKeeping = () => {
    globalThis.removeEventListener('error', keepError);
    globalThis.removeEventListener('unhandledrejection', keepRejection);
  };
  globalThis.addEventListener('error', keepError);
  globalThis.addEventListener('unhandledrejection', keepRejection);
  let started = false;
  const startFaro = () => {
    if (started) return;
    started = true;
    // Initialize Grafana Faro for real user monitoring (RUM).
    Promise.all([import('@grafana/faro-web-sdk'), import('@grafana/faro-web-tracing')])
      .then(([{ getWebInstrumentations, initializeFaro }, { TracingInstrumentation }]) => {
        const instance = initializeFaro({
          url: faro.url,
          app: {
            name: 'HMS',
            version: '1.0.0',
            environment: faro.envName,
          },
          instrumentations: [...getWebInstrumentations(), new TracingInstrumentation()],
          // Every item leaves the browser scrubbed: URLs without their query string and with
          // their ids replaced, no request or response header or body (telemetry-sanitizer.ts).
          beforeSend: (item) => sanitizeTelemetryItem(item),
        });
        stopKeeping();
        for (const reason of early.splice(0))
          instance.api.pushError(reason instanceof Error ? reason : new Error(String(reason)));
      })
      .catch(() => {
        // Monitoring is optional: the portal works without it.
        stopKeeping();
        early.length = 0;
      });
  };
  document.addEventListener(FIRST_SCREEN_EVENT, startFaro, { once: true });
  setTimeout(startFaro, FARO_LATEST_START_MS);
}

// Go-live line O2 / QA D4062: on the sign-in page, its code is asked for now,
// alongside the language file and the start-up checks, not after them. The
// route's own import() then finds it already loaded.
if (openedOnSignInPage(globalThis.location?.pathname ?? '')) {
  import('./app/login/login').catch(() => {
    /* the router asks again and reports a failed load (ChunkRecoveryService) */
  });
}

bootstrapApplication(AppComponent, {
  ...appConfig,
  providers: [provideZoneChangeDetection(), ...appConfig.providers],
}).catch((err) => console.error(err));
