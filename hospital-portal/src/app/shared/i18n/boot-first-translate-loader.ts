import { HttpClient } from '@angular/common/http';
import { Injectable, Injector, inject } from '@angular/core';
import type { CanActivateFn } from '@angular/router';
import { TranslateLoader, TranslateService, type TranslationObject } from '@ngx-translate/core';
import { Observable, catchError, firstValueFrom, tap, timeout } from 'rxjs';

import { TRANSLATIONS_WAIT_MS } from './translations-ready';

const I18N_DIR = './assets/i18n/';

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
 * is loaded at once, as before.
 */
@Injectable({ providedIn: 'root' })
export class BootFirstTranslateLoader implements TranslateLoader {
  private readonly http = inject(HttpClient);
  // TranslateService itself depends on this loader: resolved on first use.
  private readonly injector = inject(Injector);
  /** Languages shown from their boot file whose whole file is not merged yet. */
  private readonly partial = new Set<string>();
  private bootPhase = openedOnSignInPage(globalThis.location?.pathname ?? '');
  private rest?: Promise<void>;

  getTranslation(lang: string): Observable<TranslationObject> {
    if (!this.bootPhase) return this.whole(lang);
    return this.http.get<TranslationObject>(`${I18N_DIR}boot/${lang}.json`).pipe(
      tap(() => {
        this.partial.add(lang);
        // The rest was already asked for while this boot file was on its way.
        if (!this.bootPhase) void this.loadRest();
      }),
      catchError(() => this.whole(lang)),
    );
  }

  /** True once boot files are no longer used and every language shown has all its strings. */
  get complete(): boolean {
    return !this.bootPhase && this.partial.size === 0;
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

  private async mergeWholeFiles(): Promise<void> {
    const translate = this.injector.get(TranslateService);
    const tried = new Set<string>();
    for (;;) {
      const langs = [...this.partial].filter((lang) => !tried.has(lang));
      if (langs.length === 0) return;
      await Promise.all(
        langs.map(async (lang) => {
          tried.add(lang);
          try {
            const all = await firstValueFrom(this.whole(lang).pipe(timeout(TRANSLATIONS_WAIT_MS)));
            translate.setTranslation(lang, all, true);
            this.partial.delete(lang);
          } catch {
            // Slow or failed: the screen starts anyway, as at start-up (translations-ready.ts).
          }
        }),
      );
    }
  }

  private whole(lang: string): Observable<TranslationObject> {
    return this.http.get<TranslationObject>(`${I18N_DIR}${lang}.json`);
  }
}

/** Holds a route until the whole language file is merged; passes at once when it already is. */
export const fullTranslationsGuard: CanActivateFn = () => {
  const loader = inject(BootFirstTranslateLoader);
  return loader.complete ? true : loader.loadRest().then(() => true);
};
