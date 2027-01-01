import { formatNumber } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  LOCALE_ID,
  computed,
  effect,
  inject,
  signal,
  untracked,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import { AuthService } from '../auth/auth.service';
import { ConnectivityService } from '../core/connectivity.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import {
  announceHypertensionWarning,
  announceMaternalWarning,
  announceNewbornWarning,
  announcePostpartumWarning,
} from '../shared/newborn-vital-alerts';
import { pluralKey } from '../shared/i18n/plural';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { OfflineCaptureKeyService } from './offline-capture-key.service';
import {
  OfflineVitalsQueueService,
  QueuedVitals,
  SentVitals,
} from './offline-vitals-queue.service';

/** What the indicator says: the connection, and whether something of the reader's waits here. */
export type OfflineIndicatorState = 'online' | 'offline' | 'pending' | 'rejected';

/**
 * Offline phase 1: the indicator in the top bar, on every page.
 *
 * It always says one of: connected; no connection; connected or not, N sets of vital signs wait
 * on this device; a set was refused. It opens the list of what waits: each set with when it was
 * captured, what it holds and, when the server refused it, why; a refused set can be sent again
 * or deleted, and nothing is deleted without a question.
 *
 * It also says, as each set is stored by the server, that it was — with the warnings the server
 * raised on it, which could not be computed while the set waited.
 */
@Component({
  selector: 'app-offline-status',
  standalone: true,
  imports: [TranslatePipe, ModalDialogDirective, DateTimePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <button
      type="button"
      class="offline-chip"
      data-testid="offline-status"
      [attr.data-state]="state()"
      [attr.aria-label]="name()"
      [title]="summary()"
      aria-haspopup="dialog"
      (click)="open.set(true)"
    >
      <span class="offline-dot" aria-hidden="true"></span>
      <span class="offline-label">{{ label() }}</span>
      @if (waiting() > 0) {
        <span class="offline-count" data-testid="offline-status-count" aria-hidden="true">{{
          waiting()
        }}</span>
      }
    </button>

    @if (open()) {
      <div class="modal-backdrop" tabindex="-1" (click)="close()" (keydown.escape)="close()">
        <div
          class="modal modal-lg shared-dialog"
          appModalDialog
          tabindex="-1"
          aria-labelledby="offline-queue-title"
          data-testid="offline-queue"
          (escaped)="close()"
          (click)="$event.stopPropagation()"
          (keydown.escape)="$event.stopPropagation()"
        >
          <h2 id="offline-queue-title">{{ 'OFFLINE.QUEUE.TITLE' | translate }}</h2>
          <div class="dialog-body">
            <p class="offline-state" role="status" [attr.data-state]="state()">{{ summary() }}</p>
            <p>{{ 'OFFLINE.QUEUE.EXPLAIN' | translate }}</p>
            @if (!keys.ready() && keys.eligible()) {
              <p class="offline-note" data-testid="offline-not-ready">
                {{ 'OFFLINE.QUEUE.NOT_READY' | translate }}
              </p>
            }
            @if (queue.othersWaiting() > 0) {
              <p class="offline-note" data-testid="offline-others">
                {{ 'OFFLINE.QUEUE.OTHERS' | translate: { count: queue.othersWaiting() } }}
              </p>
            }

            @if (elsewhere() > 0) {
              <!-- A set entered at another hospital: its patient and readings are shown there only. -->
              <p class="offline-note" data-testid="offline-elsewhere">{{ elsewhereNote() }}</p>
            }

            @if (queue.items().length === 0) {
              <p class="offline-empty" data-testid="offline-queue-empty">
                {{ 'OFFLINE.QUEUE.EMPTY' | translate }}
              </p>
            } @else if (here().length > 0) {
              <ul class="offline-list">
                @for (item of here(); track item.id) {
                  <li
                    class="offline-item"
                    data-testid="offline-queue-item"
                    [attr.data-status]="item.status"
                  >
                    <div class="offline-item-head">
                      <strong>{{ item.patientName }}</strong>
                      <span class="offline-item-status" [attr.data-status]="statusOf(item)">{{
                        statusLabel(item)
                      }}</span>
                    </div>
                    <p class="offline-item-when">
                      {{
                        'OFFLINE.QUEUE.CAPTURED_AT'
                          | translate: { when: (item.capturedAt | dateTime) }
                      }}
                    </p>
                    @if (item.timeUncertain) {
                      <p class="offline-item-reason" data-testid="offline-queue-time-uncertain">
                        {{ 'OFFLINE.QUEUE.TIME_UNCERTAIN' | translate }}
                      </p>
                    }
                    <p class="offline-item-readings">{{ readings(item) }}</p>
                    @if (item.status === 'rejected') {
                      <p class="offline-item-reason" data-testid="offline-queue-reason">
                        {{
                          item.rejection?.message ||
                            ('OFFLINE.QUEUE.REJECTED_NO_REASON' | translate)
                        }}
                      </p>
                      <p class="offline-item-hint">
                        {{ 'OFFLINE.QUEUE.REJECTED_HINT' | translate }}
                      </p>
                    } @else if (item.attempts > 0) {
                      <p class="offline-item-hint">
                        {{ 'OFFLINE.QUEUE.ATTEMPTS' | translate: { count: item.attempts } }}
                      </p>
                    }
                    <div class="offline-item-actions">
                      @if (item.status === 'rejected') {
                        <button
                          type="button"
                          class="btn-secondary"
                          data-testid="offline-queue-retry"
                          [attr.aria-label]="
                            'OFFLINE.QUEUE.RETRY_FOR' | translate: { patient: item.patientName }
                          "
                          (click)="retry(item)"
                        >
                          {{ 'OFFLINE.QUEUE.RETRY' | translate }}
                        </button>
                      }
                      <button
                        type="button"
                        class="btn-secondary"
                        data-testid="offline-queue-delete"
                        [attr.aria-label]="
                          'OFFLINE.QUEUE.DELETE_FOR' | translate: { patient: item.patientName }
                        "
                        (click)="discard(item)"
                      >
                        {{ 'COMMON.DELETE' | translate }}
                      </button>
                    </div>
                  </li>
                }
              </ul>
            }
          </div>
          <div class="modal-actions">
            <button
              type="button"
              class="btn-secondary"
              data-testid="offline-queue-close"
              (click)="close()"
            >
              {{ 'COMMON.CLOSE' | translate }}
            </button>
            @if (queue.pendingCount() > 0) {
              <button
                type="button"
                class="btn-primary"
                data-testid="offline-queue-send"
                [disabled]="queue.syncing()"
                (click)="sendNow()"
              >
                {{
                  (queue.syncing() ? 'OFFLINE.QUEUE.SENDING' : 'OFFLINE.QUEUE.SEND_NOW') | translate
                }}
              </button>
            }
          </div>
        </div>
      </div>
    }
  `,
  styleUrls: ['../shared/styles/shared-dialog.scss', './offline-status.component.scss'],
})
export class OfflineStatusComponent {
  protected readonly queue = inject(OfflineVitalsQueueService);
  protected readonly keys = inject(OfflineCaptureKeyService);
  private readonly auth = inject(AuthService);
  private readonly connectivity = inject(ConnectivityService);
  private readonly roleContext = inject(RoleContextService);
  private readonly translate = inject(TranslateService);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);
  private readonly locale = inject(LOCALE_ID);

  protected readonly open = signal(false);
  /** Everything of the reader's still on this device: waiting and refused. */
  protected readonly waiting = computed(() => this.queue.items().length);

  readonly state = computed<OfflineIndicatorState>(() => {
    if (this.queue.rejectedCount() > 0) return 'rejected';
    if (this.queue.pendingCount() > 0) return 'pending';
    return this.connectivity.state() === 'online' ? 'online' : 'offline';
  });

  /** The short word next to the dot. */
  protected readonly label = computed(() =>
    this.translate.instant(
      this.connectivity.state() === 'online' ? 'OFFLINE.STATE.ONLINE' : 'OFFLINE.STATE.OFFLINE',
    ),
  );

  /**
   * The indicator's accessible name: the word that is on screen, as it is written there, then
   * what waits. A name that did not hold the visible word would fail whoever speaks it to their
   * device (WCAG 2.5.3), in every state and language.
   */
  protected readonly name = computed(() => [`${this.label()}.`, ...this.waitingParts()].join(' '));

  /** The whole sentence: the indicator's tooltip and the list's first line. */
  protected readonly summary = computed(() => {
    const online = this.connectivity.state() === 'online';
    return [
      this.translate.instant(online ? 'OFFLINE.SUMMARY.ONLINE' : 'OFFLINE.SUMMARY.OFFLINE'),
      ...this.waitingParts(),
    ].join(' ');
  });

  /** What waits on this device and what was refused, one sentence each; nothing when nothing does. */
  private readonly waitingParts = computed(() => {
    const pending = this.queue.pendingCount();
    const rejected = this.queue.rejectedCount();
    const parts: string[] = [];
    if (pending > 0) {
      parts.push(
        this.translate.instant(pluralKey('OFFLINE.SUMMARY.PENDING', pending), { count: pending }),
      );
    }
    if (rejected > 0) {
      parts.push(
        this.translate.instant(pluralKey('OFFLINE.SUMMARY.REJECTED', rejected), {
          count: rejected,
        }),
      );
    }
    return parts;
  });

  constructor() {
    // QA OFF-05: this window says the state of the connection itself; the banner would lie over
    // its buttons on a phone, so it stands aside while the window is open.
    effect(() => {
      const open = this.open();
      untracked(() => this.connectivity.saidElsewhere.set(open));
    });
    inject(DestroyRef).onDestroy(() => this.connectivity.saidElsewhere.set(false));
    this.queue.sent$.pipe(takeUntilDestroyed()).subscribe((sent) => this.announceSent(sent));
    // The key is asked for as soon as the session can have it (the account and its roles are
    // known, the connection is there), so a later cut finds it in memory.
    effect(() => {
      this.auth.currentProfile();
      const roles = this.roleContext.activeRoles;
      if (!roles || this.connectivity.state() !== 'online' || this.keys.ready()) return;
      // A new connection, account or role: the key service's own bounded retries start again.
      untracked(() => void this.keys.ensure(true));
    });
  }

  protected close(): void {
    this.open.set(false);
  }

  protected sendNow(): void {
    void this.queue.sync().then((result) => {
      if (result.sent === 0 && result.rejected === 0 && result.waiting > 0) {
        this.toast.warning(this.translate.instant('OFFLINE.TOAST.STILL_WAITING'));
      }
    });
  }

  protected retry(item: QueuedVitals): void {
    void this.queue.retry(item.id);
  }

  protected async discard(item: QueuedVitals): Promise<void> {
    const confirmed = await this.confirm.ask({
      titleKey: 'OFFLINE.QUEUE.DELETE_TITLE',
      messageKey: 'OFFLINE.QUEUE.DELETE_MESSAGE',
      params: { patient: item.patientName },
      confirmKey: 'COMMON.DELETE',
    });
    if (confirmed) await this.queue.discard(item.id);
  }

  /**
   * The reader's sets entered at the hospital on screen: the only ones whose patient and readings
   * are shown. A set entered at another hospital is clinical data of that hospital: here it is
   * counted, never detailed, and it is neither sent nor deleted from here.
   */
  protected here(): QueuedVitals[] {
    const active = this.roleContext.effectiveHospitalIdForRequest();
    return this.queue.items().filter((item) => item.hospitalId === active);
  }

  /** How many of the reader's sets were entered at another hospital. */
  protected elsewhere(): number {
    return this.queue.items().length - this.here().length;
  }

  protected elsewhereNote(): string {
    const count = this.elsewhere();
    return this.translate.instant(pluralKey('OFFLINE.QUEUE.ELSEWHERE', count), { count });
  }

  protected statusOf(item: QueuedVitals): 'pending' | 'rejected' {
    return item.status === 'rejected' ? 'rejected' : 'pending';
  }

  protected statusLabel(item: QueuedVitals): string {
    return this.translate.instant(
      this.statusOf(item) === 'rejected'
        ? 'OFFLINE.QUEUE.STATUS_REJECTED'
        : 'OFFLINE.QUEUE.STATUS_PENDING',
    );
  }

  /** The readings of a set, each with its unit, in the dialog's order. */
  protected readings(item: QueuedVitals): string {
    const r = item.request;
    const n = (value: number): string => formatNumber(value, this.locale, '1.0-1');
    const parts: string[] = [];
    const add = (key: string, params: Record<string, string>): void => {
      parts.push(this.translate.instant(key, params));
    };
    if (r.temperatureCelsius != null) {
      add('OFFLINE.READING.TEMPERATURE', { value: n(r.temperatureCelsius) });
    }
    if (r.heartRateBpm != null) add('OFFLINE.READING.HEART_RATE', { value: n(r.heartRateBpm) });
    if (r.systolicBpMmHg != null || r.diastolicBpMmHg != null) {
      add('OFFLINE.READING.BLOOD_PRESSURE', {
        systolic: r.systolicBpMmHg != null ? n(r.systolicBpMmHg) : '–',
        diastolic: r.diastolicBpMmHg != null ? n(r.diastolicBpMmHg) : '–',
      });
    }
    if (r.respiratoryRateBpm != null) {
      add('OFFLINE.READING.RESP_RATE', { value: n(r.respiratoryRateBpm) });
    }
    if (r.spo2Percent != null) add('OFFLINE.READING.SPO2', { value: n(r.spo2Percent) });
    if (r.bloodGlucoseMgDl != null)
      add('OFFLINE.READING.GLUCOSE', { value: n(r.bloodGlucoseMgDl) });
    if (r.weightKg != null) add('OFFLINE.READING.WEIGHT', { value: n(r.weightKg) });
    if (r.heightCm != null) add('OFFLINE.READING.HEIGHT', { value: n(r.heightCm) });
    if (r.headCircumferenceCm != null) {
      add('OFFLINE.READING.HEAD_CIRCUMFERENCE', { value: n(r.headCircumferenceCm) });
    }
    if (r.painScale != null) add('OFFLINE.READING.PAIN', { value: n(r.painScale) });
    if (r.onOxygen) add('OFFLINE.READING.ON_OXYGEN', {});
    return parts.join(' · ');
  }

  /** The server stored a set: say so, with the warnings it raised on it. */
  private announceSent({ item, response }: SentVitals): void {
    if (item.hospitalId !== this.roleContext.effectiveHospitalIdForRequest()) {
      // The hospital on screen changed while the set was being sent: it is said, with no patient
      // and no warning of another hospital's record.
      this.toast.success(this.translate.instant('OFFLINE.TOAST.SENT_ELSEWHERE'));
      return;
    }
    if (response?.timeUncertain) {
      // Stored, but not as a set of a known time: the nurse checks it, and triages with a new set.
      this.toast.warning(
        this.translate.instant('OFFLINE.TOAST.SENT_TIME_UNCERTAIN', { patient: item.patientName }),
      );
    } else {
      this.toast.success(
        this.translate.instant('OFFLINE.TOAST.SENT', { patient: item.patientName }),
      );
    }
    announceNewbornWarning(response?.newbornAlerts, this.toast, this.translate, item.patientName);
    announcePostpartumWarning(
      response?.postpartumAlerts,
      this.toast,
      this.translate,
      item.patientName,
    );
    announceHypertensionWarning(
      response?.hypertensionAlerts,
      this.toast,
      this.translate,
      item.patientName,
    );
    announceMaternalWarning(response?.maternalAlerts, this.toast, this.translate, item.patientName);
  }
}
