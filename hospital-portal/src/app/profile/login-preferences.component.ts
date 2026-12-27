import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refuseFields } from '../shared/forms/invalid-fields';
import { refusedFieldReasons } from '../shared/refusal-reason';
import { AuthService } from '../auth/auth.service';
import { HttpErrorResponse } from '@angular/common/http';
import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  ElementRef,
  inject,
  Injector,
  input,
  OnInit,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { firstValueFrom } from 'rxjs';
import { NotificationDeliveryStatus } from '../shared/delivery-warnings';
import { LoginPreferences, LoginPreferencesService } from './login-preferences.service';

/** "f•••@example.org": enough to recognise one's own address, not enough to read it over a shoulder. */
export function maskEmail(raw: string | null | undefined): string | null {
  const value = (raw ?? '').trim();
  const at = value.lastIndexOf('@');
  if (at < 1 || at === value.length - 1) return null;
  return `${value[0]}•••${value.slice(at)}`;
}

/**
 * What became of the verification mail, from the answer's delivery report: on its way (QUEUED, the
 * normal answer, or SENT), not sent (the server tried and says it failed or has no mail transport), or
 * unconfirmed (no report for the code, or an outcome that says neither).
 */
export function codeMailOutcome(
  delivery: readonly NotificationDeliveryStatus[] | null | undefined,
): 'SENT' | 'NOT_SENT' | 'UNCONFIRMED' {
  const rows = (delivery ?? []).filter((d) => d.purpose === 'EMAIL_CHANGE_CODE');
  if (rows.some((d) => d.outcome === 'QUEUED' || d.outcome === 'SENT')) return 'SENT';
  if (rows.some((d) => d.outcome === 'UNKNOWN') || rows.length === 0) return 'UNCONFIRMED';
  return 'NOT_SENT';
}

/** The last two digits of a phone number, or null when there is no usable number. */
export function phoneEnding(raw: string | null | undefined): string | null {
  const digits = (raw ?? '').replace(/\D/g, '');
  return digits.length >= 6 ? digits.slice(-2) : null;
}

@Component({
  selector: 'app-login-preferences',
  standalone: true,
  imports: [FormsModule, TranslatePipe, FormControlStyleDirective, SubmitGuardDirective],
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
      .verify {
        margin: 0.5rem 0 1.25rem;
        padding: 0.25rem 0 0.25rem 1rem;
        border-left: 3px solid #cbd5e1;
      }
      .verify p {
        margin: 0 0 0.5rem;
      }
      .verify .note {
        color: var(--text-secondary);
        font-size: 0.875rem;
      }
      .verify .sent {
        font-weight: 600;
      }
      .verify .sent:empty {
        display: none;
      }
      .done {
        font-weight: 600;
        color: var(--success-text);
      }
      .done:empty {
        display: none;
      }
      .field {
        display: flex;
        flex-direction: column;
        gap: 0.25rem;
        margin: 0.75rem 0;
        max-width: 20rem;
      }
      .field label {
        margin: 0;
      }
      .field input {
        min-width: 0;
        max-width: 100%;
        padding: 0.5rem;
      }
      .actions {
        display: flex;
        flex-wrap: wrap;
        gap: 0.75rem;
        margin: 0.75rem 0 0;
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
            id="login-choice-toggle-email"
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
        @if (s.emailUnavailableReason === 'UNVERIFIED') {
          <form class="verify" data-testid="login-email-form" (ngSubmit)="verifyEmail()">
            <!-- Always rendered: a live region is announced only when its text changes. -->
            <p class="sent" role="status" data-testid="login-email-sent">
              @if (emailPending && emailUnconfirmed) {
                {{ 'LOGIN_CHOICES.EMAIL_CODE_UNCONFIRMED' | translate }}
              } @else if (emailPending) {
                @if (maskedEmail(); as to) {
                  {{ 'LOGIN_CHOICES.EMAIL_CODE_SENT' | translate: { destination: to } }}
                } @else {
                  {{ 'LOGIN_CHOICES.EMAIL_CODE_SENT_ACCOUNT' | translate }}
                }
              }
            </p>
            @if (emailNotSent()) {
              <p role="alert" data-testid="login-email-not-sent">
                {{ 'LOGIN_CHOICES.EMAIL_CODE_NOT_SENT' | translate }}
              </p>
            }
            @if (!emailPending) {
              <p data-testid="login-email-destination">
                @if (maskedEmail(); as to) {
                  {{ 'LOGIN_CHOICES.EMAIL_DESTINATION' | translate: { destination: to } }}
                } @else {
                  {{ 'LOGIN_CHOICES.EMAIL_DESTINATION_ACCOUNT' | translate }}
                }
              </p>
              <p class="note">
                {{
                  'LOGIN_CHOICES.CHANGE_EMAIL'
                    | translate: { tab: 'PROFILE.EDIT_PROFILE' | translate }
                }}
              </p>
              <div class="field">
                <label for="login-choice-password">{{ 'LOGIN.PASSWORD' | translate }} *</label>
                <input
                  appFormControl
                  data-server-field="currentPassword"
                  id="login-choice-password"
                  name="password"
                  type="password"
                  autocomplete="current-password"
                  required
                  aria-describedby="login-choice-password-why"
                  [(ngModel)]="password"
                  [disabled]="busy()"
                />
                <span class="note" id="login-choice-password-why">{{
                  'LOGIN_CHOICES.PASSWORD_WHY' | translate
                }}</span>
              </div>
              <div class="actions">
                <button
                  type="submit"
                  class="btn-primary"
                  data-testid="login-email-verify"
                  appSubmitGuard
                  submitGuardRequired
                  [disabled]="busy()"
                >
                  {{ 'LOGIN_CHOICES.SEND_EMAIL_CODE' | translate }}
                </button>
              </div>
            } @else {
              <div class="field">
                <label for="login-choice-email-code"
                  >{{ 'LOGIN_CHOICES.CODE' | translate }} *</label
                >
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
              </div>
              <p class="note">{{ 'LOGIN_CHOICES.RESEND_HINT' | translate }}</p>
              <div class="actions">
                <button
                  type="submit"
                  class="btn-primary"
                  data-testid="login-email-confirm"
                  appSubmitGuard
                  submitGuardRequired
                  [disabled]="busy()"
                >
                  {{ 'LOGIN_CHOICES.CONFIRM_CODE' | translate }}
                </button>
                <button
                  type="button"
                  class="btn-secondary"
                  data-testid="login-email-cancel"
                  [disabled]="busy()"
                  (click)="restartVerification('EMAIL')"
                >
                  {{ 'COMMON.CANCEL' | translate }}
                </button>
              </div>
            }
          </form>
        }
        <label
          ><input
            type="checkbox"
            id="login-choice-toggle-sms"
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
        @if (s.phoneUnavailableReason === 'UNVERIFIED') {
          <form class="verify" data-testid="login-phone-form" (ngSubmit)="verifyPhone()">
            <p class="sent" role="status" data-testid="login-phone-sent">
              @if (phoneChallenge) {
                @if (phoneDelivery) {
                  {{ phoneDelivery }}
                } @else if (phoneEnding(); as digits) {
                  {{ 'LOGIN_CHOICES.PHONE_CODE_SENT' | translate: { digits: digits } }}
                } @else {
                  {{ 'LOGIN_CHOICES.PHONE_CODE_SENT_ACCOUNT' | translate }}
                }
              }
            </p>
            @if (phoneCodeSpent()) {
              <p role="alert" data-testid="login-phone-code-spent">
                {{ 'LOGIN_CHOICES.PHONE_CODE_SPENT' | translate }}
              </p>
            }
            @if (!phoneChallenge) {
              <p data-testid="login-phone-destination">
                @if (phoneEnding(); as digits) {
                  {{ 'LOGIN_CHOICES.PHONE_DESTINATION' | translate: { digits: digits } }}
                } @else {
                  {{ 'LOGIN_CHOICES.PHONE_DESTINATION_ACCOUNT' | translate }}
                }
              </p>
              <p class="note">
                {{
                  'LOGIN_CHOICES.CHANGE_PHONE'
                    | translate: { tab: 'PROFILE.EDIT_PROFILE' | translate }
                }}
              </p>
              <div class="actions">
                <!-- Nothing to fill in at this step: a plain action, not a form submit. -->
                <button
                  type="button"
                  class="btn-primary"
                  id="login-choice-sms-send"
                  data-testid="login-phone-verify"
                  [disabled]="busy()"
                  (click)="verifyPhone()"
                >
                  {{ 'LOGIN_CHOICES.SEND_PHONE_CODE' | translate }}
                </button>
              </div>
            } @else {
              <div class="field">
                <label for="login-choice-phone-code"
                  >{{ 'LOGIN_CHOICES.CODE' | translate }} *</label
                >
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
              </div>
              <p class="note">{{ 'LOGIN_CHOICES.RESEND_HINT' | translate }}</p>
              <div class="actions">
                <button
                  type="submit"
                  class="btn-primary"
                  data-testid="login-phone-confirm"
                  appSubmitGuard
                  submitGuardRequired
                  [disabled]="busy()"
                >
                  {{ 'LOGIN_CHOICES.CONFIRM_CODE' | translate }}
                </button>
                <button
                  type="button"
                  class="btn-secondary"
                  data-testid="login-phone-cancel"
                  [disabled]="busy()"
                  (click)="restartVerification('PHONE')"
                >
                  {{ 'COMMON.CANCEL' | translate }}
                </button>
              </div>
            }
          </form>
        }
      }
      <!-- Always rendered, for the same reason as the "sent" lines above. -->
      <p class="done" role="status" data-testid="login-choice-verified">
        @if (verified(); as contact) {
          {{ 'LOGIN_CHOICES.' + contact + '_VERIFIED' | translate }}
        }
      </p>
      @if (error()) {
        <p role="alert">{{ 'LOGIN_CHOICES.FAILED' | translate }}</p>
      }
      @if (!busy()) {
        <div class="actions">
          <button type="button" class="btn-secondary btn-sm" (click)="load()">
            {{ 'COMMON.REFRESH' | translate }}
          </button>
        </div>
      }
    </section>
  `,
})
export class LoginPreferencesComponent implements OnInit {
  private readonly service = inject(LoginPreferencesService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly auth = inject(AuthService);
  private readonly injector = inject(Injector);
  /** The account's own e-mail and phone, as the profile page already holds them: shown masked only. */
  readonly email = input<string | null | undefined>(null);
  readonly phone = input<string | null | undefined>(null);
  readonly maskedEmail = computed(() => maskEmail(this.email()));
  readonly phoneEnding = computed(() => phoneEnding(this.phone()));
  private owner: string | null = null;
  readonly state = signal<LoginPreferences | null>(null);
  readonly busy = signal(false);
  readonly error = signal(false);
  /** The contact a code has just proved: said once, until the next action. */
  readonly verified = signal<'EMAIL' | 'PHONE' | null>(null);
  password = '';
  emailCode = '';
  phoneCode = '';
  emailPending = false;
  /** The server answered but reported no outcome for the code mail: neither "sent" nor "failed" is said. */
  emailUnconfirmed = false;
  /** The server answered 200 and said the code mail did not leave: no code step, the patient is told. */
  readonly emailNotSent = signal(false);
  /** The server failed while confirming: the code may be spent, so a new one is asked for. */
  readonly phoneCodeSpent = signal(false);
  phoneChallenge: string | null = null;
  /** What the server said of the SMS when it could not confirm the send; shown in place of "code sent". */
  phoneDelivery: string | null = null;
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
  /** Cancel of one form: only that contact's pending code is dropped, the other form keeps its step. */
  restartVerification(contact: 'EMAIL' | 'PHONE'): void {
    // The button that was clicked leaves the page: the focus goes to where a new code is asked for.
    if (contact === 'EMAIL') {
      this.emailPending = false;
      this.emailUnconfirmed = false;
      this.password = '';
      this.emailCode = '';
      this.focusSoon('login-choice-password');
    } else {
      this.phoneChallenge = null;
      this.phoneDelivery = null;
      this.phoneCode = '';
      this.phoneCodeSpent.set(false);
      this.focusSoon('login-choice-sms-send');
    }
  }
  async verifyEmail(): Promise<void> {
    await this.run(
      async () => {
        if (this.emailPending) {
          await firstValueFrom(this.service.confirmEmail(this.emailCode));
          this.emailCode = '';
          this.emailPending = false;
          this.emailUnconfirmed = false;
          const fresh = await firstValueFrom(this.service.read());
          this.state.set(fresh);
          // Said only when the server now lets the switch be used: not while the contact is still
          // unverified, nor when it turned out shared or missing meanwhile (its own sentence says so).
          if (!fresh.emailUnavailableReason) this.verified.set('EMAIL');
          this.focusSoon('login-choice-toggle-email');
        } else {
          const password = this.password;
          this.password = '';
          this.emailNotSent.set(false);
          const answer = await firstValueFrom(this.service.requestEmail(password));
          const outcome = codeMailOutcome(answer?.delivery);
          if (outcome === 'NOT_SENT') {
            // Nothing went out: asking for a code that does not exist would be a dead end.
            this.emailNotSent.set(true);
            this.focusSoon('login-choice-password');
            return;
          }
          this.emailUnconfirmed = outcome === 'UNCONFIRMED';
          this.emailPending = true;
          this.focusSoon('login-choice-email-code');
        }
      },
      { currentPassword: 'login-choice-password', code: 'login-choice-email-code' },
    );
  }
  async verifyPhone(): Promise<void> {
    await this.run(
      async () => {
        this.phoneCodeSpent.set(false);
        if (this.phoneChallenge) {
          try {
            await firstValueFrom(this.service.confirmPhone(this.phoneChallenge, this.phoneCode));
          } catch (err) {
            if (!(err instanceof HttpErrorResponse) || err.status < 500) throw err;
            // A code is read once: after a server failure the same code would only be refused as
            // already used. Back to the send step, where a fresh one is asked for.
            this.restartVerification('PHONE');
            this.phoneCodeSpent.set(true);
            return;
          }
          this.phoneCode = '';
          this.phoneChallenge = null;
          this.phoneDelivery = null;
          const fresh = await firstValueFrom(this.service.read());
          this.state.set(fresh);
          if (!fresh.phoneUnavailableReason) this.verified.set('PHONE');
          this.focusSoon('login-choice-toggle-sms');
        } else {
          const sent = await firstValueFrom(this.service.requestPhone());
          this.phoneDelivery = sent.deliveryMessage?.trim() || null;
          this.phoneChallenge = sent.challengeId;
          this.focusSoon('login-choice-phone-code');
        }
      },
      { code: 'login-choice-phone-code' },
    );
  }
  /** The send and confirm steps swap their controls: the focus follows, it is never left on a removed button. */
  private focusSoon(id: string): void {
    afterNextRender(() => this.host.nativeElement.querySelector<HTMLElement>(`#${id}`)?.focus(), {
      injector: this.injector,
    });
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
    this.verified.set(null);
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
