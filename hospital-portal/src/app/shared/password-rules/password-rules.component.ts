import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

/** The server's minimum length (`PasswordPolicy.MIN_LENGTH`). */
export const PASSWORD_MIN_LENGTH = 8;

/** The rules only the server can check: stated, never ticked here. */
const STATED_RULES = [
  'PASSWORD_RULES.NOT_COMMON',
  'PASSWORD_RULES.NOT_IDENTITY',
  'PASSWORD_RULES.NOT_RECENT',
] as const;

/**
 * The rules of a password its holder chooses, shown under the new-password field of every form
 * that sets one (profile, reset by link, first sign-in). One component, so the three forms cannot
 * drift apart.
 *
 * Only what the server enforces is listed. The length is checked as it is typed; the other rules
 * need the account (its name, its previous passwords) and are stated here, then answered by the
 * server under the field when one is not met.
 */
@Component({
  selector: 'app-password-rules',
  standalone: true,
  imports: [TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="pw-rules" [id]="rulesId()" data-testid="password-rules">
      <p class="pw-rules-title">{{ 'PASSWORD_RULES.TITLE' | translate }}</p>
      <ul>
        <li class="pw-rule" [class.pw-rule-met]="longEnough()" data-rule="length">
          <span class="pw-rule-mark" aria-hidden="true">{{ longEnough() ? '✓' : '○' }}</span>
          <span>{{ 'PASSWORD_RULES.MIN_LENGTH' | translate: { min: minLength } }}</span>
          <span class="sr-only" data-testid="password-rule-length-state">{{
            (longEnough() ? 'PASSWORD_RULES.MET' : 'PASSWORD_RULES.NOT_MET') | translate
          }}</span>
        </li>
        @for (rule of statedRules; track rule) {
          <li class="pw-rule" data-rule="stated">
            <span class="pw-rule-mark" aria-hidden="true">•</span>
            <span>{{ rule | translate }}</span>
          </li>
        }
      </ul>
    </div>
  `,
  styles: `
    .pw-rules {
      margin: 0.5rem 0 0;
      font-size: 0.8125rem;
      line-height: 1.45;
      text-align: left;
      color: var(--text-secondary, #4b5563);
    }
    .pw-rules-title {
      margin: 0 0 0.25rem;
      font-weight: 600;
    }
    ul {
      list-style: none;
      margin: 0;
      padding: 0;
    }
    .pw-rule {
      display: flex;
      gap: 0.4rem;
      align-items: baseline;
    }
    .pw-rule-mark {
      flex: 0 0 1em;
      text-align: center;
    }
    .pw-rule-met {
      color: var(--success-dark, #166534);
      font-weight: 600;
    }
  `,
})
export class PasswordRulesComponent {
  /** The password as typed so far. */
  readonly password = input('');
  /** The id of the list, for the field's `aria-describedby`. */
  readonly rulesId = input('passwordRules');

  readonly minLength = PASSWORD_MIN_LENGTH;
  readonly statedRules = STATED_RULES;
  readonly longEnough = computed(() => (this.password() ?? '').length >= PASSWORD_MIN_LENGTH);
}
