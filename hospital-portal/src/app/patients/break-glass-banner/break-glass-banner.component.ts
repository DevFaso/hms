import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnChanges,
  OnDestroy,
  SimpleChanges,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { refuseFields } from '../../shared/forms/invalid-fields';

import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Subscription } from 'rxjs';

import {
  BreakGlassDeclareRequest,
  BreakGlassService,
  BreakGlassSession,
} from '../../services/break-glass.service';
import { ToastService } from '../../core/toast.service';
import { AuthService } from '../../auth/auth.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
const SERVER_TIME = new ServerTimePipe();

type LoadState = 'idle' | 'loading' | 'ready' | 'error';

/**
 * Patient-detail emergency-access banner.
 *
 * <p>Shows the caller's currently-active break-glass session for the patient
 * (with a live countdown to expiry), or a "Declare break-the-glass" button
 * that opens an inline modal. Hidden entirely for users without a privileged
 * clinical/admin role so it doesn't add noise for receptionists/patients.
 */
@Component({
  selector: 'app-break-glass-banner',
  standalone: true,
  imports: [SubmitGuardDirective, ModalDialogDirective, FormsModule, TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './break-glass-banner.component.html',
  styleUrl: './break-glass-banner.component.scss',
})
export class BreakGlassBannerComponent implements OnChanges, OnDestroy {
  readonly patientId = input<string | null | undefined>(null);
  readonly compactWhenIdle = input(false);
  readonly hospitalId = input<string | null | undefined>(null);

  /** Emitted whenever a session is declared or revoked, so the parent can refresh dependent data. */
  readonly sessionChanged = output<BreakGlassSession | null>();

  private readonly service = inject(BreakGlassService);
  private readonly toast = inject(ToastService);
  private readonly auth = inject(AuthService);
  /**
   * r96: emergency access is declared by a role held at the hospital (a clinician or its
   * administrator); a platform administrator holding none there is not offered it.
   */
  private readonly capabilities = inject(ActingCapabilitiesService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  protected readonly state = signal<LoadState>('idle');
  protected readonly mySession = signal<BreakGlassSession | null>(null);
  protected readonly modalOpen = signal(false);
  protected readonly submitting = signal(false);

  protected readonly reason = signal('');
  protected readonly ttlMinutes = signal<number>(240);

  protected readonly remainingLabel = signal<string>('');
  private clockTimer?: ReturnType<typeof setInterval>;
  private inFlight?: Subscription;

  private static readonly DECLARE_ROLES = new Set([
    'DOCTOR',
    'ROLE_DOCTOR',
    'NURSE',
    'ROLE_NURSE',
    'MIDWIFE',
    'ROLE_MIDWIFE',
    'HOSPITAL_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'SUPER_ADMIN',
    'ROLE_SUPER_ADMIN',
  ]);

  /**
   * True when the caller's role allows declaring break-glass at all (drives
   * whether the banner appears at all).
   */
  protected readonly canDeclare = computed(() => {
    // Owner decision 2026-12-11: the server asks for the hospital administrator's, a doctor's, a nurse's or a
    // midwife's role held at the hospital. Each of them turns this flag on; a surgeon alone is refused there.
    if (!this.capabilities.canWrite('patientRecordWrite')) {
      return false;
    }
    const roles = this.auth.getRoles?.() ?? [];
    return roles.some((r) => BreakGlassBannerComponent.DECLARE_ROLES.has(r));
  });

  /**
   * True only when the declare action is *actually* invokable — caller is
   * privileged AND we know which patient/hospital to attach the session to.
   * Used by the template to disable the button (with a tooltip) instead of
   * letting the user click and then hit a useless "missing patient/hospital"
   * error toast.
   */
  /**
   * QA D436: BreakGlassController#findMyLiveSession admits the declaring roles
   * plus the front desk. Any other role (lab, pharmacy, billing...) got a 403
   * on every chart open; such a caller can hold no session, so it does not ask.
   */
  private canAskForMySession(): boolean {
    const roles = this.auth.getRoles?.() ?? [];
    return roles.some(
      (r) =>
        BreakGlassBannerComponent.DECLARE_ROLES.has(r) ||
        r === 'ROLE_RECEPTIONIST' ||
        r === 'RECEPTIONIST',
    );
  }

  protected readonly canInvokeDeclare = computed(
    () => this.canDeclare() && !!this.patientId() && !!this.hospitalId(),
  );

  ngOnChanges(_changes: SimpleChanges): void {
    this.refreshFromInputs();
  }

  ngOnDestroy(): void {
    this.cancelInFlight();
    this.stopClock();
  }

  /**
   * E9 #64 — "Ouvrir avec motif" on a restricted row lands here: the same
   * declaration, the same reason textarea, whichever row prompted it. Says
   * why when it cannot open, instead of doing nothing.
   *
   * @returns true when the declaration modal opened.
   */
  openDeclare(): boolean {
    if (this.mySession()?.live) {
      // Already unlocked; the restricted lines clear on the next read.
      return false;
    }
    if (!this.canDeclare()) {
      this.toast.error(this.translate.instant('BREAK_GLASS.NOT_ALLOWED'));
      return false;
    }
    if (!this.canInvokeDeclare()) {
      this.toast.error(this.translate.instant('BREAK_GLASS.NEED_HOSPITAL'));
      return false;
    }
    this.openModal();
    return true;
  }

  protected openModal(): void {
    if (!this.canDeclare()) return;
    this.reason.set('');
    this.ttlMinutes.set(240);
    this.modalOpen.set(true);
  }

  protected closeModal(): void {
    if (this.submitting()) {
      return;
    }
    this.modalOpen.set(false);
  }

  /**
   * Closes the modal only when the user clicks the backdrop itself —
   * clicks inside the panel bubble up here too (no stopPropagation on the
   * panel, which would trip @angular-eslint/template/click-events-have-key-events).
   */
  protected onBackdropClick(event: MouseEvent): void {
    if (event.target === event.currentTarget) {
      this.closeModal();
    }
  }

  protected submit(): void {
    if (!this.canDeclare()) return;
    const patientId = this.patientId();
    const hospitalId = this.hospitalId();
    const reason = this.reason().trim();

    if (!patientId || !hospitalId) {
      this.toast.error(this.translate.instant('BREAK_GLASS.MISSING_CONTEXT'));
      return;
    }
    const nonWhitespace = Array.from(reason).filter((ch) => {
      const code = ch.codePointAt(0) ?? 0;
      return !/\s/u.test(ch) && (code < 28 || code > 31);
    }).length;
    if (nonWhitespace < 10) {
      // QA D1281 class: the short justification is marked where it is typed.
      const message = this.translate.instant('CLINICAL_OVERRIDE.MIN_REASON_HINT');
      refuseFields(this.host.nativeElement, ['bgReason'], ['bgReason'], message);
      this.toast.error(message);
      return;
    }

    const ttl = this.ttlMinutes();
    const body: BreakGlassDeclareRequest = {
      patientId,
      hospitalId,
      reason,
      ttlMinutes: ttl >= 15 && ttl <= 240 ? ttl : 240,
    };

    this.submitting.set(true);
    this.cancelInFlight();
    this.inFlight = this.service.declare(body).subscribe({
      next: (session) => {
        this.mySession.set(session);
        this.sessionChanged.emit(session);
        this.toast.success(this.translate.instant('BREAK_GLASS.SESSION_ACTIVE'));
        this.submitting.set(false);
        this.modalOpen.set(false);
        this.startClock();
      },
      error: (err) => {
        this.submitting.set(false);
        this.toast.error(
          err?.error?.message ?? this.translate.instant('BREAK_GLASS.DECLARE_FAILED'),
        );
      },
    });
  }

  protected async revoke(): Promise<void> {
    const session = this.mySession();
    if (!session || !session.live) {
      return;
    }
    // QA CX-010: one click ended the emergency access mid-care.
    const confirmed = await this.confirm.ask({
      titleKey: 'BREAK_GLASS.REVOKE_CONFIRM',
      confirmKey: 'COMMON.CONFIRM',
    });
    if (!confirmed) return;
    this.cancelInFlight();
    this.inFlight = this.service.revoke(session.id, {}).subscribe({
      next: (updated) => {
        this.mySession.set(updated.live ? updated : null);
        this.sessionChanged.emit(null);
        this.toast.success(this.translate.instant('BREAK_GLASS.SESSION_REVOKED'));
        this.stopClock();
      },
      error: (err) => {
        this.toast.error(
          err?.error?.message ?? this.translate.instant('BREAK_GLASS.REVOKE_FAILED'),
        );
      },
    });
  }

  private refreshFromInputs(): void {
    const id = this.patientId();
    if (!id || !this.canAskForMySession()) {
      this.mySession.set(null);
      this.state.set('idle');
      this.stopClock();
      return;
    }
    this.state.set('loading');
    this.cancelInFlight();
    this.inFlight = this.service.findMyLiveSession(id).subscribe({
      next: (session) => {
        this.mySession.set(session);
        this.state.set('ready');
        if (session) {
          this.startClock();
        } else {
          this.stopClock();
        }
      },
      error: () => {
        this.state.set('error');
        this.mySession.set(null);
        this.stopClock();
      },
    });
  }

  private startClock(): void {
    this.cancelClockTimer();
    this.remainingLabel.set('');
    this.tickClock();
    this.clockTimer = setInterval(() => this.tickClock(), 30_000);
  }

  /** Cancels the interval but leaves {@link remainingLabel} alone — needed
   *  for the "expired" path so the label stays observable in the template. */
  private cancelClockTimer(): void {
    if (this.clockTimer) {
      clearInterval(this.clockTimer);
      this.clockTimer = undefined;
    }
  }

  /** Cancels the interval AND resets the label — used when the banner returns
   *  to the idle/no-session state. */
  private stopClock(): void {
    this.cancelClockTimer();
    this.remainingLabel.set('');
  }

  private tickClock(): void {
    const session = this.mySession();
    if (!session || !session.expiresAt) {
      this.stopClock();
      return;
    }
    // QA D532: a zone-less stamp is the server's UTC wall clock (the
    // serverTime convention); parsed raw, the browser read it as local time and
    // the countdown was off by the browser's UTC offset.
    const ms = new Date(SERVER_TIME.transform(session.expiresAt)).getTime() - Date.now();
    if (ms <= 0) {
      this.remainingLabel.set(this.translate.instant('BREAK_GLASS.EXPIRED'));
      this.mySession.set({ ...session, live: false });
      this.sessionChanged.emit(null);
      // Stop the timer but keep the 'expired' label so the template shows it.
      this.cancelClockTimer();
      return;
    }
    const totalMinutes = Math.floor(ms / 60_000);
    const hours = Math.floor(totalMinutes / 60);
    const minutes = totalMinutes % 60;
    this.remainingLabel.set(hours > 0 ? `${hours}h ${minutes}m` : `${minutes}m`);
  }

  private cancelInFlight(): void {
    this.inFlight?.unsubscribe();
    this.inFlight = undefined;
  }
}
