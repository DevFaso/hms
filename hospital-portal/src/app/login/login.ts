import {
  clearTenantBlock,
  pendingTenantBlock,
  tenantBlockMessage,
} from '../core/tenant-block-notice';
import { activationContactBody } from '../shared/activation-contact';
import { isPlatformBrowser } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import {
  AfterViewInit,
  afterNextRender,
  Component,
  ElementRef,
  inject,
  Injector,
  OnInit,
  PLATFORM_ID,
  ViewChild,
  ChangeDetectionStrategy,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterModule } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import { AuthService, type LoginUserProfile } from '../auth/auth.service';
import { OidcAuthService } from '../auth/oidc-auth.service';
import { safeReturnUrl } from '../auth/return-url';
import { SESSION_LIFETIME_REASON } from '../auth/session-lifetime';
import { RoleContextService } from '../core/role-context.service';
import { SessionScopeService } from '../core/session-scope.service';
import { BrandMarkComponent } from '../shared/brand-mark/brand-mark.component';
import { OfflineDeviceNoticeComponent } from '../offline/offline-device-notice.component';
import { LegalLinksComponent } from '../legal/legal-links';
import { toE164 } from '../shared/phone-number';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refuseFields } from '../shared/forms/invalid-fields';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { SUPPORTED_LANGS, storedLang, switchLanguage } from '../shared/i18n/app-locale';
import { environment } from '../../environments/environment';
import {
  clearIdleLock,
  readRememberedUsername,
  rememberUsername,
  takeSsoSignInRefused,
} from '../core/browser-storage';

const SUPER_ADMIN_ROLE = 'ROLE_SUPER_ADMIN';

@Component({
  selector: 'app-login',
  standalone: true,
  imports: [
    SubmitGuardDirective,
    ModalDialogDirective,
    FormsModule,
    RouterModule,
    TranslatePipe,
    BrandMarkComponent,
    LegalLinksComponent,
    RoleLabelPipe,
    OfflineDeviceNoticeComponent,
  ],
  templateUrl: './login.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: ['./login.scss'],
})
export class Login implements OnInit, AfterViewInit {
  /**
   * v1.0 row 11: keyboard-first staff (receptionists, data clerks) land
   * on /login on every shift change. Programmatic focus on
   * `#usernameInput` after the view paints — preferred over the HTML
   * `autofocus` attribute because `autofocus` fires before assistive
   * tech is ready and can steal focus mid-page-load. See
   * docs/ui/accessibility.md §6.8.
   */
  @ViewChild('usernameInput') private usernameInput?: ElementRef<HTMLInputElement>;
  @ViewChild('bootstrapPhoneInput') private bootstrapPhoneInput?: ElementRef<HTMLInputElement>;

  username = '';
  password = '';
  error = '';
  loading = false;
  /**
   * « Remember my username »: only the username is kept on this browser for
   * the next sign-in; the session itself always ends with the tab.
   */
  remember = false;
  showPassword = false;
  showBootstrapPassword = false;
  currentYear = new Date().getFullYear();

  /** The « Besoin d'aide » section: forgotten username, resend activation, activation code. */
  readonly helpOpen = signal(false);
  /** FR | EN | ES switch in the top-right corner: every language the portal ships. */
  readonly switchableLangs = SUPPORTED_LANGS;
  readonly currentLang = signal<string>(storedLang());
  /** Store badges are links only when the environment configures a URL; otherwise a « soon » label. */
  readonly appStoreUrl: string = environment.appStoreUrl;
  readonly playStoreUrl: string = environment.playStoreUrl;
  readonly supportEmail: string = environment.supportEmail;

  /** Multi-role selection state */
  roleSelectionMode = false;
  availableRoles: string[] = [];

  /** Bootstrap (first-time setup) state */
  bootstrapAllowed = false;
  bootstrapMode = false;
  bootstrapLoading = false;
  bootstrapSuccess = '';
  bootstrap = {
    username: '',
    email: '',
    password: '',
    confirmPassword: '',
    firstName: '',
    lastName: '',
    phoneNumber: '',
  };
  /**
   * QA D906: the phone field's own error, shown under it. A browser that
   * autofilled the e-mail address there used to get only the server's banner
   * at the top of the card, with nothing pointing at the field.
   */
  bootstrapPhoneError = '';

  /** Forgot-password state */
  forgotPasswordMode = false;
  forgotPasswordEmail = '';
  forgotPasswordLoading = false;
  forgotPasswordSuccess = '';
  forgotUsernameIdentifier = '';
  forgotUsernameLoading = false;
  forgotUsernameAck = '';

  /** Forgot-username state */
  forgotUsernameMode = false;

  // Resend activation e-mail (the third link under the form). The e-mail
  // activation link now lands on /verify; this is the way to get a fresh one
  // when the first never arrived or expired.
  resendActivationMode = false;
  resendActivationEmail = '';
  resendActivationLoading = false;
  resendActivationSuccess = '';

  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly auth = inject(AuthService);
  private readonly oidcAuth = inject(OidcAuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly injector = inject(Injector);
  private readonly hostEl = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly sessionScope = inject(SessionScopeService);
  private readonly translate = inject(TranslateService);
  private readonly confirmService = inject(ConfirmService);
  private readonly platformId = inject(PLATFORM_ID);
  private readonly isBrowser = isPlatformBrowser(this.platformId);

  /**
   * KC-2b: true when SSO is enabled <em>and</em> the issuer is reachable
   * (i.e. Keycloak discovery succeeded). Bound to the SSO button —
   * hides the button automatically when Keycloak is unreachable so the
   * user falls back to the legacy form rather than tripping over a 502.
   */
  get oidcLoginEnabled(): boolean {
    return this.oidcAuth.isAvailable();
  }

  /**
   * KC-2b: true when SSO was configured but discovery failed. Drives the
   * "temporarily unavailable" banner above the legacy form so the user
   * understands why the SSO button vanished.
   */
  get oidcDiscoveryFailed(): boolean {
    return this.oidcAuth.isEnabled() && this.oidcAuth.discoveryFailed();
  }

  /** KC-2b: kick off Authorization Code + PKCE — browser navigates to Keycloak. */
  loginWithKeycloak(): void {
    if (!this.isBrowser || !this.oidcLoginEnabled) return;
    clearTenantBlock();
    this.error = '';
    this.oidcAuth.login();
  }

  ngOnInit(): void {
    if (!this.isBrowser) return;
    const remembered = readRememberedUsername();
    if (remembered) {
      this.username = remembered;
      this.remember = true;
    }
    const reason = this.route.snapshot.queryParamMap.get('reason');
    // D2001: the lock screen signed the user out on the account lockout.
    if (reason === 'locked') {
      this.error = this.translate.instant('LOGIN.LOCKED_FROM_LOCK_SCREEN');
    }
    // The session ended a fixed time after its sign-in: say so, not "error".
    if (reason === SESSION_LIFETIME_REASON) {
      this.error = this.translate.instant('LOGIN.SESSION_LIFETIME_REACHED');
    }
    // QA PC-2 (r123): the session ended because the account's facility is suspended.
    this.showTenantBlock();
    // The identity provider's sign-in was refused twice (OidcAuthService.signInAgain).
    if (takeSsoSignInRefused()) {
      this.error = this.translate.instant('LOGIN.SSO_SIGN_IN_REFUSED');
    }
    // An account-link page sends its reader here for a new reset link.
    const forgot = this.route.snapshot.queryParamMap.get('forgot');
    if (forgot === 'password') {
      this.openForgotPassword();
    } else if (forgot === 'username') {
      this.helpOpen.set(true);
      this.openForgotUsername();
    } else if (forgot === 'activation') {
      this.helpOpen.set(true);
      this.openResendActivation();
    }
    this.checkBootstrapStatus();
  }

  /**
   * v1.0 row 11: focus the username input on initial paint. Skipped
   * when bootstrap or role-selection modes are active — those modes
   * render a different first field and we don't want to steal focus
   * from the field the user actually needs.
   */
  ngAfterViewInit(): void {
    if (!this.isBrowser) return;
    if (this.bootstrapMode || this.roleSelectionMode || this.forgotPasswordMode) return;
    // queueMicrotask defers one tick past Angular's first change-
    // detection cycle so the @ViewChild is populated.
    queueMicrotask(() => this.usernameInput?.nativeElement.focus({ preventScroll: true }));
  }

  toggleHelp(): void {
    this.helpOpen.update((open) => !open);
  }

  async switchLang(lang: string): Promise<void> {
    if (await switchLanguage(lang, this.translate, this.confirmService)) {
      this.currentLang.set(storedLang());
    }
  }

  /** Check if the system needs initial setup (no users exist) */
  private checkBootstrapStatus(attempt = 1): void {
    this.http.get<{ allowed: boolean }>('/auth/bootstrap-status').subscribe({
      next: (res) => {
        this.bootstrapAllowed = res?.allowed === true;
        if (this.bootstrapAllowed) {
          this.bootstrapMode = true;
        }
      },
      error: (err) => {
        // Retry once after a short delay (backend may still be starting)
        if (attempt < 2) {
          setTimeout(() => this.checkBootstrapStatus(attempt + 1), 2000);
          return;
        }
        // After retries exhausted, show a helpful message
        this.bootstrapAllowed = false;
        console.error('[bootstrap-status] Failed after retries:', err?.status, err?.message);
        this.error = this.translate.instant('LOGIN.SERVER_UNREACHABLE');
      },
    });
  }

  /** Create the first Super Admin account */
  submitBootstrap(): void {
    if (!this.isBrowser || this.bootstrapLoading) return;
    this.error = '';
    this.bootstrapSuccess = '';
    this.bootstrapPhoneError = '';

    if (
      !this.bootstrap.username ||
      !this.bootstrap.email ||
      !this.bootstrap.password ||
      !this.bootstrap.firstName ||
      !this.bootstrap.lastName ||
      !this.bootstrap.phoneNumber
    ) {
      this.error = this.translate.instant('LOGIN.ALL_FIELDS_REQUIRED');
      const fields = [
        'firstName',
        'lastName',
        'username',
        'email',
        'phoneNumber',
        'password',
      ] as const;
      const id = (field: (typeof fields)[number]) =>
        field === 'phoneNumber' ? 'bs-phone' : `bs-${field}`;
      refuseFields(
        this.hostEl.nativeElement,
        fields.filter((field) => !this.bootstrap[field]).map(id),
        [...fields.map(id), 'bs-confirm'],
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      return;
    }
    // QA D906: the server's rule (PhoneNumbers.toE164), checked here so the
    // field is flagged and focused before anything is sent.
    if (toE164(this.bootstrap.phoneNumber) === null) {
      this.bootstrapPhoneError = this.translate.instant('USERS.PHONE_INVALID');
      this.bootstrapPhoneInput?.nativeElement.focus();
      return;
    }
    if (this.bootstrap.password.length < 8) {
      this.error = this.translate.instant('LOGIN.PASSWORD_MIN_LENGTH');
      refuseFields(
        this.hostEl.nativeElement,
        ['bs-password'],
        ['bs-password', 'bs-confirm'],
        this.error,
      );
      return;
    }
    if (this.bootstrap.password !== this.bootstrap.confirmPassword) {
      this.error = this.translate.instant('LOGIN.PASSWORDS_MISMATCH');
      refuseFields(
        this.hostEl.nativeElement,
        ['bs-confirm'],
        ['bs-password', 'bs-confirm'],
        this.error,
      );
      return;
    }

    this.bootstrapLoading = true;

    this.http
      .post<{ message?: string; username?: string }>('/auth/bootstrap-signup', {
        username: this.bootstrap.username,
        email: this.bootstrap.email,
        password: this.bootstrap.password,
        firstName: this.bootstrap.firstName,
        lastName: this.bootstrap.lastName,
        phoneNumber: this.bootstrap.phoneNumber,
      })
      .subscribe({
        next: (res) => {
          this.bootstrapLoading = false;
          this.bootstrapSuccess = this.translate.instant('LOGIN.BOOTSTRAP_SUCCESS', {
            username: res?.username ?? this.bootstrap.username,
          });
          // Pre-fill login form with the new username
          this.username = this.bootstrap.username;
          this.password = '';
          // Switch back to login mode
          this.bootstrapMode = false;
          this.bootstrapAllowed = false;
        },
        error: (err) => {
          this.bootstrapLoading = false;
          this.error = err?.error?.message ?? this.translate.instant('LOGIN.SETUP_FAILED');
        },
      });
  }

  /** QA PC-2 (r123): says why the account cannot be used, when the server said so. */
  private showTenantBlock(): void {
    const blocked = pendingTenantBlock();
    if (!blocked) return;
    const said = tenantBlockMessage(blocked);
    this.error = this.translate.instant(said.key, said.params);
  }

  submit(selectedRole?: string): void {
    if (!this.isBrowser || this.loading) return;
    // A new sign-in is a new answer: a facility restored since is not announced as suspended.
    clearTenantBlock();
    this.error = '';
    this.bootstrapSuccess = '';
    if (!this.username || !this.password) {
      this.error = this.translate.instant('LOGIN.CREDENTIALS_REQUIRED');
      refuseFields(
        this.hostEl.nativeElement,
        [...(!this.username ? ['username'] : []), ...(!this.password ? ['password'] : [])],
        ['username', 'password'],
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      return;
    }
    this.loading = true;

    const payload: Record<string, string> = {
      username: this.username,
      password: this.password,
    };
    if (selectedRole) {
      payload['selectedRole'] = selectedRole;
    }

    this.http
      .post<{
        tokenType?: string;
        accessToken?: string;
        refreshToken?: string;
        token?: string;
        jwt?: string;
        error?: string;
        id?: string;
        username?: string;
        email?: string;
        firstName?: string;
        lastName?: string;
        phoneNumber?: string;
        profilePictureUrl?: string;
        roles?: string[];
        profileType?: 'STAFF' | 'PATIENT';
        licenseNumber?: string;
        staffId?: string;
        roleName?: string;
        active?: boolean;
        forcePasswordChange?: boolean;
        forceUsernameChange?: boolean;
        primaryHospitalId?: string;
        primaryHospitalName?: string;
        hospitalIds?: string[];
        roleSelectionRequired?: boolean;
        availableRoles?: string[];
        mfaRequired?: boolean;
        mfaEnrolled?: boolean;
        mfaToken?: string;
      }>('/auth/login', payload)
      .subscribe({
        next: (res) => {
          // The credentials were accepted: keep (or forget) the username only.
          rememberUsername(this.remember ? (res.username ?? this.username) : null);

          // ── Multi-role gate: ask user to pick a role ──
          if (res?.roleSelectionRequired && res.availableRoles?.length) {
            // ROLE_SUPER_ADMIN first: it reaches every page an inherited role
            // would, and picking a lesser role by mistake 403s the admin pages.
            this.availableRoles = [...res.availableRoles].sort(
              (a, b) => Number(b === SUPER_ADMIN_ROLE) - Number(a === SUPER_ADMIN_ROLE),
            );
            this.roleContext.setHeldRoles(res.availableRoles);
            this.focusRecommendedRole();
            this.roleSelectionMode = true;
            this.loading = false;
            return;
          }

          // ── MFA gate (T-33): redirect to challenge or enrollment ──
          if (res?.mfaRequired) {
            this.loading = false;
            if (res.mfaEnrolled) {
              this.router.navigateByUrl('/mfa-challenge', {
                state: {
                  mfaToken: res.mfaToken,
                  mfaEnrolled: true,
                  username: res.username ?? this.username,
                },
              });
            } else {
              // User needs to enroll — pass the MFA token via router state
              // so the enrollment page can authenticate with it.
              this.router.navigateByUrl('/mfa-enroll', {
                state: {
                  mfaToken: res.mfaToken,
                  username: res.username ?? this.username,
                },
              });
            }
            return;
          }

          const token = res?.token ?? res?.accessToken ?? res?.jwt;
          if (!token) {
            this.error = this.translate.instant('LOGIN.TOKEN_MISSING');
            this.loading = false;
            return;
          }

          this.auth.setToken(token);
          // A fresh sign-in never lands on a previous lock screen.
          clearIdleLock();

          // The refresh token travels as an HttpOnly cookie; this call only
          // purges a legacy stored copy.
          if (res.refreshToken) {
            this.auth.setRefreshToken(res.refreshToken);
          }

          // Seed role context from JWT immediately so the UI has provisional
          // role information before the session bootstrap response arrives.
          const jwtRoles = this.auth.getRoles();
          this.roleContext.setRoles(jwtRoles);
          // No picker means the token holds every role; with one, the picker kept them.
          if (!selectedRole) this.roleContext.setHeldRoles(jwtRoles);
          if (jwtRoles.length === 1) {
            this.roleContext.activeRole = jwtRoles[0];
          }
          // Cross-tenant (design call #5): super-admins land on every list
          // page in "all hospitals" mode by default. Without this seed,
          // _globalView stays at its default (false) and the auth
          // interceptor falls back to _activeHospitalId — silently
          // scoping every request to the JWT primary hospital even
          // though the dropdown shows "All hospitals". That mismatch
          // showed up as "/consultations returns [] but tile says 3"
          // for super-admins whose primary hospital had no consultations.
          // app.component.ts already does this on hard-refresh /
          // re-hydration; this seeds the same state on the cold-login
          // path so the bug doesn't appear in the brand-new session.
          this.roleContext.resetSuperAdminScope();

          // ── Session scope (E9 #55b): the live session decides, never the token ──
          // The login body is DB-fresh, so it stands in when the server cannot
          // be asked; the JWT claims are not consulted on either path.
          let resolved = false;
          this.sessionScope
            .hydrate({
              forcePasswordChange: res.forcePasswordChange ?? false,
              forceUsernameChange: res.forceUsernameChange ?? false,
              phoneNumber: res.phoneNumber,
              licenseNumber: res.licenseNumber,
            })
            .subscribe((bootstrap) => {
              resolved = true;
              const forcePasswordChange = res.forcePasswordChange ?? false;
              const forceUsernameChange = res.forceUsernameChange ?? false;

              if (!bootstrap) {
                this.sessionScope.applyScope(
                  (res.hospitalIds ?? []).filter((v) => !!v),
                  res.primaryHospitalId ?? null,
                );
                if (res.id && res.username) {
                  const profile: LoginUserProfile = {
                    id: res.id,
                    username: res.username,
                    email: res.email ?? '',
                    firstName: res.firstName,
                    lastName: res.lastName,
                    phoneNumber: res.phoneNumber,
                    profileImageUrl: res.profilePictureUrl,
                    roles: jwtRoles,
                    profileType: res.profileType,
                    licenseNumber: res.licenseNumber,
                    staffId: res.staffId,
                    roleName: res.roleName,
                    active: res.active ?? true,
                    forcePasswordChange,
                    forceUsernameChange,
                    primaryHospitalId: res.primaryHospitalId,
                    primaryHospitalName: res.primaryHospitalName,
                    hospitalIds: res.hospitalIds,
                  };
                  this.auth.setUserProfile(profile);
                }
              }

              const needsSetup = forcePasswordChange || forceUsernameChange;
              // A returnUrl means the user clicked a deep link (almost always
              // from an email) and was bounced here to sign in. Honour it —
              // but account setup still wins, since a forced password or
              // username change has to happen before anything else.
              const returnUrl = safeReturnUrl(this.route.snapshot.queryParamMap.get('returnUrl'));
              const dest = needsSetup
                ? '/account-setup'
                : (returnUrl ?? this.auth.resolveLandingPath());
              void this.router.navigateByUrl(dest);
              this.loading = false;
            })
            // The session ended while its scope was being read (QA PC-2: the account's
            // facility is suspended, so the first call was refused and the interceptor
            // signed out). The read then completes without an answer and this page is
            // still the one on screen: the form is given back, with the reason.
            .add(() => {
              if (resolved) return;
              this.loading = false;
              this.showTenantBlock();
            });
        },
        error: (err) => {
          this.loading = false;
          this.error =
            // `error` is the HTTP reason phrase ("Unauthorized") — English and
            // not a sentence. The backend's message is translated (D64).
            err?.error?.message ?? this.translate.instant('LOGIN.LOGIN_FAILED');
        },
      });
  }

  // ─── Multi-Role Selection ─────────────────────────────────────────────────

  /** User picks a role from the role-picker UI → re-submit with that role. */
  selectRole(role: string): void {
    this.roleSelectionMode = false;
    this.submit(role);
  }

  /** Go back to the credential form. */
  cancelRoleSelection(): void {
    this.roleSelectionMode = false;
    this.availableRoles = [];
    this.password = '';
    this.error = '';
  }

  /** Pre-selects the recommended card: Enter signs in with it, Tab still reaches the others. */
  private focusRecommendedRole(): void {
    afterNextRender(
      () =>
        this.hostEl.nativeElement
          .querySelector<HTMLButtonElement>('.role-card--recommended')
          ?.focus(),
      { injector: this.injector },
    );
  }

  /** The card the picker pre-selects: ROLE_SUPER_ADMIN when the account holds it. */
  isRecommendedRole(role: string): boolean {
    return role === SUPER_ADMIN_ROLE;
  }

  /** Material icon for a role — used in the role-picker cards. */
  roleIcon(role: string): string {
    const icons: Record<string, string> = {
      ROLE_SUPER_ADMIN: 'admin_panel_settings',
      ROLE_HOSPITAL_ADMIN: 'local_hospital',
      ROLE_ADMIN: 'settings',
      ROLE_DOCTOR: 'stethoscope',
      ROLE_NURSE: 'medical_services',
      ROLE_MIDWIFE: 'pregnant_woman',
      ROLE_RECEPTIONIST: 'desk',
      ROLE_LAB_DIRECTOR: 'biotech',
      ROLE_LAB_MANAGER: 'science',
      ROLE_LAB_SCIENTIST: 'science',
      ROLE_LAB_TECHNICIAN: 'biotech',
      ROLE_QUALITY_MANAGER: 'verified',
      ROLE_PHARMACIST: 'medication',
      ROLE_RADIOLOGIST: 'radiology',
      ROLE_IMAGING_TECHNICIAN: 'radiology',
      ROLE_BILLING_OFFICER: 'payments',
      ROLE_PATIENT: 'person',
      ROLE_STAFF: 'badge',
    };
    return icons[role] ?? 'person';
  }

  togglePasswordVisibility(): void {
    this.showPassword = !this.showPassword;
  }

  toggleBootstrapPasswordVisibility(): void {
    this.showBootstrapPassword = !this.showBootstrapPassword;
  }

  // ─── Forgot Password ────────────────────────────────────────────────────────

  openForgotPassword(): void {
    this.forgotPasswordMode = true;
    this.forgotUsernameMode = false;
    this.resendActivationMode = false;
    this.error = '';
    this.forgotPasswordEmail = '';
    this.forgotPasswordSuccess = '';
  }

  closeForgotPassword(): void {
    this.forgotPasswordMode = false;
    this.forgotPasswordSuccess = '';
    this.error = '';
  }

  submitForgotPassword(): void {
    if (!this.isBrowser || this.forgotPasswordLoading) return;
    this.error = '';
    this.forgotPasswordSuccess = '';
    const identifier = this.forgotPasswordEmail.trim();
    if (!identifier) {
      this.error = this.translate.instant('LOGIN.ENTER_RESET_IDENTIFIER');
      refuseFields(this.hostEl.nativeElement, ['fp-email'], ['fp-email'], this.error);
      return;
    }
    this.forgotPasswordLoading = true;
    // QA D787 (D171): an e-mail address, a username or a phone number; the
    // server finds the account and the channel that reaches it.
    this.http.post<void>('/auth/password/request', { identifier }).subscribe({
      next: () => {
        this.forgotPasswordLoading = false;
        this.forgotPasswordSuccess = this.translate.instant('LOGIN.RESET_REQUEST_ACK');
      },
      error: () => {
        this.forgotPasswordLoading = false;
        // One neutral answer: it never says whether the account exists or how
        // it was reached, and it sends a holder nothing reached to reception.
        this.forgotPasswordSuccess = this.translate.instant('LOGIN.RESET_REQUEST_ACK');
      },
    });
  }

  // ─── Forgot Username ─────────────────────────────────────────────────────────

  openForgotUsername(): void {
    this.forgotUsernameMode = true;
    this.forgotPasswordMode = false;
    this.resendActivationMode = false;
    this.error = '';
    this.forgotUsernameIdentifier = '';
    this.forgotUsernameAck = '';
  }

  closeForgotUsername(): void {
    this.forgotUsernameMode = false;
    this.forgotUsernameAck = '';
    this.error = '';
  }

  /**
   * Sends the username to the account's own e-mail address or phone. One
   * answer whatever happens: it never says whether an account matched.
   */
  submitForgotUsername(): void {
    if (!this.isBrowser || this.forgotUsernameLoading) return;
    const identifier = this.forgotUsernameIdentifier.trim();
    if (!identifier) {
      const message = this.translate.instant('LOGIN.ENTER_EMAIL_OR_PHONE');
      refuseFields(this.hostEl.nativeElement, ['fu-identifier'], ['fu-identifier'], message);
      return;
    }
    this.forgotUsernameLoading = true;
    const acknowledge = (): void => {
      this.forgotUsernameLoading = false;
      this.forgotUsernameAck = this.translate.instant('LOGIN.FU_ACK');
    };
    this.http
      .post<void>('/auth/username/reminder', { identifier })
      .subscribe({ next: acknowledge, error: acknowledge });
  }

  // ─── Resend activation e-mail ───────────────────────────────────────────────

  openResendActivation(): void {
    this.resendActivationMode = true;
    this.forgotPasswordMode = false;
    this.forgotUsernameMode = false;
    this.error = '';
    this.resendActivationEmail = '';
    this.resendActivationSuccess = '';
  }

  closeResendActivation(): void {
    this.resendActivationMode = false;
    this.resendActivationSuccess = '';
    this.error = '';
  }

  submitResendActivation(): void {
    if (!this.isBrowser || this.resendActivationLoading) return;
    this.error = '';
    this.resendActivationSuccess = '';
    const contact = this.resendActivationEmail.trim();
    if (!contact) {
      this.error = this.translate.instant('LOGIN.ENTER_EMAIL_OR_PHONE');
      refuseFields(this.hostEl.nativeElement, ['ra-email'], ['ra-email'], this.error);
      return;
    }
    // QA D542: the contact goes in the body, never the URL (logs, history).
    // QA D311/D418: a phone-only account has no address to type; the server
    // re-sends its activation code by SMS when given the number instead.
    const params = activationContactBody(contact);
    this.resendActivationLoading = true;
    // One answer whatever the backend said: it does not reveal whether the
    // address exists, and neither does this dialog.
    const done = (): void => {
      this.resendActivationLoading = false;
      this.resendActivationSuccess = this.translate.instant('LOGIN.ACTIVATION_LINK_SENT');
    };
    this.http
      .post<void>('/auth/resend-verification', params)
      .subscribe({ next: done, error: done });
  }
}
