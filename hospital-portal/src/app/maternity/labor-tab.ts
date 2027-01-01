import {
  ChangeDetectionStrategy,
  Component,
  computed,
  ElementRef,
  inject,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  LaborService,
  LaborEpisodeResponse,
  LaborEpisodeRequest,
  PartographEntryResponse,
  PartographEntryRequest,
  DeliveryRecordResponse,
  DeliveryRecordRequest,
  MembraneStatus,
  LiquorColour,
  MouldingDegree,
  DeliveryMode,
  InfantSex,
  PerinealTear,
  LaborTransferRequest,
  BabyOutcome,
} from '../services/labor.service';
import { AdmissionService, StayLeftInLabour } from '../services/admission.service';
import { HospitalService, HospitalDirectoryEntry } from '../services/hospital.service';
import { actionRoles } from '../core/action-permissions';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { PatientResponse, PatientService } from '../services/patient.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import {
  labelledRefusalReason,
  refusalReason,
  refusedFieldReasons,
} from '../shared/refusal-reason';
import { FieldLimit, firstOutOfRange, labelKeysOf, rangeMessage } from '../shared/field-limits';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { PluralKeyPipe } from '../shared/pipes/plural-key.pipe';
import { FocusOnRenderDirective } from '../shared/a11y/focus-on-render.directive';
import { InlineSubFormDirective } from '../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../shared/a11y/inline-discard-ask.component';
import { anyVitalEntered, bloodPressureReversed } from '../shared/vital-sign-limits';
import { PartographChartComponent } from './partograph-chart.component';
import { labourNeedsReview } from '../shared/work-ageing';

/**
 * Labor & Delivery tab (P1 #6): start a labor episode, chart WHO partograph
 * timepoints against the alert/action lines, file the delivery record.
 */
import { fromServerDateTime, localInputInstant, withServerDateTimes } from '../shared/date-utils';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { FieldRefusal, refuseFields } from '../shared/forms/invalid-fields';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { MaternityStayComponent } from './maternity-stay.component';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { BloodRequestLinkComponent } from '../shared/blood-request-link/blood-request-link.component';
import { personName } from '../shared/pipes/person-name.pipe';
import { RuleStatusComponent } from '../shared/rule-status/rule-status.component';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { alertChips, alertSeverityClass, alertsToRead } from './alert-display';
import { NEW_TARGET, StillCurrent, hasUrgentAlert, injectLateAnswers } from './late-answers';
import { injectUnreadableNumberCheck } from '../shared/forms/number-entry';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
/**
 * QA D808: the bounds PartographEntryRequestDTO puts on each number. The
 * server refused a dilation of 15 with a bare "≤ 10"; the form now refuses it
 * first and names the field.
 */
export const PARTOGRAPH_LIMITS: readonly FieldLimit[] = [
  { field: 'fetalHeartRateBpm', labelKey: 'LABOR.FHR', min: 0, max: 300 },
  { field: 'cervicalDilationCm', labelKey: 'LABOR.DILATION', min: 0, max: 10 },
  { field: 'descentFifths', labelKey: 'LABOR.DESCENT', min: 0, max: 5 },
  { field: 'contractionsPerTenMinutes', labelKey: 'LABOR.CONTRACTIONS_TEN', min: 0, max: 10 },
  { field: 'contractionDurationSeconds', labelKey: 'LABOR.CONTRACTION_SECONDS', min: 0, max: 600 },
  { field: 'oxytocinDropsPerMinute', labelKey: 'LABOR.OXYTOCIN_DROPS', min: 0, max: 120 },
  // QA D1424: VitalSignLimits, as on every other vitals form.
  { field: 'pulseBpm', labelKey: 'LABOR.PULSE', min: 20, max: 300 },
  { field: 'systolicBpMmHg', labelKey: 'LABOR.SYSTOLIC', min: 40, max: 300 },
  { field: 'diastolicBpMmHg', labelKey: 'LABOR.DIASTOLIC', min: 20, max: 200 },
  { field: 'temperatureCelsius', labelKey: 'LABOR.TEMPERATURE', min: 25, max: 44 },
  { field: 'urineOutputMl', labelKey: 'LABOR.URINE_ML', min: 0 },
];

/** QA D808: the bounds DeliveryRecordRequestDTO puts on each number (APGAR 15 was sent). */
export const DELIVERY_LIMITS: readonly FieldLimit[] = [
  { field: 'numberOfInfants', labelKey: 'LABOR.NUMBER_OF_INFANTS', min: 1, max: 5 },
  { field: 'birthWeightGrams', labelKey: 'LABOR.BIRTH_WEIGHT', min: 200, max: 9000 },
  { field: 'apgarOneMinute', labelKey: 'LABOR.APGAR_ONE', min: 0, max: 10 },
  { field: 'apgarFiveMinute', labelKey: 'LABOR.APGAR_FIVE', min: 0, max: 10 },
  { field: 'estimatedBloodLossMl', labelKey: 'LABOR.BLOOD_LOSS', min: 0, max: 5000 },
];

/** QA D809: the bounds LaborEpisodeRequestDTO puts on the admission's numbers. */
export const EPISODE_LIMITS: readonly FieldLimit[] = [
  { field: 'gestationalAgeWeeks', labelKey: 'MATERNITY.GESTATIONAL_AGE', min: 20, max: 45 },
  // A woman admitted in labour is pregnant: G >= 1.
  { field: 'gravida', labelKey: 'MATERNITY.GRAVIDA', min: 1 },
  { field: 'para', labelKey: 'MATERNITY.PARA', min: 0 },
];

const PARTOGRAPH_LABELS: Record<string, string> = {
  ...labelKeysOf(PARTOGRAPH_LIMITS),
  observationTime: 'LABOR.TIME',
};
const DELIVERY_LABELS: Record<string, string> = {
  ...labelKeysOf(DELIVERY_LIMITS),
  birthDateTime: 'LABOR.BIRTH_TIME',
  placentaDeliveredAt: 'LABOR.PLACENTA_TIME',
  recentDeliveryOverrideReason: 'LABOR.RECENT_DELIVERY_OVERRIDE',
  bornBeforeArrivalReason: 'LABOR.BORN_BEFORE_ARRIVAL_REASON',
};
const EPISODE_LABELS: Record<string, string> = {
  ...labelKeysOf(EPISODE_LIMITS),
  laborOnsetAt: 'LABOR.ONSET_TIME',
  recentDeliveryOverrideReason: 'LABOR.RECENT_DELIVERY_OVERRIDE',
};

/** QA D1306 (round 28): the template id of each field a form's check may refuse. */
const EPISODE_FIELD_IDS: Readonly<Record<string, string>> = {
  gestationalAgeWeeks: 'labor-ga',
  gravida: 'labor-gravida',
  para: 'labor-para',
  laborOnsetAt: 'labor-onset',
  recentDeliveryOverrideReason: 'labor-override',
};
const PARTOGRAPH_FIELD_IDS: Readonly<Record<string, string>> = {
  fetalHeartRateBpm: 'pe-fhr',
  cervicalDilationCm: 'pe-dilation',
  descentFifths: 'pe-descent',
  contractionsPerTenMinutes: 'pe-contractions',
  contractionDurationSeconds: 'pe-duration',
  oxytocinDropsPerMinute: 'pe-oxytocin',
  pulseBpm: 'pe-pulse',
  systolicBpMmHg: 'pe-sys',
  diastolicBpMmHg: 'pe-dia',
  temperatureCelsius: 'pe-temp',
  urineOutputMl: 'pe-urine',
};
/** QA D1446: the template id of each field the server may name under a partograph refusal. */
const PARTOGRAPH_SERVER_FIELD_IDS: Readonly<Record<string, string>> = {
  ...PARTOGRAPH_FIELD_IDS,
  observationTime: 'pe-time',
};
const DELIVERY_MODE_ID = 'dl-mode';
const DELIVERY_BIRTH_TIME_ID = 'dl-time';
const DELIVERY_PLACENTA_TIME_ID = 'dl-placenta-time';
const DELIVERY_FIELD_IDS: Readonly<Record<string, string>> = {
  numberOfInfants: 'dl-infants',
  // QA D1714: a refusal of the babies' outcomes marks the first baby's outcome.
  babies: 'dl-baby-1',
  liveBirth: 'dl-baby-1',
  birthWeightGrams: 'dl-weight',
  apgarOneMinute: 'dl-apgar1',
  apgarFiveMinute: 'dl-apgar5',
  estimatedBloodLossMl: 'dl-ebl',
  recentDeliveryOverrideReason: 'dl-override',
  bornBeforeArrivalReason: 'dl-bba-reason',
  bornBeforeArrival: 'dl-bba',
};

/**
 * QA D1339 (D1272 / D1256 class, round 29): the server refuses a labour, or a
 * birth, within this many days of another recorded birth unless an override
 * reason is given (`LaborServiceImpl.MIN_DAYS_BETWEEN_DELIVERIES`; the hint
 * says "20 weeks"). The override field is then required, starred and marked.
 */
const RECENT_DELIVERY_DAYS = 140;
const DAY_MS = 24 * 60 * 60 * 1000;
const EPISODE_IDS = Object.values(EPISODE_FIELD_IDS);
/** The template id of each field the server may name under a delivery refusal's `fieldErrors`. */
const DELIVERY_SERVER_FIELD_IDS: Readonly<Record<string, string>> = {
  ...DELIVERY_FIELD_IDS,
  deliveryMode: DELIVERY_MODE_ID,
  birthDateTime: DELIVERY_BIRTH_TIME_ID,
  placentaDeliveredAt: DELIVERY_PLACENTA_TIME_ID,
};
const PARTOGRAPH_IDS = Object.values(PARTOGRAPH_SERVER_FIELD_IDS);

/**
 * Labour transfer (provisional rule, 2026-11-12, pending clinical approval):
 * the template id of each field the transfer and arrival dialogs, and the
 * server's refusals of them, may mark.
 */
const TRANSFER_FIELD_IDS: Readonly<Record<string, string>> = {
  destinationHospitalId: 'lt-destination',
  reason: 'lt-reason',
};
const TRANSFER_IDS = Object.values(TRANSFER_FIELD_IDS);
const TRANSFER_LABELS: Record<string, string> = {
  destinationHospitalId: 'LABOR.TRANSFER.DESTINATION',
  reason: 'LABOR.TRANSFER.REASON',
};
const ARRIVAL_FIELD_IDS: Readonly<Record<string, string>> = { reason: 'la-reason' };
const ARRIVAL_IDS = Object.values(ARRIVAL_FIELD_IDS);
const ARRIVAL_LABELS: Record<string, string> = { reason: 'LABOR.TRANSFER.REASON' };
/** LaborTransferRequestDTO's bound on the reason. */
export const TRANSFER_REASON_MAX = 2000;
const DELIVERY_IDS = [
  DELIVERY_BIRTH_TIME_ID,
  DELIVERY_MODE_ID,
  ...Object.values(DELIVERY_FIELD_IDS),
  DELIVERY_PLACENTA_TIME_ID,
];

@Component({
  selector: 'app-labor-tab',
  standalone: true,
  imports: [
    NumberEntryDirective,
    DateTimeFieldComponent,
    RuleStatusComponent,
    DateTimePipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    MeasurePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    PatientPickerComponent,
    PartographChartComponent,
    RouterLink,
    MaternityStayComponent,
    PatientSafetyHeaderComponent,
    BloodRequestLinkComponent,
    PluralKeyPipe,
    FocusOnRenderDirective,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
  ],
  templateUrl: './labor-tab.html',
  styleUrl: './maternity.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LaborTabComponent {
  /** QA R105-05: chips by kind, then every alert's sentence as text. */
  protected readonly alertChips = alertChips;
  protected readonly alertSeverityClass = alertSeverityClass;
  protected readonly alertsToRead = alertsToRead;

  wardLabourNeedsReview(episode: LaborEpisodeResponse): boolean {
    if (episode.entryCount === 0) return labourNeedsReview(episode.admittedAt, []);
    return (
      !!episode.latestObservationAt &&
      labourNeedsReview(episode.admittedAt, [episode.latestObservationAt])
    );
  }

  activeLabourNeedsReview(episode: LaborEpisodeResponse): boolean {
    const entries = this.entries();
    if (episode.entryCount === 0) return labourNeedsReview(episode.admittedAt, []);
    if (
      entries.length !== episode.entryCount ||
      entries.some((entry) => entry.episodeId !== episode.id)
    )
      return false;
    return labourNeedsReview(
      episode.admittedAt,
      entries.map((entry) => entry.observationTime),
    );
  }
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly laborService = inject(LaborService);
  private readonly admissionService = inject(AdmissionService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly roleContext = inject(RoleContextService);
  /**
   * r96: a platform administrator holding no role at the hospital reads the labour record; the
   * partograph, the delivery and the transfer are written by a role held there (the server decides).
   */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly hospitalService = inject(HospitalService);
  private readonly patientService = inject(PatientService);

  patient = signal<PatientResponse | null>(null);

  /**
   * QA D3868: the women in labour at this hospital. The tab opened empty, so the midwife had to know an exact
   * identifier to reach a woman delivering on a labour bed. 'idle' when no hospital is in scope (a super-admin in
   * global view): the list is one hospital's.
   */
  readonly ward = signal<LaborEpisodeResponse[]>([]);
  readonly wardState = signal<'idle' | 'loading' | 'loaded' | 'failed'>('idle');
  /** The woman whose record is being opened from the list. */
  readonly openingWardPatientId = signal<string | null>(null);

  /**
   * Review of #1802: an answer that comes after another record was opened, or after the tab was left,
   * writes and names nothing here (see {@link LateAnswers}).
   */
  private readonly late = injectLateAnswers({
    // Review of #1809: a save of this labour that ended in a tab since left is read here again.
    key: () => (this.patient() ? `labor:${this.patient()!.id}` : null),
    // Second review of #1809: with no record open the tab shows the ward list, which every labour
    // saved changes (a labour started joins it, a birth or a transfer leaves it).
    concerns: (key) => !this.patient() && key.startsWith('labor:'),
    reread: () => {
      const patient = this.patient();
      if (patient) this.rereadIfShown(patient.id);
      else this.loadWard();
    },
  });
  /**
   * One per form: what it is open on, and what its fields hold (fourth review of #1809). All are of
   * the patient on screen, and all but one create something and are emptied when they open.
   */
  private readonly startScope = this.late.form(
    () => (this.startFormOpen() ? NEW_TARGET : null),
    () => this.startForm,
  );
  /**
   * The entry form keeps what was typed when it closes: opened again while its save is on its way it
   * holds the entry being saved. Like every creation its save always empties and closes it.
   */
  private readonly entryScope = this.late.form(
    () => (this.entryFormOpen() ? `${NEW_TARGET}:entry:${this.activeEpisode()?.id ?? ''}` : null),
    () => this.entryForm,
  );
  private readonly deliveryScope = this.late.form(
    () => (this.deliveryFormOpen() ? NEW_TARGET : null),
    () => [this.deliveryForm, this.babyOutcomes],
  );
  private readonly transferScope = this.late.form(
    () => (this.transferOpen() ? NEW_TARGET : null),
    () => this.transferForm,
  );
  private readonly arrivalScope = this.late.form(
    () => (this.arrivalOpen() ? NEW_TARGET : null),
    () => this.arrivalReason,
  );

  /** Optional: the tab is also built where no router is (its own specs). */
  private readonly route = inject(ActivatedRoute, { optional: true });
  private readonly router = inject(Router, { optional: true });

  constructor() {
    // Opening the tab also re-asks for the write capabilities after a failed load.
    this.capabilities.refresh();
    this.loadWard();
    this.openFromLink();
  }

  /**
   * The labour board links to a woman's labour (`/maternity?tab=labor&patientId=…`): she is opened
   * as if picked from the list, by the same lookup and the same refusals. The link is used once:
   * it leaves the address, so coming back to the tab shows the list and not her record again.
   */
  private openFromLink(): void {
    const patientId = this.route?.snapshot.queryParamMap.get('patientId');
    if (!patientId) return;
    void this.router?.navigate([], {
      relativeTo: this.route,
      queryParams: { tab: null, patientId: null },
      queryParamsHandling: 'merge',
      replaceUrl: true,
    });
    if (/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(patientId)) {
      this.openFromWard({ patientId });
    }
  }

  loadWard(): void {
    this.capabilities.refresh();
    if (!this.roleContext.hasHospitalScope()) {
      this.wardState.set('idle');
      return;
    }
    this.wardState.set('loading');
    const current = this.late.beginSharedRead('ward');
    this.laborService.activeEpisodes().subscribe({
      next: (rows) => {
        if (!current()) return;
        this.ward.set(rows);
        this.wardState.set('loaded');
      },
      error: () => {
        if (current()) this.wardState.set('failed');
      },
    });
  }

  /**
   * Opens a woman of the list as if she had been picked: her record first, for the safety header.
   *
   * Review of #1802: the lookup belongs to the moment it was asked. When another patient is picked before
   * it answers, its answer is dropped: it used to switch the screen back to the woman of the list and
   * empty what had been typed for the patient picked since.
   */
  openFromWard(row: Pick<LaborEpisodeResponse, 'patientId'>): void {
    if (this.openingWardPatientId()) return;
    this.openingWardPatientId.set(row.patientId);
    const current = this.late.beginRead('open');
    this.patientService.getById(row.patientId).subscribe({
      next: (patient) => {
        if (!current()) return;
        this.openingWardPatientId.set(null);
        this.onPatientChange(patient);
      },
      error: (err) => {
        if (!current()) return;
        this.openingWardPatientId.set(null);
        this.toast.error(refusalReason(err) ?? this.translate.instant('LABOR.WARD_OPEN_FAILED'));
      },
    });
  }
  episodes = signal<LaborEpisodeResponse[]>([]);
  episodesLoading = signal(false);
  entries = signal<PartographEntryResponse[]>([]);
  private readonly entriesReadFailed = signal(false);
  readonly recentLiquor = computed(() => {
    const episodeId = this.activeEpisode()?.id;
    if (!episodeId || this.entriesReadFailed()) return undefined;
    return this.entries()
      .filter((e) => e.episodeId === episodeId && !!e.liquorColour)
      .sort((a, b) => b.observationTime.localeCompare(a.observationTime))[0]?.liquorColour;
  });
  delivery = signal<DeliveryRecordResponse | null>(null);
  saving = signal(false);

  /** QA D2594: the patient's name on the stay card. */
  readonly patientDisplayName = computed(() => {
    return personName(this.patient());
  });

  /** Newest ACTIVE episode, if any. */
  readonly activeEpisode = computed(
    () => this.episodes().find((episode) => episode.status === 'ACTIVE') ?? null,
  );
  /** Newest episode of any status — drives the delivered-summary view. */
  readonly latestEpisode = computed(() => this.episodes()[0] ?? null);
  /**
   * QA D1631: the active labour is another hospital's (a shared patient). It
   * is shown read only, named, with no record button: the server refuses
   * every write on it, and a second labour while it is open.
   */
  readonly activeEpisodeForeign = computed(() => {
    const episode = this.activeEpisode();
    return !!episode && this.isForeign(episode);
  });

  /**
   * QA D1631, the shared-patient read-only idiom (#1103): a record another
   * hospital owns is read only here. Judged against the hospital the requests
   * are pinned to; in global view (no scope) nothing is "elsewhere".
   */
  isForeign(record: { hospitalId?: string | null }): boolean {
    const scope = this.roleContext.effectiveHospitalIdForRequest();
    return !!record.hospitalId && !!scope && record.hospitalId !== scope;
  }

  /* ── Labour transfer (provisional rule, 2026-11-12) ───────── */

  /**
   * "Transférer": the active labour is this hospital's, and the caller may
   * admit a labour (a doctor; a midwife, #1102). The server also requires the
   * role at this hospital.
   */
  readonly canTransfer = computed(
    () =>
      !!this.activeEpisode() &&
      !this.activeEpisodeForeign() &&
      this.capabilities.canWrite('clinicalWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('laborTransfer')),
  );
  /** "Arrivée sans transmission": the active labour is another hospital's, shown read only here. */
  readonly canRecordArrival = computed(
    () =>
      this.activeEpisodeForeign() &&
      this.capabilities.canWrite('clinicalWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('laborArrivalWithoutHandover')),
  );
  /** The episode the active one continues (a transfer or an arrival), when this hospital may read it. */
  readonly previousEpisode = computed(() => {
    const from = this.activeEpisode()?.transferredFromEpisodeId;
    return from ? (this.episodes().find((episode) => episode.id === from) ?? null) : null;
  });
  /** The partograph of the episode the active one continues: read only. */
  previousEntries = signal<PartographEntryResponse[]>([]);
  /** The newest episode when it closed by a transfer or an arrival elsewhere, and none is active. */
  readonly closedByTransfer = computed(() => {
    const latest = this.latestEpisode();
    return !this.activeEpisode() &&
      latest &&
      (latest.status === 'TRANSFERRED_OUT' || latest.status === 'LEFT_WITHOUT_HANDOVER')
      ? latest
      : null;
  });

  /**
   * Re-test of QA R117-I-01 (F2): this hospital's stay is still open although she left in labour for another
   * hospital. The sentence that said so stood under {@link closedByTransfer}, which is empty while ANY episode is
   * active, the receiving hospital's included: so for as long as the labour went on there, nothing here said that
   * the stay and its bed were still to be closed. Read from the server, which knows whether a stay is open:
   * `undefined` while it is not known (not read yet, or the read failed), `null` when there is none.
   */
  readonly stayLeftOpen = signal<StayLeftInLabour | null | undefined>(undefined);

  /**
   * Review of #1800: true while `patientId` is the patient on screen. A save or a read that ends after the
   * clinician opened another patient writes nothing here: not that patient's episodes or partograph under this
   * one's name, and no form of this one's closed or emptied.
   */
  private isShown(patientId: string): boolean {
    return this.patient()?.id === patientId;
  }

  /**
   * After the sentence of a save answered late: the same patient opened again while her save was on its
   * way is read again, since what was read at her opening may predate the save.
   */
  private rereadIfShown(patientId: string): void {
    // Second review of #1809: back on the ward list before the answer came. The list was read as it
    // was before the save (a labour just started was missing from it): it is read again.
    if (!this.patient()) {
      this.loadWard();
      return;
    }
    if (!this.isShown(patientId)) return;
    this.loadEpisodes(patientId);
    this.loadStayLeftOpen(patientId);
  }

  /**
   * Review of #1802: what a record leaves behind when another is opened. A draft typed for one patient is
   * never offered, or sent, for the next: every form is closed and emptied, and a save still on its way no
   * longer holds the buttons.
   */
  private resetDrafts(): void {
    this.late.recordChanged();
    this.startFormOpen.set(false);
    this.startForm = {};
    this.entryFormOpen.set(false);
    this.entryForm = {};
    this.deliveryFormOpen.set(false);
    this.deliveryForm = { numberOfInfants: 1 };
    this.babyOutcomes = ['LIVE'];
    this.transferOpen.set(false);
    this.transferForm = {};
    this.arrivalOpen.set(false);
    this.arrivalReason = '';
  }

  /**
   * Read when the patient opens and after every write that moves her labour between hospitals or opens one here
   * (a transfer, an arrival without handover, a labour started): she may have left, or come back.
   */
  private loadStayLeftOpen(patientId: string, afterTransfer = false): void {
    // Review of #1800: a save that finishes after the clinician moved to another patient asks nothing. Asking
    // would take the counter from the read made for the patient now on screen, whose answer would then be
    // dropped as an old one: her notice would be missing.
    if (!this.isShown(patientId)) return;
    const current = this.late.beginRead('stayLeft');
    this.admissionService.leftInLabour(patientId).subscribe({
      next: (rows) => {
        if (!current()) return;
        const left = rows?.[0] ?? null;
        this.stayLeftOpen.set(left);
        // The transfer's own answer: the stay she leaves behind is said at once, not found later.
        if (left && afterTransfer) {
          this.toast.info(this.translate.instant('LABOR.TRANSFER.STAY_OPEN_TOAST'));
        }
      },
      error: () => {
        if (!current()) return;
        this.stayLeftOpen.set(undefined);
      },
    });
  }

  transferOpen = signal(false);
  transferForm: Partial<LaborTransferRequest> = {};
  destinations = signal<HospitalDirectoryEntry[]>([]);
  arrivalOpen = signal(false);
  arrivalReason = '';
  readonly transferReasonMax = TRANSFER_REASON_MAX;

  /* ── Forms ─────────────────────────────────────────────── */
  startFormOpen = signal(false);
  startForm: LaborEpisodeRequest = {};
  entryFormOpen = signal(false);
  entryForm: PartographEntryRequest = {};
  deliveryFormOpen = signal(false);
  deliveryForm: Partial<DeliveryRecordRequest> = { numberOfInfants: 1 };
  /** QA D1714: one outcome per baby, LIVE or STILLBORN, so mixed twins can be recorded. */
  babyOutcomes: BabyOutcome[] = ['LIVE'];
  readonly babyOutcomeChoices: readonly BabyOutcome[] = ['LIVE', 'STILLBORN'];

  readonly membraneStatuses: MembraneStatus[] = [
    'INTACT',
    'SPONTANEOUS_RUPTURE',
    'ARTIFICIAL_RUPTURE',
  ];
  readonly liquorColours: LiquorColour[] = [
    'MEMBRANES_INTACT',
    'CLEAR',
    'MECONIUM_STAINED',
    'BLOOD_STAINED',
    'ABSENT',
  ];
  readonly mouldingDegrees: MouldingDegree[] = ['NONE', 'PLUS_ONE', 'PLUS_TWO', 'PLUS_THREE'];
  readonly deliveryModes: DeliveryMode[] = [
    'SPONTANEOUS_VAGINAL',
    'VACUUM_EXTRACTION',
    'FORCEPS',
    'CAESAREAN_ELECTIVE',
    'CAESAREAN_EMERGENCY',
    'ASSISTED_BREECH',
  ];
  readonly infantSexes: InfantSex[] = ['MALE', 'FEMALE', 'UNDETERMINED'];
  readonly perinealTears: PerinealTear[] = [
    'NONE',
    'FIRST_DEGREE',
    'SECOND_DEGREE',
    'THIRD_DEGREE',
    'FOURTH_DEGREE',
    'EPISIOTOMY',
  ];

  onPatientChange(patient: PatientResponse | null): void {
    this.patient.set(patient);
    this.episodes.set([]);
    this.entries.set([]);
    this.entriesReadFailed.set(false);
    this.previousEntries.set([]);
    this.delivery.set(null);
    this.resetDrafts();
    this.stayLeftOpen.set(undefined);
    // Another patient, or none: an answer still on its way is for nobody (resetDrafts said so), the
    // lookup of a woman of the list included.
    this.openingWardPatientId.set(null);
    this.recordReadFailed.set(false);
    this.episodesLoading.set(false);
    if (patient) {
      this.loadEpisodes(patient.id);
      this.loadStayLeftOpen(patient.id);
    } else {
      // Back to the list: it may have changed while a record was open.
      this.loadWard();
    }
  }

  /**
   * Debt of #1802: a read of the record that failed. What is on screen is then what an EARLIER read
   * showed (a partograph without the entry just saved, a delivery not yet shown): it is said, with a way
   * to read again, instead of being left to pass for the current record.
   */
  readonly recordReadFailed = signal(false);

  /** Reads the open record again, after a read of it failed. */
  rereadRecord(): void {
    const patient = this.patient();
    if (patient) this.loadEpisodes(patient.id);
  }

  private loadEpisodes(patientId: string): void {
    const current = this.late.beginRead('record');
    this.recordReadFailed.set(false);
    this.episodesLoading.set(true);
    this.laborService.episodes(patientId).subscribe({
      next: (episodes) => {
        if (!current()) return;
        this.episodes.set(episodes);
        this.episodesLoading.set(false);
        const latest = episodes.find((episode) => episode.status === 'ACTIVE') ?? episodes[0];
        if (latest) {
          this.loadEntries(current, patientId, latest.id);
          if (latest.deliveryRecorded) {
            this.loadDelivery(current, patientId, latest.id);
          }
        }
        this.loadPreviousEntries(current, patientId, latest?.transferredFromEpisodeId ?? null);
      },
      error: () => {
        if (!current()) return;
        this.recordReadFailed.set(true);
        this.toast.error(this.translate.instant('LABOR.LOAD_ERROR'));
        this.episodesLoading.set(false);
      },
    });
  }

  private loadEntries(current: StillCurrent, patientId: string, episodeId: string): void {
    this.laborService.entries(patientId, episodeId).subscribe({
      next: (entries) => {
        if (!current()) return;
        this.entries.set(entries);
        this.entriesReadFailed.set(false);
      },
      error: () => {
        if (!current()) return;
        // Keep the earlier partograph with its warning, but omit its colour from the header.
        this.entriesReadFailed.set(true);
        this.recordReadFailed.set(true);
        this.toast.error(this.translate.instant('LABOR.LOAD_ERROR'));
      },
    });
  }

  /**
   * Labour transfer: the partograph charted before the transfer, at the other
   * hospital, read only. Not readable here (the sharing rule) leaves it empty.
   */
  private loadPreviousEntries(
    current: StillCurrent,
    patientId: string,
    episodeId: string | null,
  ): void {
    this.previousEntries.set([]);
    if (!episodeId) return;
    this.laborService.entries(patientId, episodeId).subscribe({
      next: (entries) => {
        if (current()) this.previousEntries.set(entries);
      },
      error: () => {
        if (current()) this.previousEntries.set([]);
      },
    });
  }

  private loadDelivery(current: StillCurrent, patientId: string, episodeId: string): void {
    this.laborService.delivery(patientId, episodeId).subscribe({
      next: (delivery) => {
        if (current()) this.delivery.set(delivery);
      },
      error: () => {
        if (!current()) return;
        this.delivery.set(null);
        this.recordReadFailed.set(true);
      },
    });
  }

  /* ── Start episode ─────────────────────────────────────── */

  openStartForm(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.startForm = {};
    this.startFormOpen.set(true);
    this.startScope.opened();
  }

  cancelStart(): void {
    this.startFormOpen.set(false);
  }

  submitStart(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    const patient = this.patient();
    // QA D295: an episode needs its onset time; the button is disabled without it.
    if (!patient || !this.startForm.laborOnsetAt) return;
    const outOfRange = firstOutOfRange(this.startForm, EPISODE_LIMITS);
    if (outOfRange) {
      const message = rangeMessage(outOfRange, this.translate);
      // QA D1306 (round 28): the field is marked, not only a toast.
      refuseFields(
        this.host.nativeElement,
        [EPISODE_FIELD_IDS[outOfRange.field]],
        EPISODE_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    // QA D809: G1 P3 was saved. P counts births, each of which ended a pregnancy counted in G.
    const { gravida, para } = this.startForm;
    if (
      gravida !== undefined &&
      gravida !== null &&
      para !== undefined &&
      para !== null &&
      para > gravida
    ) {
      const message = this.translate.instant('MATERNITY.PARA_ABOVE_GRAVIDA');
      refuseFields(this.host.nativeElement, [EPISODE_FIELD_IDS['para']], EPISODE_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], EPISODE_IDS, '');
    const settle = this.late.beginSave(this.saving, this.startScope, () =>
      this.rereadIfShown(patient.id),
    );
    this.laborService
      .startEpisode(
        patient.id,
        withServerDateTimes(this.startForm, ['laborOnsetAt', 'admittedAt', 'membraneRuptureAt']),
      )
      .subscribe({
        next: () =>
          settle('saved', () => {
            this.toast.success(this.translate.instant('LABOR.EPISODE_STARTED'));
            this.cancelStart();
            this.loadEpisodes(patient.id);
            // Review of #1800: a labour started here means she is here; an earlier departure no longer stands.
            this.loadStayLeftOpen(patient.id);
          }),
        error: (err: unknown) =>
          settle('failed', () => {
            // QA D1339: the fields the refusal names are marked, each with its reason.
            this.markServerRefusals(err, EPISODE_FIELD_IDS, EPISODE_IDS);
            // QA D214: the server's reason (e.g. a recent delivery needs an
            // override) is shown, not hidden behind a generic failure; QA D746:
            // a field reason (an admission in the future) included.
            this.toast.error(
              labelledRefusalReason(err, this.translate, EPISODE_LABELS) ??
                this.translate.instant('LABOR.EPISODE_START_ERROR'),
            );
          }),
      });
  }

  /* ── Partograph entries ────────────────────────────────── */

  /** "Nouvelle entrée": the partograph entry form. */
  openEntryForm(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.entryFormOpen.set(true);
    this.entryScope.opened();
  }

  /** Closes the entry form and keeps what was typed, as Escape always did. */
  closeEntryForm(): void {
    this.entryFormOpen.set(false);
  }

  submitEntry(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    const patient = this.patient();
    const episode = this.activeEpisode();
    if (!patient || !episode) return;
    // An unreadable number (« 1e », « 140 bpm ») reads as missing: refused here, never
    // sent as an entry without that observation (number-entry.ts).
    const entryNumbers = Array.from(
      this.host.nativeElement.querySelectorAll<HTMLInputElement>('input[type="number"][id^="pe-"]'),
    ).map((el) => el.id);
    if (this.refuseUnreadableNumbers(entryNumbers)) return;
    const form = this.entryForm;
    const hasObservation = [
      form.fetalHeartRateBpm,
      form.liquorColour,
      form.mouldingDegree,
      form.cervicalDilationCm,
      form.descentFifths,
      form.contractionsPerTenMinutes,
      form.pulseBpm,
      form.systolicBpMmHg,
      form.temperatureCelsius,
      form.oxytocinDropsPerMinute,
      form.drugsGiven,
      form.notes,
    ].some((value) => value !== undefined && value !== null && value !== ('' as unknown));
    if (!hasObservation) {
      const message = this.translate.instant('LABOR.ENTRY_REQUIRED');
      // At least one observation: the first one (the fetal heart rate) is marked.
      refuseFields(
        this.host.nativeElement,
        [PARTOGRAPH_FIELD_IDS['fetalHeartRateBpm']],
        PARTOGRAPH_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    const outOfRange = firstOutOfRange(form, PARTOGRAPH_LIMITS);
    if (outOfRange) {
      const message = rangeMessage(outOfRange, this.translate);
      // QA D1306 (round 28): the field is marked, not only a toast.
      refuseFields(
        this.host.nativeElement,
        [PARTOGRAPH_FIELD_IDS[outOfRange.field]],
        PARTOGRAPH_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    if (bloodPressureReversed(form.systolicBpMmHg, form.diastolicBpMmHg)) {
      // QA D1424: 70/120 is a swapped entry; it never reaches the hypertension alert.
      const message = this.translate.instant('VITAL_LIMITS.BP_ORDER');
      refuseFields(
        this.host.nativeElement,
        [PARTOGRAPH_FIELD_IDS['diastolicBpMmHg']],
        PARTOGRAPH_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], PARTOGRAPH_IDS, '');
    const settle = this.late.beginSave(this.saving, this.entryScope, () =>
      this.rereadIfShown(patient.id),
    );
    this.laborService
      .addEntry(patient.id, episode.id, withServerDateTimes(form, ['observationTime']))
      .subscribe({
        next: (entry) =>
          settle(hasUrgentAlert(entry.alerts) ? 'action-needed' : 'saved', () => {
            this.toast.success(this.translate.instant('LABOR.ENTRY_SAVED'));
            for (const alert of entry.alerts ?? []) {
              if (alert.severity === 'URGENT') {
                this.toast.error(alert.message);
              } else if (alert.severity === 'CAUTION') {
                this.toast.info(alert.message);
              }
            }
            // Fourth review of #1809: as it always was, the form dismissed meanwhile or not: left in
            // the form, « Nouvelle entrée » offered the saved values again, to be saved a second time.
            this.entryForm = {};
            this.closeEntryForm();
            this.loadEpisodes(patient.id);
          }),
        error: (err: unknown) =>
          settle('failed', () => {
            // QA D1446: the fields the refusal names are marked, as on the delivery form.
            this.markServerRefusals(err, PARTOGRAPH_SERVER_FIELD_IDS, PARTOGRAPH_IDS);
            this.toast.error(
              labelledRefusalReason(err, this.translate, PARTOGRAPH_LABELS) ??
                this.translate.instant('LABOR.ENTRY_SAVE_ERROR'),
            );
          }),
      });
  }

  /* ── Recent-delivery override (QA D1339) ─────────────────── */

  /**
   * Whether another of this patient's labours ended in a birth within
   * {@link RECENT_DELIVERY_DAYS} days before `at`. Read from the labour's
   * admission, which precedes its birth: an admission inside the window puts
   * the birth inside it too, so the field is never required when the server
   * would not ask for it (a birth just inside the window after an admission
   * just outside it is refused by the server and marked from its fieldErrors).
   */
  private recentDeliveryBefore(at: Date, excludeEpisodeId: string | null): boolean {
    const from = at.getTime() - RECENT_DELIVERY_DAYS * DAY_MS;
    return this.episodes().some((episode) => {
      if (!episode.deliveryRecorded || episode.id === excludeEpisodeId) return false;
      const admitted = fromServerDateTime(episode.admittedAt)?.getTime();
      return admitted !== undefined && admitted >= from && admitted <= at.getTime();
    });
  }

  /** The start form's override reason is required: a birth was recorded recently. */
  startOverrideRequired(): boolean {
    return this.recentDeliveryBefore(new Date(), null);
  }

  /**
   * QA r46 (provisional, pending clinical sign-off): the active episode continues a labour from
   * another hospital, so a birth before her arrival (in transit) may be recorded, marked and explained.
   */
  bornBeforeArrivalOffered(): boolean {
    return !!this.activeEpisode()?.transferredFromEpisodeId;
  }

  /** The delivery form's override reason is required: another birth is recent. */
  deliveryOverrideRequired(): boolean {
    const at = localInputInstant(this.deliveryForm.birthDateTime) ?? new Date();
    return this.recentDeliveryBefore(at, this.activeEpisode()?.id ?? null);
  }

  /** Marks each field a refusal names under `fieldErrors` with the server's reason. */
  private markServerRefusals(
    err: unknown,
    idByField: Readonly<Record<string, string>>,
    all: readonly string[],
  ): void {
    const refused = refusedFieldReasons(err, idByField);
    if (refused.length === 0) return;
    refuseFields(
      this.host.nativeElement,
      refused.map(([id, message]) => ({ id, message })),
      all,
    );
  }

  /* ── Delivery ──────────────────────────────────────────── */

  openDeliveryForm(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.deliveryForm = { numberOfInfants: 1 };
    this.babyOutcomes = ['LIVE'];
    this.deliveryFormOpen.set(true);
    this.deliveryScope.opened();
  }

  /** QA D1714: the birth orders the form asks an outcome for (1 to the number of infants, at most 5). */
  babyOrders(): number[] {
    const count = Math.min(
      Math.max(Math.trunc(Number(this.deliveryForm.numberOfInfants) || 1), 1),
      5,
    );
    return Array.from({ length: count }, (_, i) => i + 1);
  }

  /** QA D1714: the outcome of each baby, in birth order; a baby not yet set is live. */
  deliveryBabies(): { birthOrder: number; outcome: BabyOutcome }[] {
    return this.babyOrders().map((order) => ({
      birthOrder: order,
      outcome: this.babyOutcomes[order - 1] ?? 'LIVE',
    }));
  }

  setBabyOutcome(order: number, outcome: BabyOutcome): void {
    const next = [...this.babyOutcomes];
    for (let i = next.length; i < order; i++) next.push('LIVE');
    next[order - 1] = outcome;
    this.babyOutcomes = next;
  }

  /** QA D1714: a stillborn baby of this delivery has its fetal-death event (counted on the mortality register). */
  hasFetalDeathEvent(record: DeliveryRecordResponse): boolean {
    return (record.babies ?? []).some((baby) => !!baby.fetalDeathEventId);
  }

  cancelDelivery(): void {
    this.deliveryFormOpen.set(false);
  }

  submitDelivery(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    const patient = this.patient();
    const episode = this.activeEpisode();
    if (!patient || !episode) return;
    // Review of #1674: a birth day without its time (or a time without its day) is refused here
    // too, not only by the Save button's guard: sent without birthDateTime, the server would
    // record the birth at « now », and the newborn's registration and timings with it.
    if (refuseInvalidDates(this.host.nativeElement.querySelector('#dl-time')?.closest('.modal')))
      return;
    if (!this.deliveryForm.deliveryMode) {
      const message = this.translate.instant('LABOR.DELIVERY_MODE_REQUIRED');
      refuseFields(this.host.nativeElement, [DELIVERY_MODE_ID], DELIVERY_IDS, message);
      this.toast.error(message);
      return;
    }
    const problem = this.deliveryProblem();
    if (problem) {
      // QA D1306 (round 28): the field is marked, not only a toast.
      refuseFields(this.host.nativeElement, [problem], DELIVERY_IDS);
      this.toast.error(problem.message);
      return;
    }
    refuseFields(this.host.nativeElement, [], DELIVERY_IDS, '');
    const settle = this.late.beginSave(this.saving, this.deliveryScope, () =>
      this.rereadIfShown(patient.id),
    );
    this.laborService
      .recordDelivery(
        patient.id,
        episode.id,
        withServerDateTimes(
          {
            ...(this.deliveryForm as DeliveryRecordRequest),
            liveBirth: undefined,
            numberOfInfants: this.babyOrders().length,
            babies: this.deliveryBabies(),
          },
          ['birthDateTime', 'placentaDeliveredAt'],
        ),
      )
      .subscribe({
        next: (delivery) =>
          settle(
            delivery.newbornRegistrationPending || hasUrgentAlert(delivery.alerts)
              ? 'action-needed'
              : 'saved',
            () => {
              this.toast.success(this.translate.instant('LABOR.DELIVERY_SAVED'));
              // QA D1592: the babies the birth registered are named with their MRN.
              if (delivery.newbornRegistrationPending) {
                this.toast.error(this.translate.instant('LABOR.NEWBORN_REGISTRATION_PENDING'));
              }
              const babies = delivery.newborns ?? [];
              if (babies.length > 0) {
                this.toast.success(
                  this.translate.instant('LABOR.NEWBORNS_REGISTERED', {
                    count: babies.length,
                    names: babies
                      .map((b) => `${b.displayName ?? '—'} (${b.mrn ?? '—'})`)
                      .join(', '),
                  }),
                );
              }
              for (const alert of delivery.alerts ?? []) {
                if (alert.severity === 'URGENT') {
                  this.toast.error(alert.message);
                }
              }
              this.cancelDelivery();
              this.loadEpisodes(patient.id);
            },
          ),
        error: (err: unknown) =>
          settle('failed', () => {
            // QA D1339: the fields the refusal names are marked, each with its reason.
            this.markServerRefusals(err, DELIVERY_SERVER_FIELD_IDS, DELIVERY_IDS);
            this.toast.error(
              labelledRefusalReason(err, this.translate, DELIVERY_LABELS) ??
                this.translate.instant('LABOR.DELIVERY_SAVE_ERROR'),
            );
          }),
      });
  }

  /**
   * QA D806/D808: what is wrong with the delivery form before it is sent, or
   * null. A number outside the server's bounds; a birth earlier than an
   * observation already charted on the partograph; a placenta delivered
   * before the birth (no birth time typed means the birth is recorded now).
   * The server refuses the same, on the same fields. Returns the field to mark with its reason.
   */
  private deliveryProblem(): FieldRefusal | null {
    const outOfRange = firstOutOfRange(this.deliveryForm, DELIVERY_LIMITS);
    if (outOfRange) {
      return {
        id: DELIVERY_FIELD_IDS[outOfRange.field],
        message: rangeMessage(outOfRange, this.translate),
      };
    }
    const typedBirth = localInputInstant(this.deliveryForm.birthDateTime);
    const birth = typedBirth ?? new Date();
    const lastObservation = this.entries()
      .map((entry) => fromServerDateTime(entry.observationTime))
      .filter((when): when is Date => when !== null)
      .reduce<Date | null>((latest, when) => (!latest || when > latest ? when : latest), null);
    if (
      this.deliveryForm.bornBeforeArrival &&
      !(this.deliveryForm.bornBeforeArrivalReason ?? '').trim()
    ) {
      return {
        id: DELIVERY_FIELD_IDS['bornBeforeArrivalReason'],
        message: this.translate.instant('LABOR.BORN_BEFORE_ARRIVAL_REASON_REQUIRED'),
      };
    }
    // Rex on #1140: a birth declared before her arrival is bounded by the episodes she came from (the
    // server checks them), never by what this hospital charted once she was here.
    const declaredBeforeArrival =
      this.bornBeforeArrivalOffered() && !!this.deliveryForm.bornBeforeArrival;
    // Rex on #1140: observed here in labour before the birth means she had arrived; the server refuses the same.
    const firstObservation = this.entries()
      .map((entry) => fromServerDateTime(entry.observationTime))
      .filter((when): when is Date => when !== null)
      .reduce<Date | null>(
        (earliest, when) => (!earliest || when < earliest ? when : earliest),
        null,
      );
    if (declaredBeforeArrival && firstObservation && birth >= firstObservation) {
      return {
        id: DELIVERY_FIELD_IDS['bornBeforeArrival'],
        message: this.translate.instant('LABOR.BORN_BEFORE_ARRIVAL_AFTER_OBSERVATION'),
      };
    }
    if (typedBirth && lastObservation && typedBirth < lastObservation && !declaredBeforeArrival) {
      return {
        id: DELIVERY_BIRTH_TIME_ID,
        message: this.translate.instant('LABOR.BIRTH_BEFORE_LAST_ENTRY'),
      };
    }
    const placenta = localInputInstant(this.deliveryForm.placentaDeliveredAt);
    if (placenta && placenta < birth) {
      return {
        id: DELIVERY_PLACENTA_TIME_ID,
        message: this.translate.instant('LABOR.PLACENTA_BEFORE_BIRTH'),
      };
    }
    return null;
  }

  /* ── Labour transfer dialogs ───────────────────────────── */

  openTransfer(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.transferForm = {};
    this.transferOpen.set(true);
    this.transferScope.opened();
    if (this.destinations().length === 0) {
      const current = this.late.beginSharedRead('destinations');
      this.hospitalService.directory().subscribe({
        next: (hospitals) => {
          if (!current()) return;
          const here = this.roleContext.effectiveHospitalIdForRequest();
          this.destinations.set((hospitals ?? []).filter((hospital) => hospital.id !== here));
        },
        error: () => {
          if (current()) this.destinations.set([]);
        },
      });
    }
  }

  cancelTransfer(): void {
    this.transferOpen.set(false);
  }

  submitTransfer(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    const patient = this.patient();
    const episode = this.activeEpisode();
    if (!patient || !episode || !this.canTransfer()) return;
    const reason = (this.transferForm.reason ?? '').trim();
    const missing = [
      this.transferForm.destinationHospitalId ? null : TRANSFER_FIELD_IDS['destinationHospitalId'],
      reason ? null : TRANSFER_FIELD_IDS['reason'],
    ].filter((id): id is string => id !== null);
    if (missing.length > 0) {
      const message = this.translate.instant('LABOR.TRANSFER.REQUIRED');
      refuseFields(this.host.nativeElement, missing, TRANSFER_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], TRANSFER_IDS, '');
    const settle = this.late.beginSave(this.saving, this.transferScope, () =>
      this.rereadIfShown(patient.id),
    );
    this.laborService
      .transfer(patient.id, episode.id, {
        destinationHospitalId: this.transferForm.destinationHospitalId,
        reason,
      })
      .subscribe({
        next: () =>
          settle('saved', () => {
            this.toast.success(this.translate.instant('LABOR.TRANSFER.DONE'));
            this.cancelTransfer();
            this.loadEpisodes(patient.id);
            this.loadStayLeftOpen(patient.id, true);
          }),
        error: (err: unknown) =>
          settle('failed', () => {
            this.markServerRefusals(err, TRANSFER_FIELD_IDS, TRANSFER_IDS);
            this.toast.error(
              labelledRefusalReason(err, this.translate, TRANSFER_LABELS) ??
                this.translate.instant('LABOR.TRANSFER.ERROR'),
            );
          }),
      });
  }

  openArrival(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.arrivalReason = '';
    this.arrivalOpen.set(true);
    this.arrivalScope.opened();
  }

  cancelArrival(): void {
    this.arrivalOpen.set(false);
  }

  submitArrival(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    const patient = this.patient();
    const episode = this.activeEpisode();
    if (!patient || !episode || !this.canRecordArrival()) return;
    const reason = this.arrivalReason.trim();
    if (!reason) {
      const message = this.translate.instant('LABOR.TRANSFER.REASON_REQUIRED');
      refuseFields(this.host.nativeElement, [ARRIVAL_FIELD_IDS['reason']], ARRIVAL_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], ARRIVAL_IDS, '');
    const settle = this.late.beginSave(this.saving, this.arrivalScope, () =>
      this.rereadIfShown(patient.id),
    );
    this.laborService.arrivalWithoutHandover(patient.id, episode.id, { reason }).subscribe({
      next: () =>
        settle('saved', () => {
          this.toast.success(
            this.translate.instant('LABOR.ARRIVAL.DONE', { hospital: episode.hospitalName || '—' }),
          );
          this.cancelArrival();
          this.loadEpisodes(patient.id);
          // Review of #1800: she has come back (A → B → A): the notice of her earlier departure goes.
          this.loadStayLeftOpen(patient.id);
        }),
      error: (err: unknown) =>
        settle('failed', () => {
          this.markServerRefusals(err, ARRIVAL_FIELD_IDS, ARRIVAL_IDS);
          this.toast.error(
            labelledRefusalReason(err, this.translate, ARRIVAL_LABELS) ??
              this.translate.instant('LABOR.ARRIVAL.ERROR'),
          );
        }),
    });
  }

  /* ── Display helpers ───────────────────────────────────── */

  /** QA r127 A-15: whether the mother's pressure, pulse or temperature was entered on this row. */
  hasMaternalVitals(entry: PartographEntryResponse): boolean {
    return anyVitalEntered(
      entry.systolicBpMmHg,
      entry.diastolicBpMmHg,
      entry.pulseBpm,
      entry.temperatureCelsius,
    );
  }

  entryAlertClass(entry: PartographEntryResponse): string {
    if (entry.alerts?.some((alert) => alert.severity === 'URGENT')) return 'labor-row-urgent';
    if (entry.alerts?.some((alert) => alert.severity === 'CAUTION')) return 'labor-row-caution';
    return '';
  }
}
