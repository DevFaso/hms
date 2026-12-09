import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refuseFields } from '../shared/forms/invalid-fields';
import { refusedFieldReasons } from '../shared/refusal-reason';
import { AuthService } from '../auth/auth.service';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  inject,
  OnInit,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';
import { firstValueFrom } from 'rxjs';
import { LoginPreferences, LoginPreferencesService } from './login-preferences.service';

@Component({
  selector: 'app-login-preferences',
  standalone: true,
  imports: [FormsModule, TranslateModule, FormControlStyleDirective, SubmitGuardDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [
    `
      :host {
        display: block;
      }
      section {
        padding: 1.5rem;
        background: var(--surface-card, #fff);
        border-radius: 12px;
        box-shadow: 0 2px 8px #0000000d;
      }
      label {
        display: flex;
        gap: 0.75rem;
        align-items: center;
        margin: 1rem 0 0.5rem;
      }
      input[type='checkbox'] {
        flex-shrink: 0;
        width: 1.25rem;
        height: 1.25rem;
      }
      form {
        display: flex;
        flex-wrap: wrap;
        gap: 0.75rem;
        margin: 1rem 0;
        align-items: center;
      }
      input:not([type='checkbox']) {
        min-width: 0;
        max-width: 100%;
        padding: 0.5rem;
      }
      button {
        margin: 0.5rem 0.5rem 0.5rem 0;
        padding: 0.5rem 1rem;
        cursor: pointer;
      }
      button:disabled {
        cursor: default;
        opacity: 0.65;
      }
    `,
  ],
  template: `
    <section class="card" aria-labelledby="login-choices-title">
      <h3 id="login-choices-title">{{ 'LOGIN_CHOICES.TITLE' | translate }}</h3>
      <p>{{ 'LOGIN_CHOICES.HELP' | translate }}</p>
      @if (state(); as s) {
        <label
          ><input
            type="checkbox"
            [checked]="s.loginByEmail"
            [disabled]="
              busy() ||
              s.emailUnavailableReason === 'STAFF' ||
              (!s.loginByEmail && !!s.emailUnavailableReason)
            "
            (change)="choose($event, !s.loginByEmail, s.loginByPhone)"
          />{{ 'LOGIN_CHOICES.EMAIL' | translate }}</label
        >
        @if (s.emailUnavailableReason) {
          <p>{{ 'LOGIN_CHOICES.' + s.emailUnavailableReason | translate }}</p>
        }
        <label
          ><input
            type="checkbox"
            [checked]="s.loginByPhone"
            [disabled]="
              busy() ||
              s.phoneUnavailableReason === 'STAFF' ||
              (!s.loginByPhone && !!s.phoneUnavailableReason)
            "
            (change)="choose($event, s.loginByEmail, !s.loginByPhone)"
          />{{ 'LOGIN_CHOICES.PHONE' | translate }}</label
        >
        @if (s.phoneUnavailableReason) {
          <p>{{ 'LOGIN_CHOICES.' + s.phoneUnavailableReason | translate }}</p>
        }
        @if (s.emailUnavailableReason === 'UNVERIFIED') {
          <form (ngSubmit)="verifyEmail()">
            @if (!emailPending) {
              <label for="login-choice-password">{{ 'LOGIN.PASSWORD' | translate }} *</label>
              <input
                appFormControl
                data-server-field="currentPassword"
                id="login-choice-password"
                name="password"
                type="password"
                autocomplete="current-password"
                required
                [(ngModel)]="password"
                [disabled]="busy()"
              />
            } @else {
              <label for="login-choice-email-code">{{ 'LOGIN_CHOICES.CODE' | translate }} *</label>
              <input
                appFormControl
                data-server-field="code"
                id="login-choice-email-code"
                name="emailCode"
                inputmode="numeric"
                autocomplete="one-time-code"
                required
                pattern="[0-9]{6}"
                [(ngModel)]="emailCode"
                [disabled]="busy()"
              />
            }
            <button
              type="submit"
              data-testid="login-email-verify"
              appSubmitGuard
              submitGuardRequired
              [disabled]="busy()"
            >
              {{ 'LOGIN_CHOICES.VERIFY_EMAIL' | translate }}
            </button>
          </form>
        }
        @if (s.phoneUnavailableReason === 'UNVERIFIED') {
          <form (ngSubmit)="verifyPhone()">
            @if (phoneChallenge) {
              <label for="login-choice-phone-code">{{ 'LOGIN_CHOICES.CODE' | translate }} *</label>
              <input
                appFormControl
                data-server-field="code"
                id="login-choice-phone-code"
                name="phoneCode"
                inputmode="numeric"
                autocomplete="one-time-code"
                required
                pattern="[0-9]{6}"
                [(ngModel)]="phoneCode"
                [disabled]="busy()"
              />
            }
            <button
              type="submit"
              data-testid="login-phone-verify"
              appSubmitGuard
              submitGuardRequired
              [disabled]="busy()"
            >
              {{ 'LOGIN_CHOICES.VERIFY_PHONE' | translate }}
            </button>
          </form>
        }
      }
      @if (emailPending || phoneChallenge) {
        <button type="button" [disabled]="busy()" (click)="restartVerification()">
          {{ 'COMMON.CANCEL' | translate }}
        </button>
      }
      @if (error()) {
        <p role="alert">{{ 'LOGIN_CHOICES.FAILED' | translate }}</p>
      }
      @if (!busy()) {
        <button type="button" (click)="load()">{{ 'COMMON.REFRESH' | translate }}</button>
      }
    </section>
  `,
})
export class LoginPreferencesComponent implements OnInit {
  private readonly service = inject(LoginPreferencesService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly auth = inject(AuthService);
  private owner: string | null = null;
  readonly state = signal<LoginPreferences | null>(null);
  readonly busy = signal(false);
  readonly error = signal(false);
  password = '';
  emailCode = '';
  phoneCode = '';
  emailPending = false;
  phoneChallenge: string | null = null;
  ngOnInit(): void {
    void this.load();
  }
  async load(): Promise<void> {
    await this.run(async () => this.state.set(await firstValueFrom(this.service.read())));
  }
  choose(event: Event, email: boolean, phone: boolean): void {
    const input = event.target as HTMLInputElement;
    input.checked = !input.checked;
    void this.save(email, phone);
  }
  async save(email: boolean, phone: boolean): Promise<void> {
    await this.run(async () =>
      this.state.set(await firstValueFrom(this.service.save(email, phone))),
    );
  }
  restartVerification(): void {
    this.emailPending = false;
    this.phoneChallenge = null;
    this.password = '';
    this.emailCode = '';
    this.phoneCode = '';
  }
  async verifyEmail(): Promise<void> {
    await this.run(
      async () => {
        if (this.emailPending) {
          await firstValueFrom(this.service.confirmEmail(this.emailCode));
          this.emailCode = '';
          this.emailPending = false;
          this.state.set(await firstValueFrom(this.service.read()));
        } else {
          const password = this.password;
          this.password = '';
          await firstValueFrom(this.service.requestEmail(password));
          this.emailPending = true;
        }
      },
      { currentPassword: 'login-choice-password', code: 'login-choice-email-code' },
    );
  }
  async verifyPhone(): Promise<void> {
    await this.run(
      async () => {
        if (this.phoneChallenge) {
          await firstValueFrom(this.service.confirmPhone(this.phoneChallenge, this.phoneCode));
          this.phoneCode = '';
          this.phoneChallenge = null;
          this.state.set(await firstValueFrom(this.service.read()));
        } else {
          this.phoneChallenge = (await firstValueFrom(this.service.requestPhone())).challengeId;
        }
      },
      { code: 'login-choice-phone-code' },
    );
  }
  private async run(
    action: () => Promise<void>,
    fieldMap: Readonly<Record<string, string>> = {},
  ): Promise<void> {
    if (this.busy()) return;
    const id = this.auth.getUserId();
    if (this.owner !== null && this.owner !== id) {
      this.state.set(null);
      this.error.set(true);
      return;
    }
    this.owner = id;
    this.busy.set(true);
    this.error.set(false);
    try {
      await action();
      if (id !== this.auth.getUserId()) {
        this.state.set(null);
        throw new Error('session changed');
      }
    } catch (err) {
      refuseFields(
        this.host.nativeElement,
        refusedFieldReasons(err, fieldMap).map(([id, message]) => ({ id, message })),
        Object.values(fieldMap),
      );
      this.error.set(true);
    } finally {
      this.busy.set(false);
    }
  }
}
