import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  effect,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { Router } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';

import { BootFirstTranslateLoader } from './boot-first-translate-loader';

/**
 * Shown in place of a route that was refused because the whole language file
 * could not be downloaded (fullTranslationsGuard): the route would have shown
 * raw keys (« SHELL.SIGN_OUT », « NAV.SEARCH_LABEL »). It covers the page, is
 * worded from the boot strings alone (LOADING_SHELL is a boot key:
 * scripts/build-i18n-boot.mjs) and offers to try again; once the file is
 * there, the reader is taken to the page that was asked for.
 */
@Component({
  selector: 'app-language-retry',
  standalone: true,
  imports: [TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (loader.refusedUrl() !== null) {
      <section
        class="language-retry"
        role="alert"
        aria-labelledby="language-retry-title"
        data-testid="language-retry"
      >
        <strong class="brand">e-Keneya</strong>
        <h1 id="language-retry-title">{{ 'LOADING_SHELL.LANGUAGE_FAILED_TITLE' | translate }}</h1>
        <p>{{ 'LOADING_SHELL.LANGUAGE_FAILED_MESSAGE' | translate }}</p>
        <button
          #retryButton
          type="button"
          [attr.aria-disabled]="busy()"
          (click)="retry()"
          data-testid="language-retry-button"
        >
          {{
            (busy() ? 'LOADING_SHELL.LANGUAGE_RETRYING' : 'LOADING_SHELL.LANGUAGE_RETRY')
              | translate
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

  constructor() {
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
