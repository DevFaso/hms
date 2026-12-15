import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  Component,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { catchError, of } from 'rxjs';

import { IntegrationMessagesService } from '../../services/integration-messages.service';
import { IntegrationHealthService } from '../../services/integration-health.service';
import { IntegrationHealthSummary } from '../../services/integration-health.model';
import { OrganizationResponse, OrganizationService } from '../../services/organization.service';
import { allRows } from '../../shared/all-pages';
import {
  IntegrationMessageEvent,
  IntegrationMessagePage,
  IntegrationMessageStatus,
} from '../../services/integration-messages.model';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { toServerDateTime } from '../../shared/date-utils';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { DashPipe } from '../../shared/pipes/dash.pipe';
import { OrgTextPipe } from '../../shared/pipes/org-text.pipe';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { ToastService } from '../../core/toast.service';
import { refusalReason } from '../../shared/refusal-reason';
import { currentLocale } from '../../shared/i18n/app-locale';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import { DateTimeFieldComponent } from '../../shared/forms/date-time-field.component';
import { refuseInvalidDates } from '../../shared/forms/date-submit-guard';

const DEFAULT_PAGE_SIZE = 25;
const STATUS_OPTIONS: IntegrationMessageStatus[] = ['SENT', 'RECEIVED', 'FAILED', 'REPLAYED'];

interface ReplayState {
  messageId: string;
  busy: boolean;
  errorKey: string | null;
}

/**
 * MVP-c3 — operator surface for the Bridges-style message log + DLQ
 * + replay. Backed by `SuperAdminIntegrationMessageController` on the
 * server side; gated `ROLE_SUPER_ADMIN` via the route guard.
 */
@Component({
  selector: 'app-super-admin-integration-messages',
  standalone: true,
  imports: [
    DateTimeFieldComponent,
    DashPipe,
    KeyLabelPipe,
    DateTimePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    RouterLink,
    TranslateModule,
    OrgTextPipe,
    ModalDialogDirective,
  ],
  templateUrl: './integration-messages.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './integration-messages.scss',
})
export class IntegrationMessagesComponent implements OnInit {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly service = inject(IntegrationMessagesService);
  private readonly confirm = inject(ConfirmService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly healthService = inject(IntegrationHealthService);
  private readonly organizationService = inject(OrganizationService);

  readonly statusOptions = STATUS_OPTIONS;

  /**
   * QA D4083 / D4707 (r82): the filters are chosen by name - the organisations by
   * their name, the integrations by the name « Santé des intégrations » gives them -
   * and the list and the drawer name the integration the same way. An id the
   * inventory does not know (a retired connector) is shown as stored.
   */
  readonly integrationOptions = signal<{ id: string; name: string }[]>([]);
  readonly organizationOptions = signal<OrganizationResponse[]>([]);
  private readonly integrationNames = computed(
    () => new Map(this.integrationOptions().map((option) => [option.id, option.name])),
  );

  integrationName(integrationId: string | null | undefined): string {
    if (!integrationId) return '—';
    return this.integrationNames().get(integrationId) ?? integrationId;
  }

  // ── search filters ─────────────────────────────────────────────────
  readonly integrationId = signal('');
  readonly organizationId = signal('');
  readonly status = signal<IntegrationMessageStatus | ''>('');
  readonly fromDate = signal('');
  readonly toDate = signal('');
  readonly pageNumber = signal(0);

  // ── result state ───────────────────────────────────────────────────
  readonly loading = signal(false);
  readonly errored = signal(false);
  readonly page = signal<IntegrationMessagePage | null>(null);
  readonly rows = computed<IntegrationMessageEvent[]>(() => this.page()?.content ?? []);
  readonly totalElements = computed(() => this.page()?.totalElements ?? 0);
  readonly totalPages = computed(() => this.page()?.totalPages ?? 0);
  readonly deadLetterCount = computed(() => this.page()?.deadLetterCount ?? 0);
  /** True only when the server says the sweep is actually running (not just configured). */
  readonly retentionActive = computed(() => this.page()?.retentionActive === true);
  readonly retentionOff = computed(() => this.page()?.retentionActive === false);
  readonly retentionDays = computed(() => this.page()?.payloadRetentionDays ?? null);
  readonly unresolvedMaxDays = computed(() => this.page()?.payloadUnresolvedMaxDays ?? null);
  readonly hasPrev = computed(() => this.pageNumber() > 0);
  readonly hasNext = computed(() => this.pageNumber() < this.totalPages() - 1);

  // ── replay state — keyed on messageId so multiple rows can be in
  //    flight without stomping on each other (a busy operator might
  //    fire several replays for a partner outage). ────────────────────
  readonly replayState = signal<Map<string, ReplayState>>(new Map());

  ngOnInit(): void {
    this.search();
    this.healthService
      .getInventory()
      .pipe(catchError(() => of(null as IntegrationHealthSummary | null)))
      .subscribe((summary) =>
        this.integrationOptions.set(
          (summary?.integrations ?? [])
            .map((row) => ({ id: row.integrationId, name: row.displayName || row.integrationId }))
            .sort((a, b) => a.name.localeCompare(b.name)),
        ),
      );
    allRows((page, size) => this.organizationService.list(page, size))
      .pipe(catchError(() => of([] as OrganizationResponse[])))
      .subscribe((organizations) =>
        this.organizationOptions.set(
          [...organizations].sort((a, b) => (a.name ?? '').localeCompare(b.name ?? '')),
        ),
      );
  }

  /** Review of #1674: no search or page while a date-time on screen is one the fields refuse. */
  private datesRefused(): boolean {
    return refuseInvalidDates(this.host.nativeElement.querySelector('form.filters'));
  }

  search(): void {
    if (this.datesRefused()) return;
    this.applied = {
      integrationId: this.integrationId().trim() || undefined,
      organizationId: this.organizationId().trim() || undefined,
      status: this.status() || undefined,
      // QA D777/D784: the picker gives local wall time; the server keeps UTC.
      fromDate: this.fromDate() ? toServerDateTime(this.fromDate()) : undefined,
      toDate: this.toDate() ? toServerDateTime(this.toDate()) : undefined,
    };
    this.reloadAfterChange();
  }

  /** Review of #1674: the search the list was read with; a re-read after a replay reuses it. */
  private applied: {
    integrationId?: string;
    organizationId?: string;
    status?: IntegrationMessageStatus;
    fromDate?: string;
    toDate?: string;
  } = {};

  /** The page re-read after a replay: the search it was read with, never filters edited since. */
  private reloadAfterChange(): void {
    this.loading.set(true);
    this.errored.set(false);
    this.service
      .search({
        ...this.applied,
        page: this.pageNumber(),
        size: DEFAULT_PAGE_SIZE,
      })
      .pipe(
        catchError(() => {
          this.errored.set(true);
          return of(null);
        }),
      )
      .subscribe((result) => {
        this.page.set(result);
        this.loading.set(false);
      });
  }

  /** DLQ-only filter — fast path operators reach for first. */
  showOnlyDeadLetters(): void {
    if (this.datesRefused()) return;
    this.status.set('FAILED');
    this.pageNumber.set(0);
    this.search();
  }

  resetFilters(): void {
    this.integrationId.set('');
    this.organizationId.set('');
    this.status.set('');
    this.fromDate.set('');
    this.toDate.set('');
    this.pageNumber.set(0);
    this.search();
  }

  goToPage(target: number): void {
    if (target < 0 || target >= this.totalPages() || this.datesRefused()) {
      return;
    }
    this.pageNumber.set(target);
    this.search();
  }

  /** Retention erased this row's content: it is shown as purged and cannot be replayed. */
  isPurged(row: IntegrationMessageEvent): boolean {
    return !!row.payloadPurgedAt;
  }

  /**
   * QA D4301: a failure is replayed once. One that a later attempt took over
   * (it was replayed, or the sender's retry got through) is shown as handled
   * and has no button - which is also what the banner counts.
   */
  canReplay(row: IntegrationMessageEvent): boolean {
    return row.status === 'FAILED' && !this.isPurged(row) && !row.resolved;
  }

  /** The status shown: a handled failure reads as such, not as one still waiting. */
  statusKey(row: { status: IntegrationMessageStatus; resolved?: boolean }): string {
    return row.status === 'FAILED' && row.resolved
      ? 'INTEGRATION_MESSAGES.STATUS.FAILED_RESOLVED'
      : `INTEGRATION_MESSAGES.STATUS.${row.status}`;
  }

  /** QA D4303: the product's own message types have words; a partner's (ADT^A04) is shown as sent. */
  typeLabel(messageType: string | null): string {
    if (!messageType) return '—';
    const key = `INTEGRATION_MESSAGES.TYPE.${messageType}`;
    const label = this.translate.instant(key);
    return label === key ? messageType : label;
  }

  /** French counts 0 and 1 in the singular; English and Spanish only 1. */
  readonly dlqBadgeKey = computed(() => {
    const count = this.deadLetterCount();
    const singular = currentLocale().startsWith('fr') ? count < 2 : count === 1;
    return singular ? 'INTEGRATION_MESSAGES.DLQ_BADGE_ONE' : 'INTEGRATION_MESSAGES.DLQ_BADGE';
  });

  // ── QA D4302: detail drawer ────────────────────────────────────────
  readonly detail = signal<IntegrationMessageEvent | null>(null);
  readonly detailLoading = signal(false);
  readonly detailErrored = signal(false);
  readonly detailOpen = signal(false);

  openDetail(row: IntegrationMessageEvent): void {
    this.detailOpen.set(true);
    this.detail.set(row);
    this.detailLoading.set(true);
    this.detailErrored.set(false);
    this.service
      .getById(row.id)
      .pipe(
        catchError(() => {
          this.detailErrored.set(true);
          return of(null);
        }),
      )
      .subscribe((full) => {
        // A slow answer for a row the operator has already left is dropped.
        if (this.detail()?.id !== row.id) return;
        if (full) this.detail.set(full);
        this.detailLoading.set(false);
      });
  }

  closeDetail(): void {
    this.detailOpen.set(false);
    this.detail.set(null);
  }

  async replay(messageId: string): Promise<void> {
    const row = this.rows().find((r) => r.id === messageId);
    if ((row && !this.canReplay(row)) || this.replayBusyFor(messageId)) {
      return;
    }
    // QA D4301: asked first, and said what it does.
    const confirmed = await this.confirm.ask({
      titleKey: 'INTEGRATION_MESSAGES.REPLAY_CONFIRM.TITLE',
      messageKey: 'INTEGRATION_MESSAGES.REPLAY_CONFIRM.MESSAGE',
      params: { integration: row?.integrationId ?? '' },
      confirmKey: 'INTEGRATION_MESSAGES.REPLAY',
    });
    // Asked again after the question: a second click may have started one meanwhile.
    if (!confirmed || this.replayBusyFor(messageId)) {
      return;
    }
    this.replayState.update((map) => {
      const next = new Map(map);
      next.set(messageId, { messageId, busy: true, errorKey: null });
      return next;
    });

    this.service
      .replay(messageId)
      .pipe(
        catchError((err: unknown) => {
          // 409 on a FAILED row means retention erased its content after
          // this page was loaded (the server re-checks under a row lock).
          // Say so, and reload so the row shows as purged and its Replay
          // button disables. Anything else keeps the generic error and the
          // row where the operator can see it.
          const purged = err instanceof HttpErrorResponse && err.status === 409;
          // The server's own reason when it gave one (already replayed, content
          // purged), in the reader's language.
          const reason =
            refusalReason(err) ??
            this.translate.instant('INTEGRATION_MESSAGES.ERROR.REPLAY_FAILED');
          this.toast.error(reason);
          this.replayState.update((map) => {
            const next = new Map(map);
            next.set(messageId, { messageId, busy: false, errorKey: reason });
            return next;
          });
          if (purged) {
            this.reloadAfterChange();
          }
          return of(null);
        }),
      )
      .subscribe((result) => {
        if (!result) return;
        // Successful replay — clear the row's state and reload the
        // page so the new REPLAYED row appears at the top and the
        // DLQ counter ticks down.
        this.replayState.update((map) => {
          const next = new Map(map);
          next.delete(messageId);
          return next;
        });
        this.toast.success(this.translate.instant('INTEGRATION_MESSAGES.REPLAY_DONE'));
        if (this.detail()?.id === messageId) this.closeDetail();
        this.reloadAfterChange();
      });
  }

  replayBusyFor(messageId: string): boolean {
    return this.replayState().get(messageId)?.busy === true;
  }

  replayErrorKeyFor(messageId: string): string | null {
    return this.replayState().get(messageId)?.errorKey ?? null;
  }
}
