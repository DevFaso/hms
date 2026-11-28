import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  inject,
  output,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HttpClient } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { actionRoles } from '../../core/action-permissions';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { PatientService } from '../../services/patient.service';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import {
  IDENTITY_DOCUMENT_TYPES,
  IdentityDocumentType,
} from '../guardian-access/guardian-access.component';

/** What the registration form sends to POST /patients/existing-account, besides the patient itself. */
export interface ExistingAccountLink {
  identifier: string;
  phoneVerificationId: string;
  documentType: IdentityDocumentType;
  documentReference: string;
  identityConfirmed: boolean;
}

interface CodeSent {
  challengeId: string;
  maskedPhone: string | null;
  expiresAt: string;
}

/**
 * QA D4806 (r82): the registration form's explicit « link an existing account » step, for a person who already holds
 * a staff account at another hospital and is registered here as a patient. A code goes to the account's own phone,
 * the person reads it back, and the desk records the identity document it checked. The form then registers the
 * patient on that account (POST /patients/existing-account) instead of creating a new one.
 */
@Component({
  selector: 'app-existing-account-link',
  standalone: true,
  imports: [FormsModule, TranslateModule, SubmitGuardDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (canLink) {
      <section class="existing-account" data-testid="existing-account">
        <label class="check">
          <input
            type="checkbox"
            data-testid="existing-account-toggle"
            [ngModel]="enabled()"
            (ngModelChange)="setEnabled($event)"
          />
          {{ 'EXISTING_ACCOUNT.TOGGLE' | translate }}
        </label>
        @if (enabled()) {
          <p class="hint">{{ 'EXISTING_ACCOUNT.HELP' | translate }}</p>
          <div class="row" data-submit-scope>
            <label>
              {{ 'EXISTING_ACCOUNT.IDENTIFIER' | translate }} *
              <input
                type="text"
                class="keneya-form-control"
                id="existingAccountIdentifier"
                required
                maxlength="255"
                autocomplete="off"
                data-testid="existing-account-identifier"
                [ngModel]="identifier()"
                (ngModelChange)="onIdentifier($event)"
              />
            </label>
            <button
              type="button"
              class="btn-secondary"
              data-testid="existing-account-send"
              [disabled]="busy()"
              [appSubmitGuard]="!identifier().trim()"
              [submitGuardFields]="['existingAccountIdentifier']"
              (click)="sendCode()"
            >
              {{ 'EXISTING_ACCOUNT.SEND_CODE' | translate }}
            </button>
          </div>
          @if (sent(); as s) {
            <p role="status" data-testid="existing-account-sent">
              {{ 'EXISTING_ACCOUNT.CODE_SENT' | translate: { phone: s.maskedPhone || '—' } }}
            </p>
            @if (!confirmed()) {
              <div class="row" data-submit-scope>
                <label>
                  {{ 'EXISTING_ACCOUNT.CODE' | translate }} *
                  <input
                    type="text"
                    class="keneya-form-control"
                    id="existingAccountCode"
                    required
                    inputmode="numeric"
                    maxlength="6"
                    autocomplete="one-time-code"
                    data-testid="existing-account-code"
                    [ngModel]="code()"
                    (ngModelChange)="code.set($event)"
                  />
                </label>
                <button
                  type="button"
                  class="btn-secondary"
                  data-testid="existing-account-confirm"
                  [disabled]="busy()"
                  [appSubmitGuard]="code().trim().length < 4"
                  [submitGuardFields]="['existingAccountCode']"
                  (click)="confirmCode()"
                >
                  {{ 'EXISTING_ACCOUNT.CONFIRM_CODE' | translate }}
                </button>
              </div>
            } @else {
              <p role="status" data-testid="existing-account-confirmed">
                {{ 'EXISTING_ACCOUNT.CODE_CONFIRMED' | translate }}
              </p>
            }
          }
          <div class="row">
            <label>
              {{ 'GUARDIAN_ACCESS.DOC_TYPE' | translate }}
              <select
                id="existingAccountDocType"
                class="keneya-form-control"
                data-testid="existing-account-doc-type"
                [ngModel]="documentType()"
                (ngModelChange)="documentType.set($event)"
              >
                <option [ngValue]="null">{{ 'COMMON.SELECT' | translate }}</option>
                @for (d of documentTypes; track d) {
                  <option [ngValue]="d">{{ 'GUARDIAN_ACCESS.DOC_' + d | translate }}</option>
                }
              </select>
            </label>
            <label>
              {{ 'GUARDIAN_ACCESS.DOC_REF' | translate }}
              <input
                type="text"
                id="existingAccountDocRef"
                class="keneya-form-control"
                maxlength="100"
                autocomplete="off"
                data-testid="existing-account-doc-ref"
                [ngModel]="documentReference()"
                (ngModelChange)="documentReference.set($event)"
              />
            </label>
          </div>
          <label class="check">
            <input
              type="checkbox"
              id="existingAccountIdentity"
              data-testid="existing-account-identity"
              [ngModel]="identityConfirmed()"
              (ngModelChange)="identityConfirmed.set($event)"
            />
            {{ 'EXISTING_ACCOUNT.IDENTITY_CONFIRMED' | translate }}
          </label>
        }
      </section>
    }
  `,
  styles: [
    `
      .existing-account {
        border: 1px solid var(--border, #e5e7eb);
        border-radius: 8px;
        padding: 0.75rem;
        margin: 1rem 0;
      }
      .existing-account .hint {
        font-size: 0.85rem;
        color: var(--text-muted, #666);
      }
      .existing-account .row {
        display: flex;
        flex-wrap: wrap;
        align-items: flex-end;
        gap: 0.5rem 1rem;
        margin: 0.5rem 0;
      }
      .existing-account label {
        display: flex;
        flex-direction: column;
        gap: 0.2rem;
        min-width: 0;
        flex: 1 1 14rem;
      }
      .existing-account label.check {
        flex-direction: row;
        align-items: flex-start;
        gap: 0.5rem;
      }
      .existing-account .keneya-form-control {
        max-width: 100%;
      }
    `,
  ],
})
export class ExistingAccountLinkComponent {
  private readonly http = inject(HttpClient);
  private readonly patientService = inject(PatientService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** The roles ExistingAccountPatientController admits (ActionPermissionsMirrorTest). */
  readonly canLink = this.roleContext.hasAnyActiveRole(
    actionRoles('existingAccountPatientRegister'),
  );
  readonly documentTypes = IDENTITY_DOCUMENT_TYPES;

  /** The desk switched the form to « link an existing account ». */
  readonly enabled = signal(false);
  readonly enabledChange = output<boolean>();
  readonly identifier = signal('');
  readonly code = signal('');
  readonly sent = signal<CodeSent | null>(null);
  readonly confirmed = signal(false);
  readonly documentType = signal<IdentityDocumentType | null>(null);
  readonly documentReference = signal('');
  readonly identityConfirmed = signal(false);
  readonly busy = signal(false);

  /** The link, once every step is done; null while one is missing. */
  readonly link = computed<ExistingAccountLink | null>(() => {
    const s = this.sent();
    const type = this.documentType();
    if (
      !this.enabled() ||
      !s ||
      !this.confirmed() ||
      !type ||
      this.documentReference().trim().length < 3 ||
      !this.identityConfirmed()
    ) {
      return null;
    }
    return {
      identifier: this.identifier().trim(),
      phoneVerificationId: s.challengeId,
      documentType: type,
      documentReference: this.documentReference().trim(),
      identityConfirmed: true,
    };
  });

  /**
   * The fields of the link still to complete, in reading order: the registration's submit marks and focuses the
   * first (this card has no submit of its own for the document check).
   */
  missingFieldIds(): string[] {
    const missing: string[] = [];
    if (!this.identifier().trim() || !this.sent()) missing.push('existingAccountIdentifier');
    else if (!this.confirmed()) missing.push('existingAccountCode');
    if (!this.documentType()) missing.push('existingAccountDocType');
    if (this.documentReference().trim().length < 3) missing.push('existingAccountDocRef');
    if (!this.identityConfirmed()) missing.push('existingAccountIdentity');
    return missing;
  }

  setEnabled(on: boolean): void {
    this.enabled.set(on);
    this.enabledChange.emit(on);
  }

  /** A new identifier needs a new code. */
  onIdentifier(value: string): void {
    this.identifier.set(value);
    this.sent.set(null);
    this.confirmed.set(false);
    this.code.set('');
  }

  sendCode(): void {
    const identifier = this.identifier().trim();
    if (this.busy() || !identifier) return;
    this.busy.set(true);
    this.http
      .post<CodeSent>('/patients/existing-account/code', { identifier })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (sent) => {
          this.busy.set(false);
          this.sent.set(sent);
          this.confirmed.set(false);
          this.code.set('');
        },
        error: (err: unknown) => {
          this.busy.set(false);
          this.markRefused(err);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('GUARDIAN_ACCESS.ACTION_FAILED'),
          );
        },
      });
  }

  /** Marks the identifier when the server names it under fieldErrors. */
  private markRefused(err: unknown): void {
    const idByField = { identifier: 'existingAccountIdentifier' };
    const refused = refusedFieldReasons(err, idByField);
    if (refused.length > 0) {
      refuseFields(
        this.host.nativeElement,
        refused.map(([id, message]) => ({ id, message })),
        Object.values(idByField),
      );
    }
  }

  confirmCode(): void {
    const s = this.sent();
    if (this.busy() || !s) return;
    this.busy.set(true);
    this.patientService
      .confirmPhoneVerification(s.challengeId, this.code().trim())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (result) => {
          this.busy.set(false);
          this.confirmed.set(!!result?.verified);
          if (!result?.verified) {
            this.toast.error(this.translate.instant('EXISTING_ACCOUNT.CODE_WRONG'));
          }
        },
        error: (err: unknown) => {
          this.busy.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('EXISTING_ACCOUNT.CODE_WRONG'),
          );
        },
      });
  }
}
