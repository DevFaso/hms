import { LoginPreferencesComponent } from './login-preferences.component';
import { RevealOnArrivalDirective } from '../shared/a11y/reveal-on-arrival.directive';
import { PluralPipe } from '../shared/i18n/plural';
import {
  isPatientImagingSelfRead,
  patientActivityGroups,
} from '../shared/patient-activity-description';
import { PortalWriteDirective } from '../patient-portal/portal-write.directive';
import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { refusalReason } from '../shared/refusal-reason';
import {
  Component,
  ElementRef,
  inject,
  OnInit,
  signal,
  computed,
  ChangeDetectionStrategy,
} from '@angular/core';
import { refuseFields } from '../shared/forms/invalid-fields';

import { FormsModule } from '@angular/forms';
import { finalize } from 'rxjs';
import { ActivatedRoute, Router } from '@angular/router';

import { AuthService, LoginUserProfile } from '../auth/auth.service';
import { MFA_STEP_UP_MESSAGES, MfaService, MfaEnrollmentResponse } from '../auth/mfa.service';
import { OidcAuthService } from '../auth/oidc-auth.service';
import { AuditDescriptionService } from '../audit-logs/audit-description.service';
import { ToastService } from '../core/toast.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  ProfileService,
  UserProfile,
  CredentialHealth,
  Assignment,
  AuditEvent,
  ProfileUpdateRequest,
  RecoveryContact,
} from '../services/profile.service';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';

import { currentLocale, frenchFirst } from '../shared/i18n/app-locale';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { PasswordRulesComponent } from '../shared/password-rules/password-rules.component';
import { serverInstant } from '../shared/date-utils';
import { PatientPortalService } from '../services/patient-portal.service';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { PhonePipe } from '../shared/pipes/phone.pipe';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { FocusOnRenderDirective } from '../shared/a11y/focus-on-render.directive';
import { PhoneFieldDirective } from '../shared/forms/phone-field.directive';
import { inHospitalZone } from '../shared/hospital-clock';
type ProfileTab = 'overview' | 'edit' | 'security' | 'activity';

/** QA D1306 (round 28): the fields each profile refusal marks. */
const MFA_STEPUP_IDS = ['mfaStepUpCode'];
const MFA_TOTP_IDS = ['mfaTotpCode'];
const EMAIL_PASSWORD_IDS = ['editEmailPassword'];
const PASSWORD_FIELD_IDS = ['pwdNew', 'pwdConfirm'];

@Component({
  selector: 'app-profile',
  standalone: true,
  imports: [
    RevealOnArrivalDirective,
    LoginPreferencesComponent,
    PluralPipe,
    PortalWriteDirective,
    FormControlStyleDirective,
    PhoneFieldDirective,
    SubmitGuardDirective,
    FocusOnRenderDirective,
    MeasurePipe,
    PhonePipe,
    DashPipe,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    RoleLabelPipe,
    PasswordRulesComponent,
  ],
  templateUrl: './profile.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './profile.scss',
})
export class ProfileComponent implements OnInit {
  private readonly auth = inject(AuthService);
  private readonly mfaService = inject(MfaService);
  private readonly profileService = inject(ProfileService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly oidcAuth = inject(OidcAuthService);
  private readonly auditDescriptions = inject(AuditDescriptionService);
  private readonly patientPortal = inject(PatientPortalService);
  readonly nationalUniqueIdMasked = signal<string | null>(null);

  private static readonly VALID_TABS: readonly ProfileTab[] = [
    'overview',
    'edit',
    'security',
    'activity',
  ];

  /* ── State ── */
  activeTab = signal<ProfileTab>('overview');
  /** QA R109-05: the tab a link named (`?tab=`), until it is scrolled into view and focused. */
  readonly arrivalTab = signal<ProfileTab | null>(null);
  loading = signal(true);
  saving = signal(false);
  uploadingAvatar = signal(false);

  user = signal<UserProfile | null>(null);
  credentials = signal<CredentialHealth | null>(null);
  assignments = signal<Assignment[]>([]);
  activityLog = signal<AuditEvent[]>([]);
  readonly activityGroups = computed(() =>
    patientActivityGroups(this.activityLog(), this.isPatientOnly()),
  );
  activityLoading = signal(false);

  /* ── Edit form model ── */
  editForm = signal<ProfileUpdateRequest>({});
  formDirty = signal(false);
  /** The current password, asked for only when the email is being changed. */
  emailChangePassword = signal('');

  /** Self-service password change fields (security tab). */
  pwdCurrent = signal('');
  pwdNew = signal('');
  pwdConfirm = signal('');
  changingPassword = signal(false);

  /**
   * A single sign-on session: Keycloak owns the email on that path and the
   * server refuses to change it, so the page does not offer to.
   */
  ssoSession = computed(() => this.oidcAuth.authenticated());

  /**
   * True when the form asks for a different email. A blank field is "no
   * change", never a change to ''; letter case alone is no change either,
   * since the server stores addresses in lower case.
   */
  emailChanged = computed(() => {
    const u = this.user();
    const typed = (this.editForm().email ?? '').trim().toLowerCase();
    return !!u && !this.ssoSession() && typed !== '' && typed !== (u.email ?? '').toLowerCase();
  });

  /**
   * QA D1228 (round 24): the reader emptied the e-mail field of an account
   * that has one. An account keeps its address (a blank field is "no
   * change"), so the save said nothing and did nothing; the form now refuses
   * on the field and says why.
   */
  emailCleared = computed(() => {
    const u = this.user();
    return (
      !!u &&
      !this.ssoSession() &&
      !this.pendingEmail() &&
      !!(u.email ?? '').trim() &&
      (this.editForm().email ?? '').trim() === ''
    );
  });

  /** QA D1228: the names or the phone differ from the account's. */
  detailsChanged = computed(() => {
    const u = this.user();
    const data = this.editForm();
    return (
      !!u &&
      ((data.firstName ?? '') !== (u.firstName ?? '') ||
        (data.lastName ?? '') !== (u.lastName ?? '') ||
        (data.phoneNumber ?? '') !== (u.phoneNumber ?? ''))
    );
  });

  /** QA D1228: the only edit is an emptied e-mail: nothing can be saved. */
  emailClearedOnly = computed(() => this.emailCleared() && !this.detailsChanged());

  /** The address waiting for its code, once the server has sent one. */
  pendingEmail = signal<string | null>(null);
  emailCode = signal('');
  confirmingEmail = signal(false);

  /* ── Computed ── */
  userInitials = computed(() => {
    const u = this.user();
    if (!u) return '?';
    return `${u.firstName?.charAt(0) ?? ''}${u.lastName?.charAt(0) ?? ''}`.toUpperCase();
  });

  fullName = computed(() => {
    const u = this.user();
    return u ? `${u.firstName ?? ''} ${u.lastName ?? ''}`.trim() : '';
  });

  allRoles = computed(() => {
    const u = this.user();
    if (!u?.roles) return [];
    return u.roles.map((r) => ({
      ...r,
      token: r.code ?? r.name ?? '',
    }));
  });

  /**
   * True when the JWT carries any administrative / clinical staff role.
   * A user logged in through the staff portal is ALWAYS treated as staff here,
   * even if a patient record happens to exist for them in the DB.
   */
  isStaffOrAdmin = computed(() => {
    const staffRoles = [
      'ROLE_SUPER_ADMIN',
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_ADMIN',
      'ROLE_DOCTOR',
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_RECEPTIONIST',
      'ROLE_LAB_SCIENTIST',
      'ROLE_STAFF',
    ];
    return this.auth.hasAnyRole(staffRoles);
  });

  isSuperAdmin = computed(() => this.auth.hasAnyRole(['ROLE_SUPER_ADMIN']));

  /**
   * QA D844: a patient-only session (every role is ROLE_PATIENT). The header's
   * roles / assignments / security % counters are staff ideas and are hidden
   * for it; every staff role, listed in isStaffOrAdmin or not, keeps them.
   */
  isPatientOnly = computed(() => {
    const roles = this.auth.getRoles();
    return roles.length > 0 && roles.every((r) => r === 'ROLE_PATIENT');
  });

  /**
   * The profile-type label to display — derived from the JWT session roles,
   * never from the raw `profileType` DB field returned by the API.
   * A Super Admin who also happens to have a patient record should see
   * "Super Admin" here, not "PATIENT".
   */
  sessionProfileType(): string {
    const roles = this.auth.getRoles();
    const priority: [string, string][] = [
      ['ROLE_SUPER_ADMIN', 'DASHBOARD.ROLE.SUPER_ADMIN'],
      ['ROLE_HOSPITAL_ADMIN', 'DASHBOARD.ROLE.HOSPITAL_ADMIN'],
      ['ROLE_ADMIN', 'PROFILE.TYPE_ADMINISTRATOR'],
      ['ROLE_DOCTOR', 'DASHBOARD.ROLE.DOCTOR'],
      ['ROLE_NURSE', 'DASHBOARD.ROLE.NURSE'],
      ['ROLE_MIDWIFE', 'DASHBOARD.ROLE.MIDWIFE'],
      ['ROLE_RECEPTIONIST', 'DASHBOARD.ROLE.RECEPTIONIST'],
      ['ROLE_LAB_SCIENTIST', 'DASHBOARD.ROLE.LAB_SCIENTIST'],
      ['ROLE_STAFF', 'DASHBOARD.ROLE.STAFF'],
      ['ROLE_PATIENT', 'DASHBOARD.ROLE.PATIENT'],
    ];
    for (const [role, labelKey] of priority) {
      if (roles.includes(role)) return this.translate.instant(labelKey);
    }
    return this.translate.instant('PROFILE.TYPE_USER');
  }

  /** Show license number only for clinical staff roles in this session. */
  showLicenseNumber = computed(() => {
    const clinicalRoles = ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_LAB_SCIENTIST'];
    return this.auth.hasAnyRole(clinicalRoles) && !!this.user()?.licenseNumber;
  });

  memberSince(): string {
    const u = this.user();
    if (!u?.createdAt) return '';
    return frenchFirst(
      serverInstant(u.createdAt).toLocaleDateString(
        this.dateLocale(),
        inHospitalZone({
          year: 'numeric',
          month: 'long',
          day: 'numeric',
        }),
      ),
      this.dateLocale(),
    );
  }

  lastLogin(): string {
    const u = this.user();
    if (!u?.lastLoginAt) return this.translate.instant('PROFILE.NEVER');
    return frenchFirst(
      serverInstant(u.lastLoginAt).toLocaleString(
        this.dateLocale(),
        inHospitalZone({
          year: 'numeric',
          month: 'short',
          day: 'numeric',
          hour: '2-digit',
          minute: '2-digit',
        }),
      ),
      this.dateLocale(),
    );
  }

  securityScore = computed(() => {
    const c = this.credentials();
    if (!c) return 0;
    let score = 20; // base: account active
    if (!c.forcePasswordChange) score += 20;
    if (c.hasPrimaryMfa) score += 30;
    if (c.verifiedMfaCount > 0) score += 10;
    return Math.round((score / 80) * 100);
  });

  securityScoreColor = computed(() => {
    const s = this.securityScore();
    if (s >= 80) return '#059669';
    if (s >= 50) return '#d97706';
    return '#dc2626';
  });

  securityScoreLabel(): string {
    const s = this.securityScore();
    if (s >= 80) return this.translate.instant('PROFILE.SCORE_EXCELLENT');
    if (s >= 50) return this.translate.instant('PROFILE.SCORE_GOOD');
    return this.translate.instant('PROFILE.SCORE_NEEDS_ATTENTION');
  }

  accountAge(): string {
    const u = this.user();
    if (!u?.createdAt) return '';
    const created = serverInstant(u.createdAt);
    const now = new Date();
    const diffMs = now.getTime() - created.getTime();
    const days = Math.floor(diffMs / (1000 * 60 * 60 * 24));
    if (days < 1) return this.translate.instant('PROFILE.AGE_TODAY');
    if (days < 30) {
      return this.translate.instant(days > 1 ? 'PROFILE.AGE_DAYS' : 'PROFILE.AGE_DAY', {
        count: days,
      });
    }
    const months = Math.floor(days / 30);
    if (months < 12) {
      return this.translate.instant(months > 1 ? 'PROFILE.AGE_MONTHS' : 'PROFILE.AGE_MONTH', {
        count: months,
      });
    }
    const years = Math.floor(months / 12);
    return this.translate.instant(years > 1 ? 'PROFILE.AGE_YEARS' : 'PROFILE.AGE_YEAR', {
      count: years,
    });
  }

  /* ── Inline MFA Enrollment ── */
  mfaStep = signal<'idle' | 'stepup' | 'qr' | 'verify' | 'backup'>('idle');
  mfaLoading = signal(false);
  mfaError = signal('');
  mfaEnrollment = signal<MfaEnrollmentResponse | null>(null);
  mfaTotpCode = '';
  /** Replacing the authenticator: a current code from it, or an unused backup code. */
  mfaStepUpCode = '';
  /** The flow in progress replaces an active authenticator, which works until it is confirmed. */
  mfaReplacing = signal(false);

  /**
   * An authenticator app the server counts as active: it can be replaced
   * (with the step-up), not set up again. The server decides; the portal does
   * not re-derive the rule from the other fields.
   */
  hasActiveTotp(): boolean {
    return (this.credentials()?.mfaEnrollments ?? []).some(
      (m) => m.method === 'TOTP' && m.active === true,
    );
  }

  startMfaReplacement(): void {
    this.mfaStepUpCode = '';
    this.mfaError.set('');
    this.mfaRemoving.set(false);
    this.mfaReplacing.set(true);
    this.mfaStep.set('stepup');
  }

  /** QA r64: the step-up panel removes the authenticator instead of replacing it. */
  readonly mfaRemoving = signal(false);

  /** QA r64: turn two-step verification off, after a current code or an unused backup code. */
  startMfaRemoval(): void {
    this.mfaStepUpCode = '';
    this.mfaError.set('');
    this.mfaReplacing.set(false);
    this.mfaRemoving.set(true);
    this.mfaStep.set('stepup');
  }

  /**
   * QA D2403: one status for the whole section, from the same rule the server signs in with (an
   * active authenticator), so the list and the summary never disagree: on, set-up not finished, or off.
   */
  mfaState(): 'ACTIVE' | 'PENDING' | 'OFF' {
    if (this.hasActiveTotp()) return 'ACTIVE';
    return (this.credentials()?.mfaEnrollments ?? []).length > 0 ? 'PENDING' : 'OFF';
  }

  /** QA D2403: the method in plain words (« Application d'authentification »), never « TOTP ». */
  mfaMethodKey(method: string): string {
    switch (method) {
      case 'SMS':
        return 'PROFILE.MFA_METHOD_SMS';
      case 'EMAIL':
        return 'PROFILE.MFA_METHOD_EMAIL';
      case 'TOTP':
        return 'PROFILE.MFA_METHOD_TOTP';
      default:
        return 'PROFILE.MFA_METHOD_OTHER';
    }
  }

  private async removeOwnMfa(code: string): Promise<void> {
    // QA CX-010: turning off a protection is asked first.
    const confirmed = await this.confirm.ask({
      titleKey: 'PROFILE.MFA_REMOVE',
      messageKey: 'PROFILE.MFA_REMOVE_ASK',
      confirmKey: 'PROFILE.MFA_REMOVE_CONFIRM',
    });
    if (!confirmed) return;
    this.mfaLoading.set(true);
    this.mfaError.set('');
    this.mfaService.removeOwn(code).subscribe({
      next: () => {
        this.mfaLoading.set(false);
        this.finishMfaEnrollment();
        this.toast.success(this.translate.instant('PROFILE.MFA_REMOVED'));
        this.profileService.getCredentialHealth().subscribe({
          next: (creds) => this.credentials.set(creds),
        });
      },
      error: (err) => {
        const refusal = MFA_STEP_UP_MESSAGES[err?.error?.code as string];
        this.mfaError.set(
          refusal
            ? this.translate.instant(refusal)
            : (refusalReason(err) ?? this.translate.instant('PROFILE.MFA_REMOVE_FAILED')),
        );
        this.mfaLoading.set(false);
      },
    });
  }

  submitMfaStepUp(): void {
    const code = this.mfaStepUpCode.trim();
    if (!code) {
      // QA D1306 (round 28): the code box is marked, not only the banner.
      const message = this.translate.instant('PROFILE.MFA_STEPUP_REQUIRED');
      refuseFields(this.host.nativeElement, MFA_STEPUP_IDS, MFA_STEPUP_IDS, message);
      this.mfaError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], MFA_STEPUP_IDS, '');
    if (this.mfaRemoving()) {
      void this.removeOwnMfa(code);
      return;
    }
    this.requestEnrollment(code);
  }

  cancelMfaReplacement(): void {
    this.finishMfaEnrollment();
  }

  startMfaEnrollment(): void {
    this.mfaReplacing.set(false);
    this.requestEnrollment();
  }

  private requestEnrollment(stepUpCode?: string): void {
    this.mfaLoading.set(true);
    this.mfaError.set('');
    this.mfaService.enroll(stepUpCode).subscribe({
      next: (res) => {
        this.mfaStepUpCode = '';
        this.mfaEnrollment.set(res);
        this.mfaStep.set('qr');
        this.mfaLoading.set(false);
      },
      error: (err) => {
        const code = err?.error?.code as string | undefined;
        const refusal = MFA_STEP_UP_MESSAGES[code as string];
        // The page thought there was no active authenticator (stale data:
        // one was confirmed in another tab), but the server asks for the
        // step-up: show the code field instead of a dead "Set up" button.
        if (code === 'mfa.stepup.required' && this.mfaStep() !== 'stepup') {
          this.mfaReplacing.set(true);
          this.mfaStep.set('stepup');
        }
        this.mfaError.set(
          refusal
            ? this.translate.instant(refusal)
            : (refusalReason(err) ?? this.translate.instant('PROFILE.MFA_ENROLL_FAILED')),
        );
        this.mfaLoading.set(false);
      },
    });
  }

  verifyMfaCode(): void {
    if (!this.mfaTotpCode || this.mfaTotpCode.length < 6) {
      // QA D1306 (round 28): the code box is marked, not only the banner.
      const message = this.translate.instant('PROFILE.MFA_CODE_LENGTH');
      refuseFields(this.host.nativeElement, MFA_TOTP_IDS, MFA_TOTP_IDS, message);
      this.mfaError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], MFA_TOTP_IDS, '');
    this.mfaLoading.set(true);
    this.mfaError.set('');
    this.mfaService.verifyEnrollment(this.mfaTotpCode).subscribe({
      next: () => {
        this.mfaStep.set('backup');
        this.mfaLoading.set(false);
        this.toast.success(this.translate.instant('PROFILE.MFA_ENROLLED'));
        // Refresh credential health to update the MFA status display
        this.profileService.getCredentialHealth().subscribe({
          next: (creds) => this.credentials.set(creds),
        });
      },
      error: (err) => {
        this.mfaError.set(
          refusalReason(err) ?? this.translate.instant('PROFILE.MFA_CODE_REJECTED'),
        );
        this.mfaLoading.set(false);
      },
    });
  }

  finishMfaEnrollment(): void {
    this.mfaStep.set('idle');
    this.mfaEnrollment.set(null);
    this.mfaTotpCode = '';
    this.mfaStepUpCode = '';
    this.mfaReplacing.set(false);
    this.mfaRemoving.set(false);
    this.mfaError.set('');
  }

  copyMfaBackupCodes(): void {
    const codes = this.mfaEnrollment()?.backupCodes ?? [];
    navigator.clipboard.writeText(codes.join('\n')).catch(() => {
      /* ignore */
    });
    this.toast.success(this.translate.instant('PROFILE.BACKUP_CODES_COPIED'));
  }

  /* ── Recovery Contacts ── */
  showAddRecovery = signal(false);
  newRecoveryType = signal<'EMAIL' | 'PHONE'>('EMAIL');
  newRecoveryValue = signal('');
  newRecoveryPrimary = signal(false);
  recoverySaving = signal(false);
  recoveryError = signal('');

  /**
   * D2000: the server can text a PHONE recovery contact its code only when an
   * SMS transport is configured (the signal the desk's "verify phone" uses).
   * Without it the phone option is not offered: a code that never leaves the
   * server must not be promised.
   */
  phoneRecoveryAvailable = computed(() => this.credentials()?.phoneRecoveryAvailable === true);

  /* ── Recovery Contact Verification ── */
  verifyingContactId = signal<string | null>(null);
  verificationCode = signal('');
  verificationSending = signal(false);
  verificationError = signal('');
  verificationCodeSent = signal(false);
  private confirmedRecoveryContact: { id: string; value: string } | null = null;

  async confirmRecoveryContact(contact: RecoveryContact): Promise<void> {
    if (!contact.id || this.verificationSending()) return;
    const id = contact.id;
    const value = contact.contactValue;
    const confirmed = await this.confirm.ask({
      titleKey: 'PROFILE.RECOVERY_CONFIRM_TITLE',
      messageKey: 'PROFILE.RECOVERY_CONFIRM_ADDRESS',
      params: { contact: value },
      confirmKey: 'PROFILE.RECOVERY_SEND_CODE',
    });
    if (
      !confirmed ||
      !this.credentials()?.recoveryContacts.some(
        (current) => current.id === id && current.contactValue === value,
      )
    )
      return;
    this.confirmedRecoveryContact = { id, value };
    this.sendVerificationCode(contact);
  }

  openAddRecovery(): void {
    this.showAddRecovery.set(true);
    this.newRecoveryType.set('EMAIL');
    this.newRecoveryValue.set('');
    this.newRecoveryPrimary.set(false);
    this.recoveryError.set('');
  }

  cancelAddRecovery(): void {
    this.showAddRecovery.set(false);
    this.recoveryError.set('');
  }

  saveRecoveryContact(): void {
    const value = this.newRecoveryValue().trim();
    if (!value) {
      // QA D1303 (D1306 class): the value box is marked and focused, not
      // only the message above it.
      const message = this.translate.instant('PROFILE.RECOVERY_VALUE_REQUIRED');
      refuseFields(this.host.nativeElement, ['recovery-value'], ['recovery-value'], message);
      this.recoveryError.set(message);
      return;
    }
    // D2000 (owner request): a recovery contact is a second way in, so it
    // cannot be the email or phone the user already signs in with. The
    // server refuses it too; saying so here keeps the typed value in place.
    if (this.isSignInIdentifier(this.newRecoveryType(), value)) {
      const message = this.translate.instant('PROFILE.RECOVERY_SAME_AS_SIGN_IN');
      refuseFields(this.host.nativeElement, ['recovery-value'], ['recovery-value'], message);
      this.recoveryError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], ['recovery-value'], '');
    this.recoverySaving.set(true);
    this.recoveryError.set('');

    const existing = (this.credentials()?.recoveryContacts ?? []).map((rc) => ({
      contactType: rc.contactType,
      contactValue: rc.contactValue,
      primaryContact: this.newRecoveryPrimary() ? false : rc.primaryContact,
    }));

    const payload = [
      ...existing,
      {
        contactType: this.newRecoveryType(),
        contactValue: value,
        primaryContact: this.newRecoveryPrimary(),
      },
    ];

    this.profileService.updateRecoveryContacts(payload).subscribe({
      next: () => {
        this.recoverySaving.set(false);
        this.showAddRecovery.set(false);
        this.toast.success(this.translate.instant('PROFILE.RECOVERY_ADDED'));
        this.profileService.getCredentialHealth().subscribe({
          next: (creds) => this.credentials.set(creds),
        });
      },
      error: (err) => {
        this.recoverySaving.set(false);
        this.recoveryError.set(
          refusalReason(err) ?? this.translate.instant('PROFILE.RECOVERY_SAVE_FAILED'),
        );
      },
    });
  }

  /**
   * Same rule as the server: an email equal ignoring case and spaces; a
   * phone with the same last eight digits (the subscriber number, whatever
   * country code or leading zero was typed).
   */
  private isSignInIdentifier(type: 'EMAIL' | 'PHONE', value: string): boolean {
    const u = this.user();
    if (!u) return false;
    if (type === 'EMAIL') {
      const own = (u.email ?? '').trim().toLowerCase();
      return own !== '' && own === value.trim().toLowerCase();
    }
    const tail = (raw: string | undefined | null): string => {
      const digits = (raw ?? '').replace(/\D/g, '');
      return digits.length >= 8 ? digits.slice(-8) : '';
    };
    const own = tail(u.phoneNumber);
    return own !== '' && own === tail(value);
  }

  /** QA D1430 sibling: the gate now sees this write; a recovery contact is not removed on one click. */
  async removeRecoveryContact(contact: RecoveryContact): Promise<void> {
    const confirmed = await this.confirm.ask({
      titleKey: 'PROFILE.RECOVERY_REMOVE_CONFIRM',
      confirmKey: 'COMMON.REMOVE',
    });
    if (!confirmed) return;
    this.recoverySaving.set(true);
    const remaining = (this.credentials()?.recoveryContacts ?? [])
      .filter((rc) => rc.id !== contact.id)
      .map((rc) => ({
        contactType: rc.contactType,
        contactValue: rc.contactValue,
        primaryContact: rc.primaryContact,
      }));

    this.profileService.updateRecoveryContacts(remaining).subscribe({
      next: () => {
        this.recoverySaving.set(false);
        this.toast.success(this.translate.instant('PROFILE.RECOVERY_REMOVED'));
        this.profileService.getCredentialHealth().subscribe({
          next: (creds) => this.credentials.set(creds),
        });
      },
      error: (err) => {
        this.recoverySaving.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PROFILE.RECOVERY_REMOVE_FAILED'),
        );
      },
    });
  }

  sendVerificationCode(contact: RecoveryContact): void {
    if (!contact.id || this.verificationSending()) return;
    if (
      this.confirmedRecoveryContact?.id !== contact.id ||
      this.confirmedRecoveryContact?.value !== contact.contactValue
    )
      return;
    if (this.verifyingContactId() !== contact.id) {
      this.verificationCode.set('');
      this.verificationCodeSent.set(false);
    }
    this.verifyingContactId.set(contact.id);
    this.verificationError.set('');
    this.verificationSending.set(true);

    this.profileService.sendRecoveryVerificationCode(contact.id, contact.contactValue).subscribe({
      next: () => {
        this.verificationSending.set(false);
        this.verificationCodeSent.set(true);
        this.verificationCode.set('');
        this.toast.success(
          this.translate.instant('PROFILE.VERIFICATION_CODE_SENT', {
            contact: contact.contactValue,
          }),
        );
      },
      error: (err) => {
        this.verificationSending.set(false);
        this.verificationError.set(
          refusalReason(err) ?? this.translate.instant('PROFILE.VERIFICATION_SEND_FAILED'),
        );
      },
    });
  }

  submitVerificationCode(): void {
    const contactId = this.verifyingContactId();
    const code = this.verificationCode().trim();
    if (!contactId || !code) return;

    this.verificationSending.set(true);
    this.verificationError.set('');

    this.profileService.verifyRecoveryContact(contactId, code).subscribe({
      next: () => {
        this.verificationSending.set(false);
        this.verifyingContactId.set(null);
        this.verificationCodeSent.set(false);
        this.toast.success(this.translate.instant('PROFILE.RECOVERY_VERIFIED'));
        this.profileService.getCredentialHealth().subscribe({
          next: (creds) => this.credentials.set(creds),
        });
      },
      error: (err) => {
        this.verificationSending.set(false);
        this.verificationError.set(
          refusalReason(err) ?? this.translate.instant('PROFILE.VERIFICATION_FAILED'),
        );
      },
    });
  }

  cancelVerification(): void {
    this.confirmedRecoveryContact = null;
    this.verifyingContactId.set(null);
    this.verificationCode.set('');
    this.verificationError.set('');
    this.verificationCodeSent.set(false);
  }

  /* ── Lifecycle ── */
  ngOnInit(): void {
    // Honor /profile?tab=security|edit|activity from the Settings hub so
    // the shortcuts there land on the requested tab instead of always on
    // the Overview view.
    this.route.queryParamMap.subscribe((params) => {
      const requested = params.get('tab') as ProfileTab | null;
      if (requested && ProfileComponent.VALID_TABS.includes(requested)) {
        this.activeTab.set(requested);
        this.arrivalTab.set(requested);
      }
    });
    this.loadProfile();
  }

  /* ── Data Loading ── */
  private loadProfile(): void {
    this.loading.set(true);

    // Prefer the user ID from the JWT token (always authoritative)
    const jwtUserId = this.auth.getUserId();
    const storedProfile = this.auth.getUserProfile();
    const userId = jwtUserId ?? storedProfile?.id;

    if (!userId) {
      this.toast.error(this.translate.instant('PROFILE.LOAD_FAILED'));
      this.router.navigateByUrl('/login');
      return;
    }

    let pending = 3;
    const done = () => {
      if (--pending <= 0) this.loading.set(false);
    };

    // 1. Full profile from /users/:id
    this.profileService.getUserProfile(userId).subscribe({
      next: (profile) => {
        this.user.set(profile);
        this.nationalUniqueIdMasked.set(null);
        if (this.isPatientOnly()) {
          this.patientPortal.getMyProfile().subscribe({
            next: (patient) =>
              this.nationalUniqueIdMasked.set(patient.nationalUniqueIdMasked ?? null),
            error: () => this.nationalUniqueIdMasked.set(null),
          });
        }
        this.resetEditForm(profile);

        // Sync stored profile ID if stale
        // Only while the stored profile is still the one read above: after a sign-out, or once
        // another account signed in, a late answer changes no stored profile.
        if (
          storedProfile &&
          storedProfile.id !== profile.id &&
          this.auth.getUserProfile() === storedProfile
        ) {
          storedProfile.id = profile.id;
          this.auth.setUserProfile(storedProfile);
        }
        done();
      },
      error: () => {
        // Fallback to stored profile
        if (storedProfile) {
          this.user.set(this.storedToUserProfile(storedProfile));
          this.resetEditForm(this.user()!);
        }
        done();
      },
    });

    // 2. Credential health
    this.profileService.getCredentialHealth().subscribe({
      next: (creds) => {
        this.credentials.set(creds);
        done();
      },
      error: () => done(),
    });

    // 3. Role assignments
    this.profileService.getAssignments().subscribe({
      next: (assignments) => {
        this.assignments.set(assignments);
        done();
      },
      error: () => done(),
    });
  }

  loadActivity(): void {
    const u = this.user();
    if (!u) return;
    this.activityLoading.set(true);
    this.profileService.getActivityLog(u.id).subscribe({
      next: (res) => {
        this.activityLog.set(res.content ?? []);
        this.activityLoading.set(false);
      },
      error: () => {
        this.activityLog.set([]);
        this.activityLoading.set(false);
      },
    });
  }

  /* ── Tab Navigation ── */
  switchTab(tab: ProfileTab): void {
    this.activeTab.set(tab);
    if (tab === 'activity' && this.activityLog().length === 0) {
      this.loadActivity();
    }
  }

  /* ── Edit Profile ── */
  private resetEditForm(profile: UserProfile): void {
    this.editForm.set({
      firstName: profile.firstName ?? '',
      lastName: profile.lastName ?? '',
      email: profile.email ?? '',
      phoneNumber: profile.phoneNumber ?? '',
      username: profile.username ?? '',
    });
    this.emailChangePassword.set('');
    this.formDirty.set(false);
  }

  markDirty(): void {
    this.formDirty.set(true);
  }

  updateField(field: keyof ProfileUpdateRequest, value: string): void {
    this.editForm.update((f) => ({ ...f, [field]: value }));
    this.formDirty.set(true);
  }

  cancelEdit(): void {
    const u = this.user();
    if (u) this.resetEditForm(u);
    this.activeTab.set('overview');
  }

  /**
   * Saves the profile. Names and phone go through the profile PUT, with the
   * email the account has now (the PUT refuses an email change). A changed
   * email is then REQUESTED through its own endpoint, with the current
   * password: the server sends a code to the new address, and the email only
   * changes when {@link confirmEmailChange} sends that code back.
   *
   * Each step reports its own outcome: a saved name is not reported as a
   * failure because the email step was refused, and a sent code is not
   * reported as a changed email.
   */
  /**
   * QA D1170: a blank first or last name. The server skipped it and answered
   * "Profile updated" while keeping the old name; the form now names the field.
   */
  blankName(): boolean {
    const data = this.editForm();
    return !(data.firstName ?? '').trim() || !(data.lastName ?? '').trim();
  }

  saveProfile(): void {
    const u = this.user();
    if (!u || this.saving() || this.blankName() || this.emailClearedOnly()) return;
    if (this.emailCleared()) {
      // QA D1228: the rest is saved; the reader is told the address stays.
      this.toast.info(this.translate.instant('PROFILE.EMAIL_CANNOT_CLEAR'));
    }

    const data = this.editForm();
    const emailChanged = this.emailChanged();
    // Captured now: saving the names resets the form, which clears the
    // password field before the email step would read it.
    const password = this.emailChangePassword();
    const newEmail = (data.email ?? '').trim();
    if (emailChanged && !password) {
      // QA D1306 (round 28): the password box is marked, not only a toast.
      const message = this.translate.instant('PROFILE.EMAIL_CHANGE_PASSWORD_REQUIRED');
      refuseFields(this.host.nativeElement, EMAIL_PASSWORD_IDS, EMAIL_PASSWORD_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], EMAIL_PASSWORD_IDS, '');
    const phoneChanged = (data.phoneNumber ?? '') !== (u.phoneNumber ?? '');

    this.saving.set(true);
    // QA D939: an account with no phone cannot be put back (a blank phone is not
    // written), so there the record takes the phone first and the account follows.
    if (
      phoneChanged &&
      this.isPatientOnly() &&
      !(u.phoneNumber ?? '').trim() &&
      (data.phoneNumber ?? '').trim()
    ) {
      // The record's phone is read first, so a refused account save can give it back.
      this.patientPortal.getMyProfile().subscribe({
        next: (record) =>
          this.saveRecordThenAccount(
            u,
            data,
            emailChanged,
            newEmail,
            password,
            record?.phoneNumberPrimary,
          ),
        error: () => this.saveRecordThenAccount(u, data, emailChanged, newEmail, password),
      });
      return;
    }
    this.saveAccount(u, data, emailChanged, newEmail, password, phoneChanged);
  }

  /**
   * QA D939, an account with no phone: the record takes the phone, then the
   * account; if the account refuses it (another account's phone), the record
   * gets its previous phone back, so the two never differ.
   */
  private saveRecordThenAccount(
    u: UserProfile,
    data: ProfileUpdateRequest,
    emailChanged: boolean,
    newEmail: string,
    password: string,
    recordPhoneBefore?: string | null,
  ): void {
    const previous = (recordPhoneBefore ?? '').trim();
    this.patientPortal.updateMyProfile({ phoneNumberPrimary: data.phoneNumber!.trim() }).subscribe({
      next: () =>
        this.saveAccount(u, data, emailChanged, newEmail, password, false, () => {
          if (previous) {
            this.patientPortal.updateMyProfile({ phoneNumberPrimary: previous }).subscribe({
              error: (err: unknown) =>
                this.toast.error(
                  refusalReason(err) ?? this.translate.instant('PROFILE.RECORD_PHONE_SYNC_FAILED'),
                ),
            });
          }
        }),
      error: (err) => {
        this.saving.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PROFILE.RECORD_PHONE_SYNC_FAILED'),
        );
      },
    });
  }

  /** The account part of {@link saveProfile}: names and phone, then the e-mail step. */
  private saveAccount(
    u: UserProfile,
    data: ProfileUpdateRequest,
    emailChanged: boolean,
    newEmail: string,
    password: string,
    phoneChanged = false,
    undoRecordPhone?: () => void,
  ): void {
    const detailsChanged =
      (data.firstName ?? '') !== (u.firstName ?? '') ||
      (data.lastName ?? '') !== (u.lastName ?? '') ||
      (data.phoneNumber ?? '') !== (u.phoneNumber ?? '');
    if (detailsChanged) {
      this.profileService.updateProfile(u.id, { ...data, email: u.email }).subscribe({
        next: (updated) => {
          // QA D939: a patient's phone also lives on the record the hospital
          // calls. The record follows the account; if it refuses (another
          // patient's phone) the account phone is put back, so the two never differ.
          if (phoneChanged && this.isPatientOnly() && (updated.phoneNumber ?? '').trim()) {
            this.syncRecordPhone(u, updated, emailChanged, newEmail, password);
            return;
          }
          // (An account with no phone before took the record first, in saveProfile.)
          this.applySavedProfile(updated);
          this.toast.success(this.translate.instant('PROFILE.UPDATED'));
          if (emailChanged) {
            this.requestEmailChange(newEmail, password);
          } else {
            this.saving.set(false);
          }
        },
        error: (err) => {
          undoRecordPhone?.();
          this.saving.set(false);
          this.toast.error(refusalReason(err) ?? this.translate.instant('PROFILE.UPDATE_FAILED'));
        },
      });
    } else if (emailChanged) {
      this.requestEmailChange(newEmail, password);
    } else {
      // QA D1228: a save that changes nothing says so, never nothing at all.
      this.saving.set(false);
      this.toast.info(this.translate.instant('SUBMIT_GUARD.NO_CHANGES'));
    }
  }

  /** QA D939: the record takes the account's new phone, or the account gets its old one back. */
  private syncRecordPhone(
    before: UserProfile,
    updated: UserProfile,
    emailChanged: boolean,
    newEmail: string,
    password: string,
  ): void {
    this.patientPortal
      .updateMyProfile({ phoneNumberPrimary: updated.phoneNumber!.trim() })
      .subscribe({
        next: () => {
          this.applySavedProfile(updated);
          this.toast.success(this.translate.instant('PROFILE.UPDATED'));
          if (emailChanged) {
            this.requestEmailChange(newEmail, password);
          } else {
            this.saving.set(false);
          }
        },
        error: (err) => {
          const refusal =
            refusalReason(err) ?? this.translate.instant('PROFILE.RECORD_PHONE_SYNC_FAILED');
          this.profileService
            .updateProfile(before.id, {
              firstName: updated.firstName,
              lastName: updated.lastName,
              phoneNumber: before.phoneNumber,
              email: before.email,
            })
            .subscribe({
              next: (restored) => {
                this.applySavedProfile(restored);
                this.saving.set(false);
                this.toast.error(refusal);
              },
              error: (err: unknown) => {
                this.applySavedProfile(updated);
                this.saving.set(false);
                this.toast.error(
                  refusalReason(err) ?? this.translate.instant('PROFILE.RECORD_PHONE_SYNC_FAILED'),
                );
              },
            });
        },
      });
  }

  /** Step 1 of an email change: the server sends a code to the new address. */
  private requestEmailChange(newEmail: string, password: string): void {
    this.profileService.changeOwnEmail(password, newEmail).subscribe({
      next: (res) => {
        this.saving.set(false);
        this.emailChangePassword.set('');
        this.emailCode.set('');
        this.pendingEmail.set(newEmail);
        // QUEUED is the normal answer: the code mail goes out from the
        // server's mail outbox a few seconds later.
        const sent = (res?.delivery ?? []).some(
          (d) => d.outcome === 'QUEUED' || d.outcome === 'SENT',
        );
        if (sent) {
          this.toast.info(this.translate.instant('PROFILE.EMAIL_CODE_SENT', { email: newEmail }));
        } else {
          this.toast.warning(this.translate.instant('PROFILE.VERIFICATION_SEND_FAILED'));
        }
      },
      error: (err) => {
        this.saving.set(false);
        this.toast.error(refusalReason(err) ?? this.translate.instant('PROFILE.UPDATE_FAILED'));
      },
    });
  }

  /** Step 2: the code from the new address. Only now does the email change. */
  confirmEmailChange(): void {
    const u = this.user();
    const newEmail = this.pendingEmail();
    const code = this.emailCode().trim();
    if (!u || !newEmail || !code || this.confirmingEmail()) return;

    this.confirmingEmail.set(true);
    this.profileService.confirmOwnEmailChange(code).subscribe({
      next: () => {
        this.confirmingEmail.set(false);
        this.pendingEmail.set(null);
        this.emailCode.set('');
        const applied = newEmail.toLowerCase();
        this.applySavedProfile({ ...u, email: applied });
        this.toast.success(this.translate.instant('PROFILE.EMAIL_CHANGED'));
      },
      error: (err) => {
        this.confirmingEmail.set(false);
        // 410: nothing is waiting any more (expired, or cancelled by too many
        // wrong codes). Drop the code form; a new request starts over.
        if (err?.status === 410) {
          this.pendingEmail.set(null);
          this.emailCode.set('');
          const current = this.user();
          if (current) this.resetEditForm(current);
        }
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PROFILE.VERIFICATION_FAILED'),
        );
      },
    });
  }

  /** Drop the pending change on this page; the server's code expires on its own. */
  cancelEmailChange(): void {
    this.pendingEmail.set(null);
    this.emailCode.set('');
    const u = this.user();
    if (u) this.resetEditForm(u);
  }

  /**
   * Changes the stored login profile only while it is still the account this page shows: after a
   * sign-out, or once another account signed in, a late answer changes no stored profile.
   */
  private updateStoredProfile(
    ownerId: string | undefined,
    change: (stored: LoginUserProfile) => void,
  ): void {
    const stored = this.auth.getUserProfile();
    if (!stored || !ownerId || stored.id !== ownerId) return;
    change(stored);
    this.auth.setUserProfile(stored);
  }

  /** Show a profile the server now holds, and keep the stored login profile in step. */
  private applySavedProfile(updated: UserProfile): void {
    this.user.set(updated);
    this.resetEditForm(updated);
    this.updateStoredProfile(updated.id, (stored) => {
      stored.firstName = updated.firstName;
      stored.lastName = updated.lastName;
      stored.email = updated.email;
      stored.phoneNumber = updated.phoneNumber;
      stored.profileImageUrl = updated.profileImageUrl;
    });
  }

  /* ── Avatar ── */
  onAvatarFileSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input?.files?.[0];
    if (!file) return;

    // Validate file
    const maxSize = 5 * 1024 * 1024; // 5MB
    if (file.size > maxSize) {
      this.toast.error(this.translate.instant('PROFILE.PHOTO_TOO_LARGE'));
      return;
    }
    if (!file.type.startsWith('image/')) {
      this.toast.error(this.translate.instant('PROFILE.PHOTO_NOT_IMAGE'));
      return;
    }

    this.uploadingAvatar.set(true);
    this.profileService.uploadAvatar(file).subscribe({
      next: (res) => {
        this.uploadingAvatar.set(false);
        const u = this.user();
        if (u) {
          this.user.set({ ...u, profileImageUrl: res.imageUrl });
        }
        // Update stored profile
        this.updateStoredProfile(u?.id, (stored) => {
          stored.profileImageUrl = res.imageUrl;
        });
        this.toast.success(this.translate.instant('PROFILE.PHOTO_UPDATED'));
      },
      error: (err) => {
        this.uploadingAvatar.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PROFILE.PHOTO_UPLOAD_FAILED'),
        );
      },
    });
    // Reset input so same file can be selected again
    input.value = '';
  }

  removeAvatar(): void {
    if (this.uploadingAvatar()) return;
    this.uploadingAvatar.set(true);
    this.profileService.deleteAvatar().subscribe({
      next: () => {
        this.uploadingAvatar.set(false);
        const u = this.user();
        if (u) {
          this.user.set({ ...u, profileImageUrl: undefined });
        }
        this.updateStoredProfile(u?.id, (stored) => {
          stored.profileImageUrl = undefined;
        });
        this.toast.success(this.translate.instant('PROFILE.PHOTO_REMOVED'));
      },
      error: (err: unknown) => {
        this.uploadingAvatar.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PROFILE.PHOTO_REMOVE_FAILED'),
        );
      },
    });
  }

  /* ── Security Actions ── */
  /**
   * Self-service password change (D38): an administrator-set password forces a
   * change, and the profile is where the holder makes it outside first login.
   */
  changePassword(): void {
    const current = this.pwdCurrent();
    const next = this.pwdNew();
    if (next.length < 8) {
      // QA D1281 class: the short password is marked where it is typed.
      const message = this.translate.instant('PROFILE.PASSWORD_TOO_SHORT');
      refuseFields(this.host.nativeElement, ['pwdNew'], PASSWORD_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    // QA D1306 (round 28): a mismatch marks the confirmation, a reuse the new password.
    if (next !== this.pwdConfirm()) {
      const message = this.translate.instant('PROFILE.PASSWORD_MISMATCH');
      refuseFields(this.host.nativeElement, ['pwdConfirm'], PASSWORD_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    if (next === current) {
      const message = this.translate.instant('PROFILE.PASSWORD_SAME_AS_CURRENT');
      refuseFields(this.host.nativeElement, ['pwdNew'], PASSWORD_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], PASSWORD_FIELD_IDS, '');
    this.changingPassword.set(true);
    this.profileService
      .changePassword(current, next)
      .pipe(finalize(() => this.changingPassword.set(false)))
      .subscribe({
        next: () => {
          this.pwdCurrent.set('');
          this.pwdNew.set('');
          this.pwdConfirm.set('');
          this.credentials.update((c) => (c ? { ...c, forcePasswordChange: false } : c));
          this.toast.success(this.translate.instant('PROFILE.PASSWORD_CHANGED'));
          // QA D114: the server now refuses every token issued before the change,
          // this session's included, so sign in again with the new password.
          this.auth.logout();
          void this.router.navigateByUrl('/login');
        },
        error: (err: { status?: number }) => {
          // D2001: a locked account (too many wrong passwords) — the server's
          // message is the sign-in's, already in the user's language.
          const locked = err?.status === 423 ? refusalReason(err) : null;
          if (locked !== null) {
            refuseFields(this.host.nativeElement, ['pwdCurrent'], ['pwdCurrent'], locked);
            this.toast.error(locked);
            return;
          }
          // The server's own reason for refusing the new password (too common,
          // built on the account's name…), under the field it is about.
          const refused = err?.status === 400 ? refusalReason(err) : null;
          if (refused) {
            refuseFields(this.host.nativeElement, ['pwdNew'], ['pwdNew'], refused);
            this.toast.error(refused);
            return;
          }
          let key = 'PROFILE.PASSWORD_CHANGE_FAILED';
          if (err?.status === 401) {
            key = 'PROFILE.PASSWORD_CURRENT_WRONG';
          } else if (err?.status === 400) {
            key = 'PROFILE.PASSWORD_CHANGE_REFUSED';
          }
          this.toast.error(this.translate.instant(key));
        },
      });
  }

  requestPasswordReset(): void {
    const u = this.user();
    // QA D256: a phone-only account gets its link by SMS, not "no email on file".
    const request = u?.email
      ? this.profileService.requestPasswordReset(u.email)
      : u?.phoneNumber
        ? this.profileService.requestPasswordResetByPhone(u.phoneNumber)
        : null;
    if (!request) {
      this.toast.error(this.translate.instant('PROFILE.NO_EMAIL_ON_FILE'));
      return;
    }
    request.subscribe({
      next: () => this.toast.success(this.translate.instant('PROFILE.RESET_LINK_SENT')),
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PROFILE.RESET_REQUEST_FAILED'),
        ),
    });
  }

  /* ── Helpers ── */
  private storedToUserProfile(stored: LoginUserProfile): UserProfile {
    return {
      id: stored.id,
      username: stored.username,
      email: stored.email,
      firstName: stored.firstName ?? '',
      lastName: stored.lastName ?? '',
      phoneNumber: stored.phoneNumber,
      profileImageUrl: stored.profileImageUrl,
      active: stored.active,
      roles: (stored.roles ?? []).map((r) => ({ id: '', code: r, name: r })),
      profileType: stored.profileType,
      licenseNumber: stored.licenseNumber,
      roleName: stored.roleName,
      staffId: stored.staffId,
    };
  }

  /** QA D894: the activity's description in the reader's language, as on the audit log. */
  describeActivity(event: AuditEvent): string {
    if (
      this.isPatientOnly() &&
      event.eventType === 'DATA_ACCESS' &&
      event.entityType === 'IMAGING_REPORT' &&
      isPatientImagingSelfRead(event.eventDescription)
    ) {
      return this.translate.instant('PROFILE.IMAGING_SELF_READ');
    }
    return this.auditDescriptions.describe(event);
  }

  /** The device of a sign-in row ("Chrome, Windows"), which the server names in the row's details. */
  activityDevice(event: AuditEvent): string {
    const details = event.details ?? '';
    return details.startsWith('device=') ? details.slice('device='.length).trim() : '';
  }

  /** The address a row came from, when it is one a person can recognise (never an internal one). */
  activityAddress(event: AuditEvent): string {
    const address = (event.ipAddress ?? '').trim();
    return address && !isInternalAddress(address) ? address : '';
  }

  getActivityIcon(eventType: string): string {
    const map: Record<string, string> = {
      LOGIN: 'login',
      LOGOUT: 'logout',
      PASSWORD_RESET_REQUEST: 'lock_reset',
      PASSWORD_RESET_COMPLETE: 'lock_open',
      USER_CREATE: 'person_add',
      USER_UPDATE: 'edit',
      USER_DELETE: 'person_remove',
      PATIENT_CREATE: 'personal_injury',
      PATIENT_UPDATE: 'edit_note',
      APPOINTMENT_CREATE: 'event',
      APPOINTMENT_UPDATE: 'edit_calendar',
      ENCOUNTER_CREATE: 'swap_horiz',
      PRESCRIPTION_CREATE: 'medication',
      LAB_ORDER_CREATE: 'science',
    };
    return map[eventType] ?? 'history';
  }

  getActivityColor(eventType: string): string {
    if (eventType.includes('CREATE')) return '#059669';
    if (eventType.includes('UPDATE') || eventType.includes('EDIT')) return '#0e7c6b';
    if (eventType.includes('DELETE') || eventType.includes('REMOVE')) return '#dc2626';
    if (eventType.includes('LOGIN')) return '#6d28d9';
    if (eventType.includes('LOGOUT')) return '#64748b';
    if (eventType.includes('PASSWORD')) return '#d97706';
    return '#64748b';
  }

  /**
   * Locale-aware audit-event label. Same three-tier lookup as
   * {@link EnumLabelPipe}: `PORTAL.ENUM.AUDIT_EVENT_TYPE.*` first, then a
   * prettified fallback so an unmapped event never renders as a raw key.
   */
  formatTimestamp(ts: string): string {
    if (!ts) return '';
    const date = serverInstant(ts); // #948 review: eventTimestamp is UTC, zone-less
    const now = new Date();
    const diffMs = now.getTime() - date.getTime();
    const diffMin = Math.floor(diffMs / 60000);
    if (diffMin < 1) return this.translate.instant('PROFILE.TIME_JUST_NOW');
    if (diffMin < 60) {
      return this.translate.instant('PROFILE.TIME_MINUTES_AGO', { count: diffMin });
    }
    const diffHrs = Math.floor(diffMin / 60);
    if (diffHrs < 24) {
      return this.translate.instant('PROFILE.TIME_HOURS_AGO', { count: diffHrs });
    }
    const diffDays = Math.floor(diffHrs / 24);
    if (diffDays < 7) {
      return this.translate.instant('PROFILE.TIME_DAYS_AGO', { count: diffDays });
    }
    return frenchFirst(
      date.toLocaleDateString(
        this.dateLocale(),
        inHospitalZone({
          month: 'short',
          day: 'numeric',
          year: 'numeric',
        }),
      ),
      this.dateLocale(),
    );
  }

  /**
   * BCP-47 tag for `Intl` date formatting - the active UI language, never a
   * hard-coded 'en-US'. Falls back the same way {@link EnumLabelPipe} does so
   * the first paint (before a language is set) still formats.
   */
  private dateLocale(): string {
    return currentLocale();
  }
}

/** Loopback, private (RFC 1918), link-local and unique-local addresses: the platform's own network. */
export function isInternalAddress(address: string): boolean {
  const a = address.toLowerCase();
  if (a === '::1' || a.startsWith('fc') || a.startsWith('fd') || a.startsWith('fe80:')) return true;
  const v4 = /^(?:::ffff:)?(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}$/.exec(a);
  if (!v4) return false;
  const first = Number(v4[1]);
  const second = Number(v4[2]);
  return (
    first === 10 ||
    first === 127 ||
    (first === 172 && second >= 16 && second <= 31) ||
    (first === 192 && second === 168) ||
    (first === 169 && second === 254)
  );
}
