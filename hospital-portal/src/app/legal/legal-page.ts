import { ChangeDetectionStrategy, Component, input, model } from '@angular/core';
import { RouterLink } from '@angular/router';

import { BrandMarkComponent } from '../shared/brand-mark/brand-mark.component';
import { LegalLang } from './legal-lang';

/** The revision date printed on every legal page (one place, so the three never disagree). */
export const LEGAL_REVISION: Record<LegalLang, string> = {
  fr: '6 décembre 2026',
  en: '6 December 2026',
};

/**
 * QA D6400 / D6402 (r94): the frame of the public legal pages (privacy policy,
 * mentions légales, CGU): the e-Keneya header, a way back to the sign-in page,
 * the French / English switch, the « version provisoire » notice with its date,
 * and the links between the three pages. The page projects its own text, one
 * block per language. The chrome follows the page's language switch, not the
 * portal's, so a page never mixes the two languages.
 */
@Component({
  selector: 'app-legal-page',
  standalone: true,
  imports: [RouterLink, BrandMarkComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="legal-page" [attr.lang]="lang()">
      <header class="legal-header">
        <a routerLink="/login" class="legal-brand" data-testid="legal-home">
          <app-brand-mark [size]="32" />
          <span class="legal-logo-text">e-<span class="legal-logo-accent">Keneya</span></span>
        </a>
        <div
          class="lang-toggle"
          role="group"
          [attr.aria-label]="lang() === 'fr' ? 'Langue du document' : 'Document language'"
        >
          <button
            type="button"
            lang="fr"
            [class.active]="lang() === 'fr'"
            [attr.aria-pressed]="lang() === 'fr'"
            (click)="lang.set('fr')"
          >
            Français
          </button>
          <button
            type="button"
            lang="en"
            [class.active]="lang() === 'en'"
            [attr.aria-pressed]="lang() === 'en'"
            (click)="lang.set('en')"
          >
            English
          </button>
        </div>
      </header>

      <article class="legal-body">
        <a routerLink="/login" class="legal-back" data-testid="legal-back">
          <span class="material-symbols-outlined" aria-hidden="true">arrow_back</span>
          {{ lang() === 'fr' ? 'Retour à la connexion' : 'Back to sign-in' }}
        </a>
        <h1>{{ lang() === 'fr' ? titleFr() : titleEn() }}</h1>
        <p class="legal-status" data-testid="legal-status">
          @if (lang() === 'fr') {
            <strong>Version provisoire — en attente de relecture juridique.</strong>
            Mise à jour le {{ revision.fr }}.
          } @else {
            <strong>Provisional version — pending legal review.</strong>
            Last updated {{ revision.en }}.
          }
        </p>
        <ng-content />
      </article>

      <footer class="legal-footer">
        <nav
          class="legal-footer-links"
          [attr.aria-label]="lang() === 'fr' ? 'Informations légales' : 'Legal information'"
        >
          @if (lang() === 'fr') {
            <a routerLink="/privacy-policy">Politique de confidentialité</a>
            <a routerLink="/mentions-legales">Mentions légales</a>
            <a routerLink="/cgu">Conditions générales d'utilisation</a>
          } @else {
            <a routerLink="/privacy-policy">Privacy policy</a>
            <a routerLink="/mentions-legales">Legal notice</a>
            <a routerLink="/cgu">Terms of use</a>
          }
        </nav>
        <p>© 2026 e-Keneya</p>
      </footer>
    </div>
  `,
  styles: `
    :host {
      display: block;
      min-height: 100vh;
      background: var(--surface-page);
    }
    .legal-page {
      max-width: 820px;
      margin: 0 auto;
      padding: 24px 20px 48px;
      color: var(--text-primary);
      line-height: 1.7;
    }
    .legal-header {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      justify-content: space-between;
      gap: 12px;
      margin-bottom: 16px;
    }
    .legal-brand {
      display: inline-flex;
      align-items: center;
      gap: 8px;
      color: var(--text-primary);
      text-decoration: none;
    }
    .legal-logo-text {
      font-size: 1.4rem;
      font-weight: 700;
      letter-spacing: -0.02em;
    }
    .legal-logo-accent {
      color: #e39a2b;
    }
    .lang-toggle {
      display: flex;
      gap: 8px;
    }
    .lang-toggle button {
      padding: 6px 16px;
      border: 1px solid var(--border);
      border-radius: 6px;
      background: var(--surface);
      color: var(--text-secondary);
      font-size: 0.85rem;
      cursor: pointer;
    }
    .lang-toggle button.active {
      background: var(--primary);
      color: #fff;
      border-color: var(--primary);
    }
    .legal-body {
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 12px;
      padding: 24px 28px 32px;
      overflow-wrap: anywhere;
    }
    .legal-back {
      display: inline-flex;
      align-items: center;
      gap: 4px;
      color: var(--primary);
      font-size: 0.9rem;
      text-decoration: none;
      margin-bottom: 12px;
    }
    .legal-back .material-symbols-outlined {
      font-size: 18px;
    }
    h1 {
      font-size: 1.9rem;
      line-height: 1.25;
      margin: 0 0 8px;
    }
    .legal-status {
      margin: 0 0 24px;
      padding: 10px 14px;
      border-left: 4px solid var(--warning-text);
      background: var(--surface-page);
      color: var(--text-primary);
      font-size: 0.9rem;
    }
    .legal-body ::ng-deep h2 {
      font-size: 1.25rem;
      margin: 28px 0 10px;
    }
    .legal-body ::ng-deep h3 {
      font-size: 1.05rem;
      margin: 16px 0 6px;
    }
    .legal-body ::ng-deep ul {
      padding-left: 24px;
    }
    .legal-body ::ng-deep li {
      margin-bottom: 6px;
    }
    .legal-body ::ng-deep table {
      width: 100%;
      border-collapse: collapse;
      font-size: 0.9rem;
      margin: 8px 0 12px;
    }
    .legal-body ::ng-deep th,
    .legal-body ::ng-deep td {
      border: 1px solid var(--border);
      padding: 6px 8px;
      text-align: left;
      vertical-align: top;
    }
    .legal-footer {
      margin-top: 24px;
      text-align: center;
      color: var(--text-secondary);
      font-size: 0.85rem;
    }
    .legal-footer-links {
      display: flex;
      flex-wrap: wrap;
      justify-content: center;
      gap: 4px 16px;
      margin-bottom: 8px;
    }
    .legal-footer-links a {
      color: var(--text-secondary);
    }
    @media (max-width: 480px) {
      .legal-body {
        padding: 16px 14px 24px;
      }
      h1 {
        font-size: 1.5rem;
      }
    }
  `,
})
export class LegalPageComponent {
  readonly lang = model.required<LegalLang>();
  readonly titleFr = input.required<string>();
  readonly titleEn = input.required<string>();
  protected readonly revision = LEGAL_REVISION;
}
