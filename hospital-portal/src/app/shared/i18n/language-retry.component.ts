import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  effect,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { filter, map } from 'rxjs';

import { DEFAULT_LANG, isSupportedLang, type SupportedLang } from './app-locale';
import { BootFirstTranslateLoader } from './boot-first-translate-loader';

type RetryLabel =
  | 'LOADING_SHELL.LANGUAGE_FAILED_TITLE'
  | 'LOADING_SHELL.LANGUAGE_FAILED_MESSAGE'
  | 'LOADING_SHELL.LANGUAGE_RETRY'
  | 'LOADING_SHELL.LANGUAGE_RETRYING';

/**
 * The screen's four strings, in the code: it is shown because a language file
 * could not be downloaded, and when the boot file failed too there are no
 * strings to translate with (the screen used to show its raw keys). Each value
 * is the one in assets/i18n/<lang>.json under the same key; the spec holds the
 * two in step.
 */
export const RETRY_LABELS: Record<SupportedLang, Record<RetryLabel, string>> = {
  fr: {
    'LOADING_SHELL.LANGUAGE_FAILED_TITLE': 'L’application n’a pas pu finir de se charger',
    'LOADING_SHELL.LANGUAGE_FAILED_MESSAGE':
      'Les textes de l’application n’ont pas pu être téléchargés. Vérifiez votre connexion, puis réessayez.',
    'LOADING_SHELL.LANGUAGE_RETRY': 'Réessayer',
    'LOADING_SHELL.LANGUAGE_RETRYING': 'Nouvel essai en cours…',
  },
  en: {
    'LOADING_SHELL.LANGUAGE_FAILED_TITLE': 'The application could not finish loading',
    'LOADING_SHELL.LANGUAGE_FAILED_MESSAGE':
      'The application’s texts could not be downloaded. Check your connection, then try again.',
    'LOADING_SHELL.LANGUAGE_RETRY': 'Try again',
    'LOADING_SHELL.LANGUAGE_RETRYING': 'Trying again…',
  },
  es: {
    'LOADING_SHELL.LANGUAGE_FAILED_TITLE': 'La aplicación no pudo terminar de cargarse',
    'LOADING_SHELL.LANGUAGE_FAILED_MESSAGE':
      'No se pudieron descargar los textos de la aplicación. Compruebe su conexión y vuelva a intentarlo.',
    'LOADING_SHELL.LANGUAGE_RETRY': 'Reintentar',
    'LOADING_SHELL.LANGUAGE_RETRYING': 'Reintentando…',
  },
};

/** The reader's language when the screen has its strings; the portal's default language otherwise. */
export function retryLang(lang: string | null | undefined): SupportedLang {
  return isSupportedLang(lang) ? lang : DEFAULT_LANG;
}

/**
 * Shown in place of a route that was refused because the whole language file
 * could not be downloaded (fullTranslationsGuard): the route would have shown
 * raw keys (« SHELL.SIGN_OUT », « NAV.SEARCH_LABEL »). It covers the page, is
 * worded from strings held in the code ({@link RETRY_LABELS}: it must read
 * even when no language file at all arrived) and offers to try again; once the
 * file is there, the reader is taken to the page that was asked for.
 */
@Component({
  selector: 'app-language-retry',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (loader.refusedUrl() !== null) {
      <section
        class="language-retry"
        role="alert"
        aria-labelledby="language-retry-title"
        [attr.lang]="lang()"
        data-testid="language-retry"
      >
        <strong class="brand">e-Keneya</strong>
        <h1 id="language-retry-title">{{ labels()['LOADING_SHELL.LANGUAGE_FAILED_TITLE'] }}</h1>
        <p>{{ labels()['LOADING_SHELL.LANGUAGE_FAILED_MESSAGE'] }}</p>
        <button
          #retryButton
          type="button"
          [attr.aria-disabled]="busy()"
          (click)="retry()"
          data-testid="language-retry-button"
        >
          {{
            labels()[busy() ? 'LOADING_SHELL.LANGUAGE_RETRYING' : 'LOADING_SHELL.LANGUAGE_RETRY']
          }}
        </button>
      </section>
    }
  `,
  styles: [
    `
      .language-retry {
        position: fixed;
        inset: 0;
        z-index: 2000;
        display: grid;
        align-content: center;
        justify-items: center;
        gap: 0.75rem;
        padding: 1.5rem;
        overflow-y: auto;
        text-align: center;
        background: var(--surface-page, #f1f5f9);
        color: var(--text-primary, #1e293b);
        overflow-wrap: anywhere;
      }
      .brand {
        font-size: 1.375rem;
        color: var(--primary-dark, #0a5f52);
      }
      h1 {
        margin: 0;
        font-size: 1.25rem;
      }
      p {
        max-width: 34rem;
        margin: 0;
        line-height: 1.6;
      }
      button {
        min-height: 44px;
        padding: 0.625rem 1.125rem;
        border: 0;
        border-radius: 0.5rem;
        background: var(--primary, #0e7c6b);
        color: white;
        font: inherit;
        cursor: pointer;
      }
      button[aria-disabled='true'] {
        cursor: progress;
      }
      button:focus-visible {
        outline: var(--focus-ring, 2px solid #0e7c6b);
        outline-offset: 3px;
      }
    `,
  ],
})
export class LanguageRetryComponent {
  readonly loader = inject(BootFirstTranslateLoader);
  private readonly router = inject(Router);
  private readonly host: ElementRef<HTMLElement> = inject(ElementRef);
  private readonly retryButton = viewChild<ElementRef<HTMLButtonElement>>('retryButton');
  readonly busy = signal(false);
  private readonly translate = inject(TranslateService);
  /**
   * The language the reader asked for last (set by each `use`, even when its files failed), read
   * when the screen shows, not once at start-up: a reader who switched to Spanish on the sign-in
   * page and then meets a refused route gets Spanish (review of #1686).
   */
  private readonly requestedLang = toSignal(
    this.translate.onLangChange.pipe(map((event) => event.lang)),
    { initialValue: this.translate.getCurrentLang() },
  );
  readonly lang = computed(() => {
    // Re-read when a refusal is published, and on each language change; `getCurrentLang` holds the
    // requested language even when its files failed, which `onLangChange` does not report.
    this.loader.refusedUrl();
    this.requestedLang();
    return retryLang(this.translate.getCurrentLang());
  });
  readonly labels = computed(() => RETRY_LABELS[this.lang()]);

  constructor() {
    // A page that did open (the browser's Back to /login, a later link) is what the reader
    // sees now: a retry screen from an earlier, refused navigation must not cover it.
    this.router.events
      .pipe(
        filter((event) => event instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe(() => this.loader.refusedUrl.set(null));
    // The page behind is covered: it must not be reachable by keyboard or read out either.
    effect(() => {
      const covering = this.loader.refusedUrl() !== null;
      const element = this.host.nativeElement;
      for (const sibling of Array.from(element.parentElement?.children ?? [])) {
        if (sibling !== element) sibling.toggleAttribute('inert', covering);
      }
    });
    effect(() => this.retryButton()?.nativeElement.focus());
  }

  /** Asks for the whole language file again; on success opens the page that was refused. */
  async retry(): Promise<void> {
    const url = this.loader.refusedUrl();
    if (url === null || this.busy()) return;
    this.busy.set(true);
    try {
      if (await this.loader.whenComplete()) {
        this.loader.refusedUrl.set(null);
        await this.router.navigateByUrl(url);
      }
    } finally {
      this.busy.set(false);
    }
  }
}
