import { ChunkRecoveryService } from './core/chunk-recovery.service';
import { installDecimalCommaSupport } from './shared/decimal-comma';
import { installNumberEntryCheck } from './shared/forms/number-entry';
import { installFocusRescue } from './shared/a11y/focus-rescue';
import { installDesignConventions } from './shared/a11y/design-conventions';
import {
  installServerFieldMarks,
  serverFieldErrorsInterceptor,
} from './shared/forms/server-field-errors';
import { ApplicationConfig, LOCALE_ID, provideAppInitializer, inject } from '@angular/core';
import { DOCUMENT, registerLocaleData } from '@angular/common';
import localeFr from '@angular/common/locales/fr';
import localeEs from '@angular/common/locales/es';
import {
  provideRouter,
  withNavigationErrorHandler,
  NavigationError,
  type Routes,
} from '@angular/router';
import { provideHttpClient, withInterceptors, withXhr } from '@angular/common/http';
import {
  TranslateLoader,
  TranslateService,
  provideTranslateService,
  provideTranslateParser,
} from '@ngx-translate/core';
import { FrenchTranslateParser } from './shared/i18n/french-translate-parser';
import { OAuthStorage, provideOAuthClient } from 'angular-oauth2-oidc';

import { routes } from './app.routes';
import { OidcAuthService } from './auth/oidc-auth.service';
import { apiPrefixInterceptor } from './interceptors/auth.interceptor';
import { csrfInterceptor } from './interceptors/csrf.interceptor';
import { hospitalCacheInterceptor } from './interceptors/hospital-cache.interceptor';
import { errorInterceptor } from './interceptors/error.interceptor';
import { apiTimeoutInterceptor } from './interceptors/api-timeout.interceptor';
import { sessionDocumentInterceptor } from './interceptors/session-document.interceptor';
import { connectivityInterceptor } from './interceptors/connectivity.interceptor';
import { offlineDispenseInterceptor } from './interceptors/offline-dispense.interceptor';
import { languageInterceptor } from './interceptors/language.interceptor';
import { refusalBodyInterceptor } from './interceptors/refusal-body.interceptor';
import { patientChartChangeInterceptor } from './interceptors/patient-chart-change.interceptor';
import { patientSearchNoticeInterceptor } from './interceptors/patient-search-notice.interceptor';
import { DEFAULT_LANG, currentLocale } from './shared/i18n/app-locale';
import { translationsReady } from './shared/i18n/translations-ready';
import {
  BootFirstTranslateLoader,
  fullTranslationsGuard,
} from './shared/i18n/boot-first-translate-loader';
import { announceFirstScreen } from './core/first-screen';
import { restoreSessionOnStartup } from './auth/session-restore';
import { PortalOAuthStorage } from './core/browser-storage';
import { startOfflineShell } from './offline/offline-shell';

export function handleChunkLoadNavigationError(error: NavigationError): void {
  inject(ChunkRecoveryService).handle(error);
}

/**
 * Go-live line O2 / QA D4062: the sign-in page may render from the boot strings
 * alone; every other route waits until the whole language file is merged
 * (shared/i18n/boot-first-translate-loader.ts). Added here, not route by
 * route, so a new route cannot forget it.
 */
export function withFullTranslations(all: Routes): Routes {
  return all.map((route) =>
    route.path === 'login' || route.redirectTo !== undefined
      ? route
      : { ...route, canActivate: [fullTranslationsGuard, ...(route.canActivate ?? [])] },
  );
}

// Angular ships only en-US; every other locale's date, number and currency
// rules must be registered or `| date` throws for it. French is the product
// language and Spanish the third UI language.
registerLocaleData(localeFr, 'fr');
registerLocaleData(localeEs, 'es');

export const appConfig: ApplicationConfig = {
  providers: [
    provideRouter(
      withFullTranslations(routes),
      withNavigationErrorHandler(handleChunkLoadNavigationError),
    ),
    provideHttpClient(
      withXhr(),
      withInterceptors([
        apiTimeoutInterceptor,
        // Review of #1729: a document still on its way at sign-out reaches nobody.
        sessionDocumentInterceptor,
        // QA D1341 / D1320 / D1321: a write refused with `fieldErrors` marks
        // the named fields in the form it was sent from (outermost, so it sees
        // the refusal the page sees, after CSRF replays and the error path).
        serverFieldErrorsInterceptor,
        apiPrefixInterceptor,
        languageInterceptor,
        csrfInterceptor,
        hospitalCacheInterceptor,
        // QA D957: a write on a patient's chart refreshes every summary of it.
        patientChartChangeInterceptor,
        // A patient search says how the server read it; the search boxes show the matching help.
        patientSearchNoticeInterceptor,
        // Roadmap row 4 / T-68 — must run BEFORE errorInterceptor so a queued
        // (synthetic 202) response is not treated as a real error and routed
        // through the auth-refresh / toast path. Order is the chain order.
        offlineDispenseInterceptor,
        errorInterceptor,
        // A refusal sent to a text or a file request reaches every interceptor above as JSON.
        refusalBodyInterceptor,
        // QA D2352: innermost, it sees whether a request reached the server at all.
        connectivityInterceptor,
      ]),
    ),
    // QA D2351: the fallback is the product language, as AppComponent sets it
    // at start-up anyway. An English fallback here downloaded en.json (about
    // 140 kB on a slow phone) before fr.json and showed "Sign In" first.
    provideTranslateService({
      parser: provideTranslateParser(FrenchTranslateParser),
      fallbackLang: DEFAULT_LANG,
    }),
    // ngx-translate owns the strings; this owns the dates, numbers and
    // currency behind `| date`, `| number` and `| currency`. Without it
    // Angular's built-in en-US rendered "Sep 13, 2026" on a French screen.
    // Read once at bootstrap — a language switch reloads (see applyLanguage).
    { provide: LOCALE_ID, useFactory: currentLocale },
    // Go-live line O2 / QA D4062: the sign-in page starts from a small boot file.
    { provide: TranslateLoader, useExisting: BootFirstTranslateLoader },
    provideAppInitializer(() => announceFirstScreen()),
    // Offline phase 1: the application opens with no network (offline/offline-shell.ts).
    provideAppInitializer(() => startOfflineShell()),
    // QA D2351: render once the reader's strings are here (never blank or English labels).
    provideAppInitializer(() => translationsReady(inject(TranslateService))),
    // KC-2b: Keycloak OIDC PKCE login. Bootstraps the OAuth client and
    // attempts to complete a redirect-back code exchange on app start.
    // Becomes a no-op when `environment.oidc.enabled` is false, so legacy
    // form-based login keeps working untouched during the rollout.
    provideOAuthClient(),
    // The library's tokens stay in memory, never in web storage (core/browser-storage.ts).
    { provide: OAuthStorage, useClass: PortalOAuthStorage },
    provideAppInitializer(() => inject(OidcAuthService).initialize()),
    // The session lives in memory: a reload of a signed-in tab gets it back
    // through the refresh cookie before the first route is resolved.
    provideAppInitializer(() => restoreSessionOnStartup()),
    // QA D505: comma decimals in every numeric input, whatever the browser locale.
    provideAppInitializer(() => installDecimalCommaSupport(inject(DOCUMENT))),
    // Firefox and Safari accept any text in a number field and then report it
    // empty: the field is marked as soon as it is left (shared/forms/number-entry.ts).
    provideAppInitializer(() => {
      const translate = inject(TranslateService);
      installNumberEntryCheck(inject(DOCUMENT), () => translate.instant('COMMON.NUMBER_INVALID'));
    }),
    // QA D1202 / D1198 / D1199 / D1197: focus never falls to the page body when
    // the control that held it goes away (shared/a11y/focus-rescue.ts).
    provideAppInitializer(() => installFocusRescue(inject(DOCUMENT))),
    // QA D1341: remember where the reader acts, so a refused write's fields
    // are marked in that form (shared/forms/server-field-errors.ts).
    provideAppInitializer(() => installServerFieldMarks(inject(DOCUMENT))),
    // QA r65 (D2798 / D2792 / D2807): card labels for every table, icons hidden
    // from screen readers, tooltips on icon-only buttons (shared/a11y/design-conventions.ts).
    provideAppInitializer(() => installDesignConventions(inject(DOCUMENT))),
  ],
};
