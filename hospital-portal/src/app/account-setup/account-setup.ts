import {
  Component,
  DestroyRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';

import { TranslateModule, TranslateService } from '@ngx-translate/core';

import { AuthService } from '../auth/auth.service';
import { ProfileService } from '../services/profile.service';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { BrandMarkComponent } from '../shared/brand-mark/brand-mark.component';
import { refuseFields } from '../shared/forms/invalid-fields';
import { PasswordRulesComponent } from '../shared/password-rules/password-rules.component';

/** How long the "account set up" message stays before the sign-out. */
export const SETUP_SIGN_OUT_DELAY_MS = 2500;

const USERNAME_PATTERN = /^[a-zA-Z0-9._-]+$/;

/**
 * The forced first sign-in. ONE form and ONE save: the username (when the
 * account must change it) and the password (when it must change it) go in a
 * single call, then the user is signed out to sign in with the new details.
 * Two saves could not work: the rename ends the session (the token names the
 * old username), so the password save never ran (D17).
 */
@Component({
  selector: 'app-account-setup',
  standalone: true,
  imports: [
    SubmitGuardDirective,
    FormsModule,
    TranslateModule,
    BrandMarkComponent,
    PasswordRulesComponent,
  ],
  templateUrl: './account-setup.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: ['./account-setup.scss'],
})
export class AccountSetupComponent implements OnInit {
  private readonly auth = inject(AuthService);
  private readonly profileService = inject(ProfileService);
  private readonly router = inject(Router);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private signOutTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.clearSignOutTimer());
  }

  needsUsername = signal(false);
  needsPassword = signal(false);
  /**
   * QA D256: where the temporary password went — a phone-only account got it by
   * SMS, not "par e-mail".
   */
  currentHintKey = signal('SETUP.CURRENT_HINT');

  newUsername = '';
  currentPassword = '';
  newPassword = '';
  confirmPassword = '';

  showCurrentPassword = false;
  showNewPassword = false;

  error = '';
  /** The role is not confirmed yet: the message says what to do (D22). */
  roleNotConfirmed = false;
  done = false;
  loading = false;

  ngOnInit(): void {
    const profile = this.auth.getUserProfile();
    if (!profile) {
      void this.router.navigateByUrl('/login');
      return;
    }
    this.needsUsername.set(!!profile.forceUsernameChange);
    // Offered as the default: keeping it is a valid choice (QA D52).
    if (this.needsUsername()) {
      this.newUsername = profile.username ?? '';
    }
    this.needsPassword.set(!!profile.forcePasswordChange);
    this.currentHintKey.set(
      profile.email?.trim()
        ? 'SETUP.CURRENT_HINT'
        : profile.phoneNumber?.trim()
          ? 'SETUP.CURRENT_HINT_SMS'
          : 'SETUP.CURRENT_HINT_GENERIC',
    );

    if (!this.needsUsername() && !this.needsPassword()) {
      void this.router.navigateByUrl(this.auth.resolveLandingPath());
    }
  }

  get canSubmit(): boolean {
    if (this.loading || this.done || !this.currentPassword) return false;
    if (this.needsUsername() && !this.newUsername.trim()) return false;
    if (this.needsPassword() && (!this.newPassword || !this.confirmPassword)) return false;
    return true;
  }

  /** The translation key of the first problem with the form, or null. */
  validationError(): string | null {
    if (this.needsUsername()) {
      const trimmed = this.newUsername.trim();
      if (trimmed.length < 3 || trimmed.length > 50) return 'SETUP.ERR_USERNAME_LENGTH';
      if (!USERNAME_PATTERN.test(trimmed)) return 'SETUP.ERR_USERNAME_CHARS';
    }
    if (!this.currentPassword) return 'SETUP.ERR_CURRENT_REQUIRED';
    if (this.needsPassword()) {
      if (this.newPassword.length < 8) return 'SETUP.ERR_PASSWORD_LENGTH';
      if (this.newPassword !== this.confirmPassword) return 'SETUP.ERR_PASSWORD_MISMATCH';
      if (this.newPassword === this.currentPassword) return 'SETUP.ERR_PASSWORD_SAME';
    }
    return null;
  }

  submit(): void {
    this.error = '';
    this.roleNotConfirmed = false;
    const problem = this.validationError();
    if (problem) {
      this.error = this.translate.instant(problem);
      const fields = [
        ...(this.needsUsername() ? [{ id: 'newUsername', value: this.newUsername.trim() }] : []),
        { id: 'currentPassword', value: this.currentPassword },
        ...(this.needsPassword()
          ? [
              { id: 'newPassword', value: this.newPassword },
              { id: 'confirmPassword', value: this.confirmPassword },
            ]
          : []),
      ];
      const missing = fields.filter((field) => !field.value).map((field) => field.id);
      const invalid =
        missing.length > 0
          ? missing
          : [
              problem.includes('USERNAME')
                ? 'newUsername'
                : problem.includes('CURRENT')
                  ? 'currentPassword'
                  : problem.includes('MISMATCH')
                    ? 'confirmPassword'
                    : 'newPassword',
            ];
      refuseFields(
        this.host.nativeElement,
        invalid,
        fields.map((field) => field.id),
        missing.length > 0 ? this.translate.instant('COMMON.FIELD_REQUIRED') : this.error,
      );
      return;
    }

    this.loading = true;
    this.profileService
      .completeSetup({
        newUsername: this.needsUsername() ? this.newUsername.trim() : undefined,
        currentPassword: this.currentPassword,
        newPassword: this.needsPassword() ? this.newPassword : undefined,
      })
      .subscribe({
        next: () => {
          this.loading = false;
          this.done = true;
          // Clear the typed secrets before anything else runs.
          this.currentPassword = '';
          this.newPassword = '';
          this.confirmPassword = '';
          this.signOutTimer = setTimeout(() => this.signOut(), SETUP_SIGN_OUT_DELAY_MS);
        },
        error: (err: unknown) => {
          this.loading = false;
          this.showError(err);
        },
      });
  }

  /** Leave now: sign in again with the new details. */
  signOut(): void {
    this.clearSignOutTimer();
    this.auth.logout();
    void this.router.navigateByUrl('/login');
  }

  private clearSignOutTimer(): void {
    if (this.signOutTimer !== null) {
      clearTimeout(this.signOutTimer);
      this.signOutTimer = null;
    }
  }

  private showError(err: unknown): void {
    const http = err instanceof HttpErrorResponse ? err : null;
    const body = (http?.error ?? null) as {
      code?: unknown;
      message?: unknown;
      field?: unknown;
      fieldErrors?: Record<string, unknown> | null;
    } | null;
    if (http?.status === 403 && body?.code === 'hospital_scope_refused') {
      this.roleNotConfirmed = true;
      this.error = this.translate.instant('SETUP.ROLE_NOT_CONFIRMED');
      return;
    }
    // A 400 answer is written for the user, in their language, and so is the
    // 423 of an account locked after too many wrong passwords (D2001).
    if ((http?.status === 400 || http?.status === 423) && typeof body?.message === 'string') {
      this.error = body.message;
      // A refusal of the new password itself (too common, built on the account's name, used
      // recently) is also marked on the field it is about.
      const onPassword = body.fieldErrors?.['newPassword'];
      if (http.status === 400 && (body.field === 'newPassword' || typeof onPassword === 'string')) {
        refuseFields(
          this.host.nativeElement,
          ['newPassword'],
          ['newPassword'],
          typeof onPassword === 'string' && onPassword ? onPassword : body.message,
        );
      }
      return;
    }
    this.error = this.translate.instant('SETUP.ERR_GENERIC');
  }
}
