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
  PortalActivationSmsStatus,
} from '../../services/patient.service';
import { deliveryWarningKeys, hasActivationSent } from '../../shared/delivery-warnings';
import { refusalReason } from '../../shared/refusal-reason';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ToastService } from '../../core/toast.service';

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
 * QA r70 D3206: the desk that registered a patient finishes the patient's portal account when the activation SMS
 * went nowhere. Shows the pending code (to hand over in person; the server audits the reveal and keeps it to the
 * receptionist or hospital administrator of the acting hospital) or re-sends the activation. The code lives in
 * this component only while it is open.
 *
 * QA D4712: the operator accepting an SMS is not the phone receiving it. The card shows what the operator's
 * delivery receipts said about the latest activation SMS and, when the phone has not confirmed it within the
 * window (or cannot, on a server without receipts), says so plainly and points to « Afficher le code ».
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
      @if (sms()?.invitationConfirmed) {
        <p role="status" data-testid="portal-activation-confirmed">
          {{ 'PORTAL_ACTIVATION.CONFIRMED' | translate }}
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
        } @else {
          <p class="medical-text">{{ 'PORTAL_ACTIVATION.HELP' | translate }}</p>
        }
        @if (error(); as reason) {
          <p class="portal-activation-error" role="alert" data-testid="portal-activation-error">
            {{ reason }}
          </p>
        }
        <div class="portal-activation-actions">
          @if (!code()) {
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
          <button
            type="button"
            class="btn-outline"
            data-testid="portal-activation-resend"
            [disabled]="busy()"
            (click)="resend()"
          >
            {{ 'PORTAL_ACTIVATION.RESEND' | translate }}
          </button>
        </div>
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
  protected readonly sms = signal<PortalActivationSmsStatus | null>(null);

  protected readonly smsDelivered = computed(() => this.sms()?.state === 'DELIVERED_TO_TERMINAL');
  protected readonly smsStateKey = computed(
    () => SMS_STATE_KEYS[this.sms()?.state ?? ''] ?? 'PORTAL_ACTIVATION.SMS.STATE.ACCEPTED',
  );
  protected readonly smsAdviceKey = computed(() => {
    const last = this.sms();
    if (!last) return '';
    if (last.state === 'DELIVERED_TO_TERMINAL') return 'PORTAL_ACTIVATION.SMS.DELIVERED';
    if (last.state === 'DELIVERY_IMPOSSIBLE') return 'PORTAL_ACTIVATION.SMS.FAILED';
    if (last.unconfirmed) {
      return last.receiptsTracked
        ? 'PORTAL_ACTIVATION.SMS.UNCONFIRMED'
        : 'PORTAL_ACTIVATION.SMS.UNTRACKED';
    }
    return 'PORTAL_ACTIVATION.SMS.AWAITING';
  });

  private readonly patients = inject(PatientService);
  private readonly translate = inject(TranslateService);
  private readonly toast = inject(ToastService);
  private readonly destroyRef = inject(DestroyRef);
  private pollTimer: ReturnType<typeof setTimeout> | null = null;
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
        this.sms.set(null);
        this.loadSms(id, SMS_MAX_POLLS);
      });
    });
    this.destroyRef.onDestroy(() => {
      // A read still in flight must not schedule another once the card is gone.
      this.destroyed = true;
      this.stopPolling();
    });
  }

  show(): void {
    if (this.busy() || !this.loaded() || this.sms()?.invitationConfirmed) return;
    const id = this.patientId();
    this.busy.set(true);
    this.error.set(null);
    this.patients.revealPortalActivationCode(id).subscribe({
      next: (shown) => {
        this.busy.set(false);
        // The page may have moved to another patient meanwhile: that patient never shows this code.
        if (this.patientId() === id && !this.sms()?.invitationConfirmed) this.code.set(shown);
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
    if (this.busy() || !this.loaded() || this.sms()?.invitationConfirmed) return;
    const id = this.patientId();
    this.busy.set(true);
    this.error.set(null);
    this.patients.resendPortalActivation(id).subscribe({
      next: (report) => {
        this.busy.set(false);
        // A re-send may replace an expired code: the one on screen is no longer the one to hand over.
        this.code.set(null);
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
        if (this.patientId() === id) this.loadSms(id, SMS_MAX_POLLS);
      },
      error: (err: HttpErrorResponse) => {
        this.busy.set(false);
        this.error.set(
          refusalReason(err) ?? this.translate.instant('PORTAL_ACTIVATION.RESEND_FAILED'),
        );
      },
    });
  }

  /** Reads the SMS state; while a receipt may still come, asks again at most {@code polls} more times. */
  private loadSms(id: string, polls: number): void {
    this.stopPolling();
    if (this.destroyed) return;
    this.smsRead = this.patients
      .getPortalActivationSmsStatus(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (status) => {
          // The card may be gone, or the page moved to another patient meanwhile.
          if (this.destroyed || this.patientId() !== id) return;
          this.loaded.set(true);
          this.sms.set(status ?? null);
          if (status?.invitationConfirmed) {
            this.code.set(null);
            return;
          }
          // A receipt can still come late (after the window): keep asking, a bounded number of times.
          const mayChange =
            !!status &&
            (status.awaiting ||
              (status.receiptsTracked && !FINAL_SMS_STATES.includes(status.state)));
          if (mayChange && polls > 0 && !this.destroyed) {
            this.pollTimer = setTimeout(() => this.loadSms(id, polls - 1), SMS_POLL_MS);
          }
        },
        // The card still works without it: HELP already says to show the code when the SMS did not arrive.
        error: () => {
          if (this.patientId() === id) {
            this.loaded.set(true);
            this.sms.set(null);
          }
        },
      });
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
