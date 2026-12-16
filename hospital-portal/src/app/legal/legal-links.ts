import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';

/**
 * QA D6402 (r94): the public pages (sign-in, password reset, e-mail
 * verification, « page introuvable ») link to the privacy policy, the legal
 * notice and the terms of use. The labels follow the portal's language.
 */
@Component({
  selector: 'app-legal-links',
  standalone: true,
  imports: [RouterLink, TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <nav
      class="legal-links"
      [class.on-dark]="tone() === 'onDark'"
      [class.compact]="compact()"
      [attr.aria-label]="'LEGAL.NAV_LABEL' | translate"
      data-testid="legal-links"
    >
      <a
        routerLink="/privacy-policy"
        [attr.title]="compact() ? ('LEGAL.PRIVACY' | translate) : null"
        >{{ (compact() ? 'LEGAL.PRIVACY_SHORT' : 'LEGAL.PRIVACY') | translate }}</a
      >
      <span aria-hidden="true">·</span>
      <a
        routerLink="/mentions-legales"
        [attr.title]="compact() ? ('LEGAL.NOTICE' | translate) : null"
        >{{ (compact() ? 'LEGAL.NOTICE_SHORT' : 'LEGAL.NOTICE') | translate }}</a
      >
      <span aria-hidden="true">·</span>
      <a routerLink="/cgu" [attr.title]="compact() ? ('LEGAL.TERMS' | translate) : null">{{
        (compact() ? 'LEGAL.TERMS_SHORT' : 'LEGAL.TERMS') | translate
      }}</a>
    </nav>
  `,
  styles: `
    .legal-links {
      display: flex;
      flex-wrap: wrap;
      justify-content: center;
      gap: 0.25rem 0.5rem;
      font-size: 0.8rem;
      color: var(--text-secondary);
    }
    @media (max-width: 480px) {
      .legal-links.compact {
        gap: 0.25rem 0.3rem;
        font-size: 0.72rem;
      }
    }
    .legal-links {
      align-items: center;
    }
    /* A 44 px tap target (the portal's minimum on the public pages), the text unchanged. */
    .legal-links a {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      min-width: 44px;
      min-height: 44px;
      color: var(--text-secondary);
      text-decoration: underline;
    }
    .legal-links a:hover {
      color: var(--text-primary);
    }
    .legal-links.on-dark,
    .legal-links.on-dark a,
    .legal-links.on-dark a:hover {
      color: rgba(255, 255, 255, 0.85);
    }
  `,
})
export class LegalLinksComponent {
  /** `onDark` for the dark gradient of the reset and verification pages. */
  /** Short labels (« CGU ») so the three links fit on one line; the full title stays as the tooltip (no aria-label: the name must contain the visible text). */
  readonly compact = input(false);
  readonly tone = input<'onLight' | 'onDark'>('onLight');
}
