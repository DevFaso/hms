import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
} from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Subscription } from 'rxjs';

import {
  PatientService,
  PortalActivationCode,
  PortalActivationState,
} from '../../services/patient.service';
import { serverAllows } from '../../shared/server-actions';
import { deliveryWarningKeys, hasActivationSent } from '../../shared/delivery-warnings';
import { refusalReason } from '../../shared/refusal-reason';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ToastService } from '../../core/toast.service';
import { serverInstant } from '../../shared/date-utils';

/** QA D4712: each stored delivery state, in words. */
const SMS_STATE_KEYS: Record<string, string> = {
  ACCEPTED: 'PORTAL_ACTIVATION.SMS.STATE.ACCEPTED',
  MESSAGE_WAITING: 'PORTAL_ACTIVATION.SMS.STATE.MESSAGE_WAITING',
  DELIVERED_TO_NETWORK: 'PORTAL_ACTIVATION.SMS.STATE.DELIVERED_TO_NETWORK',
  DELIVERY_UNCERTAIN: 'PORTAL_ACTIVATION.SMS.STATE.DELIVERY_UNCERTAIN',
  DELIVERED_TO_TERMINAL: 'PORTAL_ACTIVATION.SMS.STATE.DELIVERED_TO_TERMINAL',
  DELIVERY_IMPOSSIBLE: 'PORTAL_ACTIVATION.SMS.STATE.DELIVERY_IMPOSSIBLE',
  NO_RECEIPT: 'PORTAL_ACTIVATION.SMS.STATE.NO_RECEIPT',
};

/** States no later receipt changes (NO_RECEIPT is the sweep's last word, past the receipt timeout). */
const FINAL_SMS_STATES = ['DELIVERED_TO_TERMINAL', 'DELIVERY_IMPOSSIBLE', 'NO_RECEIPT'];

/** How often the card asks again while a receipt may still come, and at most how many times. */
export const SMS_POLL_MS = 15_000;
export const SMS_MAX_POLLS = 12;

/**
 * QA Low 2026-12-16: how long the server refuses another re-send of the same invitation
 * (`UserRoleHospitalAssignmentServiceImpl.DESK_RESEND_COOLDOWN`, the public re-send's
 * `AuthController.RESEND_COOLDOWN`), counted from the last activation SMS the operator accepted or
 * from the re-send made here. scripts/lib/activation-resend-cooldown.test.mjs keeps the two equal.
 */
export const RESEND_COOLDOWN_MS = 5 * 60_000;

/** The SMS advice that already says to show the code and hand it over: HELP would say it twice. */
const ADVICE_SHOWS_THE_CODE = [
  'PORTAL_ACTIVATION.SMS.UNCONFIRMED',
  'PORTAL_ACTIVATION.SMS.UNTRACKED',
  'PORTAL_ACTIVATION.SMS.FAILED',
];

/** A remaining time as « mm:ss », both padded (04:59, 00:07). */
export function cooldownClock(ms: number): string {
  const total = Math.max(0, Math.ceil(ms / 1000));
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${pad(Math.floor(total / 60))}:${pad(total % 60)}`;
}

/**
 * QA r70 D3206: the desk that registered a patient finishes the patient's portal account when the activation SMS
 * went nowhere. Shows the pending code (to hand over in person; the server audits the reveal and keeps it to the
 * receptionist or hospital administrator of the acting hospital) or re-sends the activation. The code lives in
 * this component only while it is open.
 *
 * QA D4712: the operator accepting an SMS is not the phone receiving it. The card shows what the operator's
 * delivery receipts said about the latest activation SMS and, when the phone has not confirmed it within the
 * window (or cannot, on a server without receipts), says so plainly and points to « Afficher le code ».
 *
 * QA R108-01: the card reads the server's state of the activation (GET /patients/{id}/portal-activation) and shows
 * « Afficher le code d'activation » and « Renvoyer l'activation » only when its `availableActions` lists them, as
 * #1704 did on the staff screens. A patient with no invitation here reads NONE: the card says so and asks nothing
 * more (it used to read `/sms-status`, which answered 404 on load). `npm run guards` (check-server-action-flags)
 * holds both buttons to the server's list.
 */
@Component({
  selector: 'app-patient-portal-activation',
  standalone: true,
  imports: [TranslateModule, ServerTimePipe, DateTimePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="info-card portal-activation" data-testid="portal-activation">
      <h3>
        <span class="material-symbols-outlined" aria-hidden="true">key</span>
        {{ 'PORTAL_ACTIVATION.TITLE' | translate }}
      </h3>
      @if (confirmed()) {
        <p role="status" data-testid="portal-activation-confirmed">
          {{ 'PORTAL_ACTIVATION.CONFIRMED' | translate }}
        </p>
      } @else if (loaded() && noInvitation()) {
        <p class="medical-text" data-testid="portal-activation-none">
          {{ 'PORTAL_ACTIVATION.NONE' | translate }}
        </p>
      } @else if (loaded()) {
        @if (sms(); as last) {
          <div
            class="portal-activation-sms"
            [class.portal-activation-sms-warn]="last.unconfirmed"
            [class.portal-activation-sms-ok]="smsDelivered()"
            role="status"
            data-testid="portal-activation-sms"
          >
            <p class="medical-text" data-testid="portal-activation-sms-state">
              {{
                'PORTAL_ACTIVATION.SMS.LAST'
                  | translate: { state: (smsStateKey() | translate), to: last.recipient ?? '' }
              }}
              @if (last.acceptedAt) {
                <span class="portal-activation-sms-time">
                  ({{ last.acceptedAt | serverTime | dateTime }})
                </span>
              }
            </p>
            <p class="medical-text" data-testid="portal-activation-sms-advice">
              {{ smsAdviceKey() | translate }}
            </p>
          </div>
        }
        @if (code(); as shown) {
          <p class="portal-activation-code" data-testid="portal-activation-code">
            <code>{{ shown.confirmationCode }}</code>
          </p>
          <p class="medical-text">{{ 'PORTAL_ACTIVATION.HOW_TO' | translate }}</p>
          @if (shown.expiresAt) {
            <p class="medical-text">
              {{
                'PLATFORM_SETUP.ACTIVATION.EXPIRES'
                  | translate: { date: (shown.expiresAt | serverTime | dateTime) }
              }}
            </p>
          }
        } @else if (showHelp() && can(state(), 'REVEAL_CODE')) {
          <!-- Not under an SMS advice that already says to show the code: the same advice twice. -->
          <p class="medical-text" data-testid="portal-activation-help">
            {{ 'PORTAL_ACTIVATION.HELP' | translate }}
          </p>
        }
        @if (error(); as reason) {
          <p class="portal-activation-error" role="alert" data-testid="portal-activation-error">
            {{ reason }}
          </p>
        }
        @if (
          state() && !code() && !can(state(), 'REVEAL_CODE') && !can(state(), 'RESEND_ACTIVATION')
        ) {
          <!-- R108-01: neither endpoint takes an action now (a death recorded, a child under 13, a closed
               hospital): the card says so rather than offering a button the server refuses. -->
          <p class="medical-text" data-testid="portal-activation-no-action">
            {{ 'PORTAL_ACTIVATION.NO_ACTION' | translate }}
          </p>
        }
        <div class="portal-activation-actions">
          @if (!code() && can(state(), 'REVEAL_CODE')) {
            <button
              type="button"
              class="btn-outline"
              data-testid="portal-activation-show"
              [disabled]="busy()"
              (click)="show()"
            >
              {{ 'PORTAL_ACTIVATION.SHOW' | translate }}
            </button>
          }
          @if (can(state(), 'RESEND_ACTIVATION')) {
            <button
              type="button"
              class="btn-outline"
              data-testid="portal-activation-resend"
              [disabled]="busy() || cooldownLeftMs() > 0"
              aria-describedby="portal-activation-wait"
              (click)="resend()"
            >
              {{ 'PORTAL_ACTIVATION.RESEND' | translate }}
            </button>
          }
        </div>
        <!--
          The server refuses a re-send within its cooldown: the button says when it opens again
          (aria-describedby), and the sentence is there only while the cooldown runs.
        -->
        <p id="portal-activation-wait" class="medical-text">
          @if (cooldownLeftMs() > 0) {
            <span data-testid="portal-activation-resend-wait">{{
              'PORTAL_ACTIVATION.RESEND_WAIT' | translate: { time: cooldownLabel() }
            }}</span>
          }
        </p>
      }
    </section>
  `,
  styles: [
    `
      .portal-activation-code code {
        font-size: 1.5rem;
        font-weight: 700;
        letter-spacing: 0.2em;
      }
      .portal-activation-error {
        color: var(--danger-text);
      }
      .portal-activation-sms {
        border-left: 3px solid var(--border-color, currentColor);
        padding-left: 0.5rem;
        margin-bottom: 0.5rem;
        overflow-wrap: anywhere;
      }
      .portal-activation-sms-warn {
        border-left-color: var(--warning-text, #b45309);
      }
      .portal-activation-sms-ok {
        border-left-color: var(--success-text, #15803d);
      }
      .portal-activation-sms-time {
        white-space: nowrap;
      }
      .portal-activation-actions {
        display: flex;
        flex-wrap: wrap;
        gap: 0.5rem;
      }
    `,
  ],
})
export class PatientPortalActivationComponent {
  readonly patientId = input.required<string>();

  protected readonly loaded = signal(false);
  protected readonly code = signal<PortalActivationCode | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  /** The server's state of the activation (QA R108-01); null until the first read lands. */
  protected readonly state = signal<PortalActivationState | null>(null);
  protected readonly sms = computed(() => this.state()?.sms ?? null);
  protected readonly confirmed = computed(
    () => this.state()?.invitation === 'CONFIRMED' || !!this.sms()?.invitationConfirmed,
  );
  protected readonly noInvitation = computed(() => this.state()?.invitation === 'NONE');
  /** QA R108-01: a button is shown only when the server lists its action. */
  protected readonly can = serverAllows;

  protected readonly smsDelivered = computed(() => this.sms()?.state === 'DELIVERED_TO_TERMINAL');
  protected readonly smsStateKey = computed(
    () => SMS_STATE_KEYS[this.sms()?.state ?? ''] ?? 'PORTAL_ACTIVATION.SMS.STATE.ACCEPTED',
  );
  protected readonly smsAdviceKey = computed(() => {
    const last = this.sms();
    if (!last) return '';
    if (last.state === 'DELIVERED_TO_TERMINAL') return 'PORTAL_ACTIVATION.SMS.DELIVERED';
    let advice = 'PORTAL_ACTIVATION.SMS.AWAITING';
    if (last.state === 'DELIVERY_IMPOSSIBLE') advice = 'PORTAL_ACTIVATION.SMS.FAILED';
    else if (last.unconfirmed) {
      advice = last.receiptsTracked
        ? 'PORTAL_ACTIVATION.SMS.UNCONFIRMED'
        : 'PORTAL_ACTIVATION.SMS.UNTRACKED';
    }
    // Never point at « Afficher le code » when the server does not offer it (review of #1711).
    return ADVICE_SHOWS_THE_CODE.includes(advice) && !this.can(this.state(), 'REVEAL_CODE')
      ? 'PORTAL_ACTIVATION.SMS.NOT_CONFIRMED_NO_CODE'
      : advice;
  });
  protected readonly showHelp = computed(
    () => !ADVICE_SHOWS_THE_CODE.includes(this.smsAdviceKey()),
  );

  /** When the server accepts the next re-send (epoch ms), and the clock the countdown reads. */
  private readonly resendOpensAt = signal<number | null>(null);
  private readonly clock = signal(Date.now());
  protected readonly cooldownLeftMs = computed(() => {
    const opensAt = this.resendOpensAt();
    return opensAt === null ? 0 : Math.max(0, opensAt - this.clock());
  });
  protected readonly cooldownLabel = computed(() => cooldownClock(this.cooldownLeftMs()));

  private readonly patients = inject(PatientService);
  private readonly translate = inject(TranslateService);
  private readonly toast = inject(ToastService);
  private readonly destroyRef = inject(DestroyRef);
  private pollTimer: ReturnType<typeof setTimeout> | null = null;
  private cooldownTimer: ReturnType<typeof setInterval> | null = null;
  /** The status read in flight, so a newer read or the card's end cancels it. */
  private smsRead: Subscription | null = null;
  private destroyed = false;

  constructor() {
    effect(() => {
      const id = this.patientId();
      untracked(() => {
        this.loaded.set(false);
        this.code.set(null);
        this.error.set(null);
        this.state.set(null);
        this.stopCooldown();
        this.loadState(id, SMS_MAX_POLLS);
      });
    });
    this.destroyRef.onDestroy(() => {
      // A read still in flight must not schedule another once the card is gone.
      this.destroyed = true;
      this.stopPolling();
      this.stopCooldown();
    });
  }

  show(): void {
    if (this.busy() || !this.loaded() || !this.can(this.state(), 'REVEAL_CODE')) return;
    const id = this.patientId();
    this.busy.set(true);
    this.error.set(null);
    this.patients.revealPortalActivationCode(id).subscribe({
      next: (shown) => {
        this.busy.set(false);
        // The page may have moved to another patient meanwhile: that patient never shows this code. A reveal that
        // lands after the state withdrew REVEAL_CODE (expired, confirmed) is not shown either.
        if (this.patientId() === id && this.can(this.state(), 'REVEAL_CODE')) this.code.set(shown);
      },
      error: (err: HttpErrorResponse) => {
        this.busy.set(false);
        this.error.set(
          refusalReason(err) ?? this.translate.instant('PLATFORM_SETUP.ACTIVATION.SHOW_FAILED'),
        );
      },
    });
  }

  resend(): void {
    if (this.busy() || !this.loaded() || !this.can(this.state(), 'RESEND_ACTIVATION')) return;
    if (this.cooldownLeftMs() > 0) return;
    const id = this.patientId();
    this.busy.set(true);
    this.error.set(null);
    this.patients.resendPortalActivation(id).subscribe({
      next: (report) => {
        this.busy.set(false);
        // A re-send may replace an expired code: the one on screen is no longer the one to hand over.
        this.code.set(null);
        if (this.patientId() === id) this.startCooldown(Date.now() + RESEND_COOLDOWN_MS);
        const sent = hasActivationSent(report, 'SMS') || hasActivationSent(report, 'EMAIL');
        this.toast.success(
          this.translate.instant(
            sent ? 'PORTAL_ACTIVATION.RESENT' : 'PORTAL_ACTIVATION.RESENT_NOWHERE',
          ),
        );
        for (const key of deliveryWarningKeys(report)) {
          this.toast.warning(this.translate.instant(key));
        }
        // QA D4712: « sent » is the operator's acceptance; follow the new SMS until its receipt says more.
        if (this.patientId() === id) this.loadState(id, SMS_MAX_POLLS);
      },
      error: (err: HttpErrorResponse) => {
        this.busy.set(false);
        const message =
          refusalReason(err) ?? this.translate.instant('PORTAL_ACTIVATION.RESEND_FAILED');
        // Review of #1711: a re-send whose SMS outcome is unknown has already replaced the code, and the server
        // keeps it. Read the state again so the card offers what the server now allows (a fresh code to show),
        // the warning kept; a refusal that changed nothing reads back the same state.
        if (this.patientId() === id) {
          this.code.set(null);
          this.loadState(id, SMS_MAX_POLLS);
        }
        this.error.set(message);
      },
    });
  }

  /**
   * Reads the server's state of the activation (QA R108-01) and, in it, the SMS state (QA D4712); while a receipt
   * may still come, asks again at most {@code polls} more times. No invitation here: nothing more is asked.
   */
  private loadState(id: string, polls: number): void {
    this.stopPolling();
    if (this.destroyed) return;
    this.smsRead = this.patients
      .getPortalActivationState(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (current) => {
          // The card may be gone, or the page moved to another patient meanwhile.
          if (this.destroyed || this.patientId() !== id) return;
          this.loaded.set(true);
          this.state.set(current ?? null);
          // A code on screen is only kept while the server still lets it be shown (an expired or burned code).
          if (!this.can(this.state(), 'REVEAL_CODE')) this.code.set(null);
          if (this.confirmed() || this.noInvitation()) {
            this.code.set(null);
            this.stopCooldown();
            return;
          }
          const status = current?.sms ?? null;
          // The server counts its cooldown from the SMS the operator accepted.
          if (status?.acceptedAt) {
            const sentAt = serverInstant(status.acceptedAt).getTime();
            if (Number.isFinite(sentAt)) this.startCooldown(sentAt + RESEND_COOLDOWN_MS);
          }
          // A receipt can still come late (after the window): keep asking, a bounded number of times.
          const mayChange =
            !!status &&
            (status.awaiting ||
              (status.receiptsTracked && !FINAL_SMS_STATES.includes(status.state)));
          if (mayChange && polls > 0 && !this.destroyed) {
            this.pollTimer = setTimeout(() => this.loadState(id, polls - 1), SMS_POLL_MS);
          }
        },
        // The card offers nothing it cannot back: without the server's state, no button.
        error: () => {
          if (this.patientId() === id) {
            this.loaded.set(true);
            this.state.set(null);
            // Without the server's state nothing can vouch for the code either.
            this.code.set(null);
            this.error.set(this.translate.instant('PORTAL_ACTIVATION.STATE_FAILED'));
          }
        },
      });
  }

  /** Disables « Renvoyer l'activation » until `opensAt`, the remaining time ticking each second. */
  private startCooldown(opensAt: number): void {
    if (this.destroyed) return;
    const current = this.resendOpensAt();
    if (current !== null && current >= opensAt) return;
    this.clock.set(Date.now());
    if (opensAt <= this.clock()) return;
    this.resendOpensAt.set(opensAt);
    if (this.cooldownTimer !== null) return;
    this.cooldownTimer = setInterval(() => {
      this.clock.set(Date.now());
      if (this.cooldownLeftMs() === 0) this.stopCooldown();
    }, 1000);
  }

  private stopCooldown(): void {
    if (this.cooldownTimer !== null) {
      clearInterval(this.cooldownTimer);
      this.cooldownTimer = null;
    }
    this.resendOpensAt.set(null);
  }

  private stopPolling(): void {
    this.smsRead?.unsubscribe();
    this.smsRead = null;
    if (this.pollTimer !== null) {
      clearTimeout(this.pollTimer);
      this.pollTimer = null;
    }
  }
}
