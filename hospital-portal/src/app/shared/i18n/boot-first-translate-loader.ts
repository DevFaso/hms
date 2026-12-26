import { HttpClient } from '@angular/common/http';
import { Injectable, Injector, inject, signal } from '@angular/core';
import { Router, type CanActivateFn } from '@angular/router';
import { TranslateLoader, TranslateService, type TranslationObject } from '@ngx-translate/core';
import {
  Observable,
  catchError,
  defer,
  finalize,
  firstValueFrom,
  retry,
  tap,
  throwError,
  timeout,
  timer,
} from 'rxjs';

import { storedLang } from './app-locale';
import { TRANSLATIONS_WAIT_MS } from './translations-ready';

const I18N_DIR = './assets/i18n/';

/** How many times a whole language file is asked for before the retry screen is shown. */
export const WHOLE_FILE_ATTEMPTS = 3;
/** The pause before the second attempt; it doubles before the third. */
export const WHOLE_FILE_RETRY_MS = 1000;

/**
 * True when the page was opened on the sign-in page: the only screen that may
 * render from the boot strings alone. index.html holds the same test for its
 * preload of the boot file; keep the two in step.
 */
export function openedOnSignInPage(pathname: string): boolean {
  return /^\/(login\/?)?$/.test(pathname);
}

/**
 * Go-live line O2 / QA D4062 (slow first load). The sign-in page waited for
 * the whole language file: 17 000 strings, about 280 kB compressed, close to
 * 6 s on a 400 kbit/s link, for a page that shows a few hundred of them.
 *
 * Opened on the sign-in page, a language is first read from its boot file
 * (`assets/i18n/boot/<lang>.json`, about 8 kB compressed, written by
 * scripts/build-i18n-boot.mjs: the sign-in page and the always-loaded shell
 * code). {@link loadRest} then downloads the whole file and merges it, while
 * the reader types; every route but the sign-in page waits for that merge
 * ({@link fullTranslationsGuard}), so no other screen can show a raw key.
 *
 * Opened anywhere else, or when the boot file cannot be read, the whole file
 * is loaded at once, as before. Whichever way it was asked for, a language
 * counts as complete only once its whole file has arrived: one that failed or
 * timed out is partial, like a language shown from its boot file.
 *
 * A whole file that cannot be downloaded (tried {@link WHOLE_FILE_ATTEMPTS}
 * times) never opens another route on the boot strings alone: the guard
 * refuses the navigation and the retry screen (language-retry.component.ts,
 * worded from the boot strings) offers to try again.
 */
@Injectable({ providedIn: 'root' })
export class BootFirstTranslateLoader implements TranslateLoader {
  private readonly http = inject(HttpClient);
  // TranslateService itself depends on this loader: resolved on first use.
  private readonly injector = inject(Injector);
  /**
   * Languages whose whole file has not arrived yet: shown from their boot file,
   * or from nothing because the whole file failed or timed out.
   */
  private readonly partial = new Set<string>();
  /** Partial languages whose whole file could not be downloaded at the last attempt. */
  private readonly failed = new Set<string>();
  /**
   * Language files on their way (a boot file, or a whole file read at once): a
   * route waits for them before it counts the partial languages.
   */
  private readonly loading = new Map<string, Promise<void>>();
  private bootPhase = openedOnSignInPage(globalThis.location?.pathname ?? '');
  private rest?: Promise<void>;

  /**
   * The address of the navigation refused because the whole language file
   * could not be downloaded; null otherwise. The retry screen shows while set.
   */
  readonly refusedUrl = signal<string | null>(null);

  getTranslation(lang: string): Observable<TranslationObject> {
    const bootFirst = this.bootPhase;
    return defer(() => {
      let landed!: () => void;
      this.loading.set(lang, new Promise<void>((resolve) => (landed = resolve)));
      // Opened on the sign-in page: the boot file first, the whole file if it is missing.
      // Opened anywhere else: the whole file at once.
      const strings = bootFirst
        ? this.http.get<TranslationObject>(`${I18N_DIR}boot/${lang}.json`).pipe(
            timeout(TRANSLATIONS_WAIT_MS),
            tap(() => this.markPartial(lang)),
            catchError(() => this.whole(lang)),
          )
        : this.whole(lang);
      return strings.pipe(
        catchError((error: unknown) => {
          // No whole file (refused, or no answer within the wait), whichever way it was
          // asked for: the language is not complete, and no route opens on it.
          this.failed.add(lang);
          this.markPartial(lang);
          return throwError(() => error);
        }),
        finalize(() => {
          this.loading.delete(lang);
          landed();
        }),
      );
    });
  }

  /**
   * True once boot files are no longer used, no language file is on its way and
   * every language asked for has its whole file.
   */
  get complete(): boolean {
    return !this.bootPhase && this.loading.size === 0 && this.partial.size === 0;
  }

  /**
   * Downloads and merges the whole file of every language shown from its boot
   * file. Resolves when that is done, or has failed: a language that failed
   * stays partial and the next call tries again. Never rejects.
   */
  loadRest(): Promise<void> {
    this.bootPhase = false;
    if (this.partial.size === 0) return Promise.resolve();
    this.rest ??= this.mergeWholeFiles().finally(() => (this.rest = undefined));
    return this.rest;
  }

  /**
   * For a route other than the sign-in page: waits for the language files on
   * their way, then for the whole file of every partial language. True when every
   * language has all its strings; false when a whole file could not be
   * downloaded, in which case the route must not open. Never rejects.
   */
  async whenComplete(): Promise<boolean> {
    this.bootPhase = false;
    const stillFailed = () => [...this.partial].some((lang) => this.failed.has(lang));
    // A route that has already waited for a language file (and its fallback) does not wait a second time.
    let waited = false;
    for (;;) {
      while (this.loading.size > 0) {
        waited = true;
        await Promise.all(this.loading.values());
      }
      if (this.partial.size === 0) return true;
      if (waited && stillFailed() && !this.rest) return false;
      waited = false;
      await this.loadRest();
      if (stillFailed()) return false;
    }
  }

  private markPartial(lang: string): void {
    this.partial.add(lang);
    // The rest was already asked for while this boot file was on its way. (Not for a
    // language whose whole file has just failed: the next route or the retry screen asks.)
    if (!this.bootPhase && !this.failed.has(lang)) void this.loadRest();
  }

  private async mergeWholeFiles(): Promise<void> {
    const translate = this.injector.get(TranslateService);
    const tried = new Set<string>();
    for (;;) {
      const langs = [...this.partial].filter((lang) => !tried.has(lang));
      if (langs.length === 0) return;
      await Promise.all(
        langs.map(async (lang) => {
          tried.add(lang);
          this.failed.delete(lang);
          try {
            const all = await firstValueFrom(
              this.whole(lang).pipe(
                // A refused or broken download is asked for again, within one wait in
                // all (the outer deadline): one that never answers is not.
                retry({
                  count: WHOLE_FILE_ATTEMPTS - 1,
                  delay: (_error, attempt) => timer(WHOLE_FILE_RETRY_MS * 2 ** (attempt - 1)),
                }),
                timeout(TRANSLATIONS_WAIT_MS),
              ),
            );
            translate.setTranslation(lang, all, true);
            this.partial.delete(lang);
            // ngx-translate 18 drops the current language when its download fails:
            // the reader's language is selected again once its strings are here.
            if (lang === storedLang() && translate.getCurrentLang() === null) translate.use(lang);
          } catch {
            // Stays partial: no route opens on it (fullTranslationsGuard), the next call tries again.
            this.failed.add(lang);
          }
        }),
      );
    }
  }

  /**
   * The whole file of a language, given up after TRANSLATIONS_WAIT_MS. The
   * deadline lives here so that no caller can forget it: language files bypass
   * the API timeout interceptor, and a download that never answered used to
   * hold a route for ever (no page, and no retry screen either).
   */
  private whole(lang: string): Observable<TranslationObject> {
    return this.http
      .get<TranslationObject>(`${I18N_DIR}${lang}.json`)
      .pipe(timeout(TRANSLATIONS_WAIT_MS));
  }
}

/**
 * Holds a route until the whole language file is merged; passes at once when it
 * already is. When the file cannot be downloaded the route stays closed (it
 * would show raw keys) and the retry screen takes over, unless another
 * navigation has started in the meantime.
 */
export const fullTranslationsGuard: CanActivateFn = (_route, state) => {
  const loader = inject(BootFirstTranslateLoader);
  if (loader.complete) return true;
  const router = inject(Router);
  const navigation = router.currentNavigation()?.id;
  return loader.whenComplete().then((complete) => {
    // The wait can take 30 s. A navigation started meanwhile (back to /login, another
    // link) has replaced this one: its outcome is no longer the reader's, and a retry
    // screen published now would cover the page they did open.
    if (router.currentNavigation()?.id !== navigation) return complete;
    loader.refusedUrl.set(complete ? null : state.url);
    return complete;
  });
};
