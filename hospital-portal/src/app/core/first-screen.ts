import { DOCUMENT } from '@angular/common';
import { inject } from '@angular/core';
import {
  NavigationCancel,
  NavigationCancellationCode,
  NavigationEnd,
  NavigationError,
  Router,
} from '@angular/router';
import { filter, take } from 'rxjs';

import { BootFirstTranslateLoader } from '../shared/i18n/boot-first-translate-loader';

/**
 * Dispatched on `document` once, when the first route has settled: the reader
 * has a screen to use. Work that is not needed to show that screen waits for
 * it, so it never competes with it for a slow link (go-live line O2, QA D4062):
 * the web fonts (index.html), the monitoring SDK (main.ts) and the rest of the
 * language file.
 */
export const FIRST_SCREEN_EVENT = 'portal:first-screen';

/** App initializer: announces the first settled navigation and starts the deferred work. */
export function announceFirstScreen(): void {
  const doc = inject(DOCUMENT);
  const translations = inject(BootFirstTranslateLoader);
  inject(Router)
    .events.pipe(
      filter(
        (event) =>
          event instanceof NavigationEnd ||
          event instanceof NavigationError ||
          // A redirect or a newer navigation is followed by the one that shows the screen.
          (event instanceof NavigationCancel &&
            event.code !== NavigationCancellationCode.Redirect &&
            event.code !== NavigationCancellationCode.SupersededByNewNavigation),
      ),
      take(1),
    )
    .subscribe(() => {
      void translations.loadRest();
      doc.dispatchEvent(new Event(FIRST_SCREEN_EVENT));
    });
}
