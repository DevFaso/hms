import { ChangeDetectionStrategy, Component, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';

import {
  PARTNER_SMS_CONSENT_LANGUAGES,
  PartnerSmsConsentForm,
  emptyPartnerSmsConsent,
} from './partner-sms-consent';

/**
 * K4-M3 rule (a): the consent block of every screen that offers a prescription to an outside pharmacy by
 * SMS (the prescription SMS dispatch, the stock-out route to a partner). The statements are read aloud to
 * the patient; ticking them and the agreement is the staff member's attestation, recorded by the server
 * under their name with the time, the language and the pharmacy.
 */
@Component({
  selector: 'app-partner-sms-consent',
  standalone: true,
  imports: [FormsModule, TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <fieldset class="partner-sms-consent" data-testid="partner-sms-consent">
      <legend>{{ 'PARTNER_SMS_CONSENT.TITLE' | translate }}</legend>
      <p class="partner-sms-consent__intro">{{ 'PARTNER_SMS_CONSENT.INTRO' | translate }}</p>
      <blockquote class="partner-sms-consent__script" data-testid="partner-sms-consent-script">
        <p>
          {{
            'PARTNER_SMS_CONSENT.SCRIPT_FREE_CHOICE'
              | translate: { pharmacy: pharmacyName() || '…' }
          }}
        </p>
        <p>{{ 'PARTNER_SMS_CONSENT.SCRIPT_RISK' | translate }}</p>
      </blockquote>
      <p class="partner-sms-consent__paper">{{ 'PARTNER_SMS_CONSENT.NOTE_PAPER' | translate }}</p>

      <label class="checkbox-label" [for]="idPrefix() + '-free-choice'">
        <input
          type="checkbox"
          [id]="idPrefix() + '-free-choice'"
          [ngModel]="value().freeChoiceStatementRead"
          (ngModelChange)="patch({ freeChoiceStatementRead: $event })"
          data-testid="partner-sms-consent-free-choice"
        />
        {{ 'PARTNER_SMS_CONSENT.CHECK_FREE_CHOICE' | translate }}
      </label>
      <label class="checkbox-label" [for]="idPrefix() + '-risk'">
        <input
          type="checkbox"
          [id]="idPrefix() + '-risk'"
          [ngModel]="value().smsRiskStatementRead"
          (ngModelChange)="patch({ smsRiskStatementRead: $event })"
          data-testid="partner-sms-consent-risk"
        />
        {{ 'PARTNER_SMS_CONSENT.CHECK_RISK' | translate }}
      </label>
      <label class="checkbox-label" [for]="idPrefix() + '-agreed'">
        <input
          type="checkbox"
          [id]="idPrefix() + '-agreed'"
          [ngModel]="value().patientAgreed"
          (ngModelChange)="patch({ patientAgreed: $event })"
          data-testid="partner-sms-consent-agreed"
        />
        {{ 'PARTNER_SMS_CONSENT.CHECK_AGREED' | translate }}
      </label>

      <div class="form-row">
        <label class="form-field" [for]="idPrefix() + '-language'">
          <span>{{ 'PARTNER_SMS_CONSENT.LANGUAGE' | translate }}</span>
          <select
            class="keneya-form-control"
            [id]="idPrefix() + '-language'"
            [ngModel]="value().language"
            (ngModelChange)="patch({ language: $event })"
            data-testid="partner-sms-consent-language"
          >
            @for (lang of languages; track lang) {
              <option [ngValue]="lang">{{ 'PARTNER_SMS_CONSENT.LANG_' + lang | translate }}</option>
            }
          </select>
        </label>
        <label class="checkbox-label" [for]="idPrefix() + '-interpreter'">
          <input
            type="checkbox"
            [id]="idPrefix() + '-interpreter'"
            [ngModel]="value().interpreterUsed"
            (ngModelChange)="patch({ interpreterUsed: $event })"
          />
          {{ 'PARTNER_SMS_CONSENT.INTERPRETER' | translate }}
        </label>
      </div>

      <div class="form-row">
        <label class="form-field" [for]="idPrefix() + '-representative'">
          <span>{{ 'PARTNER_SMS_CONSENT.REPRESENTATIVE' | translate }}</span>
          <input
            class="keneya-form-control"
            type="text"
            maxlength="200"
            [id]="idPrefix() + '-representative'"
            [ngModel]="value().representativeName"
            (ngModelChange)="patch({ representativeName: $event })"
          />
        </label>
        <label class="form-field" [for]="idPrefix() + '-relationship'">
          <span>{{ 'PARTNER_SMS_CONSENT.RELATIONSHIP' | translate }}</span>
          <input
            class="keneya-form-control"
            type="text"
            maxlength="60"
            [id]="idPrefix() + '-relationship'"
            [ngModel]="value().representativeRelationship"
            (ngModelChange)="patch({ representativeRelationship: $event })"
          />
        </label>
      </div>
    </fieldset>
  `,
  styles: [
    `
      .partner-sms-consent {
        border: 1px solid var(--border);
        border-radius: 8px;
        padding: 0.75rem 1rem;
        margin: 0.75rem 0;
        display: flex;
        flex-direction: column;
        gap: 0.5rem;
        min-width: 0;
      }
      .partner-sms-consent__script {
        margin: 0;
        padding: 0.5rem 0.75rem;
        border-left: 3px solid var(--primary);
        background: var(--primary-tint);
        overflow-wrap: anywhere;
      }
      .partner-sms-consent__script p {
        margin: 0.25rem 0;
      }
      .partner-sms-consent__paper {
        font-size: 0.875rem;
        margin: 0;
        overflow-wrap: anywhere;
      }
      .partner-sms-consent .form-row {
        display: flex;
        flex-wrap: wrap;
        gap: 0.75rem;
      }
    `,
  ],
})
export class PartnerSmsConsentComponent {
  /** The pharmacy the patient chose, named in the free-choice statement. */
  readonly pharmacyName = input<string | null | undefined>(null);
  /** Distinct ids when two forms could share a page. */
  readonly idPrefix = input<string>('partner-sms-consent');
  readonly value = model<PartnerSmsConsentForm>(emptyPartnerSmsConsent());

  protected readonly languages = PARTNER_SMS_CONSENT_LANGUAGES;

  protected patch(change: Partial<PartnerSmsConsentForm>): void {
    this.value.set({ ...this.value(), ...change });
  }
}
