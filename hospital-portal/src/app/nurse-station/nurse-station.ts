import { reasonFieldRefusal } from '../shared/reason-dialog/reason-refusal';
import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { BloodGroupStatusComponent } from '../shared/blood-group-status/blood-group-status.component';
import { ClinicalRulesService } from '../services/clinical-rules.service';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RoleContextService } from '../core/role-context.service';
import { ConnectivityService } from '../core/connectivity.service';
import { RecoveryReread } from '../core/recovery-reread';
import type { CaptureMark } from '../offline/offline-clock';
import { OfflineVitalsQueueService, isUnreachable } from '../offline/offline-vitals-queue.service';
import { offlineCryptoAvailable } from '../offline/offline-crypto';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
import { OfflineListsNoteComponent } from '../offline/offline-lists-note.component';
import { SessionEndService } from '../core/session-end.service';
import { NurseStationListsMemory } from './nurse-station-lists-memory.service';
import {
  Component,
  DestroyRef,
  computed,
  effect,
  untracked,
  inject,
  OnInit,
  OnDestroy,
  signal,
  HostListener,
  ViewChild,
  ElementRef,
  AfterViewChecked,
  ChangeDetectionStrategy,
} from '@angular/core';
import { isNeverSeenVisit } from '../core/encounter-start';
import { VITAL_SIGN_LIMITS, VitalSignField } from '../shared/vital-sign-limits';
import { refuseFields } from '../shared/forms/invalid-fields';
import { withUnreadableNumbers } from '../shared/forms/number-entry';
import { joinReasons } from '../shared/required-fields';

/** The vitals dialog's input of each bounded reading (nurse-station.html). */
const VITAL_FIELD_IDS: Record<VitalSignField, string> = {
  temperatureCelsius: 'vf-temp',
  heartRateBpm: 'vf-hr',
  respiratoryRateBpm: 'vf-rr',
  systolicBpMmHg: 'vf-sbp',
  diastolicBpMmHg: 'vf-dbp',
  spo2Percent: 'vf-spo2',
  bloodGlucoseMgDl: 'vf-glucose',
  weightKg: 'vf-weight',
  heightCm: 'vf-height',
  headCircumferenceCm: 'vf-head-circumference',
};

/** Every number field of the vitals dialog, in its order (the pain score is not a bounded reading). */
const VITAL_DIALOG_NUMBER_IDS: readonly string[] = [...Object.values(VITAL_FIELD_IDS), 'vf-pain'];

/** One refused reading: its input and its own reason (already translated). */
export interface VitalRefusal {
  id: string;
  message: string;
}
import {
  GLUCOSE_ENTRY_UNITS,
  GLUCOSE_ENTRY_UNIT_LABELS,
  GlucoseEntryUnit,
  glucoseFromMgDl,
  glucoseToMgDl,
} from '../shared/glucose-units';
import { formatDecimal } from '../shared/i18n/app-locale';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { defer, forkJoin, Observable, of, Subject, Subscription, interval } from 'rxjs';
import {
  catchError,
  debounceTime,
  exhaustMap,
  switchMap,
  take,
  tap,
  finalize,
  map,
} from 'rxjs/operators';
import {
  NurseTaskService,
  NurseVitalTask,
  NurseMedicationTask,
  NurseOrderTask,
  NurseHandoff,
  NurseHandoffCreateRequest,
  NurseHandoffRecipient,
  NurseAnnouncement,
  NurseDashboardSummary,
  NurseWorkboardPatient,
  NurseFlowBoard,
  NurseAdmissionSummary,
  NurseVitalCaptureRequest,
  NurseTaskItem,
  NurseTaskCreateRequest,
  NurseInboxItem,
  NurseCareNoteRequest,
  NurseCareNoteResponse,
  MedicationAdministrationRequest,
} from '../services/nurse-task.service';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { PatientResponse, PatientService } from '../services/patient.service';
import { ToastService } from '../core/toast.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  fromServerDateTime,
  isServerTimeToday,
  localDateString,
  serverInstant,
  toServerDateTime,
} from '../shared/date-utils';
import {
  EncounterService,
  EncounterResponse,
  isClosedEncounterStatus,
  isInpatientStay,
} from '../services/encounter.service';
import { PatientTrackerWsService } from '../services/patient-tracker-ws.service';
import { AuthService } from '../auth/auth.service';
import { TriageFormComponent } from './triage-form/triage-form.component';
import { NursingIntakeFormComponent } from './nursing-intake-form/nursing-intake-form.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import {
  StrengthConflictAckComponent,
  StrengthConflictAnswer,
  strengthChangedRefusal,
  strengthConflictFields,
  strengthConflictGap,
  strengthConflictHeld,
  strengthConflictRefusal,
} from './strength-conflict-ack/strength-conflict-ack.component';
import {
  ControlledDoseWaste,
  WitnessPickerComponent,
  wasteBlocksDose,
  wasteExceedsDrawn,
  wasteFields,
} from './witness-picker/witness-picker.component';
import { CdsCardListComponent } from '../shared/cds-card/cds-card.component';
import { CdsCard } from '../shared/cds-card/cds-card.model';
import { MedicationRoutePipe } from '../shared/pipes/medication-route.pipe';
import { CloseUnseenDialogComponent } from '../reception/close-unseen-dialog/close-unseen-dialog.component';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { offersHeadCircumference, offersMaternalConcerns } from '../shared/patient-measures';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refusalReason } from '../shared/refusal-reason';
import { NursingNotesPanelComponent } from '../encounters/nursing-notes-panel/nursing-notes-panel.component';
import { InBasketPanelComponent } from '../dashboard/in-basket-panel/in-basket-panel';
import {
  announceHypertensionWarning,
  announceMaternalWarning,
  announceNewbornWarning,
  announcePostpartumWarning,
} from '../shared/newborn-vital-alerts';
import { OrganDamageSymptomsComponent } from '../shared/organ-damage-symptoms/organ-damage-symptoms.component';
import { OrganDamageSymptom } from '../shared/organ-damage-symptoms';
import { MaternalConcernsComponent } from '../shared/maternal-concerns/maternal-concerns.component';
import { MaternalConcern } from '../shared/maternal-concerns';
import { ReasonDialogComponent } from '../shared/reason-dialog/reason-dialog.component';
import { MarDoseHistoryComponent } from './mar-dose-history/mar-dose-history.component';
import { EARLY_DOSE_FIELD, earlyDoseDialogKeys, earlyDoseRefusal } from './early-dose';
import { GIVEN_BEFORE_HOLD_REASON_FIELD, givenBeforeHoldRefusal } from './given-before-hold';
import {
  AllergyHold,
  allergyHoldRefusal,
} from '../shared/allergy-acknowledgement/allergy-acknowledgement';
import { AllergyHoldDialogComponent } from '../shared/allergy-acknowledgement/allergy-hold-dialog.component';
import { AllergyReviewStateComponent } from '../shared/allergy-acknowledgement/allergy-review-state.component';
import type { AllergyReviewState } from '../shared/allergy-acknowledgement/allergy-acknowledgement';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { hospitalNow } from '../shared/hospital-clock';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
import { textMatches } from '../shared/person-search';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
type FilterMode = 'me' | 'unit' | 'all';
type SectionType =
  | 'vitals'
  | 'medications'
  | 'orders'
  | 'handoffs'
  | 'workboard'
  | 'flowboard'
  | 'admissions'
  | 'tasks'
  | 'inbox';

/**
 * QA D777: a `datetime-local` value (`2026-10-24T14:00`, the reader's wall
 * time) as a UTC ISO instant, or undefined when empty or unreadable.
 */
export function localInputToUtcIso(value: string | undefined | null): string | undefined {
  if (!value) return undefined;
  const instant = new Date(value);
  return Number.isNaN(instant.getTime()) ? undefined : instant.toISOString();
}

/** QA D6008: a patient id from the record's link (anything else opens nothing). */
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** QA D6008: the only place the form goes back to: a patient record, on one of its tabs. */
const RECORD_RETURN_PATTERN =
  /^\/patients\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(\?tab=[a-z-]+)?$/i;

/** A list of the nurse station that is read on its own and can fail on its own. */
export type NurseRead =
  | 'handoffs'
  | 'completedHandoffs'
  | 'workboard'
  | 'pendingAdmissions'
  | 'nursingTasks'
  | 'inbox'
  | 'awaitingTriage';

@Component({
  selector: 'app-nurse-station',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    OfflineListsNoteComponent,
    NumberEntryDirective,
    DateTimeFieldComponent,
    BloodGroupStatusComponent,
    FormControlStyleDirective,
    PatientSafetyHeaderComponent,
    DateTimePipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    MedicationRoutePipe,
    CommonModule,
    FormsModule,
    RouterLink,
    TranslatePipe,
    TriageFormComponent,
    NursingNotesPanelComponent,
    InBasketPanelComponent,
    OrganDamageSymptomsComponent,
    MaternalConcernsComponent,
    CloseUnseenDialogComponent,
    NursingIntakeFormComponent,
    EnumLabelPipe,
    PatientPickerComponent,
    ServerTimePipe,
    CdsCardListComponent,
    WitnessPickerComponent,
    StrengthConflictAckComponent,
    ReasonDialogComponent,
    AllergyHoldDialogComponent,
    AllergyReviewStateComponent,
    MarDoseHistoryComponent,
  ],
  templateUrl: './nurse-station.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './nurse-station.scss',
})
export class NurseStationComponent implements OnInit, OnDestroy, AfterViewChecked {
  /** D622: admission times are UTC wall clock; show them in the user's zone. */
  protected readonly fromServerDateTime = fromServerDateTime;
  private readonly nurseService = inject(NurseTaskService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly encounterService = inject(EncounterService);
  formatWait(minutes: number | undefined | null): string {
    if (minutes == null) return '—';
    const hours = Math.floor(minutes / 60);
    const mins = minutes % 60;
    const min = this.translate.instant('NURSE.MIN_UNIT');
    if (!hours) return `${mins} ${min}`;
    if (hours < 24) return `${hours} h` + (mins ? ` ${mins} ${min}` : '');
    return (
      `${Math.floor(hours / 24)} ${this.translate.instant('NURSE.DAY_UNIT')}` +
      (hours % 24 ? ` ${hours % 24} h` : '')
    );
  }

  private readonly translate = inject(TranslateService);
  private readonly clinicalRules = inject(ClinicalRulesService);
  /**
   * V356: a warning's « provisoire » sentence follows this hospital's sign-off of its rule (« validée le … »).
   * The hospital's statuses are read once, as the page opens; until then the fixed wording stays.
   */
  private readonly ruleStatus = (ruleKey: string): string | null =>
    this.clinicalRules.statusSentence(
      this.roleContext.effectiveHospitalIdForRequest(),
      ruleKey,
      this.translate,
    );
  private readonly trackerWs = inject(PatientTrackerWsService);
  private readonly auth = inject(AuthService);
  private readonly destroyRef = inject(DestroyRef);
  /** Counts the sessions this page has seen end: a request begun under one is not finished under the next. */
  private sessionEpoch = 0;
  private readonly sessionEnded = inject(SessionEndService)
    .identityEnded$.pipe(takeUntilDestroyed())
    .subscribe(() => this.sessionEpoch++);
  private readonly roleContext = inject(RoleContextService);
  private readonly connectivity = inject(ConnectivityService);
  private readonly offlineQueue = inject(OfflineVitalsQueueService);
  /**
   * Offline phase 1: the connection is down and the two lists a set of vital signs is recorded
   * from (vitals due, the patient board) are shown as they were at the last answer. Nothing else
   * is kept: every other list says it could not be read, as before.
   */
  readonly listsAsOfLastAnswer = signal(false);
  /** The patient board on screen is the one last answered (it is kept on its own, without the vitals-due list). */
  readonly boardAsOfLastAnswer = signal(false);
  /** QA OFF-04: the flow board could not be read at the last attempt. */
  readonly flowBoardFailed = signal(false);
  /**
   * Rex F5 on #1940: the lists whose last read failed. Each is said on its own tab; a list that
   * could not be read is never shown as « no handoffs », « no tasks », « no admissions ».
   */
  private readonly failedReads = signal<ReadonlySet<NurseRead>>(new Set());
  readFailed(read: NurseRead): boolean {
    return this.failedReads().has(read);
  }
  /** The reads just `asked` answered, except those in `failed`. */
  private noteReads(asked: readonly NurseRead[], failed: ReadonlySet<NurseRead>): void {
    this.failedReads.update((before) => {
      const now = new Set(before);
      for (const read of asked) {
        if (failed.has(read)) now.add(read);
        else now.delete(read);
      }
      return now;
    });
  }
  /** The server cannot be reached now (the device is offline, or a request got no answer). */
  private unreachableNow(): boolean {
    return this.connectivity.state() !== 'online';
  }
  /**
   * Offline phase 1: the filter each group of lists on screen was read for (the vitals-due group
   * and the patient-board group answer separately). With a connection the filter changes at once
   * and each group follows as it answers, as it always did. With none, a list is kept on screen
   * only under the filter it was read for: a list of « my patients » is never shown as « all ».
   */
  private readonly listsOf: Record<'fast' | 'slow', FilterMode | null> = { fast: null, slow: null };

  /**
   * The connection was lost while the filter was changing to `mode`. When nothing of `mode` is on
   * screen yet (both groups still hold the lists of the filter before), the filter goes back to
   * that one: its lists stay, as of their last answer, and the note beside the filter says why.
   * When one group has already answered for `mode`, the filter stays and the other group, which
   * holds nothing of `mode`, shows that it could not be read.
   */
  private backToTheFilterOfTheLists(mode: FilterMode): void {
    const { fast, slow } = this.listsOf;
    if (this.filterMode() !== mode || fast === null || fast !== slow || fast === mode) return;
    this.filterMode.set(fast);
    this.filterAskedOffline.set(true);
    if (this.vitalsAnsweredAt()) this.listsAsOfLastAnswer.set(true);
  }

  private readonly listsMemory = inject(NurseStationListsMemory);

  /**
   * Review of #1941: on a partial connection one read of the lists fails (connection said gone)
   * and a sibling is answered (said back), and each « back » read the lists again, without end.
   * One read at a recovery, none other for 30 s: the periodic refresh covers the rest.
   *
   * Rex F6 on #1941: read in the background as soon as either list has an answer. The time of
   * the last full refresh is not that: it stays unset when the due list answered and the
   * medication list did not, or when only the patient board came back, and the lists on screen
   * were then hidden behind « loading » for as long as a hanging request takes.
   */
  private readonly recoveryReread = new RecoveryReread(
    () => this.loadAll(this.aListWasAnswered()),
    30_000,
  );
  /** The vitals-due list or the patient board was answered (or restored as last answered). */
  private aListWasAnswered(): boolean {
    return !!this.vitalsAnsweredAt() || !!this.boardAnsweredAt();
  }

  /**
   * QA OFF-03: the nurse station was just opened again and the server cannot be reached: the
   * lists as they were last answered in this session come back, under the filter they were read
   * for. Each of the two is restored on its own, with its own time of answer: the patient board
   * returns even when the vitals-due list was never answered, and the other way round.
   */
  private restoreKeptLists(): void {
    const kept = this.listsMemory.of(this.roleContext.effectiveHospitalIdForRequest());
    if (!kept) return;
    const keptMode = kept.mode as FilterMode;
    if (this.oversightOnly() && keptMode !== 'all') return;
    // A list already on screen for another filter is never joined by one of the kept filter.
    const other = [this.listsOf.fast, this.listsOf.slow].some(
      (shown) => shown !== null && shown !== keptMode,
    );
    if (other) return;
    let restored = false;
    if (this.listsOf.fast === null && kept.vitals && kept.vitalsAnsweredAt) {
      this.vitals.set(kept.vitals);
      this.vitalsAnsweredAt.set(kept.vitalsAnsweredAt);
      this.lastRefreshed.set(kept.vitalsAnsweredAt);
      this.listsOf.fast = keptMode;
      this.listsAsOfLastAnswer.set(true);
      restored = true;
    }
    if (this.listsOf.slow === null && kept.workboard && kept.boardAnsweredAt) {
      this.workboard.set(kept.workboard);
      this.boardAnsweredAt.set(kept.boardAnsweredAt);
      this.listsOf.slow = keptMode;
      this.boardAsOfLastAnswer.set(true);
      restored = true;
    }
    if (restored && this.filterMode() !== keptMode) this.filterMode.set(keptMode);
  }

  constructor() {
    let before = this.connectivity.state();
    effect(() => {
      const state = this.connectivity.state();
      const was = before;
      before = state;
      if (state === was) return;
      untracked(() => {
        if (state === 'online') {
          // QA OFF-06: the connection is back: the lists are read again now, not at the next poll
          // (over the lists on screen, when there are some). Bounded (review of #1941).
          this.recoveryReread.recovered();
        } else if (
          was === 'online' &&
          this.vitalsAnsweredAt() &&
          this.listsOf.fast === this.filterMode()
        ) {
          // The connection just went: the lists on screen are the last answer, said at once.
          this.listsAsOfLastAnswer.set(true);
        }
      });
    });
  }

  /** A change of filter was asked for with no connection: said beside the filter, while it lasts. */
  private readonly filterAskedOffline = signal(false);
  readonly filterNeedsConnection = computed(
    () => this.filterAskedOffline() && this.connectivity.state() !== 'online',
  );
  /** Administrative oversight never substitutes for a held clinical role. */
  canDocumentCare(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_DOCTOR']);
  }

  canCreateNursing(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_NURSE', 'ROLE_MIDWIFE']);
  }

  readonly oversightOnly = computed(
    () => this.roleContext.isSuperAdmin() && !this.canDocumentCare(),
  );
  readonly boardDepartment = signal('');
  readonly boardClinician = signal('');
  readonly boardView = signal<'cards' | 'table'>('cards');
  readonly boardDepartments = computed(() =>
    [
      ...new Set(
        this.workboard()
          .map((p) => p.departmentName)
          .filter(Boolean),
      ),
    ].sort(),
  );
  readonly boardClinicians = computed(() =>
    [
      ...new Set(
        this.workboard()
          .map((p) => p.attendingDoctor)
          .filter(Boolean),
      ),
    ].sort(),
  );
  readonly visibleWorkboard = computed(() => {
    const term = this.searchTerm().trim().toLocaleLowerCase();
    return this.workboard().filter(
      (p) =>
        (!this.boardDepartment() || p.departmentName === this.boardDepartment()) &&
        (!this.boardClinician() || p.attendingDoctor === this.boardClinician()) &&
        (!term ||
          [p.patientName, p.mrn, p.roomBed, p.departmentName, p.attendingDoctor].some((value) =>
            textMatches(value, term),
          )),
    );
  });

  clearBoardFilters(): void {
    this.searchTerm.set('');
    this.boardDepartment.set('');
    this.boardClinician.set('');
  }

  showOverdueDoses(): void {
    this.setSection('medications');
    this.overdueOnly.set(true);
  }

  private fastRequest = 0;
  private slowRequest = 0;
  /**
   * One sequence for every read of the patient board, whichever path asked (the periodic refresh
   * or a live event): only the latest asked is shown, so an older answer that arrives late never
   * replaces a newer board, nor dates it as fresh.
   */
  private boardRequest = 0;
  readonly searchTerm = signal('');
  readonly overdueOnly = signal(false);
  readonly vitalsFailed = signal(false);
  readonly medicationsFailed = signal(false);
  readonly ordersFailed = signal(false);
  readonly visibleVitals = computed(() =>
    this.vitals().filter(
      (v) => (!this.overdueOnly() || v.overdue) && this.matchesTask(v.patientName, v.type),
    ),
  );
  readonly visibleMedications = computed(() =>
    this.medications().filter(
      (m) =>
        (!this.overdueOnly() || m.status === 'OVERDUE') &&
        this.matchesTask(m.patientName, m.medication),
    ),
  );
  readonly visibleOrders = computed(() =>
    this.orders().filter((o) => this.matchesTask(o.patientName, o.orderType)),
  );
  readonly hasTaskFilters = computed(() => !!this.searchTerm() || this.overdueOnly());
  readonly taskListSection = computed(() =>
    ['vitals', 'medications', 'orders'].includes(this.activeSection()),
  );
  readonly sectionLabels: Record<SectionType, string> = {
    vitals: 'NURSE.VITALS_DUE',
    medications: 'NURSE.MEDICATION_MAR',
    orders: 'NURSE.ORDERS',
    handoffs: 'NURSE.HANDOFFS',
    workboard: 'NURSE.WORKBOARD',
    flowboard: 'NURSE.FLOW_BOARD',
    admissions: 'NURSE.ADMISSIONS',
    tasks: 'NURSE.TASK_BOARD',
    inbox: 'NURSE.INBOX',
  };
  private matchesTask(patient: string, detail: string): boolean {
    const term = this.searchTerm().trim().toLocaleLowerCase();
    return !term || [patient, detail].some((v) => textMatches(v, term));
  }
  clearTaskFilters(): void {
    this.searchTerm.set('');
    this.overdueOnly.set(false);
  }
  private refreshSub?: Subscription;
  private slowRefreshSub?: Subscription;
  private sentSub?: Subscription;
  private wsEventsSub?: Subscription;

  @ViewChild('reasonDialog') reasonDialogRef?: ElementRef<HTMLElement>;
  private dialogFocused = false;

  /* ── State signals ──────────────────────────────────────── */
  activeSection = signal<SectionType>('vitals');
  vitals = signal<NurseVitalTask[]>([]);
  medications = signal<NurseMedicationTask[]>([]);
  orders = signal<NurseOrderTask[]>([]);
  handoffs = signal<NurseHandoff[]>([]);

  /**
   * QA D1075: "Rapporté par … <time>" is when the handoff was reported. The
   * row's updatedAt moves when it is completed, so it showed the completion
   * time; it is only the fallback for a server that sends no createdAt.
   */
  handoffReportedAt(h: NurseHandoff): string {
    return h.createdAt ?? h.updatedAt;
  }
  /**
   * Completed handoffs, fetched on demand. The ?status= endpoint parameter
   * shipped in PR #462 with zero callers — the record of who handed off what,
   * completed by whom, existed and was unreadable from any UI.
   */
  handoffView = signal<'PENDING' | 'COMPLETED'>('PENDING');
  completedHandoffs = signal<NurseHandoff[]>([]);
  completedHandoffsLoading = signal(false);
  announcements = signal<NurseAnnouncement[]>([]);
  summary = signal<NurseDashboardSummary | null>(null);
  private pendingLoads = signal(0);
  loading = computed(() => this.pendingLoads() > 0);
  filterMode = signal<FilterMode>(this.roleContext.isSuperAdmin() ? 'all' : 'me');
  lastRefreshed = signal<Date | null>(null);
  /** When the vitals-due list and the patient board on screen were each last answered by the server. */
  private readonly vitalsAnsweredAt = signal<Date | null>(null);
  private readonly boardAnsweredAt = signal<Date | null>(null);
  /**
   * The time the offline note gives for the two lists kept on screen: the older of their two last
   * answers (they are refreshed at different rates), so neither list is ever given as more recent
   * than it is.
   */
  readonly listsAnsweredAt = computed(() => {
    const vitals = this.vitalsAnsweredAt();
    const board = this.boardAnsweredAt();
    if (!vitals || !board) return vitals ?? board;
    return board.getTime() < vitals.getTime() ? board : vitals;
  });

  /* MVP 12 signals */
  workboard = signal<NurseWorkboardPatient[]>([]);
  flowBoard = signal<NurseFlowBoard | null>(null);
  pendingAdmissions = signal<NurseAdmissionSummary[]>([]);

  /* Vitals capture dialog state */
  vitalsCaptureFor = signal<{ patientId: string; patientName: string } | null>(null);
  /**
   * QA D1077 (sibling): head circumference is a growth measurement. The ward
   * vitals offered it for a 65-year-old; it is offered only on the growth
   * tab's age rule (shared/patient-measures), read from the patient's DOB.
   */
  readonly vitalsPatientDob = signal<string | null>(null);
  readonly showHeadCircumference = computed(() => offersHeadCircumference(this.vitalsPatientDob()));
  private readonly patientLookup = inject(PatientService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  vitalsForm = signal<NurseVitalCaptureRequest>({});
  vitalsCapturing = signal(false);

  /* MVP 13 signals */
  nursingTasks = signal<NurseTaskItem[]>([]);
  inboxItems = signal<NurseInboxItem[]>([]);
  inboxUnreadCount = signal(0);

  /* Task create dialog */
  taskCreateOpen = signal(false);
  taskForm = signal<Partial<NurseTaskCreateRequest>>({});
  /** The patient picked in the create-task modal; its id is what the request carries. */
  taskPatient = signal<PatientResponse | null>(null);
  taskCreating = signal(false);

  /* Handoff create dialog (P0 #1 — real SBAR handoffs) */
  handoffCreateOpen = signal(false);
  handoffForm = signal<Partial<NurseHandoffCreateRequest>>({});
  /** QA D776: the colleagues the handoff can be addressed to. */
  handoffRecipients = signal<NurseHandoffRecipient[]>([]);
  handoffPatient = signal<PatientResponse | null>(null);
  handoffCreating = signal(false);

  /* Care note dialog */
  careNoteFor = signal<{ patientId: string; patientName: string } | null>(null);
  careNoteForm = signal<NurseCareNoteRequest>({ template: 'DAR' });
  careNoteCreating = signal(false);

  /* MAR action state */
  actionInProgress = signal<string | null>(null);
  readonly promptTask = computed(() =>
    this.medications().find((m) => m.id === this.reasonPrompt()?.taskId),
  );
  reasonPrompt = signal<{ taskId: string; action: 'GIVEN' | 'HELD' | 'REFUSED' } | null>(null);
  reasonText = signal('');

  /* Triage & Nursing-Intake dialog state (MVP 2 + MVP 3) */
  triageEncounter = signal<EncounterResponse | null>(null);
  intakeEncounter = signal<EncounterResponse | null>(null);
  encounterLookupInProgress = signal(false);
  /**
   * QA D408: outpatients who have ARRIVED or are in TRIAGE have no admission,
   * so the admission-based workboard never listed them and a nurse working
   * here had no way to triage them (only /patient-tracker did).
   */
  awaitingTriage = signal<EncounterResponse[]>([]);

  private static readonly FAST_REFRESH_MS = 60_000;
  private static readonly SLOW_REFRESH_MS = 300_000;
  /** Collapse bursts of tracker events into a single flow-panel refetch. */
  private static readonly WS_REFRESH_DEBOUNCE_MS = 2_000;
  /** QA OFF-11: several waiting sets sent in a row are one read of the lists. */
  private static readonly SENT_REFRESH_DEBOUNCE_MS = 500;

  @HostListener('document:keydown.escape')
  onEscapeKey(): void {
    if (this.triageEncounter()) {
      this.triageEncounter.set(null);
    } else if (this.intakeEncounter()) {
      this.intakeEncounter.set(null);
    } else if (this.reasonPrompt()) {
      this.cancelHoldRefuse();
    } else if (this.vitalsCaptureFor()) {
      this.closeVitalsDialog();
    } else if (this.handoffCreateOpen()) {
      this.closeHandoffCreate();
    } else if (this.taskCreateOpen()) {
      this.closeTaskCreate();
    } else if (this.careNoteFor()) {
      this.closeCareNote();
    }
  }

  ngAfterViewChecked(): void {
    if (this.reasonPrompt() && this.reasonDialogRef && !this.dialogFocused) {
      this.reasonDialogRef.nativeElement.focus();
      this.dialogFocused = true;
    }
    if (!this.reasonPrompt()) {
      this.dialogFocused = false;
    }
  }

  /* ── Lifecycle ──────────────────────────────────────────── */

  ngOnInit(): void {
    // V356: the hospital's rule statuses, for the warnings' « provisoire » sentences.
    this.clinicalRules.ensureLoaded(this.roleContext.effectiveHospitalIdForRequest());
    this.openFromPatientRecord();
    // QA OFF-03: back on the nurse station with no connection: the lists of this session return.
    if (this.unreachableNow()) this.restoreKeptLists();
    this.loadFast$().subscribe();
    this.loadSlow$().subscribe();
    // Polling stays as the heartbeat: vitals-due and MAR lists are
    // time-driven (items become due as the clock advances), so no server
    // event can replace the fast tier — the STOMP stream below only adds
    // immediacy for encounter-flow changes (task 24).
    this.refreshSub = interval(NurseStationComponent.FAST_REFRESH_MS)
      .pipe(exhaustMap(() => this.loadFast$(true)))
      .subscribe();
    // QA OFF-11: a set that waited on this device was just sent: its patient's row in the due
    // list and its card are read again (once for a burst of sets), over the lists on screen.
    this.sentSub = this.offlineQueue.sent$
      .pipe(debounceTime(NurseStationComponent.SENT_REFRESH_DEBOUNCE_MS))
      .subscribe(() => this.loadAll(true));
    this.slowRefreshSub = interval(NurseStationComponent.SLOW_REFRESH_MS)
      .pipe(exhaustMap(() => this.loadSlow$(true)))
      .subscribe();

    // Task 24: live encounter-status transitions from
    // /topic/patient-tracker/{hospitalId} refresh the flow-facing panels
    // (flow board, workboard, pending admissions, summary) within seconds
    // instead of waiting up to 5 min for the slow tier. Debounced so a
    // burst of transitions (e.g. discharge auto-completing several
    // encounters) triggers one refetch.
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    if (hospitalId) {
      this.wsEventsSub = this.trackerWs
        .getEvents()
        .pipe(
          debounceTime(NurseStationComponent.WS_REFRESH_DEBOUNCE_MS),
          exhaustMap(() => this.loadFlow$()),
        )
        .subscribe();
      this.trackerWs.connect(hospitalId);
    }
  }

  ngOnDestroy(): void {
    this.refreshSub?.unsubscribe();
    this.slowRefreshSub?.unsubscribe();
    this.sentSub?.unsubscribe();
    if (this.wsEventsSub) {
      this.wsEventsSub.unsubscribe();
      this.trackerWs.disconnect();
    }
  }

  /* ── Data loading ──────────────────────────────────────── */

  /** Fast tier (60 s): time-critical data that nurses need up-to-the-minute. */
  loadFast$(background = false): Observable<void> {
    if (background && this.pendingLoads() > 0)
      return this.afterAskedReads(() => this.loadFast$(true));
    const request = ++this.fastRequest;
    let vitalsKept = false;
    let vitalsFailed = false;
    let medicationsFailed = false;
    const failed = new Set<NurseRead>();
    const mode = this.filterMode();
    const assignee = mode === 'me' ? 'me' : 'all';
    const params = { assignee } as { assignee?: string };

    return this.trackLoading(
      background,
      forkJoin({
        vitals: this.nurseService.getVitalsDue(params).pipe(
          catchError(() => {
            if (this.unreachableNow()) this.restoreKeptLists();
            // Rex F7 on #1940: kept only when the server answered this list (it has its time).
            if (this.listsOf.fast === mode && this.unreachableNow() && this.vitalsAnsweredAt()) {
              // Offline phase 1: no connection, so the list stays as it was (the banner says so).
              // Only when it was read for this filter: a list of another filter is not kept.
              vitalsKept = true;
              return of(this.vitals());
            }
            // The connection was lost as the filter changed, before anything of the new one was shown.
            if (this.unreachableNow()) this.backToTheFilterOfTheLists(mode);
            vitalsFailed = true;
            // With no connection the note beside the filter or the banner already says why.
            if (!this.unreachableNow())
              this.toast.error(this.translate.instant('NURSE.TOAST.VITALS_LOAD_FAILED'));
            return of([] as NurseVitalTask[]);
          }),
        ),
        medications: this.nurseService.getMedicationMAR(params).pipe(
          catchError(() => {
            medicationsFailed = true;
            // With no connection the banner already says why; a toast every minute adds nothing.
            if (!this.unreachableNow())
              this.toast.error(this.translate.instant('NURSE.TOAST.MEDS_LOAD_FAILED'));
            return of([] as NurseMedicationTask[]);
          }),
        ),
        summary: this.nurseService
          .getDashboardSummary(params)
          .pipe(catchError(() => of(null as NurseDashboardSummary | null))),
        nursingTasks: this.nurseService.getNursingTasks().pipe(
          catchError(() => {
            failed.add('nursingTasks');
            return of([] as NurseTaskItem[]);
          }),
        ),
        inboxItems: this.nurseService.getNurseInbox({ limit: 20 }).pipe(
          catchError(() => {
            failed.add('inbox');
            return of([] as NurseInboxItem[]);
          }),
        ),
      }).pipe(
        tap((results) => {
          // Superseded, or read for a filter that is no longer the one on screen.
          if (request !== this.fastRequest || mode !== this.filterMode()) return;
          {
            // Rex F7 on #1940: the filter is recorded for an ANSWER only. An empty list standing in
            // for a failed read is nobody's list: a later read with no connection must not keep it.
            if (!vitalsKept) this.listsOf.fast = vitalsFailed ? null : mode;
            if (!vitalsKept && !vitalsFailed) {
              this.vitalsAnsweredAt.set(hospitalNow());
              this.listsMemory.remember(this.roleContext.effectiveHospitalIdForRequest(), mode, {
                vitals: results.vitals ?? [],
                vitalsAnsweredAt: this.vitalsAnsweredAt(),
              });
            }
            this.vitalsFailed.set(vitalsFailed);
            this.listsAsOfLastAnswer.set(vitalsKept);
            this.medicationsFailed.set(medicationsFailed);
            this.noteReads(['nursingTasks', 'inbox'], failed);
            this.vitals.set(results.vitals ?? []);
            this.medications.set(results.medications ?? []);
            this.summary.set(results.summary);
            this.nursingTasks.set(results.nursingTasks ?? []);
            this.inboxItems.set(results.inboxItems ?? []);
            this.inboxUnreadCount.set((results.inboxItems ?? []).filter((i) => !i.read).length);
            if (!vitalsFailed && !vitalsKept && !medicationsFailed)
              this.lastRefreshed.set(hospitalNow());
          }
        }),
      ),
    ).pipe(map(() => void 0));
  }

  /** Slow tier (300 s): less time-critical data that can tolerate a longer poll period. */
  loadSlow$(background = false): Observable<void> {
    if (background && this.pendingLoads() > 0)
      return this.afterAskedReads(() => this.loadSlow$(true));
    const request = ++this.slowRequest;
    const board = ++this.boardRequest;
    let flowFailed = false;
    let ordersFailed = false;
    let boardKept = false;
    let boardAnswered = true;
    const failed = new Set<NurseRead>();
    const mode = this.filterMode();
    const assignee = mode === 'me' ? 'me' : 'all';
    const params = { assignee } as { assignee?: string };

    return this.trackLoading(
      background,
      forkJoin({
        orders: this.nurseService.getOrders(params).pipe(
          catchError(() => {
            ordersFailed = true;
            if (!this.unreachableNow())
              this.toast.error(this.translate.instant('NURSE.TOAST.ORDERS_LOAD_FAILED'));
            return of([] as NurseOrderTask[]);
          }),
        ),
        handoffs: this.nurseService.getHandoffs(params).pipe(
          catchError(() => {
            failed.add('handoffs');
            if (!this.unreachableNow())
              this.toast.error(this.translate.instant('NURSE.TOAST.HANDOFFS_LOAD_FAILED'));
            return of([] as NurseHandoff[]);
          }),
        ),
        announcements: this.nurseService
          .getAnnouncements()
          .pipe(catchError(() => of([] as NurseAnnouncement[]))),
        workboard: this.nurseService
          .getWorkboard(params)
          // Offline phase 1: with no connection the board stays as it was, under its own filter.
          .pipe(
            catchError(() => {
              boardAnswered = false;
              if (this.unreachableNow()) this.restoreKeptLists();
              // Kept only when it was read for this filter: a board of another filter is not.
              boardKept =
                this.listsOf.slow === mode && this.unreachableNow() && !!this.boardAnsweredAt();
              if (!boardKept && this.unreachableNow()) this.backToTheFilterOfTheLists(mode);
              if (!boardKept) failed.add('workboard');
              return of(boardKept ? this.workboard() : []);
            }),
          ),
        flowBoard: this.nurseService.getPatientFlow().pipe(
          catchError(() => {
            flowFailed = true;
            return of(null as NurseFlowBoard | null);
          }),
        ),
        pendingAdmissions: this.nurseService.getPendingAdmissions().pipe(
          catchError(() => {
            failed.add('pendingAdmissions');
            return of([] as NurseAdmissionSummary[]);
          }),
        ),
        awaitingTriage: this.loadAwaitingTriage$(() => failed.add('awaitingTriage')),
      }).pipe(
        tap((results) => {
          if (request !== this.slowRequest || mode !== this.filterMode()) return;
          {
            this.ordersFailed.set(ordersFailed);
            this.noteReads(['handoffs'], failed);
            this.orders.set(results.orders ?? []);
            this.handoffs.set(results.handoffs ?? []);
            this.announcements.set(
              Array.isArray(results.announcements) ? results.announcements : [],
            );
            // A read of the board asked since (a live event) is the one shown.
            if (board !== this.boardRequest) return;
            // Rex F7 on #1940: recorded for an answer only (see the vitals-due list).
            if (!boardKept) this.listsOf.slow = boardAnswered ? mode : null;
            this.boardAsOfLastAnswer.set(boardKept);
            if (boardAnswered) this.boardAnswered(mode, results.workboard ?? []);
            this.noteReads(['workboard', 'pendingAdmissions', 'awaitingTriage'], failed);
            this.awaitingTriage.set(results.awaitingTriage);
            this.workboard.set(results.workboard ?? []);
            this.flowBoardFailed.set(flowFailed);
            // A flow board that could not be read leaves the one on screen: it is not « no data ».
            if (!flowFailed) this.flowBoard.set(results.flowBoard);
            this.pendingAdmissions.set(results.pendingAdmissions ?? []);
          }
        }),
      ),
    ).pipe(map(() => void 0));
  }

  /**
   * Flow tier (event-driven, task 24): the panels an encounter-status
   * transition can invalidate. Refetched when a tracker STOMP event
   * arrives; errors stay silent because this is a background refresh on
   * top of still-running polls.
   */
  loadFlow$(): Observable<void> {
    if (this.pendingLoads() > 0) return this.afterAskedReads(() => this.loadFlow$());
    const board = ++this.boardRequest;
    let flowFailed = false;
    let flowBoardKept = false;
    let boardAnswered = true;
    const failed = new Set<NurseRead>();
    const mode = this.filterMode();
    const assignee = mode === 'me' ? 'me' : 'all';
    const params = { assignee } as { assignee?: string };

    return forkJoin({
      summary: this.nurseService
        .getDashboardSummary(params)
        .pipe(catchError(() => of(null as NurseDashboardSummary | null))),
      workboard: this.nurseService
        .getWorkboard(params)
        // Offline phase 1: with no connection the board stays as it was, under its own filter.
        .pipe(
          catchError(() => {
            boardAnswered = false;
            flowBoardKept =
              this.listsOf.slow === mode && this.unreachableNow() && !!this.boardAnsweredAt();
            if (!flowBoardKept) failed.add('workboard');
            return of(flowBoardKept ? this.workboard() : []);
          }),
        ),
      flowBoard: this.nurseService.getPatientFlow().pipe(
        catchError(() => {
          flowFailed = true;
          return of(null as NurseFlowBoard | null);
        }),
      ),
      pendingAdmissions: this.nurseService.getPendingAdmissions().pipe(
        catchError(() => {
          failed.add('pendingAdmissions');
          return of([] as NurseAdmissionSummary[]);
        }),
      ),
      awaitingTriage: this.loadAwaitingTriage$(() => failed.add('awaitingTriage')),
    }).pipe(
      tap((results) => {
        // The filter changed while this read was out: its answers are another filter's. And a
        // read of the board asked since (the periodic refresh) is the one shown.
        if (mode !== this.filterMode() || board !== this.boardRequest) return;
        if (!flowBoardKept) this.listsOf.slow = boardAnswered ? mode : null;
        this.boardAsOfLastAnswer.set(flowBoardKept);
        if (boardAnswered) this.boardAnswered(mode, results.workboard ?? []);
        this.noteReads(['workboard', 'pendingAdmissions', 'awaitingTriage'], failed);
        this.awaitingTriage.set(results.awaitingTriage);
        if (results.summary) this.summary.set(results.summary);
        this.workboard.set(results.workboard ?? []);
        this.flowBoardFailed.set(flowFailed);
        if (results.flowBoard) this.flowBoard.set(results.flowBoard);
        this.pendingAdmissions.set(results.pendingAdmissions ?? []);
        // Every read above is caught: with no connection nothing was refreshed.
        if (!this.unreachableNow()) this.lastRefreshed.set(hospitalNow());
      }),
      map(() => void 0),
    );
  }

  /** The server answered the patient board for `mode`: dated, and kept for a return with no connection. */
  private boardAnswered(mode: FilterMode, workboard: NurseWorkboardPatient[]): void {
    this.boardAnsweredAt.set(hospitalNow());
    this.listsMemory.remember(this.roleContext.effectiveHospitalIdForRequest(), mode, {
      workboard,
      boardAnsweredAt: this.boardAnsweredAt(),
    });
  }

  /**
   * QA OFF-02 (round 2): a `background` read (the periodic refresh, the read after a reconnection
   * or after a waiting set was sent) leaves the lists on screen while it is out. Counted as
   * loading, it replaced them by « loading tasks… » for the 20 s a hanging request takes, every
   * minute, and no set could be started. Only a read the nurse asked for shows the loading state.
   */
  private trackLoading<T>(background: boolean, source$: Observable<T>): Observable<T> {
    if (background) return defer(() => source$.pipe(takeUntilDestroyed(this.destroyRef)));
    return defer(() => {
      this.pendingLoads.update((count) => count + 1);
      return source$.pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => {
          this.pendingLoads.update((count) => Math.max(0, count - 1));
          if (this.pendingLoads() === 0) this.askedReadsEnded$.next();
        }),
      );
    });
  }

  /** The last read the nurse asked for has just ended (its answers are on screen). */
  private readonly askedReadsEnded$ = new Subject<void>();

  /**
   * Review of #1941: a read nobody asked for (a poll, a live event, the read after a sent set)
   * never starts while a read the nurse asked for is out. Started then, it took the place of the
   * latest request: the asked read (a filter change, say) was dropped as superseded and its
   * loading state ended while the newer read was still out, so the lists of the filter before
   * showed under the new one, with their actions. It waits for the asked reads to end; an asked
   * read started after it is the newer one, and the loading state covers it as before.
   */
  private afterAskedReads(read: () => Observable<void>): Observable<void> {
    return this.askedReadsEnded$.pipe(
      take(1),
      switchMap(() => read()),
      takeUntilDestroyed(this.destroyRef),
    );
  }

  loadAll(background = false): void {
    this.loadFast$(background).subscribe();
    this.loadSlow$(background).subscribe();
  }

  /* ── Filter ────────────────────────────────────────────── */

  setFilter(mode: FilterMode): void {
    if (this.oversightOnly() && mode !== 'all') return;
    // Offline phase 1: the lists on screen were read for the current filter, and the server cannot
    // be asked for another: the filter stays, and the reader is told why beside it.
    const heldOffline = this.filterMode() !== mode && this.unreachableNow();
    this.filterAskedOffline.set(heldOffline);
    if (heldOffline) return;
    if (this.filterMode() !== mode) {
      this.filterMode.set(mode);
      this.clearTaskFilters();
      this.clearBoardFilters();
      this.loadAll();
    }
  }

  /* ── Tabs ──────────────────────────────────────────────── */

  setSection(s: SectionType): void {
    this.activeSection.set(s);
    this.clearTaskFilters();
  }

  /* ── Manual refresh ────────────────────────────────────── */

  refresh(): void {
    this.loadAll();
  }

  /* ── Computed counts ───────────────────────────────────── */

  /**
   * QA D1402: each tile says what it counts, from the server's one rule. With
   * no summary it counts the same thing in the rows on hand, never a different
   * thing (the overdue tile fell back on overdue vitals).
   */
  medsDueCount(): number {
    return (
      this.summary()?.medicationsDue ??
      this.medications().filter((m: NurseMedicationTask) => m.status === 'DUE' && !m.asNeeded)
        .length
    );
  }

  /** QA D1402: the as-needed rows of the same list, said apart from the doses due. */
  medsAsNeededCount(): number {
    return (
      this.summary()?.medicationsAsNeeded ??
      this.medications().filter((m: NurseMedicationTask) => m.asNeeded).length
    );
  }

  medsOverdueCount(): number {
    return (
      this.summary()?.medicationsOverdue ??
      this.medications().filter((m: NurseMedicationTask) => m.status === 'OVERDUE').length
    );
  }

  /* ── MAR Actions ───────────────────────────────────────── */

  /**
   * D78: the nurse station has no bedside scan, so the server refuses a
   * GIVEN without a five-rights override reason. Ask for that reason up
   * front (the eMAR is the scanning path) instead of sending a request that
   * can only fail.
   */
  administerMedication(taskId: string): void {
    if (!this.canDocumentCare()) return;
    this.reasonPrompt.set({ taskId, action: 'GIVEN' });
    this.reasonText.set('');
    this.witnessUserId.set(null);
    this.witnessConfirmed.set(false);
    this.doseWaste.set(null);
    this.strengthAnswer.set(null);
    this.strengthRefusal.set(null);
    this.strengthChanged.set(null);
  }

  /**
   * The server refused the dose because its order changed since the prompt read it (another pair of
   * strengths, or none any more): the dose, and the server's words. Nothing was recorded.
   */
  readonly strengthChanged = signal<{ taskId: string; message: string } | null>(null);

  /** The server's words of {@link strengthChanged} for the open Give prompt. */
  promptStrengthChanged(): string | null {
    const changed = this.strengthChanged();
    return changed && changed.taskId === this.reasonPrompt()?.taskId ? changed.message : null;
  }

  /** What the nurse typed under the strength warning of the Give prompt. */
  readonly strengthAnswer = signal<StrengthConflictAnswer | null>(null);
  /** The server refused this dose for a conflict the list had not shown: the dose, and its words. */
  readonly strengthRefusal = signal<{ taskId: string; message: string } | null>(null);

  /**
   * The dose of the Give prompt when its order's name and catalogue item state two strengths; null
   * otherwise, and for a dose being held or refused, which is never asked anything.
   */
  promptStrengthConflict(): NurseMedicationTask | null {
    const prompt = this.reasonPrompt();
    if (prompt?.action !== 'GIVEN') return null;
    // Not asked of a dose the pharmacist's verification still holds: the server refuses that dose.
    if (this.promptAwaitsPharmacist()) return null;
    const task = this.medications().find((m) => m.id === prompt.taskId);
    // An answer the nurse has begun is to the pair she was shown: the block stays, with that pair,
    // whatever the list read again says since (the 60-second refresh). The server says if it changed.
    const held = strengthConflictHeld(this.strengthAnswer());
    if (held) {
      return {
        ...(task ?? ({ id: prompt.taskId } as NurseMedicationTask)),
        strengthConflict: true,
        ...held,
      };
    }
    if (task?.strengthConflict) return task;
    // Refused by the server for a conflict that appeared after the list was read: asked all the same.
    const refused = this.strengthRefusal();
    if (refused?.taskId !== prompt.taskId) return null;
    return {
      ...(task ?? ({ id: prompt.taskId } as NurseMedicationTask)),
      strengthConflict: true,
      strengthInName: null,
      strengthOfCatalogItem: null,
      strengthInNameToken: null,
      strengthOfCatalogItemToken: null,
    };
  }

  /**
   * The Give prompt is for a controlled or co-signed order no pharmacist has verified yet, read as the
   * eMAR reads it. The server refuses that dose as given; the prompt says so before anything is typed.
   */
  promptAwaitsPharmacist(): boolean {
    const prompt = this.reasonPrompt();
    if (prompt?.action !== 'GIVEN') return false;
    const task = this.medications().find((m) => m.id === prompt.taskId);
    return !!task?.requiresPharmacistVerification && !task.pharmacistVerified;
  }

  /**
   * What holds the dose of {@link promptAwaitsPharmacist}, as a translation key: the pharmacist's
   * verification, or, for an order that also states two strengths, the prescriber's correction the
   * pharmacist waits for (what the server's refusal says). Null when nothing of the kind holds it.
   */
  promptPharmacistBlockKey(): string | null {
    if (!this.promptAwaitsPharmacist()) return null;
    const task = this.medications().find((m) => m.id === this.reasonPrompt()?.taskId);
    return task?.strengthConflict
      ? 'EMAR.PHARMACIST_BLOCKED_STRENGTH'
      : 'EMAR.PHARMACIST_BLOCKED_BODY';
  }

  /**
   * Enter on a dialog's backdrop closes it. Enter typed in a field inside the dialog reaches the
   * backdrop too, and is not that: the dialog stays open and what was typed is kept.
   */
  cancelHoldRefuseFromBackdrop(event: Event): void {
    if (event.target === event.currentTarget) this.cancelHoldRefuse();
  }

  /** As {@link cancelHoldRefuseFromBackdrop}, for the vitals dialog. */
  closeVitalsDialogFromBackdrop(event: Event): void {
    if (event.target === event.currentTarget) this.closeVitalsDialog();
  }

  /** The server's words for the strength block of the Give prompt, when it refused the dose for it. */
  promptStrengthRefusal(): string | null {
    const refused = this.strengthRefusal();
    return refused && refused.taskId === this.reasonPrompt()?.taskId ? refused.message : null;
  }

  /**
   * QA D799: the advisories of the dose the prompt is about, so a nurse who
   * records Give from this table (not the eMAR) still reads the
   * cross-reactivity warning first.
   */
  promptAdvisories(): CdsCard[] {
    const prompt = this.reasonPrompt();
    if (prompt?.action !== 'GIVEN') return [];
    return this.medications().find((m) => m.id === prompt.taskId)?.cdsAdvisories ?? [];
  }

  /** QA D1584: the allergy stop's review state of the dose the prompt is about (the plan to give it under). */
  promptAllergyReview(): AllergyReviewState | null {
    const prompt = this.reasonPrompt();
    if (prompt?.action !== 'GIVEN') return null;
    return this.medications().find((m) => m.id === prompt.taskId)?.allergyReview ?? null;
  }

  /** Translation key naming the action the reason prompt is for. */
  reasonActionLabelKey(): string {
    const action = this.reasonPrompt()?.action;
    if (action === 'GIVEN') return 'NURSE.GIVE';
    return action === 'HELD' ? 'NURSE.HOLD' : 'NURSE.REFUSE';
  }

  /** The server's own (localised) refusal, or the generic toast. */
  private actionError(err: unknown): string {
    const message = (err as { error?: { message?: unknown } } | null)?.error?.message;
    return typeof message === 'string' && message.trim()
      ? message
      : this.translate.instant('NURSE.TOAST.ACTION_FAILED');
  }

  promptHoldRefuse(taskId: string, action: 'HELD' | 'REFUSED'): void {
    if (!this.canDocumentCare()) return;
    this.reasonPrompt.set({ taskId, action });
    this.reasonText.set('');
  }

  /**
   * QA D1039: when the patient started waiting, read as the server reads it
   * (EncounterWait): the arrival time; else when the visit was recorded, if
   * that is within the 24 hours after its date (a date picked as a day is
   * midnight); else the visit's date.
   */
  waitStart(e: {
    arrivalTimestamp?: string | null;
    createdAt?: string | null;
    encounterDate?: string | null;
  }): string | null {
    if (e.arrivalTimestamp) return e.arrivalTimestamp;
    const date = e.encounterDate ? serverInstant(e.encounterDate).getTime() : Number.NaN;
    const created = e.createdAt ? serverInstant(e.createdAt).getTime() : Number.NaN;
    if (
      !Number.isNaN(date) &&
      !Number.isNaN(created) &&
      created > date &&
      created < date + 86_400_000
    ) {
      return e.createdAt ?? null;
    }
    return e.encounterDate ?? e.createdAt ?? null;
  }

  /** QA D922: the second clinician who witnesses a controlled dose given from this table. */
  readonly witnessUserId = signal<string | null>(null);
  /** QA R97-28: the witness picked has confirmed themselves, and the confirmation still stands. */
  readonly witnessConfirmed = signal(false);
  /** QA R97-28: the quantity drawn and the quantity discarded for a controlled dose. */
  readonly doseWaste = signal<ControlledDoseWaste | null>(null);
  /** A quantity field of the witness block holds something that is not a number: the dose is not sent. */
  readonly wasteNotANumber = computed(() => wasteBlocksDose(this.doseWaste()));

  /**
   * QA r99: why the reason dialog's confirm button refuses, every gap said on the same press (the blank
   * reason and the witness gaps together). null when the dose may be sent.
   */
  confirmBlockReason(): string | null {
    const needsWitness = this.promptNeedsWitness();
    const waste = this.doseWaste();
    const strength = strengthConflictGap(this.promptStrengthConflict(), this.strengthAnswer());
    return joinReasons([
      !!this.promptPharmacistBlockKey() &&
        this.translate.instant(this.promptPharmacistBlockKey() as string),
      !!strength && this.translate.instant('SUBMIT_GUARD.' + strength),
      !this.reasonText().trim() && this.translate.instant('SUBMIT_GUARD.REASON'),
      needsWitness && !this.witnessUserId() && this.translate.instant('SUBMIT_GUARD.WITNESS'),
      needsWitness &&
        !!this.witnessUserId() &&
        !this.witnessConfirmed() &&
        this.translate.instant('SUBMIT_GUARD.WITNESS_CONFIRM'),
      needsWitness && !!waste?.invalid && this.translate.instant('SUBMIT_GUARD.WITNESS_QUANTITY'),
      needsWitness &&
        wasteExceedsDrawn(waste) &&
        this.translate.instant('SUBMIT_GUARD.WITNESS_EXCEEDS'),
    ]);
  }

  /** QA D922: the prompt is giving a controlled drug, so a witness is asked for. */
  promptNeedsWitness(): boolean {
    const prompt = this.reasonPrompt();
    if (prompt?.action !== 'GIVEN') return false;
    return !!this.medications().find((m) => m.id === prompt.taskId)?.controlledSubstance;
  }

  confirmHoldRefuse(): void {
    if (!this.canDocumentCare()) return;
    // Not a field to fill: the prompt says it in its alert, and the button's guard says it again
    // under the button (confirmBlockReason) and stops the click. Nothing is sent from here either.
    if (this.promptAwaitsPharmacist()) return;
    refuseFields(
      this.host.nativeElement,
      [],
      [
        'mar-reason-input',
        'mar-witness',
        'mar-witness-secret',
        'mar-strength-given',
        'mar-strength-reason',
      ],
    );
    const prompt = this.reasonPrompt();
    if (!prompt) return;
    const reason = this.reasonText().trim();
    if (!reason) {
      refuseFields(
        this.host.nativeElement,
        ['mar-reason-input'],
        ['mar-reason-input'],
        this.translate.instant('NURSE.TOAST.REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('NURSE.TOAST.REASON_REQUIRED'));
      return;
    }
    if (this.promptNeedsWitness() && !this.witnessUserId()) {
      refuseFields(
        this.host.nativeElement,
        ['mar-witness'],
        ['mar-witness'],
        this.translate.instant('NURSE.WITNESS.REQUIRED'),
      );
      this.toast.error(this.translate.instant('NURSE.WITNESS.REQUIRED'));
      return;
    }
    // QA R97-28: picked is not witnessed; the witness confirms themselves under the list.
    if (this.promptNeedsWitness() && !this.witnessConfirmed()) {
      refuseFields(
        this.host.nativeElement,
        ['mar-witness-secret'],
        ['mar-witness-secret'],
        this.translate.instant('NURSE.WITNESS.CONFIRM_REQUIRED'),
      );
      this.toast.error(this.translate.instant('NURSE.WITNESS.CONFIRM_REQUIRED'));
      return;
    }
    // A quantity field that is not a number is never sent as "nothing stated".
    if (this.promptNeedsWitness() && wasteBlocksDose(this.doseWaste())) {
      const quantityMessage = this.translate.instant(
        wasteExceedsDrawn(this.doseWaste())
          ? 'SUBMIT_GUARD.WITNESS_EXCEEDS'
          : 'NURSE.WITNESS.QUANTITY_INVALID',
      );
      refuseFields(
        this.host.nativeElement,
        ['mar-witness-drawn', 'mar-witness-waste'],
        ['mar-witness-drawn', 'mar-witness-waste'],
        quantityMessage,
      );
      this.toast.error(quantityMessage);
      return;
    }
    // The order's name and item state two strengths: never sent as given without the nurse's answer
    // (the server refuses it the same way).
    const strength = strengthConflictGap(this.promptStrengthConflict(), this.strengthAnswer());
    if (strength) {
      const message = this.translate.instant('SUBMIT_GUARD.' + strength);
      const fields =
        strength === 'STRENGTH_REASON' ? ['mar-strength-reason'] : ['mar-strength-given'];
      refuseFields(this.host.nativeElement, fields, fields, message);
      this.toast.error(message);
      return;
    }
    const witness = this.witnessUserId();
    const payload: MedicationAdministrationRequest =
      prompt.action === 'GIVEN'
        ? {
            status: 'GIVEN',
            overrideReason: reason,
            ...strengthConflictFields(this.promptStrengthConflict(), this.strengthAnswer()),
            ...(this.promptNeedsWitness() && witness
              ? { witnessUserId: witness, ...wasteFields(this.doseWaste()) }
              : {}),
          }
        : { status: prompt.action, note: reason };
    this.sendAdministration(prompt, payload);
  }

  /**
   * QA D1210 (round 23): the dose the server refused as too soon after the
   * last one, with its reason (last dose, earliest next time). It opens over
   * the Give prompt, which stays open underneath; the nurse may give the dose
   * early with a reason, or go back to the prompt.
   */
  readonly earlyDose = signal<{
    prompt: { taskId: string; action: 'GIVEN' | 'HELD' | 'REFUSED' };
    payload: MedicationAdministrationRequest;
    why: string;
  } | null>(null);

  /**
   * QA D1265: the reason dialog's keys. An order whose frequency the MAR
   * cannot read is refused on the same field, but not for being early, so it
   * gets its own title and question.
   */
  readonly earlyDoseKeys = computed(() => {
    const early = this.earlyDose();
    const task = early ? this.medications().find((m) => m.id === early.prompt.taskId) : undefined;
    return earlyDoseDialogKeys(task?.frequencyUnread);
  });

  /** The order is held for review: the refusal, and the dose to chart if it was given before the hold. */
  readonly givenBeforeHold = signal<{
    prompt: { taskId: string; action: 'GIVEN' | 'HELD' | 'REFUSED' };
    payload: MedicationAdministrationRequest;
    why: string;
  } | null>(null);
  readonly givenBeforeAt = signal('');
  /** Review of #1417 (r82 F2): the server refused the typed reason itself; shown in the dialog, which stays open. */
  readonly earlyDoseError = signal<string | null>(null);
  readonly givenBeforeError = signal<string | null>(null);

  confirmGivenBeforeHold(reason: string): void {
    const prior = this.givenBeforeHold();
    if (!prior || this.actionInProgress()) return;
    // No time is the server's to refuse, on its field, and the dialog says so.
    this.sendAdministration(prior.prompt, {
      ...prior.payload,
      givenBeforeHoldAt: this.givenBeforeAt() ? toServerDateTime(this.givenBeforeAt()) : undefined,
      givenBeforeHoldReason: reason,
    });
  }

  /**
   * QA D1563 / Policy 4: the patient's current allergies stop this drug (an allergy recorded after the
   * order was signed included). The server held the dose for an authorized prescriber's review: its
   * card and who was notified. The nurse's own reason never releases it; the dose can be held.
   */
  readonly allergyHold = signal<AllergyHold | null>(null);

  /** QA D1210: the same dose again, with the nurse's reason for giving it early. */
  confirmEarlyDose(reason: string): void {
    if (!this.canDocumentCare()) return;
    const early = this.earlyDose();
    if (!early || this.actionInProgress()) return;
    this.sendAdministration(early.prompt, { ...early.payload, earlyDoseReason: reason });
  }

  /** True when the server refused the reason a dialog sent: its dialog keeps open and shows why. */
  private keepReasonDialogOn(err: unknown, payload: MedicationAdministrationRequest): boolean {
    const early = payload.earlyDoseReason ? reasonFieldRefusal(err, EARLY_DOSE_FIELD) : null;
    if (early && this.earlyDose()) {
      this.earlyDoseError.set(early);
      return true;
    }
    const given = payload.givenBeforeHoldReason
      ? reasonFieldRefusal(err, GIVEN_BEFORE_HOLD_REASON_FIELD)
      : null;
    if (given && this.givenBeforeHold()) {
      this.givenBeforeError.set(given);
      return true;
    }
    return false;
  }

  private sendAdministration(
    prompt: { taskId: string; action: 'GIVEN' | 'HELD' | 'REFUSED' },
    payload: MedicationAdministrationRequest,
  ): void {
    this.actionInProgress.set(prompt.taskId);
    this.nurseService.administerMedication(prompt.taskId, payload).subscribe({
      next: (recorded) => {
        // CR-03: the documented exposure counts this dose: a warning, the dose stands.
        for (const card of recorded?.cdsAdvisories ?? []) {
          if (card.indicator === 'warning') this.toast.warning(card.summary);
        }
        // prompt.action is already 'HELD' | 'REFUSED' (see promptHoldRefuse
        // signature), so feed it directly into the NURSE.MED_ACTION.* key.
        // The prior `=== 'HOLD'` check was always false and silently coerced
        // every Hold toast into "refused" — caught by Copilot review on PR #256.
        this.toast.success(
          this.translate.instant('NURSE.TOAST.MED_ACTION_RECORDED', {
            action: this.translate.instant('NURSE.MED_ACTION.' + prompt.action),
          }),
        );
        this.actionInProgress.set(null);
        this.earlyDose.set(null);
        this.givenBeforeHold.set(null);
        this.allergyHold.set(null);
        this.earlyDoseError.set(null);
        this.givenBeforeError.set(null);
        this.reasonPrompt.set(null);
        this.loadAll();
      },
      error: (err: unknown) => {
        this.actionInProgress.set(null);
        // QA D1563 / Policy 4: held for the prescriber's review: show the card and who was notified.
        const allergy = allergyHoldRefusal(err);
        if (allergy) {
          this.allergyHold.set(allergy);
          return;
        }
        this.allergyHold.set(null);
        // Review of #1417 (r82 F2): a reason refused as too short keeps its dialog open, with the typed reason,
        // and the server's message under it.
        if (this.keepReasonDialogOn(err, payload)) return;
        const held = givenBeforeHoldRefusal(err);
        if (held) {
          this.givenBeforeError.set(null);
          this.givenBeforeHold.set({ prompt, payload, why: held });
          return;
        }
        this.givenBeforeHold.set(null);
        // QA D1210: too soon after the last dose: say why and ask for the reason.
        const tooSoon = earlyDoseRefusal(err);
        if (tooSoon && !payload.earlyDoseReason) {
          this.earlyDoseError.set(null);
          this.earlyDose.set({ prompt, payload, why: tooSoon });
          return;
        }
        this.earlyDose.set(null);
        // The order's strengths conflict and the prompt did not ask (or asked less): the two fields are
        // shown at once, with the server's words; the toast says it too.
        // Only for the prompt that was sent: another dose's prompt opened since keeps what was typed in it.
        const stillOpen = this.reasonPrompt() === prompt;
        const strength = strengthConflictRefusal(err);
        if (strength && prompt.action === 'GIVEN' && stillOpen) {
          this.strengthRefusal.set({ taskId: prompt.taskId, message: strength });
          // The list is read again: the block then shows both strengths, and says which pair it is.
          this.loadFast$().subscribe();
        }
        // The order changed since the prompt read it: the answer was to a pair it no longer states.
        // Nothing of it is kept; the prompt says so in the server's words and reads the order again.
        const changed = strengthChangedRefusal(err);
        if (changed && prompt.action === 'GIVEN' && stillOpen) {
          this.strengthAnswer.set(null);
          this.strengthRefusal.set(null);
          this.strengthChanged.set({ taskId: prompt.taskId, message: changed });
          this.loadFast$().subscribe();
        }
        this.toast.error(this.actionError(err));
        // QA D1392: the order changed since this list was read (withdrawn by the
        // prescriber): its row is stale and no retry can help.
        if ((err as { status?: number } | null)?.status === 409) {
          this.reasonPrompt.set(null);
          this.loadAll();
        }
      },
    });
  }

  cancelHoldRefuse(): void {
    this.earlyDose.set(null);
    this.earlyDoseError.set(null);
    this.reasonPrompt.set(null);
    this.reasonText.set('');
    this.witnessUserId.set(null);
    this.witnessConfirmed.set(false);
    this.doseWaste.set(null);
    this.strengthChanged.set(null);
  }

  /* ── QA D6008: opened from the patient record ───────────── */

  private readonly route = inject(ActivatedRoute);
  /** Where the form opened from the patient record goes back to, once saved or cancelled. */
  private recordReturnUrl: string | null = null;

  /**
   * The patient record's « Saisir les signes vitaux » / « Nouvelle note de soins »
   * open this station's own form for that patient (`?record=vitals|care-note&patientId=`),
   * then return to the record (`returnTo`, a /patients/<id> path only). Only ids travel
   * in the URL; the name is read here.
   */
  private openFromPatientRecord(): void {
    const query = this.route.snapshot?.queryParamMap;
    const action = query?.get('record');
    const patientId = query?.get('patientId') ?? '';
    if ((action !== 'vitals' && action !== 'care-note') || !UUID_PATTERN.test(patientId)) return;
    if (!this.canDocumentCare()) return;
    const returnTo = query?.get('returnTo') ?? '';
    // The way back must be THIS patient's record: a link naming another chart returns nowhere.
    this.recordReturnUrl =
      RECORD_RETURN_PATTERN.test(returnTo) &&
      returnTo.split('?')[0].toLowerCase() === `/patients/${patientId}`.toLowerCase()
        ? returnTo
        : null;
    // Read once: the link leaves the URL and the history, so Back or a reload never reopens the form.
    void this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
    // The patient is read in the acting hospital; a form opened from a link always names its patient,
    // so a failed read opens nothing.
    this.patientLookup
      .getById(patientId, this.roleContext.effectiveHospitalIdForRequest() ?? undefined)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (p) => {
          const name = [p?.firstName, p?.middleName, p?.lastName]
            .map((part) => part?.trim() ?? '')
            .filter(Boolean)
            .join(' ');
          if (!name) {
            this.refuseRecordLink();
          } else if (action === 'vitals') {
            this.recordVitals(patientId, name);
          } else {
            this.openCareNote(patientId, name);
          }
        },
        error: () => this.refuseRecordLink(),
      });
  }

  private refuseRecordLink(): void {
    this.recordReturnUrl = null;
    this.toast.error(this.translate.instant('NURSE.RECORD_PATIENT_LOAD_FAILED'));
  }

  /** Back to the patient record the form was opened from, if it was (replacing the station's entry). */
  private returnToPatientRecord(): void {
    const url = this.recordReturnUrl;
    if (!url) return;
    this.recordReturnUrl = null;
    void this.router.navigateByUrl(url, { replaceUrl: true });
  }

  /* ── Vitals: open inline capture dialog ────────────────── */

  recordVitals(patientId: string, patientName?: string): void {
    if (!this.canDocumentCare()) return;
    if (!patientId) return;
    // QA D530: the modal and the toast named "Patient" when the row had no
    // name passed; the due-vitals list now passes it, and the fallback is
    // translated rather than an English word.
    this.vitalsCaptureFor.set({
      patientId,
      patientName: patientName?.trim() || this.translate.instant('NURSE.THIS_PATIENT'),
    });
    this.vitalsForm.set({});
    this.glucoseMmol.set('');
    // QA D6100 review: the unit never carries over to the next patient; each set starts in mmol/L.
    this.glucoseUnit.set('MMOL_L');
    this.vitalsPatientDob.set(null);
    this.vitalsPatientGender.set(null);
    this.patientLookup
      .getById(patientId, this.hospitalId() ?? undefined)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (p) => {
          if (this.vitalsCaptureFor()?.patientId === patientId) {
            this.vitalsPatientDob.set(p?.dateOfBirth ?? null);
            this.vitalsPatientGender.set(p?.gender ?? null);
            // QA r128: nothing stays ticked or typed behind a block the lookup has just hidden.
            this.vitalsForm.update((f) => this.offeredVitals(f));
          }
        },
        // Unknown DOB keeps the field (the server's limits still apply).
        error: () => undefined,
      });
  }

  /**
   * QA r81 D4114: the pregnancy block was offered on a 66-year-old man's vitals. It is shown unless the
   * patient is recorded male (an unknown sex keeps it, as the triage form does).
   * It is never hidden on age: the form does not know whether the patient has a pregnancy or a
   * postpartum record (review of #1948).
   */
  readonly vitalsPatientGender = signal<string | null>(null);
  readonly showVitalsMaternalConcerns = computed(() =>
    offersMaternalConcerns(this.vitalsPatientGender()),
  );

  /**
   * QA r128: the set without what the form no longer offers this patient. A maternal concern ticked,
   * or a head circumference typed, before the patient was read (a recorded male; past the growth age)
   * sits behind a hidden block: it is neither an answer nor sent.
   */
  private offeredVitals(form: NurseVitalCaptureRequest): NurseVitalCaptureRequest {
    const offered = { ...form };
    if (!this.showVitalsMaternalConcerns()) delete offered.maternalConcerns;
    if (!this.showHeadCircumference()) delete offered.headCircumferenceCm;
    return offered;
  }

  /**
   * QA D530: glucose is typed in the laboratory's unit; sent as mg/dL. QA D6100: the lab
   * may report g/L as well as mmol/L, so the unit is chosen (mmol/L by default, as before),
   * and the value is shown in the other two units so a slip read in g/L is not saved as mmol/L.
   */
  readonly glucoseMmol = signal('');
  readonly glucoseUnit = signal<GlucoseEntryUnit>('MMOL_L');
  readonly glucoseUnits = GLUCOSE_ENTRY_UNITS;
  readonly glucoseUnitLabels = GLUCOSE_ENTRY_UNIT_LABELS;

  /** The typed glucose in the other units ("1,26 g/L · 126 mg/dL"), or null when nothing valid is typed. */
  readonly glucoseEquivalents = computed(() => {
    const mgDl = this.vitalsForm().bloodGlucoseMgDl;
    if (mgDl === undefined || mgDl === null || Number.isNaN(mgDl)) return null;
    const digits: Record<GlucoseEntryUnit, number> = { MMOL_L: 1, G_L: 2, MG_DL: 0 };
    return this.glucoseUnits
      .filter((u) => u !== this.glucoseUnit())
      .map(
        (u) => `${formatDecimal(glucoseFromMgDl(mgDl, u), digits[u])} ${this.glucoseUnitLabels[u]}`,
      )
      .join(' · ');
  });

  updateGlucoseMmol(value: string): void {
    this.glucoseMmol.set(value);
    this.applyGlucose();
  }

  setGlucoseUnit(unit: GlucoseEntryUnit): void {
    this.glucoseUnit.set(unit);
    this.applyGlucose();
  }

  private applyGlucose(): void {
    const raw = this.glucoseMmol();
    const typed = raw === '' ? undefined : Number(raw);
    this.vitalsForm.update((f) => ({
      ...f,
      bloodGlucoseMgDl:
        typed === undefined || Number.isNaN(typed)
          ? undefined
          : glucoseToMgDl(typed, this.glucoseUnit()),
    }));
  }

  closeVitalsDialog(): void {
    this.vitalsCaptureFor.set(null);
    this.vitalsForm.set({});
    this.glucoseMmol.set('');
    // QA D6100 review: the unit never carries over to the next patient; each set starts in mmol/L.
    this.glucoseUnit.set('MMOL_L');
    this.returnToPatientRecord();
  }

  updateVitalsField(field: keyof NurseVitalCaptureRequest, value: string): void {
    const parsed = value === '' ? undefined : Number(value);
    this.vitalsForm.update((f) => ({ ...f, [field]: parsed }));
  }

  updateVitalsNotes(value: string): void {
    this.vitalsForm.update((f) => ({ ...f, notes: value || undefined }));
  }

  /** QA D235: the handoff types the server accepts. */
  readonly handoffDirections: string[] = [
    'SHIFT_CHANGE',
    'WARD_TRANSFER',
    'PROCEDURE',
    'BREAK_COVER',
  ];

  /* ── NEWS2 parameters (P3 #25b) ──────────────────────────────── */

  readonly consciousnessOptions: NonNullable<NurseVitalCaptureRequest['consciousnessLevel']>[] = [
    'ALERT',
    'NEW_CONFUSION',
    'VOICE',
    'PAIN',
    'UNRESPONSIVE',
  ];

  /** r54: the optional organ-damage signs; none ticked is sent as nothing, never as an answer. */
  updateVitalsOrganDamage(symptoms: OrganDamageSymptom[]): void {
    this.vitalsForm.update((f) => ({
      ...f,
      organDamageSymptoms: symptoms.length ? symptoms : undefined,
    }));
  }

  /**
   * Policy 2026-11-20 (provisional): the maternal score's additional concerns; none ticked is sent as
   * nothing. The server reads them for a pregnant or postpartum woman only.
   */
  updateVitalsMaternalConcerns(concerns: MaternalConcern[]): void {
    this.vitalsForm.update((f) => ({
      ...f,
      maternalConcerns: concerns.length ? concerns : undefined,
    }));
  }

  updateVitalsOnOxygen(value: boolean): void {
    this.vitalsForm.update((f) => ({ ...f, onOxygen: value }));
  }

  updateVitalsConsciousness(value: string): void {
    this.vitalsForm.update((f) => ({
      ...f,
      consciousnessLevel: (value || undefined) as NurseVitalCaptureRequest['consciousnessLevel'],
    }));
  }

  /**
   * Whether the vitals dialog holds at least one answer (the oxygen box is a
   * yes/no answered by leaving it unticked, so it is not one).
   */
  vitalsHasReading(): boolean {
    // r54: a ticked organ-damage sign is not a reading either.
    return Object.entries(this.offeredVitals(this.vitalsForm())).some(
      ([field, v]) =>
        field !== 'onOxygen' &&
        field !== 'organDamageSymptoms' &&
        // Policy 2026-11-20: a ticked maternal concern is not a reading either.
        field !== 'maternalConcerns' &&
        v !== undefined &&
        v !== '',
    );
  }

  /**
   * QA D1330 (D1256 class, round 29): why "Enregistrer les signes vitaux"
   * refuses, for the submit guard — shown under the button and under
   * Température, as triage does; it was a toast alone with nothing marked.
   */
  vitalsBlockReason(): string | false {
    if (this.vitalsHasReading()) return false;
    return this.translate.instant('NURSE.TOAST.VITALS_REQUIRED') as string;
  }

  /** The field the vitals guard marks while the dialog is empty. */
  vitalsGuardFieldIds(): string[] {
    return this.vitalsHasReading() ? [] : [VITAL_FIELD_IDS.temperatureCelsius];
  }

  submitVitals(): void {
    if (!this.canDocumentCare()) return;
    const target = this.vitalsCaptureFor();
    if (!target) return;
    // QA D1043: the oxygen box is a yes/no the nurse answers by leaving it
    // unticked; sent as false (never omitted) so NEWS2 is complete, as from triage.
    // It is not a reading, so it alone does not make the set "not empty".
    // QA r128: what a hidden block still holds is dropped here too, whatever put it there.
    const { onOxygen, ...readings } = this.offeredVitals(this.vitalsForm());
    const form: NurseVitalCaptureRequest = { ...readings, onOxygen: onOxygen === true };
    // A reading the browser cannot read as a number ("37,5" in a Firefox or
    // Safari field) reports an empty value: it was dropped from the saved set
    // beside a valid one, without a word. It is refused, with the implausible
    // readings, on the same press (the save refuses each field with its own
    // reason, so it carries no submit guard: QA D1342).
    const refusals = withUnreadableNumbers(
      this.host.nativeElement,
      VITAL_DIALOG_NUMBER_IDS,
      this.implausibleVitals(form),
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    // With no reading there is no implausible one: only an unreadable field
    // makes the dialog other than empty.
    if (!this.vitalsHasReading() && refusals.length === 0) {
      // QA D1330 (D1256 class, round 29): refused inline, Température marked,
      // as triage does (the submit guard stops the click first; this is the
      // same refusal for a caller that reaches the method another way).
      refuseFields(
        this.host.nativeElement,
        [{ id: VITAL_FIELD_IDS.temperatureCelsius, message: this.vitalsBlockReason() || '' }],
        Object.values(VITAL_FIELD_IDS),
      );
      return;
    }
    // QA D1306 class (round 28, found by #1027): an implausible reading was
    // refused by a toast naming the first one only, and no field was marked.
    // Every implausible reading is marked at once, each with its own bounds.
    if (refusals.length > 0) {
      refuseFields(this.host.nativeElement, refusals, VITAL_DIALOG_NUMBER_IDS);
      this.toast.error(joinReasons([...new Set(refusals.map((r) => r.message))]) ?? '');
      return;
    }
    this.markVitalRefusals([]);
    this.vitalsCapturing.set(true);
    // Offline phase 1: the set carries an identifier of its own, so the copy kept on this device
    // when the connection fails and a request whose answer was lost are one set for the server.
    const captureId = offlineCryptoAvailable() ? this.offlineQueue.newId() : null;
    // The time of the measure is the time of this save: read before any request, so a save that
    // waits for an answer that never comes is not dated by the end of that wait.
    const captured = this.offlineQueue.startCapture();
    // And it belongs to the hospital on screen at that moment, whatever is on screen when the wait ends.
    const capturedHospitalId = this.roleContext.effectiveHospitalIdForRequest();
    // And to the person signed in at that moment: an answer (or the lack of one) that comes after
    // the session ended does nothing here, and above all keeps nothing under another account.
    const author = this.offlineQueue.author();
    const session = this.sessionEpoch;
    const kept = { captureId: captureId ?? '', captured, hospitalId: capturedHospitalId, author };
    if (captureId && this.unreachableNow() && this.offlineQueue.available()) {
      // Already known to be down: kept at once, without waiting for a request to time out.
      this.keepVitalsOnDevice(target, form, kept);
      return;
    }
    const sent: NurseVitalCaptureRequest = captureId
      ? { ...form, clientRequestId: captureId }
      : form;
    this.nurseService.captureVitals(target.patientId, sent).subscribe({
      next: (response) => {
        if (session !== this.sessionEpoch) return;
        this.toast.success(
          this.translate.instant('NURSE.TOAST.VITALS_RECORDED', { patient: target.patientName }),
        );
        // QA D1564: a newborn's set is judged against the newborn bands; saved, and warned.
        announceNewbornWarning(
          response?.newbornAlerts,
          this.toast,
          this.translate,
          target.patientName,
          this.ruleStatus,
        );
        // QA D1890: a mother's severe pressure after birth; saved, and warned (URGENT).
        announcePostpartumWarning(
          response?.postpartumAlerts,
          this.toast,
          this.translate,
          target.patientName,
          this.ruleStatus,
        );
        // r54: an adult's severe pressure; saved, and warned (a recheck; URGENT with a sign of organ damage).
        announceHypertensionWarning(
          response?.hypertensionAlerts,
          this.toast,
          this.translate,
          target.patientName,
          this.ruleStatus,
        );
        // Policy 2026-11-20 (provisional): a pregnant or postpartum woman's maternal early warning; saved, and warned.
        announceMaternalWarning(
          response?.maternalAlerts,
          this.toast,
          this.translate,
          target.patientName,
          this.ruleStatus,
        );
        this.vitalsCapturing.set(false);
        this.closeVitalsDialog();
        this.loadAll();
      },
      error: (err: { error?: { fieldErrors?: Record<string, string> } }) => {
        // The session that entered the set has ended: nothing of it is shown or kept.
        if (session !== this.sessionEpoch) return;
        if (captureId && isUnreachable(err)) {
          // No answer from the server: the set is kept on this device and sent later.
          this.keepVitalsOnDevice(target, form, kept);
          return;
        }
        // A 400 from the plausibility bounds carries the server's translated
        // per-field message; anything else keeps the generic toast.
        const fieldErrors = err?.error?.fieldErrors ?? {};
        const fieldMessage = Object.values(fieldErrors)[0];
        // QA D1306 class: the server's refused readings are marked too, each with its reason.
        this.markVitalRefusals(
          Object.entries(fieldErrors)
            .filter(([field]) => field in VITAL_FIELD_IDS)
            .map(([field, message]) => ({ id: VITAL_FIELD_IDS[field as VitalSignField], message })),
        );
        this.toast.error(fieldMessage ?? this.translate.instant('NURSE.TOAST.VITALS_SAVE_FAILED'));
        this.vitalsCapturing.set(false);
      },
    });
  }

  /**
   * Offline phase 1: the connection is down, so the set is kept on this device (encrypted, for
   * this account) and sent when the connection returns. The nurse is told what that means: the
   * server's warnings (early-warning score, newborn and blood-pressure alerts) come only then.
   * When it cannot be kept the dialog stays open with what was typed, and says so.
   */
  private keepVitalsOnDevice(
    target: { patientId: string; patientName: string },
    form: NurseVitalCaptureRequest,
    kept: {
      captureId: string;
      captured: CaptureMark;
      hospitalId: string | null;
      author: string | null;
    },
  ): void {
    const session = this.sessionEpoch;
    /** The dialog on screen is still the one this save was made from. */
    const stillOpenFor = (): boolean => this.vitalsCaptureFor() === target;
    const cannotKeep = (): void => {
      if (session !== this.sessionEpoch) return;
      this.toast.error(this.translate.instant('OFFLINE.TOAST.CANNOT_KEEP'));
      this.vitalsCapturing.set(false);
    };
    // Kept only for the account that entered it (the queue refuses any other), at its hospital.
    if (!kept.hospitalId || !kept.author || !this.offlineQueue.available()) {
      cannotKeep();
      return;
    }
    this.offlineQueue
      .enqueue(
        kept.captureId,
        {
          patientId: target.patientId,
          patientName: target.patientName,
          hospitalId: kept.hospitalId,
          request: form,
        },
        kept.captured,
        kept.author,
      )
      .then(() => {
        if (session !== this.sessionEpoch) return;
        // The patient is named only while the hospital the set was entered at is on screen.
        const here = kept.hospitalId === this.roleContext.effectiveHospitalIdForRequest();
        this.toast.warning(
          here
            ? this.translate.instant('OFFLINE.TOAST.KEPT', { patient: target.patientName })
            : this.translate.instant('OFFLINE.TOAST.KEPT_ELSEWHERE'),
        );
        // The dialog is closed only if it is still this patient's: one opened for somebody else
        // while the set was being stored is left as it is, with what was typed in it.
        this.vitalsCapturing.set(false);
        if (stillOpenFor()) this.closeVitalsDialog();
      }, cannotKeep);
  }

  /** Every reading outside its plausibility bounds, in the dialog's order, each with its own reason. */
  implausibleVitals(values: Partial<Record<VitalSignField, unknown>>): VitalRefusal[] {
    const out: VitalRefusal[] = [];
    for (const field of Object.keys(VITAL_SIGN_LIMITS) as VitalSignField[]) {
      const value = values[field];
      if (value === null || value === undefined || value === '') continue;
      const limit = VITAL_SIGN_LIMITS[field];
      const n = Number(value);
      if (Number.isNaN(n) || n < limit.min || n > limit.max) {
        out.push({
          id: VITAL_FIELD_IDS[field],
          message: this.translate.instant(limit.messageKey, { min: limit.min, max: limit.max }),
        });
      }
    }
    return out;
  }

  /**
   * Marks each refused reading with its own message, clears the others and
   * focuses the first refused one.
   */
  markVitalRefusals(refusals: readonly VitalRefusal[]): void {
    refuseFields(this.host.nativeElement, refusals, Object.values(VITAL_FIELD_IDS));
  }

  /* ── Acuity display ─────────────────────────────────────── */

  acuityLabel(level: string): string {
    // Map the backend enum to an i18n key. translate.instant resolves to the
    // currently-active language so the FR/EN/ES toggle in the header
    // re-renders these on the next change-detection pass without a reload.
    // Falls through to the raw enum value for any unknown level so the UI
    // stays useful if a future backend adds a new tier before the i18n
    // catalogue catches up.
    const map: Record<string, string> = {
      LEVEL_1_MINIMAL: 'NURSE.ACUITY_L1_MINIMAL',
      LEVEL_2_MODERATE: 'NURSE.ACUITY_L2_MODERATE',
      LEVEL_3_MAJOR: 'NURSE.ACUITY_L3_MAJOR',
      LEVEL_4_SEVERE: 'NURSE.ACUITY_L4_SEVERE',
      LEVEL_5_CRITICAL: 'NURSE.ACUITY_L5_CRITICAL',
    };
    const key = map[level];
    return key ? this.translate.instant(key) : level;
  }

  acuityCssClass(level: string): string {
    const map: Record<string, string> = {
      LEVEL_1_MINIMAL: 'acuity-1',
      LEVEL_2_MODERATE: 'acuity-2',
      LEVEL_3_MAJOR: 'acuity-3',
      LEVEL_4_SEVERE: 'acuity-4',
      LEVEL_5_CRITICAL: 'acuity-5',
    };
    return map[level] ?? '';
  }

  /* ── Handoffs: create + complete ───────────────────────── */

  openHandoffCreate(): void {
    if (!this.canCreateNursing()) return;
    this.handoffForm.set({});
    this.handoffPatient.set(null);
    this.handoffCreateOpen.set(true);
    this.nurseService.getHandoffRecipients().subscribe({
      next: (rows) => this.handoffRecipients.set(rows),
      error: () => this.handoffRecipients.set([]),
    });
  }

  closeHandoffCreate(): void {
    this.handoffCreateOpen.set(false);
    this.handoffForm.set({});
    this.handoffPatient.set(null);
  }

  updateHandoffField(field: keyof NurseHandoffCreateRequest, value: string): void {
    this.handoffForm.update((f) => ({ ...f, [field]: value }));
  }

  onHandoffPatientChange(patient: PatientResponse | null): void {
    this.handoffPatient.set(patient);
    this.handoffForm.update((f) => ({ ...f, patientId: patient?.id }));
  }

  hospitalId(): string | null {
    return this.auth.getHospitalId();
  }

  submitCreateHandoff(): void {
    if (!this.canCreateNursing()) return;
    refuseFields(this.host.nativeElement, [], ['ho-patient', 'ho-direction']);
    refuseFields(this.host.nativeElement, [], ['ho-situation', 'ho-recipient']);
    const form = this.handoffForm();
    if (!form.patientId || !form.direction?.trim()) {
      refuseFields(
        this.host.nativeElement,
        [
          ...(!form.patientId ? ['ho-patient'] : []),
          ...(!form.direction?.trim() ? ['ho-direction'] : []),
        ],
        ['ho-patient', 'ho-direction'],
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(this.translate.instant('NURSE.TOAST.HANDOFF_REQUIRED'));
      return;
    }
    // QA D331: the S of SBAR is required; the server refuses a blank one too.
    if (!form.situation?.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['ho-situation'],
        ['ho-situation'],
        this.translate.instant('NURSE.TOAST.HANDOFF_SITUATION_REQUIRED'),
      );
      this.toast.error(this.translate.instant('NURSE.TOAST.HANDOFF_SITUATION_REQUIRED'));
      return;
    }
    // QA D776: a handoff is handed to a named colleague; the server refuses none.
    if (!form.recipientUserId) {
      refuseFields(
        this.host.nativeElement,
        ['ho-recipient'],
        ['ho-recipient'],
        this.translate.instant('NURSE.TOAST.HANDOFF_RECIPIENT_REQUIRED'),
      );
      this.toast.error(this.translate.instant('NURSE.TOAST.HANDOFF_RECIPIENT_REQUIRED'));
      return;
    }
    this.handoffCreating.set(true);
    this.nurseService.createHandoff(form as NurseHandoffCreateRequest).subscribe({
      next: (handoff) => {
        this.toast.success(
          this.translate.instant('NURSE.TOAST.HANDOFF_CREATED', { patient: handoff.patientName }),
        );
        this.handoffCreating.set(false);
        this.closeHandoffCreate();
        this.loadAll();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('NURSE.TOAST.HANDOFF_CREATE_FAILED'),
        );
        this.handoffCreating.set(false);
      },
    });
  }

  setHandoffView(view: 'PENDING' | 'COMPLETED'): void {
    this.handoffView.set(view);
    if (view === 'COMPLETED') {
      // Always refetched: the completed list changes with every completion,
      // and it is outside the polling tiers.
      this.loadCompletedHandoffs();
    }
  }

  private loadCompletedHandoffs(): void {
    const assignee = this.filterMode() === 'me' ? 'me' : 'all';
    this.completedHandoffsLoading.set(true);
    this.nurseService.getHandoffs({ assignee, status: 'COMPLETED' }).subscribe({
      next: (rows) => {
        this.completedHandoffs.set(rows);
        this.completedHandoffsLoading.set(false);
        this.noteReads(['completedHandoffs'], new Set());
      },
      error: () => {
        this.noteReads(['completedHandoffs'], new Set<NurseRead>(['completedHandoffs']));
        this.toast.error(this.translate.instant('NURSE.TOAST.HANDOFFS_LOAD_FAILED'));
        this.completedHandoffsLoading.set(false);
      },
    });
  }

  /**
   * QA D776: only the colleague a handoff is addressed to completes it (the
   * server decides and says so per row); the author is never offered it.
   */
  canCompleteHandoff(h: NurseHandoff): boolean {
    return this.canDocumentCare() && h.status === 'PENDING' && h.completableByMe === true;
  }

  completeHandoff(handoffId: string): void {
    if (!this.canDocumentCare()) return;
    this.actionInProgress.set(handoffId);
    this.nurseService.completeHandoff(handoffId).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('NURSE.TOAST.HANDOFF_COMPLETED'));
        this.actionInProgress.set(null);
        this.loadAll();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('NURSE.TOAST.HANDOFF_FAILED'),
        );
        this.actionInProgress.set(null);
      },
    });
  }
  /* ── MVP 13: Task Board ─────────────────────────────────────── */

  openTaskCreate(): void {
    if (!this.canCreateNursing()) return;
    this.taskForm.set({});
    this.taskPatient.set(null);
    this.taskCreateOpen.set(true);
  }

  closeTaskCreate(): void {
    this.taskCreateOpen.set(false);
    this.taskForm.set({});
    this.taskPatient.set(null);
  }

  /** The modal picks a patient by name; a raw UUID field was the only way in before (QA D45). */
  onTaskPatientChange(patient: PatientResponse | null): void {
    this.taskPatient.set(patient);
    this.taskForm.update((f) => ({ ...f, patientId: patient?.id }));
  }

  updateTaskField(field: keyof NurseTaskCreateRequest, value: string): void {
    this.taskForm.update((f) => ({ ...f, [field]: value }));
  }

  submitCreateTask(): void {
    if (!this.canCreateNursing()) return;
    refuseFields(this.host.nativeElement, [], ['tc-patient', 'tc-category']);
    const form = this.taskForm();
    if (!form.patientId || !form.category) {
      refuseFields(
        this.host.nativeElement,
        [...(!form.patientId ? ['tc-patient'] : []), ...(!form.category ? ['tc-category'] : [])],
        ['tc-patient', 'tc-category'],
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(this.translate.instant('NURSE.TOAST.TASK_REQUIRED'));
      return;
    }
    this.taskCreating.set(true);
    // QA D777: the picker gives the nurse's local wall time with no zone; the
    // server keeps UTC, so the instant is sent with its zone.
    const request: NurseTaskCreateRequest = {
      ...(form as NurseTaskCreateRequest),
      dueAt: localInputToUtcIso(form.dueAt),
    };
    this.nurseService.createNursingTask(request).subscribe({
      next: (task) => {
        this.toast.success(
          this.translate.instant('NURSE.TOAST.TASK_CREATED', { patient: task.patientName }),
        );
        this.taskCreating.set(false);
        this.closeTaskCreate();
        this.loadAll();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('NURSE.TOAST.TASK_CREATE_FAILED'),
        );
        this.taskCreating.set(false);
      },
    });
  }

  completeTask(taskId: string, note?: string): void {
    if (!this.canDocumentCare()) return;
    this.actionInProgress.set(taskId);
    this.nurseService
      .completeNursingTask(taskId, note ? { completionNote: note } : undefined)
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('NURSE.TOAST.TASK_COMPLETED'));
          this.actionInProgress.set(null);
          this.loadAll();
        },
        error: (err: unknown) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('NURSE.TOAST.TASK_COMPLETE_FAILED'),
          );
          this.actionInProgress.set(null);
        },
      });
  }

  taskPriorityClass(priority: string): string {
    const map: Record<string, string> = {
      STAT: 'priority-stat',
      URGENT: 'priority-urgent',
      ROUTINE: 'priority-routine',
    };
    return map[priority] ?? '';
  }

  taskCategoryLabel(category: string): string {
    // The NURSE.<CATEGORY> keys already exist in en/fr/es.json (added with
    // MVP 13). The previous hardcoded English copy was a leftover from the
    // initial scaffolding and was producing mixed-language output on the FR
    // toggle.
    const map: Record<string, string> = {
      DRESSING_CHANGE: 'NURSE.DRESSING_CHANGE',
      IV_CHECK: 'NURSE.IV_CHECK',
      CATHETER_CARE: 'NURSE.CATHETER_CARE',
      PAIN_REASSESSMENT: 'NURSE.PAIN_REASSESSMENT',
      MOBILITY_ASSIST: 'NURSE.MOBILITY_ASSIST',
      INTAKE_OUTPUT: 'NURSE.INTAKE_OUTPUT',
      WOUND_CARE: 'NURSE.WOUND_CARE',
      OTHER: 'NURSE.OTHER',
    };
    const key = map[category];
    return key ? this.translate.instant(key) : category;
  }

  /* ── MVP 13: Inbox ─────────────────────────────────────────── */

  markRead(itemId: string): void {
    this.nurseService.markInboxRead(itemId).subscribe({
      next: () => {
        this.inboxItems.update((items) =>
          items.map((i) => (i.id === itemId ? { ...i, read: true } : i)),
        );
        this.inboxUnreadCount.update((n) => Math.max(0, n - 1));
      },
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('NURSE.TOAST.MARK_READ_FAILED'),
        ),
    });
  }

  markAllRead(): void {
    const unread = this.inboxItems().filter((i) => !i.read);
    unread.forEach((i) => this.markRead(i.id));
  }

  /* ── MVP 13: Care Notes ────────────────────────────────────── */

  openCareNote(patientId: string, patientName: string): void {
    if (!this.canDocumentCare()) return;
    this.careNoteFor.set({ patientId, patientName });
    this.careNoteForm.set({ template: 'DAR' });
  }

  closeCareNote(): void {
    this.careNoteFor.set(null);
    this.careNoteForm.set({ template: 'DAR' });
    this.returnToPatientRecord();
  }

  updateCareNoteField(field: keyof NurseCareNoteRequest, value: string): void {
    this.careNoteForm.update((f) => ({ ...f, [field]: value }));
  }

  /**
   * QA D1189 (round 22): the server refuses a care note with nothing written
   * in it (nurse.careNote.contentRequired, any of the DAR / SOAPIE parts or the
   * narrative counts; the title does not). The same rule here, so the reason
   * is said at the field before anything is sent.
   */
  careNoteEmptyReason(): string | null {
    const form = this.careNoteForm();
    const parts = [
      form.dataPart,
      form.actionPart,
      form.responsePart,
      form.subjective,
      form.objective,
      form.assessment,
      form.plan,
      form.implementation,
      form.evaluation,
      form.narrative,
    ];
    return parts.some((p) => (p ?? '').trim() !== '')
      ? null
      : this.translate.instant('NURSE.CARE_NOTE_EMPTY');
  }

  submitCareNote(): void {
    if (!this.canDocumentCare()) return;
    const target = this.careNoteFor();
    if (!target || this.careNoteEmptyReason()) return;
    const form = this.careNoteForm();
    this.careNoteCreating.set(true);
    this.nurseService.createCareNote(target.patientId, form).subscribe({
      next: (note: NurseCareNoteResponse) => {
        this.toast.success(
          this.translate.instant('NURSE.TOAST.NOTE_SAVED', { patient: note.patientName }),
        );
        this.careNoteCreating.set(false);
        this.closeCareNote();
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('NURSE.TOAST.NOTE_FAILED'));
        this.careNoteCreating.set(false);
      },
    });
  }

  /* ── MVP 2 + 3: Triage & Nursing-Intake dialogs ────────────── */

  /**
   * Look up the most recent non-completed encounter for a patient and open the triage dialog.
   */
  openTriage(patientId: string): void {
    if (!this.canTriage()) return;
    // QA D179: triage is for the visit waiting to be triaged, not whichever
    // open encounter came first (a hospital stay has one too now).
    this.lookupActiveEncounter(patientId, (enc) => this.triageEncounter.set(enc), [
      'ARRIVED',
      'TRIAGE',
    ]);
  }

  /** Triage is recorded by a nurse (POST /encounters/{id}/triage). */
  canTriage(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_NURSE']);
  }

  /** Outpatient visits waiting to be triaged in the active hospital (D408). */
  loadAwaitingTriage$(onFailed?: () => void): Observable<EncounterResponse[]> {
    if (!this.canTriage()) return of([]);
    // Today's visits only (stale ARRIVED rows from earlier days are not a
    // queue), and one page large enough that a busy clinic hides no one.
    // #948 review: "today" starts at the reader's local midnight, sent on the
    // server's UTC clock that encounterDate is compared on. Sent as the local
    // wall clock, New York listed the previous evening's 20:00-24:00 visits
    // and a reader east of UTC lost the early-morning arrivals.
    const fromDate = toServerDateTime(`${localDateString()}T00:00`);
    const byStatus = (status: 'ARRIVED' | 'TRIAGE') =>
      this.encounterService
        .list({ status, fromDate })
        // Rex F5 on #1940: the caller is told; a queue that could not be read is not an empty queue.
        .pipe(
          catchError(() => {
            onFailed?.();
            return of([] as EncounterResponse[]);
          }),
        );
    return forkJoin([byStatus('ARRIVED'), byStatus('TRIAGE')]).pipe(
      map(([arrived, triage]) => [...arrived, ...triage].filter((e) => !isInpatientStay(e))),
    );
  }

  /**
   * QA D954: the visit the nurse is closing as "left without being seen"
   * (the reception's close-unseen dialog, reused; the endpoint admits the nurse).
   */
  readonly closeUnseenEncounter = signal<EncounterResponse | null>(null);

  /** QA D1108: LWBS is offered until the patient is seen, the server's rule. */
  readonly isNeverSeenVisit = isNeverSeenVisit;

  openCloseUnseen(encounter: EncounterResponse): void {
    this.closeUnseenEncounter.set(encounter);
  }

  onUnseenVisitClosed(): void {
    this.closeUnseenEncounter.set(null);
    this.loadAll();
  }

  /**
   * QA D949: a dose whose slot is not today shows its date, so tomorrow's
   * 23:04 never reads as a time to give today.
   */
  isDueToday(dueTime: string | null | undefined): boolean {
    return isServerTimeToday(dueTime);
  }

  /** QA D929/D949: Give/Hold/Refuse only on a dose that can be recorded now. */
  canRecordDose(m: NurseMedicationTask): boolean {
    return this.canDocumentCare() && (m.status === 'DUE' || m.status === 'OVERDUE');
  }

  /** Open the triage form on the exact encounter listed (no lookup needed). */
  openTriageForEncounter(encounter: EncounterResponse): void {
    if (!this.canTriage()) return;
    this.triageEncounter.set(encounter);
  }

  onTriageCompleted(): void {
    this.triageEncounter.set(null);
    this.loadAll();
  }

  /**
   * Look up the most recent non-completed encounter for a patient and open the intake dialog.
   */
  openIntake(patientId: string): void {
    if (!this.canCreateNursing()) return;
    this.lookupActiveEncounter(patientId, (enc) => this.intakeEncounter.set(enc));
  }

  onIntakeCompleted(): void {
    this.intakeEncounter.set(null);
    this.loadAll();
  }

  /**
   * Shared helper: find an active encounter for a patient, then invoke a callback.
   */
  private lookupActiveEncounter(
    patientId: string,
    callback: (enc: EncounterResponse) => void,
    preferredStatuses: string[] = [],
  ): void {
    this.encounterLookupInProgress.set(true);
    this.encounterService.list({ patientId }).subscribe({
      next: (encounters) => {
        this.encounterLookupInProgress.set(false);
        const open = encounters.filter((e) => !isClosedEncounterStatus(e.status));
        // An inpatient stay's encounter is never the outpatient visit a
        // triage or an intake is about (D179).
        const visits = open.filter((e) => e.encounterType !== 'INPATIENT');
        const active =
          visits.find((e) => preferredStatuses.includes(e.status ?? '')) ?? visits[0] ?? open[0];
        if (active) {
          callback(active);
        } else {
          this.toast.error(this.translate.instant('NURSE.TOAST.NO_ENCOUNTER'));
        }
      },
      error: (err: unknown) => {
        this.encounterLookupInProgress.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('NURSE.TOAST.ENCOUNTER_LOOKUP_FAILED'),
        );
      },
    });
  }
}
