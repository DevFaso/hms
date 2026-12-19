import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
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
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { PatientService } from '../../services/patient.service';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { joinReasons } from '../../shared/required-fields';

export type GuardianRelationship = 'FATHER' | 'MOTHER' | 'LEGAL_GUARDIAN';
export type IdentityDocumentType =
  | 'NATIONAL_ID_CARD'
  | 'PASSPORT'
  | 'BIRTH_CERTIFICATE'
  | 'FAMILY_BOOKLET'
  | 'GUARDIANSHIP_ORDER'
  | 'OTHER_OFFICIAL_DOCUMENT';
export type GuardianRefusalReason =
  | 'NO_DOCUMENT'
  | 'DOCUMENT_DOES_NOT_MATCH'
  | 'RELATIONSHIP_NOT_SHOWN'
  | 'PATIENT_OBJECTS'
  | 'OTHER';

export const GUARDIAN_RELATIONSHIPS: readonly GuardianRelationship[] = [
  'FATHER',
  'MOTHER',
  'LEGAL_GUARDIAN',
];
export const IDENTITY_DOCUMENT_TYPES: readonly IdentityDocumentType[] = [
  'NATIONAL_ID_CARD',
  'PASSPORT',
  'BIRTH_CERTIFICATE',
  'FAMILY_BOOKLET',
  'GUARDIANSHIP_ORDER',
  'OTHER_OFFICIAL_DOCUMENT',
];
export const GUARDIAN_REFUSAL_REASONS: readonly GuardianRefusalReason[] = [
  'NO_DOCUMENT',
  'DOCUMENT_DOES_NOT_MATCH',
  'RELATIONSHIP_NOT_SHOWN',
  'PATIENT_OBJECTS',
  'OTHER',
];

/**
 * One family-access grant as GET /patients/{id}/guardian-access returns it: the holder only by a masked phone, never a
 * name or a username, and no clinical content.
 */
export interface GuardianGrant {
  grantId: string;
  holderMaskedPhone: string | null;
  relationship: string;
  guardianRelationship: GuardianRelationship | null;
  status: 'ACTIVE' | 'EXPIRED' | 'REVOKED';
  verifiedParentOrGuardian: boolean;
  verifiedAt: string | null;
  grantedAtDesk: boolean;
  documentType: IdentityDocumentType | null;
  documentReferenceEnding: string | null;
  grantedAt: string | null;
}

/** A family access staff withdrew, with the reason given. */
export interface GuardianWithdrawal {
  grantId: string;
  holderMaskedPhone: string | null;
  relationship: string;
  revokedAt: string | null;
  revocationReason: string | null;
}

export interface GuardianAccessOverview {
  patientId: string;
  minor: boolean;
  ageBand: 'UNDER_13' | 'AGE_13_14' | 'AGE_15_17' | 'ADULT';
  sharingClosed: boolean;
  grants: GuardianGrant[];
  withdrawals?: GuardianWithdrawal[];
  /**
   * The acting hospital is of the patient's home organisation. When false the server gives no access and re-opens no
   * sharing from here (it answers another organisation's desk as for an unknown patient): the forms are not offered.
   */
  homeOrganisation?: boolean;
}

/** What POST .../guardian-access/holder-code answers: the code went to the account's own phone. */
interface HolderCodeSent {
  challengeId: string;
  maskedPhone: string | null;
  relationship: GuardianRelationship;
  expiresAt: string;
}

/**
 * QA D4803 (r82): a minor's family access and sharing, managed at the desk, on the patient's « Gestion
 * administrative » tab. A hospital admin or the receptionist checks the parent or the legal guardian in person, sends a
 * code to the phone of the parent's own account (the desk sees only the masked number), and gives access once the
 * parent reads it back. It also records a refusal, withdraws an access or switches sharing back on with the parent
 * present (from 15, with the patient agreeing). Access management only: no clinical content is read or shown.
 */
@Component({
  selector: 'app-guardian-access',
  standalone: true,
  imports: [DateTimePipe, FormsModule, TranslateModule, ServerTimePipe, SubmitGuardDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (canManage && overview(); as o) {
      @if (o.minor) {
        <section
          class="info-card guardian-access"
          data-testid="guardian-access"
          aria-labelledby="guardian-access-title"
        >
          <h3 id="guardian-access-title">
            <span class="material-symbols-outlined" aria-hidden="true">family_restroom</span>
            {{ 'GUARDIAN_ACCESS.TITLE' | translate }}
          </h3>
          <p class="hint">{{ 'GUARDIAN_ACCESS.INTRO' | translate }}</p>
          <p class="hint" data-testid="guardian-band">
            {{ 'GUARDIAN_ACCESS.BAND_' + o.ageBand | translate }}
          </p>
          <p class="hint">{{ 'GUARDIAN_ACCESS.RESTRICTED_NOTE' | translate }}</p>

          <h4>{{ 'GUARDIAN_ACCESS.GRANTS_TITLE' | translate }}</h4>
          @if (o.grants.length === 0) {
            <p data-testid="guardian-no-grants">{{ 'GUARDIAN_ACCESS.NO_GRANTS' | translate }}</p>
          } @else {
            <ul class="grant-list">
              @for (g of o.grants; track g.grantId) {
                <li class="grant" [attr.data-testid]="'guardian-grant-' + g.grantId">
                  <div class="grant-head">
                    <strong>{{
                      'GUARDIAN_ACCESS.HOLDER_PHONE'
                        | translate: { phone: g.holderMaskedPhone || '—' }
                    }}</strong>
                  </div>
                  <div class="grant-meta">
                    <span>{{ relationshipKey(g) | translate }}</span>
                    @if (g.verifiedParentOrGuardian) {
                      {{ ' '
                      }}<span class="badge verified" data-testid="guardian-verified">{{
                        'GUARDIAN_ACCESS.VERIFIED' | translate
                      }}</span>
                    } @else {
                      {{ ' '
                      }}<span class="badge">{{ 'GUARDIAN_ACCESS.NOT_VERIFIED' | translate }}</span>
                    }
                    @if (g.status === 'EXPIRED') {
                      {{ ' '
                      }}<span class="badge">{{ 'GUARDIAN_ACCESS.EXPIRED' | translate }}</span>
                    }
                    <span>{{
                      (g.grantedAtDesk ? 'GUARDIAN_ACCESS.BY_DESK' : 'GUARDIAN_ACCESS.BY_PATIENT')
                        | translate
                    }}</span>
                    @if (g.documentType) {
                      <span
                        >{{ 'GUARDIAN_ACCESS.DOC_' + g.documentType | translate }}
                        @if (g.documentReferenceEnding) {
                          {{ g.documentReferenceEnding }}
                        }
                      </span>
                    }
                    @if (g.grantedAt) {
                      <time [attr.datetime]="g.grantedAt | serverTime">{{
                        g.grantedAt | serverTime | dateTime: 'date'
                      }}</time>
                    }
                  </div>
                  @if (revoking() === g.grantId) {
                    <div class="revoke-form" data-submit-scope>
                      <label>
                        {{ 'GUARDIAN_ACCESS.REVOKE_REASON' | translate }} *
                        <input
                          type="text"
                          id="guardianRevokeReason"
                          required
                          minlength="5"
                          class="keneya-form-control"
                          maxlength="500"
                          data-testid="guardian-revoke-reason"
                          [ngModel]="revokeReason()"
                          (ngModelChange)="revokeReason.set($event)"
                        />
                      </label>
                      <div class="actions">
                        <button type="button" class="btn-secondary" (click)="revoking.set(null)">
                          {{ 'COMMON.CANCEL' | translate }}
                        </button>
                        <button
                          type="button"
                          class="btn-danger"
                          data-testid="guardian-revoke-confirm"
                          [disabled]="busy()"
                          [appSubmitGuard]="revokeReason().trim().length < 5"
                          [submitGuardFields]="['guardianRevokeReason']"
                          (click)="revoke(g.grantId)"
                        >
                          {{ 'GUARDIAN_ACCESS.REVOKE_CONFIRM' | translate }}
                        </button>
                      </div>
                    </div>
                  } @else {
                    <button
                      type="button"
                      class="btn-secondary"
                      [attr.data-testid]="'guardian-revoke-' + g.grantId"
                      [disabled]="busy()"
                      (click)="startRevoke(g.grantId)"
                    >
                      {{ 'GUARDIAN_ACCESS.REVOKE' | translate }}
                    </button>
                  }
                </li>
              }
            </ul>
          }

          @if (o.withdrawals?.length) {
            <h4>{{ 'GUARDIAN_ACCESS.WITHDRAWALS_TITLE' | translate }}</h4>
            <ul class="grant-list" data-testid="guardian-withdrawals">
              @for (w of o.withdrawals; track w.grantId) {
                <li class="grant" [attr.data-testid]="'guardian-withdrawal-' + w.grantId">
                  <div class="grant-meta">
                    <span>{{
                      'GUARDIAN_ACCESS.HOLDER_PHONE'
                        | translate: { phone: w.holderMaskedPhone || '—' }
                    }}</span>
                    <span>{{ 'GUARDIAN_ACCESS.PROXY_' + w.relationship | translate }}</span>
                    @if (w.revokedAt) {
                      {{ ' ' }}<span>{{ w.revokedAt | serverTime | dateTime: 'date' }}</span>
                    }
                  </div>
                  @if (w.revocationReason) {
                    <p class="reason">
                      {{ 'COMMON.REASON_VALUE' | translate: { reason: w.revocationReason } }}
                    </p>
                  }
                </li>
              }
            </ul>
          }

          @if (o.homeOrganisation === false) {
            <!-- Giving an access and re-opening sharing belong to the patient's home facility: the server refuses another's. -->
            <p class="hint" data-testid="guardian-home-only">
              {{ 'GUARDIAN_ACCESS.HOME_ONLY' | translate }}
            </p>
          } @else {
            <h4>{{ 'GUARDIAN_ACCESS.GRANT_TITLE' | translate }}</h4>
            <p class="hint">{{ 'GUARDIAN_ACCESS.GRANT_HELP' | translate }}</p>
            <div class="row" data-submit-scope>
              <label>
                {{ 'GUARDIAN_ACCESS.HOLDER' | translate }} *
                <input
                  type="text"
                  id="guardianHolder"
                  required
                  class="keneya-form-control"
                  maxlength="255"
                  autocomplete="off"
                  data-testid="guardian-holder"
                  [ngModel]="holderIdentifier()"
                  (ngModelChange)="onHolder($event)"
                />
              </label>
              <button
                type="button"
                class="btn-secondary"
                data-testid="guardian-send-code"
                [disabled]="busy()"
                [appSubmitGuard]="sendCodeGuard()"
                [submitGuardFields]="['guardianHolder']"
                (click)="sendHolderCode()"
              >
                {{ 'GUARDIAN_ACCESS.SEND_CODE' | translate }}
              </button>
            </div>
            @if (codeSent(); as c) {
              <p role="status" data-testid="guardian-code-sent">
                {{
                  'GUARDIAN_ACCESS.CODE_SENT'
                    | translate
                      : {
                          phone: c.maskedPhone || '—',
                          relationship: codeSentRelationshipKey() | translate,
                        }
                }}
              </p>
              @if (!codeConfirmed()) {
                <div class="row" data-submit-scope>
                  <label>
                    {{ 'GUARDIAN_ACCESS.CODE' | translate }} *
                    <input
                      type="text"
                      id="guardianCode"
                      required
                      class="keneya-form-control"
                      inputmode="numeric"
                      maxlength="6"
                      autocomplete="one-time-code"
                      data-testid="guardian-code"
                      [ngModel]="code()"
                      (ngModelChange)="code.set($event)"
                    />
                  </label>
                  <button
                    type="button"
                    class="btn-secondary"
                    data-testid="guardian-confirm-code"
                    [disabled]="busy()"
                    [appSubmitGuard]="code().trim().length < 4"
                    [submitGuardFields]="['guardianCode']"
                    (click)="confirmCode()"
                  >
                    {{ 'GUARDIAN_ACCESS.CONFIRM_CODE' | translate }}
                  </button>
                </div>
              } @else {
                <p role="status" data-testid="guardian-code-confirmed">
                  {{ 'GUARDIAN_ACCESS.CODE_CONFIRMED' | translate }}
                </p>
              }
            }
            <div data-submit-scope>
              <h4>{{ 'GUARDIAN_ACCESS.CHECK_TITLE' | translate }}</h4>
              <p class="hint">{{ 'GUARDIAN_ACCESS.CHECK_HELP' | translate }}</p>
              <div class="form-grid">
                <label>
                  {{ 'GUARDIAN_ACCESS.RELATIONSHIP' | translate }} *
                  <select
                    id="guardianRelationship"
                    required
                    class="keneya-form-control"
                    data-testid="guardian-relationship"
                    [ngModel]="relationship()"
                    (ngModelChange)="onRelationship($event)"
                  >
                    <option [ngValue]="null">{{ 'COMMON.SELECT' | translate }}</option>
                    @for (r of relationships; track r) {
                      <option [ngValue]="r">{{ 'GUARDIAN_ACCESS.REL_' + r | translate }}</option>
                    }
                  </select>
                </label>
                <label>
                  {{ 'GUARDIAN_ACCESS.DOC_TYPE' | translate }} *
                  <select
                    id="guardianDocType"
                    required
                    class="keneya-form-control"
                    data-testid="guardian-doc-type"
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
                  {{ 'GUARDIAN_ACCESS.DOC_REF' | translate }} *
                  <input
                    type="text"
                    id="guardianDocRef"
                    required
                    minlength="3"
                    class="keneya-form-control"
                    maxlength="100"
                    autocomplete="off"
                    data-testid="guardian-doc-ref"
                    [ngModel]="documentReference()"
                    (ngModelChange)="documentReference.set($event)"
                  />
                </label>
              </div>
              <label class="check">
                <input
                  type="checkbox"
                  data-testid="guardian-in-person"
                  [ngModel]="inPersonChecked()"
                  (ngModelChange)="inPersonChecked.set($event)"
                />
                {{ 'GUARDIAN_ACCESS.IN_PERSON' | translate }}
              </label>

              <div class="actions">
                <button
                  type="button"
                  class="btn-primary"
                  data-testid="guardian-grant"
                  [disabled]="busy()"
                  [appSubmitGuard]="grantGuard()"
                  submitGuardRequired
                  (click)="grant()"
                >
                  {{ 'GUARDIAN_ACCESS.GRANT' | translate }}
                </button>
              </div>

              <h4>{{ 'GUARDIAN_ACCESS.SHARING_TITLE' | translate }}</h4>
              @if (o.sharingClosed) {
                <p data-testid="guardian-sharing-closed">
                  {{ 'GUARDIAN_ACCESS.SHARING_CLOSED' | translate }}
                </p>
                @if (o.ageBand === 'AGE_15_17') {
                  <label class="check">
                    <input
                      type="checkbox"
                      data-testid="guardian-minor-agrees"
                      [ngModel]="minorCoApproved()"
                      (ngModelChange)="minorCoApproved.set($event)"
                    />
                    {{ 'GUARDIAN_ACCESS.MINOR_AGREES' | translate }}
                  </label>
                }
                <div class="actions">
                  <button
                    type="button"
                    class="btn-primary"
                    data-testid="guardian-sharing-reopen"
                    [disabled]="busy()"
                    [appSubmitGuard]="reopenGuard()"
                    [submitGuardFields]="[
                      'guardianRelationship',
                      'guardianDocType',
                      'guardianDocRef',
                    ]"
                    (click)="reopenSharing()"
                  >
                    {{ 'GUARDIAN_ACCESS.SHARING_REOPEN' | translate }}
                  </button>
                </div>
              } @else {
                <p data-testid="guardian-sharing-open">
                  {{ 'GUARDIAN_ACCESS.SHARING_OPEN' | translate }}
                </p>
              }
            </div>

            <div data-submit-scope>
              <h4>{{ 'GUARDIAN_ACCESS.REFUSE_TITLE' | translate }}</h4>
              <div class="form-grid">
                <label>
                  {{ 'GUARDIAN_ACCESS.REFUSE_REASON' | translate }} *
                  <select
                    id="guardianRefusalReason"
                    required
                    class="keneya-form-control"
                    data-testid="guardian-refusal-reason"
                    [ngModel]="refusalReason()"
                    (ngModelChange)="refusalReason.set($event)"
                  >
                    <option [ngValue]="null">{{ 'COMMON.SELECT' | translate }}</option>
                    @for (r of refusalReasons; track r) {
                      <option [ngValue]="r">{{ 'GUARDIAN_ACCESS.REASON_' + r | translate }}</option>
                    }
                  </select>
                </label>
              </div>
              <div class="actions">
                <button
                  type="button"
                  class="btn-secondary"
                  data-testid="guardian-refuse"
                  [disabled]="busy()"
                  [appSubmitGuard]="refuseGuard()"
                  [submitGuardFields]="['guardianRefusalReason']"
                  (click)="refuse()"
                >
                  {{ 'GUARDIAN_ACCESS.REFUSE' | translate }}
                </button>
              </div>
            </div>
          }
        </section>
      }
    } @else if (canManage && loadFailed()) {
      <p class="error" role="alert">{{ 'GUARDIAN_ACCESS.LOAD_FAILED' | translate }}</p>
    }
  `,
  styles: [
    `
      .guardian-access .hint {
        font-size: 0.85rem;
        color: var(--text-muted, #666);
      }
      .guardian-access h4 {
        margin: 1rem 0 0.4rem;
      }
      .grant-list {
        list-style: none;
        padding: 0;
        margin: 0;
      }
      .grant {
        border-bottom: 1px solid var(--border, #e5e7eb);
        padding: 0.5rem 0;
        overflow-wrap: anywhere;
      }
      .grant-meta {
        display: flex;
        flex-wrap: wrap;
        gap: 0.25rem 0.75rem;
        font-size: 0.85rem;
        margin: 0.25rem 0;
      }
      .grant .reason {
        margin: 0.25rem 0 0;
        font-size: 0.85rem;
      }
      .badge {
        border: 1px solid var(--border, #e5e7eb);
        border-radius: 999px;
        padding: 0 0.5rem;
      }
      .badge.verified {
        border-color: var(--success, #2e7d32);
        color: var(--success, #2e7d32);
      }
      .form-grid {
        display: grid;
        grid-template-columns: repeat(auto-fit, minmax(14rem, 1fr));
        gap: 0.5rem 1rem;
      }
      .guardian-access .row {
        display: flex;
        flex-wrap: wrap;
        align-items: flex-end;
        gap: 0.5rem 1rem;
        margin: 0.5rem 0;
      }
      .guardian-access .row label {
        flex: 1 1 14rem;
      }
      .guardian-access label {
        display: flex;
        flex-direction: column;
        gap: 0.2rem;
        min-width: 0;
      }
      .guardian-access label.check {
        flex-direction: row;
        align-items: flex-start;
        gap: 0.5rem;
        margin-top: 0.5rem;
      }
      .guardian-access .keneya-form-control {
        max-width: 100%;
      }
      .guardian-access .actions {
        display: flex;
        flex-wrap: wrap;
        justify-content: flex-end;
        gap: 0.5rem;
        margin-top: 0.5rem;
      }
      .error {
        color: var(--danger, #c62828);
      }
    `,
  ],
})
export class GuardianAccessComponent {
  private readonly http = inject(HttpClient);
  private readonly patientService = inject(PatientService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** The request properties the server may name under fieldErrors, and the control each is shown in. */
  private static readonly FIELD_IDS: Readonly<Record<string, string>> = {
    relationship: 'guardianRelationship',
    documentType: 'guardianDocType',
    documentReference: 'guardianDocRef',
    holderIdentifier: 'guardianHolder',
    phoneVerificationId: 'guardianHolder',
    reason: 'guardianRevokeReason',
  };

  /** The patient whose family access is managed (none: nothing is read). */
  readonly patientId = input<string>('');

  readonly relationships = GUARDIAN_RELATIONSHIPS;
  readonly documentTypes = IDENTITY_DOCUMENT_TYPES;
  readonly refusalReasons = GUARDIAN_REFUSAL_REASONS;
  /** The roles GuardianAccessController admits (ActionPermissionsMirrorTest). */
  readonly canManage = this.roleContext.hasAnyActiveRole(actionRoles('guardianAccessManage'));

  private requestGeneration = 0;
  readonly overview = signal<GuardianAccessOverview | null>(null);
  readonly loadFailed = signal(false);
  readonly busy = signal(false);

  readonly relationship = signal<GuardianRelationship | null>(null);
  readonly documentType = signal<IdentityDocumentType | null>(null);
  readonly documentReference = signal('');
  readonly inPersonChecked = signal(false);
  readonly holderIdentifier = signal('');
  readonly codeSent = signal<HolderCodeSent | null>(null);
  readonly code = signal('');
  readonly codeConfirmed = signal(false);
  /** The label key of the relationship the code step recorded. */
  readonly codeSentRelationshipKey = computed(
    () => 'GUARDIAN_ACCESS.REL_' + (this.codeSent()?.relationship ?? ''),
  );
  readonly minorCoApproved = signal(false);
  readonly refusalReason = signal<GuardianRefusalReason | null>(null);
  readonly revoking = signal<string | null>(null);
  readonly revokeReason = signal('');

  /** The in-person check is recorded: relationship, document and reference, and the attestation. */
  readonly checkComplete = computed(
    () =>
      !!this.relationship() &&
      !!this.documentType() &&
      this.documentReference().trim().length >= 3 &&
      this.inPersonChecked(),
  );

  constructor() {
    effect(() => {
      const id = this.patientId();
      untracked(() => this.load(id));
    });
  }

  private url(id: string, suffix = ''): string {
    return `/patients/${encodeURIComponent(id)}/guardian-access${suffix}`;
  }

  private load(id: string): void {
    const generation = ++this.requestGeneration;
    this.overview.set(null);
    this.loadFailed.set(false);
    if (!this.canManage || !id) return;
    this.http
      .get<GuardianAccessOverview>(this.url(id))
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (o) => {
          if (generation === this.requestGeneration) this.overview.set(o);
        },
        error: () => {
          if (generation === this.requestGeneration) this.loadFailed.set(true);
        },
      });
  }

  relationshipKey(g: GuardianGrant): string {
    return g.guardianRelationship
      ? 'GUARDIAN_ACCESS.REL_' + g.guardianRelationship
      : 'GUARDIAN_ACCESS.PROXY_' + g.relationship;
  }

  startRevoke(grantId: string): void {
    this.revokeReason.set('');
    this.revoking.set(grantId);
  }

  /** Why the code cannot be sent yet (a translated reason), or true while the holder is blank. */
  sendCodeGuard(): string | boolean {
    if (!this.relationship()) return this.translate.instant('GUARDIAN_ACCESS.RELATIONSHIP_FIRST');
    return !this.holderIdentifier().trim();
  }

  /** The check fields, then the attestation, then the code read back. */
  grantGuard(): string | boolean {
    if (!this.checkFieldsFilled()) return true;
    return (
      joinReasons([
        !this.inPersonChecked() && this.translate.instant('GUARDIAN_ACCESS.IN_PERSON_FIRST'),
        !this.codeConfirmed() && this.translate.instant('GUARDIAN_ACCESS.CODE_FIRST'),
      ]) ?? false
    );
  }

  refuseGuard(): string | boolean {
    if (!this.relationship()) return this.translate.instant('GUARDIAN_ACCESS.RELATIONSHIP_FIRST');
    return !this.refusalReason();
  }

  /** The check above, and from 15 the patient's agreement. */
  reopenGuard(): string | boolean {
    if (!this.checkFieldsFilled()) return true;
    const teen = this.overview()?.ageBand === 'AGE_15_17';
    return (
      joinReasons([
        !this.inPersonChecked() && this.translate.instant('GUARDIAN_ACCESS.IN_PERSON_FIRST'),
        teen &&
          !this.minorCoApproved() &&
          this.translate.instant('GUARDIAN_ACCESS.MINOR_AGREES_FIRST'),
      ]) ?? false
    );
  }

  private checkFieldsFilled(): boolean {
    return (
      !!this.relationship() && !!this.documentType() && this.documentReference().trim().length >= 3
    );
  }

  /** A new holder or relationship needs a new code. */
  onHolder(value: string): void {
    this.holderIdentifier.set(value);
    this.resetCode();
  }

  onRelationship(value: GuardianRelationship | null): void {
    this.relationship.set(value);
    this.resetCode();
  }

  private resetCode(): void {
    this.codeSent.set(null);
    this.codeConfirmed.set(false);
    this.code.set('');
  }

  private checkBody() {
    return {
      relationship: this.relationship(),
      documentType: this.documentType(),
      documentReference: this.documentReference().trim(),
      inPersonChecked: this.inPersonChecked(),
    };
  }

  private resetCheck(): void {
    this.relationship.set(null);
    this.documentType.set(null);
    this.documentReference.set('');
    this.inPersonChecked.set(false);
    this.holderIdentifier.set('');
    this.minorCoApproved.set(false);
    this.refusalReason.set(null);
    this.resetCode();
  }

  /** Sends a code to the phone of the parent's own account; the desk sees only the masked number. */
  sendHolderCode(): void {
    const holderIdentifier = this.holderIdentifier().trim();
    const relationship = this.relationship();
    if (this.busy() || !holderIdentifier || !relationship) return;
    const generation = this.requestGeneration;
    this.busy.set(true);
    this.http
      .post<HolderCodeSent>(this.url(this.patientId(), '/holder-code'), {
        holderIdentifier,
        relationship,
      })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (sent) => {
          if (generation !== this.requestGeneration) return;
          this.busy.set(false);
          this.codeSent.set(sent);
          this.codeConfirmed.set(false);
          this.code.set('');
        },
        error: (err: unknown) => {
          if (generation !== this.requestGeneration) return;
          this.busy.set(false);
          this.markRefused(err);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('GUARDIAN_ACCESS.ACTION_FAILED'),
          );
        },
      });
  }

  /** The parent reads the code back. */
  confirmCode(): void {
    const sent = this.codeSent();
    if (this.busy() || !sent) return;
    this.busy.set(true);
    this.patientService
      .confirmPhoneVerification(sent.challengeId, this.code().trim())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (result) => {
          this.busy.set(false);
          this.codeConfirmed.set(!!result?.verified);
          if (!result?.verified) {
            this.toast.error(this.translate.instant('GUARDIAN_ACCESS.CODE_WRONG'));
          }
        },
        error: (err: unknown) => {
          this.busy.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('GUARDIAN_ACCESS.CODE_WRONG'),
          );
        },
      });
  }

  grant(): void {
    const sent = this.codeSent();
    if (this.busy() || !this.checkComplete() || !sent || !this.codeConfirmed()) return;
    this.write<GuardianAccessOverview>(
      'grants',
      {
        ...this.checkBody(),
        holderIdentifier: this.holderIdentifier().trim(),
        phoneVerificationId: sent.challengeId,
      },
      'GUARDIAN_ACCESS.GRANTED_OK',
    );
  }

  refuse(): void {
    if (this.busy() || !this.relationship() || !this.refusalReason()) return;
    this.write<null>(
      'refusals',
      { relationship: this.relationship(), reason: this.refusalReason() },
      'GUARDIAN_ACCESS.REFUSED_OK',
    );
  }

  revoke(grantId: string): void {
    const reason = this.revokeReason().trim();
    if (this.busy() || reason.length < 5) return;
    this.write<GuardianAccessOverview>(
      `grants/${encodeURIComponent(grantId)}/revoke`,
      { reason },
      'GUARDIAN_ACCESS.REVOKED_OK',
    );
  }

  reopenSharing(): void {
    const teen = this.overview()?.ageBand === 'AGE_15_17';
    if (this.busy() || !this.checkComplete() || (teen && !this.minorCoApproved())) return;
    this.write<GuardianAccessOverview>(
      'sharing/reopen',
      { ...this.checkBody(), minorCoApproved: teen ? true : null },
      'GUARDIAN_ACCESS.SHARING_REOPENED_OK',
    );
  }

  private write<T extends GuardianAccessOverview | null>(
    path: string,
    body: unknown,
    successKey: string,
  ): void {
    const id = this.patientId();
    const generation = this.requestGeneration;
    this.busy.set(true);
    this.http
      .post<T>(this.url(id, '/' + path), body)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (result) => {
          if (generation !== this.requestGeneration) return;
          this.busy.set(false);
          this.revoking.set(null);
          this.resetCheck();
          if (result) this.overview.set(result);
          this.toast.success(this.translate.instant(successKey));
        },
        error: (err: unknown) => {
          if (generation !== this.requestGeneration) return;
          this.busy.set(false);
          this.markRefused(err);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('GUARDIAN_ACCESS.ACTION_FAILED'),
          );
        },
      });
  }

  /** Marks each field the server named under fieldErrors, with its own reason. */
  private markRefused(err: unknown): void {
    const idByField = GuardianAccessComponent.FIELD_IDS;
    const refused = refusedFieldReasons(err, idByField);
    if (refused.length > 0) {
      refuseFields(
        this.host.nativeElement,
        refused.map(([id, message]) => ({ id, message })),
        Object.values(idByField),
      );
    }
  }
}
