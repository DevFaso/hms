import { RouterLink } from '@angular/router';
import { FormControlStyleDirective } from '../../shared/forms/form-control-style.directive';
import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../../core/toast.service';
import { refusalReason } from '../../shared/refusal-reason';
import {
  BillingDeferralService,
  HospitalBillingPolicy,
} from '../../services/billing-deferral.service';

/**
 * Scorecard M6: the hospital's tax attachment (DGE, DME, RSI, CME, unknown), on its own page so a super-admin
 * acting at a hospital can reach it (the billing policy page is the hospital's own staff's). Every invoice, receipt
 * and bordereau e-Keneya prints says it is not the certified invoice (FEC) when the attachment is DGE or DME. A
 * hospital admin there or a super-admin acting there may change it; nothing else of the policy is shown here.
 */
@Component({
  selector: 'app-tax-attachment-settings',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TranslateModule, RouterLink, FormControlStyleDirective],
  styleUrl: './tax-attachment-settings.component.scss',
  template: `
    <div class="page-container" data-testid="tax-attachment-page">
      <div class="page-header">
        <h1 class="page-title">{{ 'PHARMACY_MONEY.POLICY.TAX_ATTACHMENT' | translate }}</h1>
        <a class="btn-secondary" routerLink="/billing">{{
          'COMMON.BACK_TO_BILLING' | translate
        }}</a>
      </div>
      <section class="tax-setting-card">
        <p class="muted">{{ 'PHARMACY_MONEY.POLICY.TAX_ATTACHMENT_HINT' | translate }}</p>
        @if (policy(); as p) {
          <label for="tax-attachment-choice">{{
            'PHARMACY_MONEY.POLICY.TAX_ATTACHMENT' | translate
          }}</label>
          <select
            appFormControl
            id="tax-attachment-choice"
            data-testid="policy-tax-attachment"
            [attr.aria-label]="'PHARMACY_MONEY.POLICY.TAX_ATTACHMENT' | translate"
            [disabled]="!p.canEditTaxAttachment || saving()"
            (change)="set($any($event.target).value)"
          >
            @for (option of options; track option) {
              <option [value]="option" [selected]="p.taxAttachment === option">
                {{ 'PHARMACY_MONEY.POLICY.TAX_ATTACHMENT_' + option | translate }}
              </option>
            }
          </select>
          @if (!p.canEditTaxAttachment) {
            <p class="muted">{{ 'PHARMACY_MONEY.POLICY.ADMIN_ONLY' | translate }}</p>
          }
        } @else if (failed()) {
          <p class="muted" role="alert" data-testid="tax-attachment-failed">
            {{ 'PHARMACY_MONEY.POLICY.TAX_ATTACHMENT_LOAD_FAILED' | translate }}
          </p>
        }
        @if (saved()) {
          <p role="status" data-testid="tax-attachment-saved">
            {{ 'PHARMACY_MONEY.POLICY.SAVED' | translate }}
          </p>
        }
      </section>
    </div>
  `,
})
export class TaxAttachmentSettingsComponent implements OnInit {
  private readonly api = inject(BillingDeferralService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  readonly options = ['DGE', 'DME', 'RSI', 'CME', 'UNKNOWN'] as const;
  readonly policy = signal<HospitalBillingPolicy | null>(null);
  readonly saving = signal(false);
  readonly failed = signal(false);
  readonly saved = signal(false);

  ngOnInit(): void {
    this.api.policy().subscribe({
      next: (res) => this.policy.set(res?.data ?? null),
      error: () => this.failed.set(true),
    });
  }

  set(value: string): void {
    const current = this.policy();
    if (this.saving() || !current?.canEditTaxAttachment) return;
    this.saved.set(false);
    this.saving.set(true);
    this.api
      .updatePolicy({ taxAttachment: value as HospitalBillingPolicy['taxAttachment'] })
      .subscribe({
        next: (res) => {
          this.saving.set(false);
          this.saved.set(true);
          this.policy.set(res?.data ?? this.policy());
          this.toast.success(this.translate.instant('PHARMACY_MONEY.POLICY.SAVED'));
        },
        error: (err: unknown) => {
          this.saving.set(false);
          // The select goes back to what the server holds.
          this.policy.set({ ...(this.policy() as HospitalBillingPolicy) });
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY_MONEY.POLICY.FAILED'),
          );
        },
      });
  }
}
