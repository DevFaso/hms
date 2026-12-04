import { Component, ElementRef, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { BrandMarkComponent } from '../shared/brand-mark/brand-mark.component';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import { AuthService, type LoginUserProfile } from '../auth/auth.service';
import { MfaService } from '../auth/mfa.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionScopeService } from '../core/session-scope.service';
import { refuseFields } from '../shared/forms/invalid-fields';
import { clearIdleLock } from '../core/browser-storage';

const CODE_FIELD_IDS = ['mfa-challenge-code'];

/**
 * T-33: MFA Challenge page.
 * Shown after login when mfaRequired=true.
 * The mfaToken and mfaEnrolled flags are passed via Router state.
 */
@Component({
  selector: 'app-mfa-challenge',
  standalone: true,
  imports: [FormsModule, TranslateModule, BrandMarkComponent],
  templateUrl: './mfa-challenge.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: ['./mfa-enroll.scss', './mfa-challenge.scss'], // the enrolment page's styles, plus its own
})
export class MfaChallengeComponent {
  private readonly translate = inject(TranslateService);
  private readonly mfaService = inject(MfaService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly roleContext = inject(RoleContextService);
  private readonly sessionScope = inject(SessionScopeService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  loading = signal(false);
  error = signal('');
  /** The refusal is shown under the code field: the banner does not repeat it. */
  errorOnField = signal(false);

  /** 6-digit TOTP or 8-char backup code */
  code = '';

  /** Short-lived MFA token from login response */
  mfaToken = '';

  /** Whether user already has MFA enrolled */
  mfaEnrolled = true;

  /** Username for display */
  username = '';

  constructor() {
    const nav = this.router.getCurrentNavigation();
    const state = nav?.extras?.state as Record<string, unknown> | undefined;
    this.mfaToken = (state?.['mfaToken'] as string) ?? '';
    this.mfaEnrolled = (state?.['mfaEnrolled'] as boolean) ?? true;
    this.username = (state?.['username'] as string) ?? '';

    // If no mfaToken, redirect back to login
    if (!this.mfaToken) {
      this.router.navigateByUrl('/login');
    }
  }

  submitCode(): void {
    if (!this.code || this.code.length < 6) {
      // QA D1306 (round 28): the field is marked, not only the banner.
      const message = this.translate.instant('MFA.CHALLENGE_INVALID_CODE');
      refuseFields(this.host.nativeElement, CODE_FIELD_IDS, CODE_FIELD_IDS, message);
      this.error.set(message);
      this.errorOnField.set(true);
      return;
    }
    refuseFields(this.host.nativeElement, [], CODE_FIELD_IDS, '');
    this.loading.set(true);
    this.error.set('');
    this.errorOnField.set(false);

    this.mfaService.verifyLogin(this.mfaToken, this.code).subscribe({
      next: (res) => {
        const token = res.accessToken;
        if (!token) {
          this.error.set(res.message ?? this.translate.instant('MFA.CHALLENGE_VERIFY_FAILED'));
          this.loading.set(false);
          return;
        }

        // Successful MFA — same flow as normal login completion
        this.auth.setToken(token);
        // A fresh sign-in never lands on a previous lock screen.
        clearIdleLock();
        if (res.refreshToken) {
          this.auth.setRefreshToken(res.refreshToken);
        }

        // E9 #55b: the live session decides the hospital scope; the MFA body
        // stands in when the server cannot be asked; the token never does.
        this.roleContext.setRoles(this.auth.getRoles());
        this.sessionScope
          .hydrate({
            forcePasswordChange: res.forcePasswordChange,
            forceUsernameChange: res.forceUsernameChange,
            phoneNumber: res.phoneNumber,
            licenseNumber: res.licenseNumber,
          })
          .subscribe((bootstrap) => {
            if (!bootstrap) {
              this.sessionScope.applyScope(
                (res.hospitalIds ?? []).filter((v: string) => !!v),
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
                  roles: res.roles ?? [],
                  profileType: res.profileType,
                  licenseNumber: res.licenseNumber,
                  staffId: res.staffId,
                  roleName: res.roleName,
                  active: res.active ?? true,
                  forcePasswordChange: res.forcePasswordChange,
                  forceUsernameChange: res.forceUsernameChange,
                  primaryHospitalId: res.primaryHospitalId,
                  primaryHospitalName: res.primaryHospitalName,
                  hospitalIds: res.hospitalIds,
                };
                this.auth.setUserProfile(profile);
              }
            }

            const needsSetup = res.forcePasswordChange || res.forceUsernameChange;
            const dest = needsSetup ? '/account-setup' : this.auth.resolveLandingPath();
            this.router.navigateByUrl(dest);
            this.loading.set(false);
          });
      },
      error: (err) => {
        this.loading.set(false);
        // QA D2401: a refused code keeps the user on the challenge. The reason is said in the banner and
        // under the field, the spent code is cleared and the field takes the focus for the next one.
        const message = err?.error?.message ?? this.translate.instant('MFA.CHALLENGE_WRONG_CODE');
        this.error.set(message);
        this.code = '';
        refuseFields(this.host.nativeElement, CODE_FIELD_IDS, CODE_FIELD_IDS, message);
        this.errorOnField.set(true);
      },
    });
  }

  backToLogin(): void {
    this.router.navigateByUrl('/login');
  }
}
