import { refusalReason } from '../../shared/refusal-reason';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import {
  Component,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { forkJoin, of } from 'rxjs';
import { catchError } from 'rxjs/operators';

import {
  InstrumentOutboxService,
  OutboxMessage,
  OutboxPage,
  OutboxStatus,
  OutboxTransport,
} from '../../services/instrument-outbox.service';
import { AuthService } from '../../auth/auth.service';
import { ToastService } from '../../core/toast.service';
import { RoleContextService } from '../../core/role-context.service';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { elapsedWholeMinutes, WORK_AGEING } from '../../shared/work-ageing';
import { LabValuePipe } from '../../shared/pipes/lab-value.pipe';
import { LabCorrectionBadgeComponent } from '../shared/lab-correction-badge.component';
import {
  flagKey,
  hl7Readable,
  hl7SegmentLines,
  messageTypeKey,
  parseHl7Summary,
  resultStatusKey,
} from './hl7-summary';

/**
 * Instrument outbox monitor (P2 #17).
 *
 * Every outbound HL7 message for the caller's hospital, with its delivery
 * state — the V119 tracking columns had no reader anywhere, so a permanently
 * failed interface was indistinguishable from a working one. ERROR rows can be
 * requeued from here; nothing else in the system can move a parked row.
 */
@Component({
  selector: 'app-lab-outbox',
  standalone: true,
  imports: [
    ModalDialogDirective,
    ServerTimePipe,
    DateTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    LabValuePipe,
    LabCorrectionBadgeComponent,
  ],
  templateUrl: './lab-outbox.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './lab-outbox.scss',
})
export class LabOutboxComponent implements OnInit {
  pendingAge(createdAt: string): string | null {
    const minutes = elapsedWholeMinutes(createdAt);
    if (minutes === null) return null;
    if (minutes >= WORK_AGEING.daysDisplayHours * 60) {
      return this.translate.instant('LAB_OUTBOX.WAIT_DAYS', {
        days: Math.floor(minutes / 1440),
        hours: Math.floor((minutes % 1440) / 60),
      });
    }
    return this.translate.instant('LAB_OUTBOX.WAIT_HOURS', {
      hours: Math.floor(minutes / 60),
      minutes: minutes % 60,
    });
  }
  private readonly outboxService = inject(InstrumentOutboxService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  protected scopeName(): string | null {
    const id = this.roleContext.effectiveHospitalIdForRequest?.();
    if (!id) return null;
    return (
      this.roleContext.workHospitals?.find((h) => h.id === id)?.name ??
      (this.roleContext.activeHospitalId === id ? this.roleContext.activeHospitalName?.() : null)
    );
  }
  private readonly translate = inject(TranslateService);

  loading = signal(true);
  error = signal<string | null>(null);
  actionError = signal(false);
  page = signal<OutboxPage | null>(null);
  transport = signal<OutboxTransport | null>(null);

  statusFilter = signal<OutboxStatus | ''>('');
  pageIndex = signal(0);
  readonly pageSize = 25;

  /** Message id currently being requeued, so the button can't double-fire. */
  retryingId = signal<string | null>(null);

  detail = signal<{ message: OutboxMessage; siblings: OutboxMessage[] } | null>(null);
  detailLoading = signal(false);
  private detailRequest = 0;

  /** D4168: the Order column shows only when the list carries an order code, patient or test. */
  hasOrderColumn = computed(() =>
    (this.page()?.content ?? []).some((r) => !!(r.labOrderCode || r.patientName || r.testName)),
  );

  /** Display-only reading of the open message; null = show the raw text only. */
  detailSummary = computed(() => {
    const d = this.detail();
    if (!d) {
      return null;
    }
    // QA D5020: no HL7 text for an administrator, so the summary comes from the row's own routing facts.
    if (d.message.payloadWithheld) {
      return {
        messageType: d.message.messageType,
        patientName: d.message.patientName ?? null,
        test: d.message.testName ?? null,
        value: null,
        unit: null,
        flag: null,
        resultStatus: d.message.resultStatus ?? null,
      };
    }
    return parseHl7Summary(d.message.payload);
  });
  /** One line per HL7 segment (CR, LF or CRLF), never the stored payload rewritten. */
  detailLines = computed(() => hl7SegmentLines(this.detail()?.message.payload));
  /**
   * Why the open message is still waiting: the transport is off, or the last
   * delivery error. Null once it has been acknowledged.
   */
  waitingReason = computed((): { key: string; params?: Record<string, string> } | null => {
    const d = this.detail();
    if (!d || d.message.status === 'ACK' || d.message.status === 'SENT') {
      return null;
    }
    if (this.transport()?.enabled === false) {
      return { key: 'LAB_OUTBOX.WAITING_TRANSPORT_OFF' };
    }
    if (d.message.lastError) {
      return { key: 'LAB_OUTBOX.WAITING_LAST_ERROR', params: { error: d.message.lastError } };
    }
    return d.message.status === 'PENDING' ? { key: 'LAB_OUTBOX.WAITING_NEXT_ATTEMPT' } : null;
  });

  readonly messageTypeKey = messageTypeKey;
  readonly resultStatusKey = resultStatusKey;
  readonly flagKey = flagKey;

  rows = computed(() => this.page()?.content ?? []);
  totalPages = computed(() => {
    const p = this.page();
    return p ? Math.max(1, Math.ceil(p.totalElements / p.size)) : 1;
  });

  /** Mirrors the backend RETRY_ROLES on POST /{id}/retry. */
  canRetry = computed(() => {
    const roles = this.auth.getRoles();
    return (
      roles.includes('ROLE_LAB_MANAGER') ||
      roles.includes('ROLE_LAB_DIRECTOR') ||
      roles.includes('ROLE_HOSPITAL_ADMIN') ||
      roles.includes('ROLE_SUPER_ADMIN')
    );
  });

  ngOnInit(): void {
    this.load();
    this.outboxService.getTransport().subscribe({
      next: (t) => this.transport.set(t),
      // The queue is still useful without the banner; don't fail the page.
      error: () => this.transport.set(null),
    });
  }

  load(): void {
    this.loading.set(true);
    this.error.set(null);
    this.outboxService.search(this.statusFilter(), this.pageIndex(), this.pageSize).subscribe({
      next: (result) => {
        this.page.set(result);
        this.loading.set(false);
      },
      error: (err) => {
        console.error('Failed to load instrument outbox', err);
        this.error.set(this.translate.instant('LAB_OUTBOX.LOAD_ERROR'));
        this.loading.set(false);
      },
    });
  }

  setStatusFilter(value: OutboxStatus | ''): void {
    this.statusFilter.set(value);
    this.pageIndex.set(0);
    this.load();
  }

  previousPage(): void {
    if (this.pageIndex() > 0) {
      this.pageIndex.set(this.pageIndex() - 1);
      this.load();
    }
  }

  nextPage(): void {
    if (this.pageIndex() + 1 < this.totalPages()) {
      this.pageIndex.set(this.pageIndex() + 1);
      this.load();
    }
  }

  openDetail(row: OutboxMessage): void {
    const request = ++this.detailRequest;
    this.actionError.set(false);
    const global = this.roleContext.isSuperAdmin() && this.roleContext.globalView();
    if (global && !row.orderingHospitalId) {
      this.detail.set(null);
      this.detailLoading.set(false);
      this.actionError.set(true);
      return;
    }
    const hospitalId = global ? row.orderingHospitalId || undefined : undefined;
    this.detailLoading.set(true);
    this.detail.set(null);
    forkJoin({
      message: hospitalId
        ? this.outboxService.getMessage(row.id, hospitalId)
        : this.outboxService.getMessage(row.id),
      siblings: row.labOrderId
        ? (hospitalId
            ? this.outboxService.getMessagesForOrder(row.labOrderId, hospitalId)
            : this.outboxService.getMessagesForOrder(row.labOrderId)
          ).pipe(catchError(() => of([] as OutboxMessage[])))
        : of([] as OutboxMessage[]),
    }).subscribe({
      next: ({ message, siblings }) => {
        if (request !== this.detailRequest) return;
        this.detail.set({ message, siblings: siblings.filter((s) => s.id !== message.id) });
        this.detailLoading.set(false);
      },
      error: (err) => {
        if (request !== this.detailRequest) return;
        console.error('Failed to load outbox message', err);
        this.toast.error(refusalReason(err) ?? this.translate.instant('LAB_OUTBOX.DETAIL_ERROR'));
        this.detailLoading.set(false);
      },
    });
  }

  /** Copies the message with one segment per line (LF), ready to paste into a ticket. */
  copyPayload(): void {
    const payload = this.detail()?.message.payload;
    if (!payload) {
      return;
    }
    const done = () => this.toast.success(this.translate.instant('LAB_OUTBOX.COPIED'));
    const failed = () => this.toast.error(this.translate.instant('LAB_OUTBOX.COPY_ERROR'));
    try {
      navigator.clipboard.writeText(hl7Readable(payload)).then(done, failed);
    } catch {
      failed();
    }
  }

  closeDetail(): void {
    this.detailRequest++;
    this.detail.set(null);
    this.detailLoading.set(false);
  }

  retry(row: OutboxMessage): void {
    this.actionError.set(false);
    if (this.retryingId()) {
      return;
    }
    const global = this.roleContext.isSuperAdmin() && this.roleContext.globalView();
    if (global && !row.orderingHospitalId) {
      this.actionError.set(true);
      return;
    }
    const hospitalId = global ? row.orderingHospitalId || undefined : undefined;
    // Set the in-flight guard BEFORE dispatching — a guard read after the
    // service call has fired guards nothing (the #443 lesson).
    this.retryingId.set(row.id);
    const request = hospitalId
      ? this.outboxService.retry(row.id, hospitalId)
      : this.outboxService.retry(row.id);
    request.subscribe({
      next: () => {
        this.toast.success(this.translate.instant('LAB_OUTBOX.RETRIED'));
        this.retryingId.set(null);
        this.load();
      },
      error: (err) => {
        // The backend refusal names the actual state — surface it verbatim
        // rather than a generic failure.
        const message = refusalReason(err) ?? this.translate.instant('LAB_OUTBOX.RETRY_ERROR');
        this.toast.error(message);
        this.retryingId.set(null);
      },
    });
  }
}
