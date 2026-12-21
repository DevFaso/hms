import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { refusalReason } from '../../shared/refusal-reason';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Observable } from 'rxjs';
import {
  Component,
  DestroyRef,
  ElementRef,
  WritableSignal,
  inject,
  signal,
  computed,
  OnInit,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  PendingNewbornRegistration,
  ReceptionService,
  ReceptionDashboardSummary,
  ReceptionQueueItem,
  InsuranceIssue,
  FlowBoard,
} from '../reception.service';
import { ToastService } from '../../core/toast.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { PatientSnapshotDrawerComponent } from '../patient-snapshot-drawer/patient-snapshot-drawer.component';
import { InsuranceIssuesPanelComponent } from '../insurance-issues-panel/insurance-issues-panel.component';
import { PaymentPendingPanelComponent } from '../payment-pending-panel/payment-pending-panel.component';
import {
  FlowBoardCloseUnseen,
  FlowBoardComponent,
  FlowBoardStatusChange,
} from '../flow-board/flow-board.component';
import { CloseUnseenDialogComponent } from '../close-unseen-dialog/close-unseen-dialog.component';
import { WalkInDialogComponent } from '../walkin-dialog/walkin-dialog.component';
import { WaitlistPanelComponent } from '../waitlist-panel/waitlist-panel.component';
import { NewbornsPanelComponent } from '../newborns-panel/newborns-panel.component';
import { ActivatedRoute } from '@angular/router';
import { RecallsPanelComponent } from '../recalls-panel/recalls-panel.component';
import { ReassignPanelComponent } from '../reassign-panel/reassign-panel.component';
import { AppointmentService } from '../../services/appointment.service';
import { CheckinDialogComponent } from '../checkin-dialog/checkin-dialog.component';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { DashPipe } from '../../shared/pipes/dash.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { RevealOnArrivalDirective } from '../../shared/a11y/reveal-on-arrival.directive';
import { refuseInvalidDates } from '../../shared/forms/date-submit-guard';
import { LocalDayService, followingToday } from '../../shared/local-day.service';
import { textMatches } from '../../shared/person-search';
type Tab =
  | 'queue'
  | 'insurance'
  | 'payments'
  | 'flowboard'
  | 'waitlist'
  | 'recalls'
  | 'reassign'
  | 'newborns';
type StatusFilter =
  | 'ALL'
  | 'SCHEDULED'
  | 'CONFIRMED'
  | 'ARRIVED'
  | 'IN_PROGRESS'
  | 'COMPLETED'
  | 'NO_SHOW'
  | 'WALK_IN';

@Component({
  selector: 'app-reception-cockpit',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    DashPipe,
    KeyLabelPipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    ServerTimePipe,
    PatientSnapshotDrawerComponent,
    InsuranceIssuesPanelComponent,
    PaymentPendingPanelComponent,
    FlowBoardComponent,
    WalkInDialogComponent,
    WaitlistPanelComponent,
    RecallsPanelComponent,
    ReassignPanelComponent,
    NewbornsPanelComponent,
    CheckinDialogComponent,
    CloseUnseenDialogComponent,
    RevealOnArrivalDirective,
  ],
  templateUrl: './reception-cockpit.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './reception-cockpit.component.scss',
})
export class ReceptionCockpitComponent implements OnInit {
  private readonly receptionService = inject(ReceptionService);
  /** QA r112 R112-04: the « to reassign » count for the tab's badge and the banner. */
  private readonly appointmentService = inject(AppointmentService);
  private readonly toast = inject(ToastService);
  /**
   * r96: a platform administrator holding no role at the hospital reads the desk; a walk-in, a
   * check-in and a move on the board are the desk's acts, by a role held there (the server decides).
   */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly translate = inject(TranslateService);

  private readonly destroyRef = inject(DestroyRef);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readEpoch = 0;
  readonly searchTerm = signal('');
  readonly attentionFilter = signal<'all' | 'insurance' | 'balance'>('all');
  readonly summaryLoading = signal(false);
  readonly insuranceLoading = signal(false);
  readonly paymentsLoading = signal(false);
  readonly flowLoading = signal(false);
  readonly newbornsLoading = signal(false);
  readonly newbornsFailed = signal(false);
  /**
   * QA r112 R112-04: visits whose practitioner was deactivated, waiting for reception. Shown on the
   * tab and in a banner so nobody has to open the tab to learn there are some; null until read.
   */
  readonly reassignCount = signal<number | null>(null);
  readonly reassignFailed = signal(false);
  private readonly reassignLoading = signal(false);
  /** The births here whose babies have no patient record yet, whatever the day shown. */
  readonly newborns = signal<PendingNewbornRegistration[]>([]);
  readonly summaryFailed = signal(false);
  readonly queueFailed = signal(false);
  readonly insuranceFailed = signal(false);
  readonly paymentsFailed = signal(false);
  readonly flowFailed = signal(false);
  clearQueueFilters(): void {
    this.searchTerm.set('');
    this.attentionFilter.set('all');
    this.statusFilter.set('ALL');
  }
  readonly STATUS_FILTERS: StatusFilter[] = [
    'ALL',
    'SCHEDULED',
    'CONFIRMED',
    'ARRIVED',
    'IN_PROGRESS',
    'COMPLETED',
    'NO_SHOW',
    'WALK_IN',
  ];

  /* ── State ─────────────────────────────── */
  loading = signal(false);
  /**
   * QA R101-18: the desk always shows a day. Emptied, the field waits (no reload without a date,
   * then a second one for the day typed) and takes today back when it is left empty.
   */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return this.clock.today();
  }
  /** The day the desk opens on: read from the clock now (r101 review), then the reader's. */
  // Follow-up to #1674 (day change): the day shown follows the calendar past midnight until the reader picks one.
  selectedDate = followingToday(() => this.loadAll());
  /** « ?tab=newborns » (the in-basket task's link) opens the newborns to register. */
  activeTab = signal<Tab>(
    inject(ActivatedRoute, { optional: true })?.snapshot.queryParamMap.get('tab') === 'newborns'
      ? 'newborns'
      : 'queue',
  );
  /** QA R109-05: the tab the link named, until it is scrolled into view and focused. */
  readonly arrivalTab = signal<Tab | null>(this.activeTab() === 'newborns' ? 'newborns' : null);
  statusFilter = signal<StatusFilter>('ALL');
  snapPatientId = signal<string | null>(null);
  showWalkIn = signal(false);
  checkinQueueItem = signal<ReceptionQueueItem | null>(null);
  /** QA D788: the never-seen visit the desk is closing without a consultation. */
  closeUnseenTarget = signal<FlowBoardCloseUnseen | null>(null);

  summary = signal<ReceptionDashboardSummary | null>(null);
  queueItems = signal<ReceptionQueueItem[]>([]);
  insuranceIssues = signal<InsuranceIssue[]>([]);
  paymentsPending = signal<ReceptionQueueItem[]>([]);
  flowBoard = signal<FlowBoard | null>(null);

  filteredQueue = computed(() => {
    const term = this.searchTerm().trim().toLocaleLowerCase();
    const f = this.statusFilter();
    return this.queueItems().filter(
      (item) =>
        // QA D1400 + D1401: the server says which filters open a row, by the rule its
        // summary counts through, so a card's number is the rows it opens. A walk-in's
        // status is ARRIVED, IN_PROGRESS, ...: it carries WALK_IN here, never as a status.
        (f === 'ALL' || (item.queueFilters ?? [item.status]).includes(f)) &&
        (this.attentionFilter() !== 'insurance' || item.hasInsuranceIssue) &&
        (this.attentionFilter() !== 'balance' || item.hasOutstandingBalance) &&
        (!term ||
          [
            item.patientName,
            item.mrn,
            item.providerName,
            item.departmentName,
            item.appointmentReason,
          ].some((v) => textMatches(v, term))),
    );
  });

  ngOnInit(): void {
    this.reloadAfterChange();
  }

  /**
   * r101 follow-up: « Actualiser » (and each panel's « Réessayer ») stands beside the day field,
   * outside any guard region; a read the reader asks for never happens while the field shows a
   * day it refuses (it would read the last accepted one).
   */
  loadAll(): void {
    // The desk day's own container: a draft in a panel's field (a recall's due day) is that
    // form's business, never a veto on the desk's day.
    if (refuseInvalidDates(this.host.nativeElement.querySelector('.cockpit-actions'))) return;
    this.reloadAfterChange();
  }

  /**
   * The desk re-read after a walk-in, a check-in, a payment or a closed visit: the day it was
   * loaded for (the model's) is read again, so the change shows even while a refused draft sits
   * in the day field (the draft never reached the model; nothing on screen is loaded for it).
   */
  reloadAfterChange(): void {
    // Opening the desk and Refresh also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const date = this.selectedDate();
    const request = ++this.readEpoch;
    this.summary.set(null);
    this.queueItems.set([]);
    this.insuranceIssues.set([]);
    this.paymentsPending.set([]);
    this.flowBoard.set(null);
    this.newborns.set([]);
    this.loadReassignCount(request);
    this.loadPart(
      this.receptionService.getDashboardSummary(date),
      this.summaryLoading,
      this.summaryFailed,
      (value) => this.summary.set(value),
      request,
      'RECEPTION.LOAD_SUMMARY_FAILED',
    );
    this.loadPart(
      this.receptionService.getQueue({ date }),
      this.loading,
      this.queueFailed,
      (value) => this.queueItems.set(value ?? []),
      request,
      'RECEPTION.LOAD_QUEUE_FAILED',
    );
    this.loadPart(
      this.receptionService.getInsuranceIssues(date),
      this.insuranceLoading,
      this.insuranceFailed,
      (value) => this.insuranceIssues.set(value ?? []),
      request,
    );
    this.loadPart(
      this.receptionService.getPaymentsPending(date),
      this.paymentsLoading,
      this.paymentsFailed,
      (value) => this.paymentsPending.set(value ?? []),
      request,
    );
    this.loadPart(
      this.receptionService.getFlowBoard(date),
      this.flowLoading,
      this.flowFailed,
      (value) => this.flowBoard.set(value),
      request,
    );
    this.loadPart(
      this.receptionService.getPendingNewborns(),
      this.newbornsLoading,
      this.newbornsFailed,
      (value) => this.newborns.set(value ?? []),
      request,
    );
  }

  /**
   * QA r112 R112-04 (review of #1739): the badge's count has its own generation. A total the panel emits is newer
   * than any count still on its way, so it invalidates that read, which would otherwise put back an older count.
   */
  private reassignRead = 0;

  private loadReassignCount(request: number): void {
    const read = ++this.reassignRead;
    const current = () => request === this.readEpoch && read === this.reassignRead;
    this.reassignCount.set(null);
    this.reassignLoading.set(true);
    this.reassignFailed.set(false);
    this.appointmentService
      .toReassign(0, 1)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (page) => {
          if (!current()) return;
          this.reassignCount.set(page?.totalElements ?? 0);
          this.reassignLoading.set(false);
        },
        error: () => {
          if (!current()) return;
          this.reassignFailed.set(true);
          this.reassignLoading.set(false);
        },
      });
  }

  private loadPart<T>(
    source: Observable<T>,
    loading: WritableSignal<boolean>,
    failed: WritableSignal<boolean>,
    apply: (value: T) => void,
    request: number,
    errorKey?: string,
  ): void {
    loading.set(true);
    failed.set(false);
    source.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (value) => {
        if (request !== this.readEpoch) return;
        apply(value);
        loading.set(false);
      },
      error: () => {
        if (request !== this.readEpoch) return;
        failed.set(true);
        loading.set(false);
        if (errorKey) this.toast.error(this.translate.instant(errorKey));
      },
    });
  }

  onDateChange(): void {
    this.clearQueueFilters();
    this.loadAll();
  }

  openSnapshot(patientId: string): void {
    this.snapPatientId.set(patientId);
  }

  closeSnapshot(): void {
    this.snapPatientId.set(null);
  }

  /** "Sans rendez-vous": the walk-in registration dialog. */
  openWalkIn(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.showWalkIn.set(true);
  }

  onWalkInCreated(): void {
    this.showWalkIn.set(false);
    this.reloadAfterChange();
    this.toast.success(this.translate.instant('RECEPTION.WALKIN_CREATED'));
  }

  statusClass(status: string): string {
    const map: Record<string, string> = {
      SCHEDULED: 'badge-scheduled',
      CONFIRMED: 'badge-confirmed',
      ARRIVED: 'badge-arrived',
      IN_PROGRESS: 'badge-in-progress',
      NO_SHOW: 'badge-no-show',
      COMPLETED: 'badge-completed',
      WALK_IN: 'badge-walk-in',
      CANCELLED: 'badge-cancelled',
      LEFT_WITHOUT_BEING_SEEN: 'badge-cancelled',
    };
    return 'status-badge ' + (map[status] ?? 'badge-default');
  }

  filterLabel(f: StatusFilter): string {
    if (f === 'ALL') return this.translate.instant('COMMON.ALL');
    const key = 'RECEPTION.' + f;
    return this.translate.instant(key);
  }

  formatWait(minutes: number): string {
    if (!Number.isFinite(minutes)) return '—';
    const value = Math.round(minutes);
    return this.translate.instant(value >= 60 ? 'TRACKER.DURATION_HM' : 'TRACKER.DURATION_M', {
      hours: Math.floor(value / 60),
      minutes: value >= 60 ? value % 60 : value,
    });
  }

  onFlowBoardStatusChanged(change: FlowBoardStatusChange): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.receptionService.updateEncounterStatus(change.encounterId, change.newStatus).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.STATUS_UPDATED'));
        this.reloadFlowBoard();
      },
      error: (err) => {
        // QA D788: the server says why (a visit nobody saw, the clinician's
        // steps), and the card goes back where it was.
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('RECEPTION.STATUS_UPDATE_FAILED'),
        );
        this.reloadFlowBoard();
      },
    });
  }

  onCloseUnseenRequested(request: FlowBoardCloseUnseen): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.closeUnseenTarget.set(request);
  }

  onCloseUnseenDismissed(): void {
    this.closeUnseenTarget.set(null);
  }

  onUnseenVisitClosed(): void {
    this.closeUnseenTarget.set(null);
    this.reloadAfterChange();
  }

  private reloadFlowBoard(): void {
    const request = this.readEpoch;
    this.receptionService
      .getFlowBoard(this.selectedDate())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (board) => {
          if (request === this.readEpoch) this.flowBoard.set(board);
        },
      });
  }

  openCheckIn(item: ReceptionQueueItem): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.checkinQueueItem.set(item);
  }

  onCheckedIn(): void {
    this.checkinQueueItem.set(null);
    this.reloadAfterChange();
  }

  canCheckIn(item: ReceptionQueueItem): boolean {
    return (
      this.capabilities.canWrite('appointmentWrite') &&
      !!item.appointmentId &&
      (item.status === 'SCHEDULED' || item.status === 'CONFIRMED') &&
      // QA D1489: an action that could only be refused is not offered.
      !item.patientDeceased &&
      !item.registrationInactive
    );
  }

  /** QA r112 R112-04: the panel's own read is newer than the desk's; the badge follows it. */
  onReassignTotal(total: number): void {
    this.reassignRead++;
    this.reassignCount.set(total);
    this.reassignFailed.set(false);
    this.reassignLoading.set(false);
  }
}
