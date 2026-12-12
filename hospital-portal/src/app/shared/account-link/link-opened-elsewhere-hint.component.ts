import { ChangeDetectionStrategy, Component, inject, input } from '@angular/core';
import { Router } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';

/** The query parameter that opens the "forgot password" dialog of the sign-in page. */
export const FORGOT_PASSWORD_QUERY = { forgot: 'password' } as const;

/**
 * What to do when an account link (password reset, activation) arrives incomplete.
 *
 * A link received by text message is complete when it is tapped in the message on the phone.
 * Copied by hand, or opened on a computer that mirrors the phone's messages, it can arrive without
 * its last part, and the page then has nothing to exchange. The page says so, and offers a new link.
 */
@Component({
  selector: 'app-link-opened-elsewhere-hint',
  standalone: true,
  imports: [TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <p class="link-hint" data-testid="link-hint">
      {{ 'ACCOUNT_LINK.OPENED_ELSEWHERE_HINT' | translate }}
    </p>
    @if (offerNewLink()) {
      <button
        type="button"
        class="link-hint-action"
        data-testid="link-hint-new-link"
        (click)="requestNewLink()"
      >
        {{ 'ACCOUNT_LINK.REQUEST_NEW_LINK' | translate }}
      </button>
    }
  `,
  styles: `
    :host {
      display: block;
      margin: 0 0 1.25rem;
      text-align: left;
    }
    .link-hint {
      margin: 0 0 0.75rem;
      font-size: 0.875rem;
      line-height: 1.5;
      color: var(--text-secondary, #4b5563);
    }
    .link-hint-action {
      background: none;
      border: 1px solid var(--primary, #0f766e);
      border-radius: 8px;
      color: var(--primary, #0f766e);
      cursor: pointer;
      font-size: 0.875rem;
      font-weight: 600;
      padding: 0.5rem 0.9rem;
    }
    .link-hint-action:hover,
    .link-hint-action:focus-visible {
      text-decoration: underline;
    }
  `,
})
export class LinkOpenedElsewhereHintComponent {
  /** Offer the "request a new link" action (the password reset; activation has its own form). */
  readonly offerNewLink = input(false);

  private readonly router = inject(Router);

  requestNewLink(): void {
    void this.router.navigate(['/login'], { queryParams: FORGOT_PASSWORD_QUERY });
  }
}
