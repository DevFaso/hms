import { ElapsedPipe } from '../shared/pipes/elapsed.pipe';
import { map } from 'rxjs';
import { worklistCounts } from './worklist-counts';
import { InlineDiscardAskComponent } from '../shared/a11y/inline-discard-ask.component';
import { InlineSubFormDirective } from '../shared/a11y/inline-sub-form.directive';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { personName } from '../shared/pipes/person-name.pipe';
import { isOrderCancellable } from '../shared/order-lifecycle';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  ElementRef,
  inject,
  OnInit,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { RevealOnArrivalDirective } from '../shared/a11y/reveal-on-arrival.directive';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import {
  MaternityService,
  MaternalHistoryRequest,
  ObstetricHistory,
  MaternalHistoryResponse,
  PageResponse,
} from '../services/maternity.service';
import {
  ObgynReferralService,
  ObgynReferralCareContext,
  ObgynReferralCreateRequest,
  ObgynReferralMessage,
  ObgynReferralResponse,
  ObgynReferralStatus,
  ObgynReferralUrgency,
  ObgynTransferType,
  ReferralStatusSummary,
} from '../services/obgyn-referral.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { NEW_TARGET, injectLateAnswers } from './late-answers';
import { labelledRefusalReason, refusalReason } from '../shared/refusal-reason';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import {
  localInputInstant,
  nowLocalDatetime,
  withServerDateTimes,
  serverInstant,
} from '../shared/date-utils';
import { UltrasoundTabComponent } from './ultrasound-tab';
import { BirthPlanTabComponent } from './birth-plan-tab';
import { PrenatalTabComponent } from './prenatal-tab';
import { PostpartumTabComponent } from './postpartum-tab';
import { LaborTabComponent } from './labor-tab';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import {
  dueDateFromLmp,
  effectiveDueDate,
  gestationalAge,
  isDelivered,
  ongoingPregnancy,
} from './pregnancy-dates';
import { AuthorshipService } from '../shared/authorship.service';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { focusWhenRendered } from '../shared/a11y/focus-when-rendered';
import { refuseFields } from '../shared/forms/invalid-fields';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { missingRequiredMessage } from '../shared/required-fields';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { LocalDayService } from '../shared/local-day.service';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
/** The history form's fields the server names under `fieldErrors`. */
const HISTORY_LABELS: Record<string, string> = {
  recordedDate: 'MATERNITY.RECORDED',
  'menstrualHistory.lastMenstrualPeriod': 'MATERNITY.LMP',
  'menstrualHistory.estimatedDueDate': 'MATERNITY.EDD',
  'obstetricHistory.gravida': 'MATERNITY.GRAVIDA',
  'obstetricHistory.para': 'MATERNITY.PARA',
  'obstetricHistory.termBirths': 'MATERNITY.TERM_BIRTHS',
  'obstetricHistory.pretermBirths': 'MATERNITY.PRETERM_BIRTHS',
  'obstetricHistory.abortions': 'MATERNITY.ABORTIONS',
  'obstetricHistory.livingChildren': 'MATERNITY.LIVING_CHILDREN',
  'obstetricHistory.previousCesareanSections': 'MATERNITY.CSECTIONS',
};

const HISTORY_PATIENT_ID = 'history-patient';
const HISTORY_RECORDED_ID = 'history-recorded';
const HISTORY_PARA_ID = 'ob-para';
const HISTORY_ABORTIONS_ID = 'ob-abortions';
const HISTORY_EDD_ID = 'history-edd';
const HISTORY_TERM_ID = 'ob-term';
const HISTORY_LIVING_ID = 'ob-living';
const HISTORY_CSECTIONS_ID = 'ob-csections';
/** QA D1306 (round 28): the history field each historyFormProblem() key refuses. */
const HISTORY_PROBLEM_FIELD: Readonly<Record<string, string>> = {
  'MATERNITY.RECORDED_FUTURE': HISTORY_RECORDED_ID,
  'MATERNITY.PARA_ABOVE_GRAVIDA': HISTORY_PARA_ID,
  'MATERNITY.OUTCOMES_ABOVE_GRAVIDA': HISTORY_ABORTIONS_ID,
  'MATERNITY.EDD_BEFORE_LMP': HISTORY_EDD_ID,
  'MATERNITY.TERM_PRETERM_ABOVE_PARA': HISTORY_TERM_ID,
  'MATERNITY.CESAREANS_ABOVE_PARA': HISTORY_CSECTIONS_ID,
  'MATERNITY.LIVING_ABOVE_PARA': HISTORY_LIVING_ID,
};
/** Every history field submitHistory() may refuse. */
const HISTORY_FIELD_IDS = [
  HISTORY_PATIENT_ID,
  HISTORY_RECORDED_ID,
  HISTORY_PARA_ID,
  HISTORY_ABORTIONS_ID,
  HISTORY_EDD_ID,
  HISTORY_TERM_ID,
  HISTORY_LIVING_ID,
  HISTORY_CSECTIONS_ID,
];

/** The charting-device clock allowance the server grants a clinical time (NotInClinicalFuture). */
const CLOCK_SKEW_MS = 10 * 60 * 1000;

/**
 * What is wrong with a maternal history form before it is sent, as an i18n
 * key, or null. QA D821: a record dated in the future (the server refuses it
 * beyond its clock allowance). QA D809: "G1 P3" was saved; parity counts
 * births, each of which ended a pregnancy counted in gravidity, and a
 * pregnancy ends in at most one birth or one abortion. QA D1465: a due date on
 * or before the LMP; births and living children against parity. The server
 * refuses the same, on the same fields.
 */
export function historyFormProblem(
  form: MaternalHistoryRequest,
  now: Date = new Date(),
): string | null {
  const recorded = localInputInstant(form.recordedDate);
  if (recorded && recorded.getTime() > now.getTime() + CLOCK_SKEW_MS) {
    return 'MATERNITY.RECORDED_FUTURE';
  }
  const lmp = form.menstrualHistory?.lastMenstrualPeriod;
  const edd = form.menstrualHistory?.estimatedDueDate;
  if (lmp && edd && edd <= lmp) return 'MATERNITY.EDD_BEFORE_LMP';
  const counts = form.obstetricHistory ?? {};
  return gravidaProblem(counts) ?? parityProblem(counts);
}

/** P and A against G; a blank gravidity is not compared. */
function gravidaProblem(counts: ObstetricHistory): string | null {
  const gravida = counts.gravida;
  if (gravida === undefined || gravida === null) return null;
  const para = counts.para ?? 0;
  if (para > gravida) return 'MATERNITY.PARA_ABOVE_GRAVIDA';
  if (
    counts.abortions !== undefined &&
    counts.abortions !== null &&
    para + counts.abortions > gravida
  ) {
    return 'MATERNITY.OUTCOMES_ABOVE_GRAVIDA';
  }
  return null;
}

/** What parity bounds (ObstetricCounts on the server); a blank parity is not compared. */
function parityProblem(counts: ObstetricHistory): string | null {
  const para = counts.para;
  if (para === undefined || para === null) return null;
  if ((counts.termBirths ?? 0) + (counts.pretermBirths ?? 0) > para) {
    return 'MATERNITY.TERM_PRETERM_ABOVE_PARA';
  }
  if ((counts.previousCesareanSections ?? 0) > para) return 'MATERNITY.CESAREANS_ABOVE_PARA';
  if ((counts.livingChildren ?? 0) > para && !counts.multipleBirth) {
    return 'MATERNITY.LIVING_ABOVE_PARA';
  }
  return null;
}

type BoardWorklist =
  'high-risk' | 'pending-review' | 'specialist-referral' | 'psychosocial' | 'all';
type ReferralListMode = 'hospital' | 'awaiting' | 'assigned' | 'patient';
type MaternityTab =
  'board' | 'referrals' | 'ultrasound' | 'birth-plans' | 'prenatal' | 'labor' | 'postpartum';

@Component({
  selector: 'app-maternity',
  standalone: true,
  imports: [
    RevealOnArrivalDirective,
    ListLoadFailedComponent,
    NumberEntryDirective,
    DateTimeFieldComponent,
    DateFieldDirective,
    ElapsedPipe,
    DateTimePipe,
    InlineDiscardAskComponent,
    InlineSubFormDirective,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    PatientPickerComponent,
    UltrasoundTabComponent,
    BirthPlanTabComponent,
    PrenatalTabComponent,
    PostpartumTabComponent,
    LaborTabComponent,
  ],
  templateUrl: './maternity.html',
  styleUrl: './maternity.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MaternityComponent implements OnInit {
  /**
   * QA R101-14: a newly typed LMP is not in the future (the server refuses one). No floor here: a
   * history is also recorded late (postpartum, a past pregnancy) and the server sets none; the
   * 44-week floor belongs to the prenatal schedule, which dates a current pregnancy.
   */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return this.clock.today();
  }
  private readonly maternityService = inject(MaternityService);
  /** Optional: the page is also built where no router is (its own specs). */
  private readonly route = inject(ActivatedRoute, { optional: true });
  private readonly hostEl = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly authorship = inject(AuthorshipService);
  private readonly referralService = inject(ObgynReferralService);
  private readonly patientService = inject(PatientService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  /* ── Context ── */
  protected hospitalId: string | null = null;
  private patientNames = signal(new Map<string, string>());

  /* ── Role gates (effective backend roles — permission authorities are dead) ── */
  readonly canManageHistory = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
  ]);
  /** mark-reviewed + calculate-risk are DOCTOR only (QA D2120: never a super-admin alone). */
  readonly canReview = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR']);
  /** pending-review + specialist-referral worklists exclude NURSE. */
  readonly canSeeRestrictedWorklists = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_MIDWIFE',
    'ROLE_SUPER_ADMIN',
  ]);
  readonly canCreateReferral = this.roleContext.hasAnyActiveRole(['ROLE_MIDWIFE', 'ROLE_DOCTOR']);
  readonly canDecideReferral = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR']);
  readonly canCancelReferral = this.roleContext.hasAnyActiveRole(['ROLE_MIDWIFE']);
  readonly canMessage = this.canCreateReferral;
  readonly canListHospitalReferrals = this.roleContext.hasAnyActiveRole(['ROLE_SUPER_ADMIN']);
  readonly canListAssigned = this.canDecideReferral;
  /**
   * QA r127 A-02: a referral names its doctor only once one acknowledges it, so a new one was in
   * nobody's "assigned to me". The hospital's referrals no doctor has taken yet: the doctor's first
   * list, and where the midwife sees that hers still waits.
   */
  readonly canListAwaiting = this.roleContext.hasAnyActiveRole(['ROLE_MIDWIFE', 'ROLE_DOCTOR']);

  /* ── Tab visibility (effective backend role lists per domain) ── */
  readonly canSeeReferrals = this.roleContext.hasAnyActiveRole([
    'ROLE_MIDWIFE',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_SUPER_ADMIN',
  ]);
  readonly canSeeUltrasound = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_MIDWIFE',
    'ROLE_SUPER_ADMIN',
  ]);
  readonly canSeeBirthPlans = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_SUPER_ADMIN',
  ]);
  readonly canSeePrenatal = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
  ]);
  readonly canSeePostpartum = this.canSeeBirthPlans;
  readonly canSeeLabor = this.canSeeBirthPlans;

  activeTab = signal<MaternityTab>('board');
  /** The tab a link named (`?tab=labor`), until it is brought into view and focused (QA R109-05). */
  readonly arrivalTab = signal<MaternityTab | null>(null);

  /* ── Board (maternal histories) ── */
  readonly boardCounts = worklistCounts<BoardWorklist>();
  worklist = signal<BoardWorklist>('all');
  histories = signal<MaternalHistoryResponse[]>([]);
  readonly boardSearch = signal('');
  readonly visibleHistories = computed(() =>
    this.histories().filter(
      (row) =>
        !this.boardSearch().trim() ||
        (this.patientNames().get(row.patientId) ?? '')
          .toLocaleLowerCase()
          .includes(this.boardSearch().trim().toLocaleLowerCase()),
    ),
  );
  historiesLoading = signal(false);
  /** The last read of the board failed: said in the page with a Retry, never as "no record". */
  readonly boardLoadFailed = signal(false);
  /** The worklist and page the rows on screen answer. */
  private boardRowsView: string | null = null;
  /**
   * QA r81 D4107: « Haut risque 0 » was the open list while « Tous 3 » sat beside it, and the empty
   * list said « Aucun antécédent maternel ». The empty list names the open list and how many
   * records « Tous » holds.
   */
  readonly recordsInOtherLists = computed(() =>
    this.worklist() === 'all' ? 0 : (this.boardCounts.values()['all'] ?? 0),
  );
  boardPage = signal(0);
  boardTotalPages = signal(0);
  boardTotal = signal(0);

  viewedHistory = signal<MaternalHistoryResponse | null>(null);
  historyVersions = signal<MaternalHistoryResponse[]>([]);
  historyVersionsLoading = signal(false);
  historyVersionsError = signal(false);

  showHistoryModal = signal(false);
  editingHistoryId = signal<string | null>(null);
  historySaving = signal(false);
  historyForm: MaternalHistoryRequest = this.emptyHistoryForm();
  selectedPatient = signal<PatientResponse | null>(null);
  /**
   * QA D826: the current history of the patient picked in "Nouvel historique",
   * when she already has one. The form then offers to open that record (a
   * patient has one history, versioned by update) instead of a create the
   * server refuses.
   */
  existingHistory = signal<MaternalHistoryResponse | null>(null);
  /**
   * QA D826 (#958 review): the patient's history is held by another facility.
   * The update only writes over a record of the acting hospital, so this form
   * cannot record a new version: it says so and keeps Save disabled.
   */
  historyHeldElsewhere = signal(false);
  reviewBusyId = signal<string | null>(null);

  /* ── Referrals ── */
  referralMode = signal<ReferralListMode>('patient');
  referrals = signal<ObgynReferralResponse[]>([]);
  readonly referralSearch = signal('');
  readonly referralUrgency = signal('');
  readonly referralStatus = signal('');
  readonly overdueOnly = signal(false);
  readonly visibleReferrals = computed(() =>
    this.referrals().filter(
      (row) =>
        (!this.referralSearch().trim() ||
          [this.patientDisplay(row), row.patient?.mrn, row.obgyn?.displayName].some((value) =>
            value?.toLocaleLowerCase().includes(this.referralSearch().trim().toLocaleLowerCase()),
          )) &&
        (!this.referralUrgency() || row.urgency === this.referralUrgency()) &&
        (!this.referralStatus() || row.status === this.referralStatus()) &&
        (!this.overdueOnly() || this.isOverdue(row)),
    ),
  );
  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  refreshWorkspace(): void {
    if (refuseInvalidDates(this.hostEl.nativeElement)) return;
    if (this.activeTab() === 'board') this.loadBoard();
    if (this.activeTab() === 'referrals') {
      this.loadReferrals();
      this.loadSummary();
    }
  }
  overdueMinutes(row: ObgynReferralResponse): number {
    return row.slaDueAt && this.isOverdue(row)
      ? Math.max(1, Math.floor((Date.now() - serverInstant(row.slaDueAt).getTime()) / 60000))
      : 0;
  }
  referralsLoading = signal(false);
  referralPage = signal(0);
  referralTotalPages = signal(0);
  referralPatient = signal<PatientResponse | null>(null);
  summary = signal<ReferralStatusSummary | null>(null);

  showReferralModal = signal(false);
  referralSaving = signal(false);
  referralForm: ObgynReferralCreateRequest = this.emptyReferralForm();
  referralFormPatient = signal<PatientResponse | null>(null);

  viewedReferral = signal<ObgynReferralResponse | null>(null);
  messages = signal<ObgynReferralMessage[]>([]);
  messagesLoading = signal(false);
  messageDraft = '';
  messageSending = signal(false);

  /** acknowledge | complete share a plan-summary prompt; cancel uses reason. */
  referralAction = signal<'acknowledge' | 'complete' | 'cancel' | null>(null);
  referralActionText = '';
  referralActionUpdateCareTeam = false;
  referralActionBusy = signal(false);

  readonly worklists: BoardWorklist[] = [
    'high-risk',
    'pending-review',
    'specialist-referral',
    'psychosocial',
    'all',
  ];
  readonly careContexts: ObgynReferralCareContext[] = ['ANTENATAL', 'INTRAPARTUM', 'POSTPARTUM'];
  readonly urgencies: ObgynReferralUrgency[] = ['ROUTINE', 'PRIORITY', 'URGENT'];
  readonly transferTypes: ObgynTransferType[] = ['CONSULTATION', 'SHARED_CARE', 'TRANSFER_OF_CARE'];

  readonly visibleWorklists = computed(() =>
    this.canSeeRestrictedWorklists
      ? this.worklists
      : this.worklists.filter((w) => w !== 'pending-review' && w !== 'specialist-referral'),
  );

  /**
   * Review of #1802: an answer that comes after another history or referral was opened, after another
   * list was chosen, or after the page was left, writes and names nothing here (see {@link LateAnswers}).
   */
  private readonly late = injectLateAnswers({
    // Review of #1809: a save sent from this page before it was left and opened again is read here.
    key: () => (this.hospitalId ? `maternity-page:${this.hospitalId}` : null),
    reread: () => {
      if (this.canManageHistory) this.loadBoard();
      if (this.referralsInitialized) this.rereadReferrals();
    },
  });
  /** One per form: what it is open on, and what its fields hold (fourth review of #1809). */
  readonly historyScope = this.late.form(
    () =>
      this.showHistoryModal()
        ? (this.editingHistoryId() ?? `${NEW_TARGET}:${this.historyForm.patientId ?? ''}`)
        : null,
    () => this.historyForm,
  );
  private readonly referralScope = this.late.form(
    () => (this.showReferralModal() ? `${NEW_TARGET}:${this.referralForm.patientId ?? ''}` : null),
    () => this.referralForm,
  );
  /** The message box of the referral detail: each message is a new one of that thread. */
  private readonly messageScope = this.late.form(
    () => (this.viewedReferral() ? `${NEW_TARGET}:message:${this.viewedReferral()!.id}` : null),
    () => this.messageDraft,
  );
  /** The referral detail and the action form opened in it (none: the detail's own buttons). */
  readonly actionScope = this.late.form(
    () =>
      this.viewedReferral() ? `${this.viewedReferral()!.id}:${this.referralAction() ?? ''}` : null,
    () => [this.referralActionText, this.referralActionUpdateCareTeam],
  );

  ngOnInit(): void {
    this.hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    if (!this.canManageHistory) {
      this.activeTab.set(
        this.canSeeReferrals ? 'referrals' : this.canSeePrenatal ? 'prenatal' : 'board',
      );
    }
    // The labour board links here with ?tab=labor (and the woman to open, read by the labour tab).
    if (this.canSeeLabor && this.route?.snapshot.queryParamMap.get('tab') === 'labor') {
      this.activeTab.set('labor');
      this.arrivalTab.set('labor');
    }
    this.referralMode.set(
      this.canListHospitalReferrals
        ? 'hospital'
        : this.canListAssigned && this.canListAwaiting
          ? 'awaiting'
          : this.canListAssigned
            ? 'assigned'
            : 'patient',
    );
    if (this.canManageHistory) {
      this.loadPatientNames();
      this.loadBoard();
    }
    // Referral data loads lazily on first tab activation: eager loading hit
    // a guaranteed 403 on the summary endpoint for receptionists (who only
    // see the prenatal tab) and wasted two round-trips for everyone else.
    if (this.activeTab() === 'referrals') {
      this.initReferralsTab();
    }
  }

  setTab(tab: MaternityTab): void {
    this.activeTab.set(tab);
    if (tab === 'referrals') {
      this.initReferralsTab();
    }
  }

  private referralsInitialized = false;

  private initReferralsTab(): void {
    if (this.referralsInitialized || !this.canSeeReferrals) return;
    this.referralsInitialized = true;
    this.loadSummary();
    if (this.referralMode() !== 'patient') {
      this.loadReferrals();
    }
  }

  /* ── Board ── */

  private loadPatientNames(): void {
    if (!this.hospitalId) return;
    const current = this.late.beginSharedRead('patientNames');
    this.patientService.list(this.hospitalId).subscribe({
      next: (patients) => {
        if (!current()) return;
        this.patientNames.set(new Map((patients ?? []).map((p) => [p.id, personName(p)])));
      },
      error: () => {
        // Names stay blank; the table says the name is unavailable.
      },
    });
  }

  /**
   * QA D1005: the due date follows the LMP (Naegele, as the server computes
   * it) unless the midwife typed her own; the gestational age is shown beside
   * it and on the list.
   */
  onLmpChange(lmp: string): void {
    const menstrual = this.historyForm.menstrualHistory ?? (this.historyForm.menstrualHistory = {});
    const previousAuto = dueDateFromLmp(menstrual.lastMenstrualPeriod);
    menstrual.lastMenstrualPeriod = lmp;
    if (!menstrual.estimatedDueDate || menstrual.estimatedDueDate === previousAuto) {
      menstrual.estimatedDueDate = dueDateFromLmp(lmp) || undefined;
    }
  }

  formGestationalAge(): { weeks: number; days: number } | null {
    return gestationalAge(effectiveDueDate(this.historyForm.menstrualHistory));
  }

  dueDateOf(history: MaternalHistoryResponse): string {
    return effectiveDueDate(history.menstrualHistory);
  }

  /** QA D1067: a delivered woman's history shows no running gestational age. */
  gestationalAgeOf(history: MaternalHistoryResponse): { weeks: number; days: number } | null {
    return ongoingPregnancy(history);
  }

  /** QA D1067: the delivery that ended this history's pregnancy, if any. */
  deliveredAtOf(history: MaternalHistoryResponse): string | null {
    return isDelivered(history) ? (history.deliveredAt ?? null) : null;
  }

  patientName(patientId: string): string {
    // QA D992 class: never a slice of the UUID; say the name is unavailable.
    return (
      this.patientNames().get(patientId) ||
      (this.translate.instant('MATERNITY.PATIENT_NAME_UNAVAILABLE') as string)
    );
  }

  worklistLabelKey(w: BoardWorklist): string {
    return 'MATERNITY.WORKLIST_' + w.toUpperCase().replaceAll('-', '_');
  }

  setWorklist(w: BoardWorklist): void {
    if (refuseInvalidDates(this.hostEl.nativeElement)) return;
    this.worklist.set(w);
    this.boardPage.set(0);
    this.forgetBoardRows();
    this.loadBoard(false);
  }

  /**
   * Second review of #1809: the rows shown are those of what is chosen NOW. They are emptied the moment
   * the choice changes (a patient, a filter, a worklist), before the request: a read that then fails
   * leaves an empty table, never the earlier choice's rows and pages under the new one.
   */
  private forgetBoardRows(): void {
    // The read still on its way was for the earlier choice.
    this.late.dropRead('board');
    this.historiesLoading.set(false);
    this.boardLoadFailed.set(false);
    this.boardRowsView = null;
    this.histories.set([]);
    this.boardTotalPages.set(0);
    this.boardTotal.set(0);
  }

  boardPrev(): void {
    if (refuseInvalidDates(this.hostEl.nativeElement)) return;
    if (this.boardPage() > 0) {
      this.boardPage.update((p) => p - 1);
      this.loadBoard(false);
    }
  }

  boardNext(): void {
    if (refuseInvalidDates(this.hostEl.nativeElement)) return;
    if (this.boardPage() + 1 < this.boardTotalPages()) {
      this.boardPage.update((p) => p + 1);
      this.loadBoard(false);
    }
  }

  private loadBoardCounts(hospitalId: string): void {
    this.boardCounts.load(
      Object.fromEntries(
        this.visibleWorklists().map((worklist) => [
          worklist,
          () => {
            const source =
              worklist === 'high-risk'
                ? this.maternityService.highRisk(hospitalId, 0, 1)
                : worklist === 'pending-review'
                  ? this.maternityService.pendingReview(hospitalId, 0, 1)
                  : worklist === 'specialist-referral'
                    ? this.maternityService.specialistReferral(hospitalId, 0, 1)
                    : worklist === 'psychosocial'
                      ? this.maternityService.psychosocialConcerns(hospitalId, 0, 1)
                      : this.maternityService.search(hospitalId, { page: 0, size: 1 });
            return source.pipe(map((page) => page.totalElements));
          },
        ]),
      ),
    );
  }

  isFrench(): boolean {
    return (this.translate.getCurrentLang() || 'fr').toLowerCase().startsWith('fr');
  }

  loadBoard(refreshCounts = true): void {
    if (!this.hospitalId || !this.canManageHistory) return;
    const hospitalId = this.hospitalId;
    if (refreshCounts) this.loadBoardCounts(hospitalId);
    const page = this.boardPage();
    const view = `${hospitalId}|${this.worklist()}|${page}`;
    this.historiesLoading.set(true);
    const source =
      this.worklist() === 'high-risk'
        ? this.maternityService.highRisk(hospitalId, page)
        : this.worklist() === 'pending-review'
          ? this.maternityService.pendingReview(hospitalId, page)
          : this.worklist() === 'specialist-referral'
            ? this.maternityService.specialistReferral(hospitalId, page)
            : this.worklist() === 'psychosocial'
              ? this.maternityService.psychosocialConcerns(hospitalId, page)
              : this.maternityService.search(hospitalId, { page, size: 20 });
    // The board of the worklist and page chosen last: an answer for an earlier choice is dropped.
    const current = this.late.beginSharedRead('board');
    source.subscribe({
      next: (result) => {
        if (!current()) return;
        this.applyBoardPage(result);
        this.boardRowsView = view;
        this.boardLoadFailed.set(false);
        this.historiesLoading.set(false);
      },
      error: () => {
        if (!current()) return;
        // Rows of another page or worklist are not this one's: only the same view stays, as stale.
        if (view !== this.boardRowsView) this.histories.set([]);
        this.boardLoadFailed.set(true);
        this.toast.error(this.translate.instant('MATERNITY.BOARD_LOAD_ERROR'));
        this.historiesLoading.set(false);
      },
    });
  }

  private applyBoardPage(result: PageResponse<MaternalHistoryResponse>): void {
    this.histories.set(result?.content ?? []);
    // Review of #1809: the detail left open is the same record: a list read again brings it up to date.
    this.viewedHistory.update(
      (shown) => (result?.content ?? []).find((history) => history.id === shown?.id) ?? shown,
    );
    this.boardTotalPages.set(result?.totalPages ?? 0);
    this.boardTotal.set(result?.totalElements ?? 0);
  }

  riskClass(category: string | null | undefined): string {
    switch (category) {
      case 'HIGH':
        return 'risk-badge risk-high';
      case 'MODERATE':
        return 'risk-badge risk-moderate';
      case 'LOW':
        return 'risk-badge risk-low';
      default:
        return 'risk-badge';
    }
  }

  openHistoryDetail(history: MaternalHistoryResponse): void {
    this.viewedHistory.set(history);
    this.historyVersions.set([]);
    this.historyVersionsLoading.set(true);
    this.historyVersionsError.set(false);
    // The versions of the history opened last, never those of the one opened before it.
    const current = this.late.beginSharedRead('historyVersions');
    this.maternityService.versionsForPatient(history.patientId).subscribe({
      next: (versions) => {
        if (!current()) return;
        this.historyVersions.set(versions ?? []);
        this.historyVersionsLoading.set(false);
      },
      error: () => {
        if (!current()) return;
        this.historyVersions.set([]);
        this.historyVersionsLoading.set(false);
        this.historyVersionsError.set(true);
      },
    });
  }

  closeHistoryDetail(): void {
    this.viewedHistory.set(null);
  }

  markReviewed(history: MaternalHistoryResponse): void {
    const settle = this.late.beginSave(this.rowBusy(history.id), null, () => this.loadBoard(false));
    this.maternityService.markReviewed(history.id).subscribe({
      next: (updated) =>
        settle(
          'saved',
          () => this.toast.success(this.translate.instant('MATERNITY.MARKED_REVIEWED')),
          // The row is the board's, whatever form was opened or closed meanwhile.
          () => this.replaceHistory(updated),
        ),
      error: (err: unknown) =>
        settle('failed', () => {
          this.toast.error(refusalReason(err) ?? this.translate.instant('MATERNITY.REVIEW_ERROR'));
        }),
    });
  }

  calculateRisk(history: MaternalHistoryResponse): void {
    const settle = this.late.beginSave(this.rowBusy(history.id), null, () => this.loadBoard(false));
    this.maternityService.calculateRisk(history.id).subscribe({
      next: (updated) =>
        settle(
          'saved',
          () => this.toast.success(this.translate.instant('MATERNITY.RISK_CALCULATED')),
          () => this.replaceHistory(updated),
        ),
      error: (err: unknown) =>
        settle('failed', () => {
          this.toast.error(refusalReason(err) ?? this.translate.instant('MATERNITY.RISK_ERROR'));
        }),
    });
  }

  /** The busy mark of one row of the board, as the flag a save holds and releases. */
  private rowBusy(historyId: string): { set(busy: boolean): void } {
    return { set: (busy) => this.reviewBusyId.set(busy ? historyId : null) };
  }

  private replaceHistory(updated: MaternalHistoryResponse): void {
    this.histories.update((list) => list.map((h) => (h.id === updated.id ? updated : h)));
    // Third review of #1809: a read of the board still on its way was asked before the save: its
    // answer would put the row back as it was. It is asked again.
    if (this.historiesLoading()) this.loadBoard(false);
    // The detail stays open on the same history: its content is brought up to date, nothing opens.
    this.viewedHistory.update((shown) => (shown?.id === updated.id ? updated : shown));
  }

  /* ── History create/edit ── */

  emptyHistoryForm(): MaternalHistoryRequest {
    return {
      patientId: '',
      hospitalId: '',
      recordedDate: nowLocalDatetime(),
      updateReason: '',
      menstrualHistory: {},
      obstetricHistory: {},
      complicationsHistory: {},
      medicalHistory: {},
      lifestyleFactors: {},
      psychosocialFactors: {},
      clinicalNotes: '',
      dataComplete: false,
      requiresSpecialistReferral: false,
      specialistReferralReason: '',
    };
  }

  openCreateHistory(): void {
    this.historyForm = this.emptyHistoryForm();
    this.editingHistoryId.set(null);
    this.selectedPatient.set(null);
    // No history is looked up for what is in the dialog now: a look-up still on its way is dropped.
    this.late.dropRead('existingHistory');
    this.existingHistory.set(null);
    this.historyHeldElsewhere.set(false);
    this.showHistoryModal.set(true);
    this.historyScope.opened();
  }

  openEditHistory(history: MaternalHistoryResponse): void {
    this.historyForm = {
      patientId: history.patientId,
      hospitalId: history.hospitalId,
      recordedDate: nowLocalDatetime(),
      updateReason: '',
      menstrualHistory: { ...(history.menstrualHistory ?? {}) },
      obstetricHistory: { ...(history.obstetricHistory ?? {}) },
      complicationsHistory: { ...(history.complicationsHistory ?? {}) },
      medicalHistory: { ...(history.medicalHistory ?? {}) },
      medicationsImmunizations: history.medicationsImmunizations
        ? { ...history.medicationsImmunizations }
        : undefined,
      familyHistory: history.familyHistory ? { ...history.familyHistory } : undefined,
      lifestyleFactors: { ...(history.lifestyleFactors ?? {}) },
      psychosocialFactors: { ...(history.psychosocialFactors ?? {}) },
      clinicalNotes: history.clinicalNotes ?? '',
      dataComplete: history.dataComplete ?? false,
      requiresSpecialistReferral: history.requiresSpecialistReferral ?? false,
      specialistReferralReason: history.specialistReferralReason ?? '',
    };
    this.editingHistoryId.set(history.id);
    // No history is looked up for what is in the dialog now: a look-up still on its way is dropped.
    this.late.dropRead('existingHistory');
    this.existingHistory.set(null);
    this.historyHeldElsewhere.set(false);
    this.selectedPatient.set({
      id: history.patientId,
      firstName: this.patientName(history.patientId),
      lastName: '',
      email: '',
    } as PatientResponse);
    this.showHistoryModal.set(true);
    this.historyScope.opened();
  }

  closeHistoryModal(): void {
    this.showHistoryModal.set(false);
  }

  /**
   * QA D1124: why the history form refuses, shown next to "Save"; null when
   * it may be sent. The button is never silently disabled.
   */
  historyBlockReason(): string | null {
    if (!this.historyForm.patientId) return this.translate.instant('SUBMIT_GUARD.PATIENT');
    if (this.editingHistoryId()) return null;
    if (this.existingHistory()) return this.translate.instant('MATERNITY.HISTORY_ALREADY_EXISTS');
    if (this.historyHeldElsewhere())
      return this.translate.instant('MATERNITY.HISTORY_HELD_ELSEWHERE');
    return null;
  }

  onHistoryPatientPicked(p: PatientResponse | null): void {
    // Review of #1809: another patient in the dialog is another history being written (the patient
    // is part of what the form is open on): a save sent for the first one leaves this dialog alone.
    this.selectedPatient.set(p);
    this.historyForm.patientId = p?.id ?? '';
    // No history is looked up for what is in the dialog now: a look-up still on its way is dropped.
    this.late.dropRead('existingHistory');
    this.existingHistory.set(null);
    this.historyHeldElsewhere.set(false);
    if (p && !this.editingHistoryId()) {
      this.lookUpExistingHistory(p.id);
    }
  }

  /**
   * QA D826: finds the picked patient's current history; none (404) leaves the
   * create open. Only a record of this hospital can be updated here (the server
   * refuses an update of another facility's record), so a current history held
   * elsewhere gets the "held by another facility" notice instead of an edit
   * that would fail. After a 409 the server has proved a history exists, so a
   * lookup that finds nothing readable (404) means it is held elsewhere too.
   */
  private lookUpExistingHistory(patientId: string, afterConflict = false): void {
    const wanted = this.late.beginSharedRead('existingHistory');
    this.maternityService.currentForPatient(patientId).subscribe({
      next: (current) => {
        // A late answer is dropped: for a patient no longer picked, or from an earlier look-up of her.
        if (!wanted() || this.historyForm.patientId !== patientId || this.editingHistoryId())
          return;
        if (current && current.hospitalId === this.hospitalId) {
          this.existingHistory.set(current);
          if (afterConflict) {
            this.toast.error(this.translate.instant('MATERNITY.HISTORY_ALREADY_EXISTS'));
          }
        } else if (current || afterConflict) {
          this.markHistoryHeldElsewhere(afterConflict);
        }
      },
      error: (err: unknown) => {
        if (!wanted() || this.historyForm.patientId !== patientId || this.editingHistoryId())
          return;
        if (afterConflict && (err as { status?: number } | null)?.status === 404) {
          this.markHistoryHeldElsewhere(true);
        } else if (afterConflict) {
          this.toast.error(this.translate.instant('MATERNITY.HISTORY_SAVE_ERROR'));
        }
        /* before any save, no current history: the create stays available */
      },
    });
  }

  private markHistoryHeldElsewhere(announce: boolean): void {
    this.historyHeldElsewhere.set(true);
    if (announce) {
      this.toast.error(this.translate.instant('MATERNITY.HISTORY_HELD_ELSEWHERE'));
    }
  }

  /** QA D826: from the "already has a history" notice, edit that record instead. */
  openExistingHistory(): void {
    const current = this.existingHistory();
    if (current) {
      this.openEditHistory(current);
    }
  }

  submitHistory(): void {
    if (!this.hospitalId) return;
    if (this.late.refuses(this.historyScope)) return;
    // QA D826: a history held by another facility cannot be written here.
    if (!this.editingHistoryId() && this.historyHeldElsewhere()) return;
    const form = this.historyForm;
    if (!form.patientId || !form.recordedDate) {
      // QA D1358: name the blank fields, not a fixed list.
      const message =
        missingRequiredMessage(this.translate, [
          { labelKey: 'MATERNITY.PATIENT', value: form.patientId },
          { labelKey: 'MATERNITY.RECORDED', value: form.recordedDate },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED');
      const blank = [
        form.patientId ? null : HISTORY_PATIENT_ID,
        form.recordedDate ? null : HISTORY_RECORDED_ID,
      ].filter((id): id is string => id !== null);
      refuseFields(
        this.hostEl.nativeElement,
        blank,
        HISTORY_FIELD_IDS,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(message);
      return;
    }
    const problem = historyFormProblem(form);
    if (problem) {
      const message = this.translate.instant(problem);
      // QA D1306 (round 28): the field is marked, not only a toast.
      refuseFields(
        this.hostEl.nativeElement,
        [HISTORY_PROBLEM_FIELD[problem]],
        HISTORY_FIELD_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    refuseFields(this.hostEl.nativeElement, [], HISTORY_FIELD_IDS, '');
    form.hospitalId = this.hospitalId;
    form.recordedByStaffId = this.auth.getUserProfile()?.staffId ?? undefined;
    const settle = this.late.beginSave(this.historySaving, this.historyScope, () =>
      this.loadBoard(),
    );
    const editingId = this.editingHistoryId();
    const op = editingId
      ? this.maternityService.update(editingId, withServerDateTimes(form, ['recordedDate']))
      : this.maternityService.create(withServerDateTimes(form, ['recordedDate']));
    op.subscribe({
      next: () =>
        settle('saved', () => {
          this.toast.success(
            this.translate.instant(
              editingId ? 'MATERNITY.HISTORY_UPDATED' : 'MATERNITY.HISTORY_CREATED',
            ),
          );
          this.closeHistoryModal();
          this.loadBoard();
        }),
      error: (err: unknown) =>
        settle('failed', () => {
          if (!editingId && (err as { status?: number } | null)?.status === 409) {
            // QA D826: she already has a history (picked before the lookup
            // answered, written meanwhile, or held by another facility): the
            // lookup decides between "open it" and "held elsewhere", and says so.
            this.lookUpExistingHistory(form.patientId, true);
            return;
          }
          this.toast.error(
            labelledRefusalReason(err, this.translate, HISTORY_LABELS) ??
              this.translate.instant('MATERNITY.HISTORY_SAVE_ERROR'),
          );
        }),
    });
  }

  /* ── Referrals ── */

  setReferralMode(mode: ReferralListMode): void {
    this.referralMode.set(mode);
    this.referralPage.set(0);
    // Second review of #1809: the rows of the mode left are not shown under the mode chosen, whether
    // its read is on its way, fails, or is not asked for at all (no patient picked yet).
    this.clearReferrals();
    if (mode === 'patient' && !this.referralPatient()) return;
    this.loadReferrals();
  }

  onReferralPatientPicked(p: PatientResponse | null): void {
    this.referralPatient.set(p);
    this.referralPage.set(0);
    // Second review of #1809: never one patient's referrals under another: emptied before the read,
    // so a read that fails for the second leaves an empty table and no pages of the first.
    this.clearReferrals();
    if (p) this.loadReferrals();
  }

  /**
   * Review of #1809: what the list was read for is no longer chosen (another patient, another mode,
   * the patient cleared, none picked yet). The list is emptied AND the read still on its way for the
   * earlier choice is dropped: its answer put the previous patient's referrals back in the table.
   */
  private clearReferrals(): void {
    this.late.dropRead('referrals');
    this.referrals.set([]);
    this.referralTotalPages.set(0);
    this.referralsLoading.set(false);
  }

  referralPrev(): void {
    if (this.referralPage() > 0) {
      this.referralPage.update((p) => p - 1);
      this.loadReferrals();
    }
  }

  referralNext(): void {
    if (this.referralPage() + 1 < this.referralTotalPages()) {
      this.referralPage.update((p) => p + 1);
      this.loadReferrals();
    }
  }

  loadReferrals(): void {
    const mode = this.referralMode();
    const page = this.referralPage();
    let source;
    if (mode === 'hospital') {
      if (!this.hospitalId || !this.canListHospitalReferrals) return;
      source = this.referralService.byHospital(this.hospitalId, page);
    } else if (mode === 'awaiting') {
      if (!this.canListAwaiting) return;
      source = this.referralService.awaiting(page);
    } else if (mode === 'assigned') {
      const userId = this.auth.getUserProfile()?.id;
      if (!userId || !this.canListAssigned) return;
      source = this.referralService.assignedTo(userId, page);
    } else {
      const patient = this.referralPatient();
      if (!patient) {
        this.clearReferrals();
        return;
      }
      source = this.referralService.byPatient(patient.id, page);
    }
    this.referralsLoading.set(true);
    // The list of the mode, patient and page chosen last: an answer for an earlier choice is dropped.
    const current = this.late.beginSharedRead('referrals');
    source.subscribe({
      next: (result) => {
        if (!current()) return;
        // Review of #1945: the last row of the last page left the queue (acknowledged, cancelled): the
        // page asked for no longer exists. The last page that does is read instead of an empty one.
        const pages = result?.totalPages ?? 0;
        if (page > 0 && page >= pages && !(result?.content ?? []).length) {
          this.referralPage.set(Math.max(pages - 1, 0));
          this.loadReferrals();
          return;
        }
        this.referrals.set(result?.content ?? []);
        // Review of #1809: the detail left open is the same record: a list read again brings it up to date.
        this.viewedReferral.update(
          (shown) => (result?.content ?? []).find((referral) => referral.id === shown?.id) ?? shown,
        );
        this.referralTotalPages.set(result?.totalPages ?? 0);
        this.referralsLoading.set(false);
      },
      error: () => {
        if (!current()) return;
        this.toast.error(this.translate.instant('MATERNITY.REFERRALS_LOAD_ERROR'));
        this.referralsLoading.set(false);
      },
    });
  }

  loadSummary(): void {
    const current = this.late.beginSharedRead('summary');
    this.referralService.summary().subscribe({
      next: (summary) => {
        if (current()) this.summary.set(summary);
      },
      error: () => {
        if (current()) this.summary.set(null);
      },
    });
  }

  referralStatusClass(status: ObgynReferralStatus): string {
    switch (status) {
      case 'SUBMITTED':
        return 'status-badge status-submitted';
      case 'ACKNOWLEDGED':
        return 'status-badge status-acknowledged';
      case 'IN_PROGRESS':
        return 'status-badge status-in-progress';
      case 'COMPLETED':
        return 'status-badge status-completed';
      default:
        return 'status-badge status-cancelled';
    }
  }

  urgencyClass(urgency: ObgynReferralUrgency | undefined): string {
    switch (urgency) {
      case 'URGENT':
        return 'risk-badge risk-high';
      case 'PRIORITY':
        return 'risk-badge risk-moderate';
      default:
        return 'risk-badge risk-low';
    }
  }

  patientDisplay(referral: ObgynReferralResponse): string {
    const p = referral.patient;
    if (!p) return '—';
    return personName(p) || (p.mrn ?? p.id);
  }

  /** Mirrors the backend summary: SUBMITTED and ACKNOWLEDGED both count. */
  isOverdue(referral: ObgynReferralResponse): boolean {
    return (
      (referral.status === 'SUBMITTED' || referral.status === 'ACKNOWLEDGED') &&
      !!referral.slaDueAt &&
      serverInstant(referral.slaDueAt).getTime() < Date.now()
    );
  }

  /* ── Referral create ── */

  emptyReferralForm(): ObgynReferralCreateRequest {
    return {
      patientId: '',
      hospitalId: '',
      careContext: 'ANTENATAL',
      referralReason: '',
      clinicalIndication: '',
      urgency: 'ROUTINE',
      historySummary: '',
      ongoingMidwiferyCare: true,
      transferType: 'CONSULTATION',
      generateLetter: true,
    };
  }

  openCreateReferral(): void {
    this.referralForm = this.emptyReferralForm();
    this.referralFormPatient.set(null);
    this.showReferralModal.set(true);
    this.referralScope.opened();
  }

  closeReferralModal(): void {
    this.showReferralModal.set(false);
  }

  onReferralFormPatientPicked(p: PatientResponse | null): void {
    // Review of #1809: another patient in the dialog is another referral being written: a save sent
    // for the first one leaves this dialog alone.
    this.referralFormPatient.set(p);
    this.referralForm.patientId = p?.id ?? '';
  }

  submitReferral(): void {
    if (!this.hospitalId) return;
    const form = this.referralForm;
    if (!form.patientId || !form.referralReason.trim()) {
      // QA D1358: name the blank fields, not a fixed list.
      this.toast.error(
        missingRequiredMessage(this.translate, [
          { labelKey: 'MATERNITY.PATIENT', value: form.patientId },
          { labelKey: 'MATERNITY.REFERRAL_REASON', value: form.referralReason.trim() },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED'),
      );
      return;
    }
    // QA r127 A-02: every urgency is sent. A priority or urgent referral was refused here for want
    // of an attachment this form cannot take; the server no longer asks for one.
    form.hospitalId = this.hospitalId;
    form.referralReason = form.referralReason.trim();
    const settle = this.late.beginSave(this.referralSaving, this.referralScope, () =>
      this.rereadReferrals(),
    );
    this.referralService.create(form).subscribe({
      next: () =>
        settle('saved', () => {
          this.toast.success(this.translate.instant('MATERNITY.REFERRAL_CREATED'));
          this.closeReferralModal();
          this.rereadReferrals();
        }),
      error: (err: unknown) =>
        settle('failed', () => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('MATERNITY.REFERRAL_SAVE_ERROR'),
          );
        }),
    });
  }

  clearReferralFilters(): void {
    this.referralSearch.set('');
    this.referralStatus.set('');
    this.referralUrgency.set('');
    this.overdueOnly.set(false);
  }

  /* ── Referral detail + lifecycle ── */

  openReferral(referral: ObgynReferralResponse): void {
    this.viewedReferral.set(referral);
    this.messageDraft = '';
    this.loadMessages(referral.id);
    this.messageScope.opened();
    this.actionScope.opened();
  }

  closeReferral(): void {
    this.viewedReferral.set(null);
    // No thread is shown: the one still being read is dropped.
    this.late.dropRead('messages');
    this.messages.set([]);
    this.messagesLoading.set(false);
    this.referralAction.set(null);
  }

  private loadMessages(referralId: string): void {
    this.messagesLoading.set(true);
    // The thread of the referral opened last, never that of the one opened before it.
    const current = this.late.beginSharedRead('messages');
    this.referralService.messages(referralId).subscribe({
      next: (messages) => {
        if (!current()) return;
        this.messages.set(messages ?? []);
        this.messagesLoading.set(false);
      },
      error: () => {
        if (!current()) return;
        this.messages.set([]);
        this.messagesLoading.set(false);
      },
    });
  }

  sendMessage(): void {
    const referral = this.viewedReferral();
    const body = this.messageDraft.trim();
    if (!referral || !body) return;
    // A message sent on one referral is never added to the thread, nor empties the draft, of the
    // referral opened since.
    // Another referral opened since: nothing of it is touched; this one opened again later reads
    // its thread.
    const settle = this.late.beginSave(this.messageSending, this.messageScope, () => {
      if (this.viewedReferral()?.id === referral.id) this.loadMessages(referral.id);
    });
    this.referralService.postMessage(referral.id, body).subscribe({
      next: (message) =>
        settle('saved', () => {
          // Third review of #1809: the thread still being read was asked before the message was
          // sent: its answer replaced the thread and the message was gone, as if never sent. The
          // thread is then read again; otherwise the message joins what is shown.
          if (this.messagesLoading()) this.loadMessages(referral.id);
          else
            this.messages.update((list) =>
              // The thread read again since (the detail closed and opened) may hold it already.
              list.some((m) => m.id === message.id) ? list : [...list, message],
            );
          // Second review of #1809: the box stays open to the keyboard while its message is sent.
          // It is emptied only of the text that was sent, never of what was typed since.
          if (this.messageDraft.trim() === body) this.messageDraft = '';
        }),
      error: (err: unknown) =>
        settle('failed', () => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('MATERNITY.MESSAGE_SEND_ERROR'),
          );
        }),
    });
  }

  openReferralAction(action: 'acknowledge' | 'complete' | 'cancel'): void {
    // QA r127 A-09: the footer button pressed again while its form is open did nothing visible (and
    // emptied what was typed): the form is kept as it is and brought back into view.
    if (this.referralAction() !== action) {
      this.referralAction.set(action);
      this.referralActionText = '';
      this.referralActionUpdateCareTeam = false;
      this.actionScope.opened();
    }
    // QA D1144 sibling: the keyboard goes to the reason the action asks for.
    focusWhenRendered(this.hostEl.nativeElement, '#referral-action-text');
    // QA r127 A-09: the form opens in the scrolling body of the dialog; its Confirm button was below
    // the fold. The whole form is brought into view, button included.
    setTimeout(() => {
      (this.hostEl.nativeElement as HTMLElement)
        .querySelector<HTMLElement>('.action-form .modal-actions')
        ?.scrollIntoView?.({ block: 'nearest' });
    }, 0);
  }

  /** QA D1081: an OB/GYN referral is cancelled by the midwife who sent it. */
  canCancelThisReferral(r: ObgynReferralResponse): boolean {
    return this.canCancelReferral && isOrderCancellable(r.status) && this.authorship.isAuthor(r);
  }

  cancelReferralAction(): void {
    this.referralAction.set(null);
  }

  startReferral(): void {
    const referral = this.viewedReferral();
    if (!referral) return;
    if (this.late.refuses(this.actionScope)) return;
    const settle = this.late.beginSave(this.referralActionBusy, this.actionScope, () =>
      this.rereadReferrals(),
    );
    this.referralService.start(referral.id).subscribe({
      next: (updated) =>
        settle(
          'saved',
          () => this.afterReferralAction('MATERNITY.REFERRAL_STARTED'),
          () => this.referralChanged(updated),
        ),
      error: (err: unknown) => settle('failed', () => this.referralActionError(err)),
    });
  }

  submitReferralAction(): void {
    const referral = this.viewedReferral();
    const action = this.referralAction();
    const text = this.referralActionText.trim();
    if (!referral || !action || !text) return;
    if (this.late.refuses(this.actionScope)) return;
    const settle = this.late.beginSave(this.referralActionBusy, this.actionScope, () =>
      this.rereadReferrals(),
    );
    const op =
      action === 'acknowledge'
        ? this.referralService.acknowledge(referral.id, this.auth.getUserProfile()?.id ?? '', text)
        : action === 'complete'
          ? this.referralService.complete(referral.id, text, this.referralActionUpdateCareTeam)
          : this.referralService.cancel(referral.id, text);
    const successKey =
      action === 'acknowledge'
        ? 'MATERNITY.REFERRAL_ACKNOWLEDGED'
        : action === 'complete'
          ? 'MATERNITY.REFERRAL_COMPLETED'
          : 'MATERNITY.REFERRAL_CANCELLED';
    op.subscribe({
      next: (updated) =>
        settle(
          'saved',
          () => this.afterReferralAction(successKey),
          () => this.referralChanged(updated),
        ),
      error: (err: unknown) => settle('failed', () => this.referralActionError(err)),
    });
  }

  /** For the form the action was sent from: its result is said and it closes. */
  private afterReferralAction(successKey: string): void {
    this.toast.success(this.translate.instant(successKey));
    this.cancelReferralAction();
  }

  /**
   * Review of #1809, for the referral itself: its row, and the detail if it is still the one open,
   * show what the action made of it, whether the form of the action was dismissed meanwhile or not
   * (a referral already started was still offered to start).
   */
  private referralChanged(updated: ObgynReferralResponse): void {
    this.viewedReferral.update((shown) => (shown?.id === updated.id ? updated : shown));
    this.referrals.update((list) => list.map((r) => (r.id === updated.id ? updated : r)));
    // A read of the list asked before the action would put the row back as it was: asked again.
    // Review of #1945: the queue of referrals awaiting a doctor is read again after every change: an
    // acknowledged or cancelled referral has left it, and stayed listed until the page was refreshed.
    if (this.referralsLoading() || this.referralMode() === 'awaiting') this.loadReferrals();
    this.loadSummary();
  }

  private referralActionError(err?: unknown): void {
    // QA D930 class: a cancel refused to anyone but the referring midwife says so.
    this.toast.error(
      refusalReason(err) ?? this.translate.instant('MATERNITY.REFERRAL_ACTION_ERROR'),
    );
  }

  /** The referral list and its summary, read again after a change (or after one answered late). */
  private rereadReferrals(): void {
    this.loadSummary();
    this.loadReferrals();
  }
}
