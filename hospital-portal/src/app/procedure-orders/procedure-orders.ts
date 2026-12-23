import { InlineDiscardAskComponent } from '../shared/a11y/inline-discard-ask.component';
import { InlineSubFormDirective } from '../shared/a11y/inline-sub-form.directive';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  ElementRef,
  OnInit,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { textMatches } from '../shared/person-search';
import { isOrderCancellable } from '../shared/order-lifecycle';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import {
  ProcedureOrderService,
  ProcedureOrderRequest,
  ProcedureOrderResponse,
  ProcedureOrderStatus,
  ProcedureOrderUpdate,
  ProcedureUrgency,
} from '../services/procedure-order.service';
import { PatientResponse } from '../services/patient.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import {
  localInputInstant,
  nowLocalDatetime,
  toLocalInputValue,
  toServerDateTime,
  withServerDateTimes,
} from '../shared/date-utils';
import { refusalReason } from '../shared/refusal-reason';
import { AuthorshipService } from '../shared/authorship.service';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { blankFields, refuseFields } from '../shared/forms/invalid-fields';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { missingRequiredMessage } from '../shared/required-fields';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
type Worklist = 'all' | 'pending-consent' | ProcedureOrderStatus;

/**
 * Procedure orders (Phase 3 task 16): order → consent → schedule → progress →
 * complete/cancel against /procedure-orders. Detail renders from the list row
 * (never GET-by-id) because HOSPITAL_ADMIN may list but not read single
 * orders on the backend.
 */
/** The required fields of the order form (QA D1306). */
const PROC_REQUIRED_IDS = ['proc-patient', 'proc-name', 'proc-indication'];
/** Every field the order form may refuse. */
const PROC_ORDER_IDS = [...PROC_REQUIRED_IDS, 'proc-scheduled'];
/** The date of the schedule action. */
const SCHEDULE_IDS = ['proc-schedule'];
const PAST_DATE_KEY = 'PROCEDURES.PAST_DATE';

@Component({
  selector: 'app-procedure-orders',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    NumberEntryDirective,
    DateTimeFieldComponent,
    DateTimePipe,
    InlineDiscardAskComponent,
    InlineSubFormDirective,
    SubmitGuardDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    PatientPickerComponent,
    EnumLabelPipe,
    ModalDialogDirective,
  ],
  templateUrl: './procedure-orders.html',
  styleUrl: './procedure-orders.scss',
})
export class ProcedureOrdersComponent implements OnInit {
  private readonly orderService = inject(ProcedureOrderService);
  private readonly authorship = inject(AuthorshipService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  private readonly destroyRef = inject(DestroyRef);
  private loadVersion = 0;
  private get hospitalId(): string | null {
    return this.roleContext.effectiveHospitalIdForRequest();
  }
  readonly hasScope = computed(() => !!this.roleContext.effectiveHospitalIdForRequest());
  readonly search = signal('');
  readonly urgencyFilter = signal<ProcedureUrgency | ''>('');
  readonly visibleOrders = computed(() =>
    this.orders().filter(
      (order) =>
        (!this.urgencyFilter() || order.urgency === this.urgencyFilter()) &&
        (!this.search().trim() ||
          [order.patientName, order.patientMrn, order.procedureName, order.procedureCode].some(
            (value) => textMatches(value, this.search().trim()),
          )),
    ),
  );
  resetFilters(): void {
    this.search.set('');
    this.urgencyFilter.set('');
  }

  /**
   * Create/update = DOCTOR/NURSE; HOSPITAL_ADMIN is read-only. QA D2120/D2122: a super-admin
   * reads procedures and never orders one (the server refuses with a role sentence).
   */
  readonly canManage = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_NURSE']);
  /** Cancel = DOCTOR only (no NURSE, no super-admin alone). */
  readonly canCancel = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR']);

  /**
   * QA D1081: the ordering clinician cancels; a physician also ends a nurse's
   * or a midwife's order (ProcedureOrderServiceImpl.requireCancelAuthor).
   */
  canCancelOrder(o: ProcedureOrderResponse): boolean {
    return (
      this.canCancel &&
      isOrderCancellable(o.status) &&
      (this.authorship.isAuthor(o) || o.authorIsPhysician === false)
    );
  }

  worklist = signal<Worklist>('all');
  readonly worklists: Worklist[] = [
    'all',
    'ORDERED',
    'SCHEDULED',
    'PRE_OP_CLEARANCE_PENDING',
    'READY_FOR_PROCEDURE',
    'POSTPONED',
    'pending-consent',
    'IN_PROGRESS',
    'COMPLETED',
    'CANCELLED',
  ];

  orders = signal<ProcedureOrderResponse[]>([]);
  loading = signal(false);
  loadError = signal(false);

  readonly urgencies: ProcedureUrgency[] = ['ROUTINE', 'ELECTIVE', 'URGENT', 'EMERGENT'];
  readonly lateralities = ['LEFT', 'RIGHT', 'BILATERAL', 'NOT_APPLICABLE'];

  /* ── Create modal ── */
  showOrderModal = signal(false);
  orderSaving = signal(false);
  orderForm: ProcedureOrderRequest = this.emptyOrderForm();
  orderPatient = signal<PatientResponse | null>(null);

  /* ── Detail + lifecycle actions ── */
  viewedOrder = signal<ProcedureOrderResponse | null>(null);
  /** 'schedule' | 'consent' | 'cancel' | 'start' | 'finish' inline action form inside the detail. */
  detailAction = signal<'schedule' | 'consent' | 'cancel' | 'start' | 'finish' | null>(null);
  actionBusy = signal(false);
  scheduleDatetime = '';
  consentBy = '';
  consentFormLocation = '';
  cancelReason = '';
  operativeNote = '';
  checklistConfirmed = false;
  /** QA r115: why the act starts with no consent recorded. */
  startWithoutConsentReason = '';

  /** QA r115: the act needs a consent to start, and none is recorded: the start step asks why. */
  startsWithoutConsent(order: ProcedureOrderResponse | null): boolean {
    return !!order?.consentRequiredToStart && !order.consentObtained;
  }

  /** The server's own minimum (ClinicalOverrideReason): ten characters that are not spaces. */
  private consentReasonMissing(): boolean {
    return (
      this.startsWithoutConsent(this.viewedOrder()) &&
      this.startWithoutConsentReason.replace(/\s/g, '').length < 10
    );
  }

  private checklistMissing(): boolean {
    return !!this.viewedOrder()?.preProcedureInstructions?.trim() && !this.checklistConfirmed;
  }

  /** A reason was typed, and is too short: the refusal says so instead of asking for one. */
  consentReasonTooShort(): boolean {
    return (
      this.detailAction() === 'start' &&
      !!this.startWithoutConsentReason.trim() &&
      this.consentReasonMissing()
    );
  }

  ngOnInit(): void {
    this.load();
  }

  setWorklist(w: Worklist): void {
    this.worklist.set(w);
    this.load();
  }

  load(): void {
    const version = ++this.loadVersion;
    const hospitalId = this.hospitalId;
    if (!hospitalId) {
      this.orders.set([]);
      this.loading.set(false);
      this.closeOrder();
      this.closeOrderModal();
      return;
    }
    const worklist = this.worklist();
    this.loading.set(true);
    this.loadError.set(false);
    const source =
      worklist === 'pending-consent'
        ? this.orderService.pendingConsent(hospitalId)
        : this.orderService.byHospital(hospitalId, worklist === 'all' ? undefined : worklist);
    source.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (orders) => {
        if (version !== this.loadVersion || hospitalId !== this.hospitalId) return;
        this.orders.set(orders ?? []);
        this.loading.set(false);
      },
      error: () => {
        if (version !== this.loadVersion || hospitalId !== this.hospitalId) return;
        this.loadError.set(true);
        this.loading.set(false);
        this.toast.error(this.translate.instant('PROCEDURES.LOAD_ERROR'));
      },
    });
  }

  statusClass(status: ProcedureOrderStatus): string {
    switch (status) {
      case 'ORDERED':
        return 'status-badge status-submitted';
      case 'SCHEDULED':
      case 'READY_FOR_PROCEDURE':
        return 'status-badge status-acknowledged';
      case 'PRE_OP_CLEARANCE_PENDING':
      case 'POSTPONED':
        return 'status-badge status-warning';
      case 'IN_PROGRESS':
        return 'status-badge status-in-progress';
      case 'COMPLETED':
        return 'status-badge status-completed';
      default:
        return 'status-badge status-cancelled';
    }
  }

  urgencyClass(urgency: ProcedureUrgency | undefined): string {
    switch (urgency) {
      case 'EMERGENT':
        return 'risk-badge risk-high';
      case 'URGENT':
        return 'risk-badge risk-moderate';
      default:
        return 'risk-badge risk-low';
    }
  }

  isTerminal(order: ProcedureOrderResponse): boolean {
    return order.status === 'COMPLETED' || order.status === 'CANCELLED';
  }

  needsConsent(order: ProcedureOrderResponse): boolean {
    return !order.consentObtained && !this.isTerminal(order);
  }

  /* ── Create ── */

  emptyOrderForm(): ProcedureOrderRequest {
    return {
      patientId: '',
      hospitalId: '',
      procedureName: '',
      indication: '',
      urgency: 'ROUTINE',
      requiresAnesthesia: false,
      requiresSedation: false,
      bloodProductsRequired: false,
      imagingGuidanceRequired: false,
    };
  }

  /**
   * QA D857: whether a datetime-local value (the reader's wall clock) lies
   * before the current minute. A procedure is not planned in the past; the
   * server refuses it too. Compared as instants, so nothing here is sent.
   */
  static isPastLocal(value: string | null | undefined, nowMs: number = Date.now()): boolean {
    const at = localInputInstant(value);
    return at !== null && at.getTime() < nowMs - 60_000;
  }

  openCreate(): void {
    if (!this.hasScope()) return;
    this.orderForm = this.emptyOrderForm();
    this.orderPatient.set(null);
    this.showOrderModal.set(true);
  }

  closeOrderModal(): void {
    this.showOrderModal.set(false);
  }

  onPatientPicked(p: PatientResponse | null): void {
    this.orderPatient.set(p);
    this.orderForm.patientId = p?.id ?? '';
  }

  submitOrder(): void {
    const form = this.orderForm;
    // QA D1306 (round 28): every refusal marks its field, not only a toast.
    const root = this.host.nativeElement;
    const blank = blankFields(
      {
        'proc-patient': form.patientId,
        'proc-name': form.procedureName,
        'proc-indication': form.indication,
      },
      PROC_REQUIRED_IDS,
    );
    if (blank.length > 0) {
      // QA D1358: name the blank fields, not a fixed list.
      const message =
        missingRequiredMessage(this.translate, [
          { labelKey: 'PROCEDURES.PATIENT', value: form.patientId },
          { labelKey: 'PROCEDURES.PROCEDURE', value: form.procedureName },
          { labelKey: 'PROCEDURES.INDICATION', value: form.indication },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED');
      refuseFields(root, blank, PROC_ORDER_IDS, this.translate.instant('COMMON.FIELD_REQUIRED'));
      this.toast.error(message);
      return;
    }
    if (ProcedureOrdersComponent.isPastLocal(form.scheduledDatetime)) {
      const message = this.translate.instant(PAST_DATE_KEY);
      refuseFields(root, ['proc-scheduled'], PROC_ORDER_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], PROC_ORDER_IDS, '');
    const hospitalId = this.hospitalId;
    if (!hospitalId) return;
    form.hospitalId = hospitalId;
    this.orderSaving.set(true);
    // #948 review: the datetime-local is the user's wall clock; the server keeps
    // UTC and the list reads it back through serverTime.
    this.orderService.create(withServerDateTimes(form, ['scheduledDatetime'])).subscribe({
      next: (created) => {
        this.orderSaving.set(false);
        if (hospitalId !== this.hospitalId || this.destroyRef.destroyed) {
          this.toast.success(this.translate.instant('HOSPITAL_SCOPE.PREVIOUS_WRITE_SAVED'));
          return;
        }
        this.toast.success(this.translate.instant('PROCEDURES.CREATED'));
        this.closeOrderModal();
        this.orders.update((list) => [created, ...list]);
      },
      error: (err: unknown) => {
        this.orderSaving.set(false);
        this.toast.error(
          hospitalId !== this.hospitalId || this.destroyRef.destroyed
            ? this.translate.instant('HOSPITAL_SCOPE.PREVIOUS_WRITE_FAILED')
            : (refusalReason(err) ?? this.translate.instant('PROCEDURES.SAVE_ERROR')),
        );
      },
    });
  }

  /* ── Detail + lifecycle ── */

  openOrder(order: ProcedureOrderResponse): void {
    this.viewedOrder.set(order);
    this.detailAction.set(null);
  }

  closeOrder(): void {
    this.viewedOrder.set(null);
    this.detailAction.set(null);
  }

  openAction(action: 'schedule' | 'consent' | 'cancel' | 'start' | 'finish'): void {
    const order = this.viewedOrder();
    this.detailAction.set(action);
    this.operativeNote = '';
    this.checklistConfirmed = false;
    this.startWithoutConsentReason = '';
    if (action === 'schedule') {
      this.scheduleDatetime = order?.scheduledDatetime
        ? toLocalInputValue(order.scheduledDatetime)
        : '';
    } else if (action === 'consent') {
      const profile = this.auth.getUserProfile();
      this.consentBy = `${profile?.firstName ?? ''} ${profile?.lastName ?? ''}`.trim();
      this.consentFormLocation = '';
    } else {
      this.cancelReason = '';
    }
  }

  cancelAction(): void {
    this.detailAction.set(null);
  }

  submitSchedule(): void {
    const order = this.viewedOrder();
    if (!order || !this.scheduleDatetime) return;
    // QA D857: 01/01/2020 was accepted and offered "Débuter la procédure".
    if (ProcedureOrdersComponent.isPastLocal(this.scheduleDatetime)) {
      // QA D1306 (round 28): the date is marked, not only a toast.
      const message = this.translate.instant(PAST_DATE_KEY);
      refuseFields(this.host.nativeElement, SCHEDULE_IDS, SCHEDULE_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], SCHEDULE_IDS, '');
    // Backend auto-promotes ORDERED→SCHEDULED; send the status explicitly so
    // rescheduling from POSTPONED also lands back on SCHEDULED.
    this.applyUpdate(
      order,
      // QA D777/D784: the picker gives local wall time; the server keeps UTC.
      { status: 'SCHEDULED', scheduledDatetime: toServerDateTime(this.scheduleDatetime) },
      'PROCEDURES.SCHEDULED_SUCCESS',
    );
  }

  submitConsent(): void {
    const order = this.viewedOrder();
    if (!order || !this.consentBy.trim()) return;
    this.applyUpdate(
      order,
      {
        consentObtained: true,
        // #948 review: the list reads this back through serverTime, so it is
        // sent on the server's UTC clock, not the browser's wall clock.
        consentObtainedAt: toServerDateTime(nowLocalDatetime()),
        consentObtainedBy: this.consentBy.trim(),
        consentFormLocation: this.consentFormLocation.trim() || undefined,
      },
      'PROCEDURES.CONSENT_RECORDED',
    );
  }

  stepIncomplete(): boolean {
    return this.detailAction() === 'finish'
      ? !this.operativeNote.trim()
      : this.checklistMissing() || this.consentReasonMissing();
  }

  confirmStep(): void {
    const order = this.viewedOrder();
    const action = this.detailAction();
    if (
      !order ||
      this.actionBusy() ||
      (action !== 'start' && action !== 'finish') ||
      this.stepIncomplete()
    )
      return;
    const step: ProcedureOrderUpdate =
      action === 'start'
        ? {
            status: 'IN_PROGRESS',
            procedureConfirmed: true,
            checklistConfirmed: this.checklistConfirmed,
            ...(this.startsWithoutConsent(order)
              ? { startWithoutConsentReason: this.startWithoutConsentReason.trim() }
              : {}),
          }
        : {
            status: 'COMPLETED',
            procedureConfirmed: true,
            operativeNote: this.operativeNote.trim(),
          };
    this.applyUpdate(order, step, 'PROCEDURES.STATUS_UPDATED');
  }

  setStatus(status: ProcedureOrderStatus): void {
    const order = this.viewedOrder();
    if (!order) return;
    this.applyUpdate(order, { status }, 'PROCEDURES.STATUS_UPDATED');
  }

  toggleSiteMarked(): void {
    const order = this.viewedOrder();
    if (!order) return;
    this.applyUpdate(order, { siteMarked: !order.siteMarked }, 'PROCEDURES.STATUS_UPDATED');
  }

  private applyUpdate(
    order: ProcedureOrderResponse,
    update: ProcedureOrderUpdate,
    successKey: string,
  ): void {
    this.actionBusy.set(true);
    this.orderService.update(order.id, update).subscribe({
      next: (updated) => {
        this.toast.success(this.translate.instant(successKey));
        this.actionBusy.set(false);
        this.detailAction.set(null);
        this.replaceOrder(updated);
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('PROCEDURES.UPDATE_ERROR'));
        this.actionBusy.set(false);
      },
    });
  }

  submitCancel(): void {
    const order = this.viewedOrder();
    const reason = this.cancelReason.trim();
    if (!order || !reason) return;
    this.actionBusy.set(true);
    this.orderService.cancel(order.id, reason).subscribe({
      next: (updated) => {
        this.toast.success(this.translate.instant('PROCEDURES.CANCELLED_SUCCESS'));
        this.actionBusy.set(false);
        this.detailAction.set(null);
        this.replaceOrder(updated);
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('PROCEDURES.CANCEL_ERROR'));
        this.actionBusy.set(false);
      },
    });
  }

  private replaceOrder(updated: ProcedureOrderResponse): void {
    this.viewedOrder.set(updated);
    this.orders.update((list) => list.map((o) => (o.id === updated.id ? updated : o)));
  }
}
