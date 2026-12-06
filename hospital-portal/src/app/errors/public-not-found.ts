import { ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';

import { LegalLinksComponent } from '../legal/legal-links';
import { BrandMarkComponent } from '../shared/brand-mark/brand-mark.component';

/**
 * QA D6402 (r94): a signed-out visitor who opens an address that does not exist
 * (`/page-qui-n-existe-pas`, a mistyped link) sees « Page introuvable », in the
 * portal's language, with a way to the sign-in page, instead of being sent to
 * /login without a word. Signed in, the shell's own 404 page opens instead
 * (errors/unknown-address.guard.ts).
 */
@Component({
  selector: 'app-public-not-found',
  standalone: true,
  imports: [RouterLink, TranslateModule, BrandMarkComponent, LegalLinksComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <main class="nf-page">
      <a routerLink="/login" class="nf-brand">
        <app-brand-mark [size]="36" />
        <span class="nf-logo-text">e-<span class="nf-logo-accent">Keneya</span></span>
      </a>
      <div class="nf-card">
        <span class="material-symbols-outlined nf-icon" aria-hidden="true">search_off</span>
        <p class="nf-code" aria-hidden="true">404</p>
        <h1>{{ 'ERROR_404.TITLE' | translate }}</h1>
        <p class="nf-body">{{ 'ERROR_404.PUBLIC_BODY' | translate }}</p>
        <a routerLink="/login" class="btn-primary" data-testid="not-found-sign-in">
          <span class="material-symbols-outlined" aria-hidden="true">login</span>
          {{ 'ERROR_404.SIGN_IN' | translate }}
        </a>
      </div>
      <app-legal-links />
    </main>
  `,
  styles: `
    :host {
      display: block;
      min-height: 100vh;
      background: var(--surface-page);
    }
    .nf-page {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 20px;
      padding: 48px 16px;
      text-align: center;
    }
    .nf-brand {
      display: inline-flex;
      align-items: center;
      gap: 8px;
      color: var(--text-primary);
      text-decoration: none;
    }
    .nf-logo-text {
      font-size: 1.5rem;
      font-weight: 700;
      letter-spacing: -0.02em;
    }
    .nf-logo-accent {
      color: #e39a2b;
    }
    .nf-card {
      width: 100%;
      max-width: 480px;
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 12px;
      padding: 32px 24px;
    }
    .nf-icon {
      font-size: 56px;
      color: var(--warning-text);
    }
    .nf-code {
      font-size: 3.5rem;
      font-weight: 800;
      line-height: 1;
      color: var(--text-primary);
      margin: 0 0 8px;
    }
    h1 {
      color: var(--text-primary);
      margin: 0 0 8px;
    }
    .nf-body {
      color: var(--text-secondary);
      margin: 0 0 24px;
    }
  `,
})
export class PublicNotFoundComponent {}
