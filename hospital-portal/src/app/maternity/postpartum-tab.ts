import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import {
  PostpartumService,
  NewbornAssessmentRequest,
  NewbornAssessmentResponse,
  NewbornAlert,
  NewbornDangerSignObservation,
  GlucoseUnit,
  NewbornFollowUpAction,
  PostpartumBladderStatus,
  PostpartumFundusTone,
  PostpartumLochiaAmount,
  PostpartumLochiaCharacter,
  PostpartumMoodStatus,
  PostpartumObservationRequest,
  PostpartumObservationResponse,
  PostpartumSchedule,
  PostpartumSleepQuality,
  PostpartumSupportStatus,
} from '../services/postpartum.service';
import { PatientResponse } from '../services/patient.service';
import { DeliveryNewborn, DeliveryRecordResponse, LaborService } from '../services/labor.service';
import {
  ProAnswers,
  ProInstrumentView,
  ProResponse,
  ProScreeningService,
} from '../services/pro-screening.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { NEW_TARGET, hasUrgentAlert, injectLateAnswers } from './late-answers';
import { labelledRefusalReason, refusedFieldReasons } from '../shared/refusal-reason';
import {
  VITAL_SIGN_LIMITS,
  anyVitalEntered,
  bloodPressureReversed,
} from '../shared/vital-sign-limits';
import { glucoseMmolToMgDl } from '../shared/glucose-units';
import { refuseFields } from '../shared/forms/invalid-fields';
import { hasClinicalContent } from '../shared/forms/clinical-content';
import { FieldLimit, firstOutOfRange, labelKeysOf, rangeMessage } from '../shared/field-limits';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import {
  ProInstrumentFormComponent,
  unansweredItems,
} from '../shared/pro-instrument-form/pro-instrument-form.component';
import {
  nowLocalDatetime,
  withServerDateTimes,
  serverInstant,
  toServerDateTime,
} from '../shared/date-utils';

import { currentLocale } from '../shared/i18n/app-locale';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { refusalReason } from '../shared/refusal-reason';
/** QA D808: the bounds NewbornAssessmentRequestDTO puts on each number (APGAR 15 was sent). */
export const NEWBORN_LIMITS: readonly FieldLimit[] = [
  { field: 'apgarOneMinute', labelKey: 'POSTPARTUM.APGAR_ONE', min: 0, max: 10 },
  { field: 'apgarFiveMinute', labelKey: 'POSTPARTUM.APGAR_FIVE', min: 0, max: 10 },
  { field: 'apgarTenMinute', labelKey: 'POSTPARTUM.APGAR_TEN', min: 0, max: 10 },
  { field: 'temperatureCelsius', labelKey: 'POSTPARTUM.TEMPERATURE', min: 0 },
  // QA D1424: warnings and escalation, never a limit that prevents saving an observation.
  // Only what cannot exist is refused; a high value saves, flagged (NewbornAlertRules).
  { field: 'heartRateBpm', labelKey: 'POSTPARTUM.PULSE', min: 0 },
  { field: 'respirationsPerMin', labelKey: 'POSTPARTUM.RESP', min: 0 },
  { field: 'oxygenSaturationPercent', labelKey: 'NURSE.SPO2', min: 0, max: 100 },
  { field: 'glucoseValue', labelKey: 'POSTPARTUM.GLUCOSE_VALUE', min: 0 },
];

/**
 * QA D808 (sibling): the bounds PostpartumObservationRequestDTO puts on each
 * number. The pain score's refusal was the same bare "≤ 10".
 */
export const OBSERVATION_LIMITS: readonly FieldLimit[] = [
  { field: 'temperatureCelsius', labelKey: 'POSTPARTUM.TEMPERATURE', min: 25, max: 44 },
  { field: 'systolicBpMmHg', labelKey: 'POSTPARTUM.SYSTOLIC', min: 40, max: 300 },
  { field: 'diastolicBpMmHg', labelKey: 'POSTPARTUM.DIASTOLIC', min: 20, max: 200 },
  { field: 'pulseBpm', labelKey: 'POSTPARTUM.PULSE', min: 20, max: 300 },
  { field: 'respirationsPerMin', labelKey: 'POSTPARTUM.RESP', min: 4, max: 80 },
  { field: 'painScore', labelKey: 'POSTPARTUM.PAIN', min: 0, max: 10 },
];

/** QA D1306 (round 28): the template id of each number a form's range check may refuse. */
const OBSERVATION_FIELD_IDS: Readonly<Record<string, string>> = {
  temperatureCelsius: 'obs-temp',
  systolicBpMmHg: 'obs-sys',
  diastolicBpMmHg: 'obs-dia',
  pulseBpm: 'obs-pulse',
  respirationsPerMin: 'obs-resp',
  painScore: 'obs-pain',
};
const NEWBORN_FIELD_IDS: Readonly<Record<string, string>> = {
  apgarOneMinute: 'nb-apgar1',
  apgarFiveMinute: 'nb-apgar5',
  apgarTenMinute: 'nb-apgar10',
  temperatureCelsius: 'nb-temp',
  heartRateBpm: 'nb-hr',
  respirationsPerMin: 'nb-resp',
  oxygenSaturationPercent: 'nb-spo2',
  glucoseValue: 'nb-glucose',
  glucoseUnit: 'nb-glucose-unit',
};
/** QA D1446: the template id of each field the server may name under a refusal. */
const OBSERVATION_SERVER_FIELD_IDS: Readonly<Record<string, string>> = {
  ...OBSERVATION_FIELD_IDS,
  observationTime: 'obs-time',
};
const NEWBORN_SERVER_FIELD_IDS: Readonly<Record<string, string>> = {
  ...NEWBORN_FIELD_IDS,
  assessmentTime: 'nb-time',
  // QA D1592: which registered baby of a multiple birth the assessment is for.
  newbornPatientId: 'nb-baby',
  poorFeeding: 'nb-danger-feeding',
  convulsions: 'nb-danger-convulsions',
  severeChestIndrawing: 'nb-danger-indrawing',
  absentSpontaneousMovement: 'nb-danger-movement',
};
const OBSERVATION_IDS = Object.values(OBSERVATION_SERVER_FIELD_IDS);
const NEWBORN_IDS = Object.values(NEWBORN_SERVER_FIELD_IDS);
/** The id prefix the screening modal gives its instrument form's radios. */
const SCREENING_ID_PREFIX = 'pp-pro';

/**
 * QA D1151: what IS a postpartum observation. A row with none of these (only
 * a time and a signer) was saved and counted as one of the 15-minute checks.
 */
export const OBSERVATION_FINDINGS = [
  'temperatureCelsius',
  'systolicBpMmHg',
  'diastolicBpMmHg',
  'pulseBpm',
  'respirationsPerMin',
  'painScore',
  'fundusTone',
  'bladderStatus',
  'lochiaAmount',
  'lochiaCharacter',
  'estimatedBloodLossMl',
  'excessiveBleeding',
  'foulLochiaOdor',
  'uterineTenderness',
  'uterineAtonySuspected',
  'chillsOrRigors',
  'uterotonicGiven',
  'hemorrhageProtocolActivated',
  'moodStatus',
  'supportStatus',
  'sleepStatus',
  'psychosocialNotes',
] as const;

/** QA D1151: what IS a newborn assessment (a time and a delivery link alone are not). */
export const NEWBORN_FINDINGS = [
  'apgarOneMinute',
  'apgarFiveMinute',
  'apgarTenMinute',
  'temperatureCelsius',
  'heartRateBpm',
  'respirationsPerMin',
  'oxygenSaturationPercent',
  'glucoseValue',
  'examGeneralAppearance',
  'examNotes',
  // CR-05: a sign looked at, present or absent, is a finding. The form sends nothing for "not assessed".
  'poorFeeding',
  'convulsions',
  'severeChestIndrawing',
  'absentSpontaneousMovement',
] as const;

/** CR-05: part of the provisional WHO postnatal pathway, not all of it: early jaundice is not here. */
const NEWBORN_DANGER_SIGNS = [
  { field: 'poorFeeding', id: 'nb-danger-feeding', label: 'POSTPARTUM.DANGER_POOR_FEEDING' },
  { field: 'convulsions', id: 'nb-danger-convulsions', label: 'POSTPARTUM.DANGER_CONVULSIONS' },
  {
    field: 'severeChestIndrawing',
    id: 'nb-danger-indrawing',
    label: 'POSTPARTUM.DANGER_CHEST_INDRAWING',
  },
  {
    field: 'absentSpontaneousMovement',
    id: 'nb-danger-movement',
    label: 'POSTPARTUM.DANGER_NO_MOVEMENT',
  },
] as const;

const NEWBORN_LABELS: Record<string, string> = {
  ...labelKeysOf(NEWBORN_LIMITS),
  assessmentTime: 'POSTPARTUM.TIME',
  newbornPatientId: 'POSTPARTUM.NEWBORN_BABY',
  ...Object.fromEntries(NEWBORN_DANGER_SIGNS.map((sign) => [sign.field, sign.label])),
};
const OBSERVATION_LABELS: Record<string, string> = {
  ...labelKeysOf(OBSERVATION_LIMITS),
  observationTime: 'POSTPARTUM.TIME',
};

/** The instrument the postpartum module screens with when the plan does not say. */
const DEFAULT_SCREENING_INSTRUMENT = 'EPDS';

/** QA D1424: the unit is chosen every time; 5.6 means nothing without it. */
export const GLUCOSE_UNITS: readonly GlucoseUnit[] = ['MG_DL', 'MMOL_L'];

import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { inHospitalZone } from '../shared/hospital-clock';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
import { alertChips, alertsToRead } from './alert-display';
import { injectUnreadableNumberCheck } from '../shared/forms/number-entry';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
@Component({
  selector: 'app-postpartum-tab',
  standalone: true,
  imports: [
    NumberEntryDirective,
    DateTimeFieldComponent,
    DateTimePipe,
    ModalDialogDirective,
    ServerTimePipe,
    MeasurePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    PatientPickerComponent,
    ProInstrumentFormComponent,
    EnumLabelPipe,
    PatientSafetyHeaderComponent,
  ],
  templateUrl: './postpartum-tab.html',
  styleUrl: './maternity.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PostpartumTabComponent {
  /** QA r127 A-15: whether a temperature, a pressure or a pulse was entered on this row. */
  protected hasVitals(o: {
    temperatureCelsius?: number | null;
    systolicBpMmHg?: number | null;
    diastolicBpMmHg?: number | null;
    pulseBpm?: number | null;
  }): boolean {
    return anyVitalEntered(o.temperatureCelsius, o.systolicBpMmHg, o.diastolicBpMmHg, o.pulseBpm);
  }

  /** QA R105-05: chips by kind, then every alert's sentence as text. */
  protected readonly alertChips = alertChips;
  protected readonly alertsToRead = alertsToRead;

  /** Refuses a number field holding text the browser cannot read (shared/forms/number-entry.ts). */
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly host = inject(ElementRef<HTMLElement>);
  private readonly postpartumService = inject(PostpartumService);
  private readonly laborService = inject(LaborService);
  private readonly screeningService = inject(ProScreeningService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  patient = signal<PatientResponse | null>(null);
  section = signal<'mother' | 'newborn'>('mother');

  /**
   * The mother's recorded deliveries, offered as the link target when filing a
   * newborn assessment. PR #450 built the deliveryRecordId column, FK and
   * validation end to end — and nothing in any UI ever SET it, so the link
   * stayed persistence-only until the 2026-08-21 reassessment. Best-effort:
   * a mother with no L&D episode simply gets no selector.
   */
  deliveries = signal<DeliveryRecordResponse[]>([]);

  schedule = signal<PostpartumSchedule | null>(null);
  observations = signal<PostpartumObservationResponse[]>([]);
  observationsLoading = signal(false);
  observationsError = signal(false);
  assessments = signal<NewbornAssessmentResponse[]>([]);
  assessmentsLoading = signal(false);
  assessmentsError = signal(false);

  readonly fundusTones: PostpartumFundusTone[] = [
    'FIRM',
    'SLIGHTLY_BOGGY',
    'BOGGY',
    'DEVIATED',
    'NOT_PALPABLE',
    'UNKNOWN',
  ];
  readonly bladderStatuses: PostpartumBladderStatus[] = [
    'VOIDED_SPONTANEOUSLY',
    'VOIDED_WITH_ASSISTANCE',
    'DISTENDED',
    'CATHETER_IN_PLACE',
    'NEEDS_STRAIGHT_CATHETERIZATION',
    'UNABLE_TO_VOID',
    'UNKNOWN',
  ];
  readonly lochiaAmounts: PostpartumLochiaAmount[] = [
    'NONE',
    'SCANT',
    'LIGHT',
    'MODERATE',
    'HEAVY',
    'EXCESSIVE',
  ];
  readonly lochiaCharacters: PostpartumLochiaCharacter[] = [
    'RUBRA',
    'SEROSA',
    'ALBA',
    'BROWN_TINGED',
    'FRESH_RED',
    'FOUL_ODOR',
    'WITH_CLOTS',
    'OTHER',
  ];
  readonly moodStatuses: PostpartumMoodStatus[] = [
    'CALM',
    'CONTENT',
    'ANXIOUS',
    'DEPRESSED',
    'TEARFUL',
    'IRRITABLE',
    'WITHDRAWN',
    'EUPHORIC',
    'OTHER',
  ];
  readonly supportStatuses: PostpartumSupportStatus[] = [
    'ROBUST',
    'ADEQUATE',
    'LIMITED',
    'NONE',
    'UNKNOWN',
  ];
  readonly sleepQualities: PostpartumSleepQuality[] = [
    'RESTED',
    'ADEQUATE',
    'INTERRUPTED',
    'EXHAUSTED',
    'UNKNOWN',
  ];
  readonly followUpActions: NewbornFollowUpAction[] = [
    'NICU_CONSULT',
    'PEDIATRICIAN_NOTIFICATION',
    'RESPIRATORY_SUPPORT',
    'GLUCOSE_MONITORING',
    'THERMAL_SUPPORT',
    'SEPSIS_EVALUATION',
    'OXYGEN_THERAPY',
    'FEEDING_SUPPORT',
    'MONITORING_RECHECK',
    'PARENT_EDUCATION_REINFORCEMENT',
  ];

  /* ── Observation modal ── */
  showObservationModal = signal(false);
  observationSaving = signal(false);
  observationForm: PostpartumObservationRequest = {};

  /* ── Newborn assessment modal ── */
  showAssessmentModal = signal(false);
  assessmentSaving = signal(false);
  assessmentForm: NewbornAssessmentRequest = {};
  selectedFollowUps = new Set<NewbornFollowUpAction>();

  /* ── Mental-health screening (Tier 2 item 47) ── */
  screenings = signal<ProResponse[]>([]);
  screeningsLoading = signal(false);
  screeningsError = signal(false);
  /** The instrument this plan screens with; the schedule says, else EPDS. */
  screeningCode = computed(
    () => this.schedule()?.screening?.instrumentCode ?? DEFAULT_SCREENING_INSTRUMENT,
  );
  /**
   * Codes of the instruments whose validated text is loaded, from
   * GET /pro-instruments; null until that answer arrives.
   */
  private readonly loadedInstrumentCodes = signal<string[] | null>(null);
  /**
   * Until the validated text is loaded (SUPER_ADMIN import), there is nothing
   * to administer — the button stays off rather than opening an empty modal.
   * QA D323: when the schedule does not say (no plan yet, or an older
   * schedule), the instrument list decides; it used to default to "available"
   * and offered EPDS on a server with no EPDS text.
   */
  screeningAvailable = computed(() => {
    const said = this.schedule()?.screening?.instrumentAvailable;
    if (said !== undefined && said !== null) return said;
    return this.loadedInstrumentCodes()?.includes(this.screeningCode()) ?? false;
  });

  showScreeningModal = signal(false);
  screeningInstrument = signal<ProInstrumentView | null>(null);
  screeningInstrumentLoading = signal(false);
  screeningInstrumentError = signal(false);
  screeningAnswers = signal<ProAnswers>({});
  screeningSaving = signal(false);
  screeningLanguage = '';
  screeningNotes = '';
  screeningAdministeredAt = '';

  showAckModal = signal(false);
  ackTarget = signal<ProResponse | null>(null);
  ackSaving = signal(false);
  ackNote = '';

  private readonly screeningDialog = viewChild<ElementRef<HTMLElement>>('screeningDialog');
  private readonly ackDialog = viewChild<ElementRef<HTMLElement>>('ackDialog');
  private dialogOpener: HTMLElement | null = null;

  /**
   * Review of #1802: an answer that comes after another patient was picked, or after the tab was left,
   * writes and names nothing here (see {@link LateAnswers}).
   */
  private readonly late = injectLateAnswers({
    // Review of #1809: a save for this patient that ended in a tab since left is read here again.
    key: () => (this.patient() ? `postpartum:${this.patient()!.id}` : null),
    reread: () => this.load(),
  });
  /** One per form: what it is open on, and what its fields hold (fourth review of #1809). */
  private readonly observationScope = this.late.form(
    () => (this.showObservationModal() ? NEW_TARGET : null),
    () => this.observationForm,
  );
  private readonly assessmentScope = this.late.form(
    () => (this.showAssessmentModal() ? NEW_TARGET : null),
    () => [this.assessmentForm, [...this.selectedFollowUps]],
  );
  private readonly screeningScope = this.late.form(
    () => (this.showScreeningModal() ? NEW_TARGET : null),
    () => [this.screeningAnswers(), this.screeningNotes, this.screeningAdministeredAt],
  );
  readonly ackScope = this.late.form(
    () => (this.showAckModal() ? (this.ackTarget()?.id ?? null) : null),
    () => this.ackNote,
  );

  constructor() {
    const current = this.late.beginSharedRead('instruments');
    this.screeningService.instruments().subscribe({
      next: (list) => {
        if (current()) this.loadedInstrumentCodes.set(list.map((i) => i.code));
      },
      error: () => {
        if (current()) this.loadedInstrumentCodes.set([]);
      },
    });
  }

  /**
   * The instrument in one language. Only the latest one asked for is shown: switching languages while
   * the earlier request is on its way never lets a slow first answer land on top of the one the midwife
   * actually asked for.
   */
  private loadInstrument(language: string): void {
    this.screeningInstrumentLoading.set(true);
    this.screeningInstrumentError.set(false);
    const current = this.late.beginSharedRead('instrument');
    this.screeningService.instrument(this.screeningCode(), language || undefined).subscribe({
      next: (view) => {
        if (!current()) return;
        this.screeningInstrument.set(view);
        this.screeningInstrumentLoading.set(false);
        this.screeningInstrumentError.set(view === null);
        // The server may have fallen back to English; show what was served.
        if (view) this.screeningLanguage = view.language;
      },
      error: () => {
        if (!current()) return;
        this.screeningInstrument.set(null);
        this.screeningInstrumentLoading.set(false);
        this.screeningInstrumentError.set(true);
      },
    });
  }

  onPatientPicked(p: PatientResponse | null): void {
    this.patient.set(p);
    this.schedule.set(null);
    this.observations.set([]);
    this.assessments.set([]);
    this.screenings.set([]);
    this.deliveries.set([]);
    // Review of #1802: what was typed for one patient is never offered, or sent, for the next; a save
    // or a read still on its way is no longer for this screen.
    this.late.recordChanged();
    this.showObservationModal.set(false);
    this.showAssessmentModal.set(false);
    this.showScreeningModal.set(false);
    this.showAckModal.set(false);
    this.ackTarget.set(null);
    this.observationsLoading.set(false);
    this.assessmentsLoading.set(false);
    this.screeningsLoading.set(false);
    this.scheduleReadPending = false;
    if (p) this.load();
  }

  /**
   * After the sentence of a save answered late: the same patient picked again while her save was on its
   * way is read again, since what was read then may predate the save.
   */
  private reloadIfShown(patientId: string): void {
    if (this.patient()?.id === patientId) this.load();
  }

  setSection(section: 'mother' | 'newborn'): void {
    this.section.set(section);
  }

  load(): void {
    const patient = this.patient();
    if (!patient) return;
    this.loadSchedule(patient.id);
    this.loadScreenings(patient.id);
    // Mother and newborn sections track their own loading/error state — a
    // shared flag let the newborn list show "no assessments" while its
    // request was still in flight (or had silently failed).
    this.observationsLoading.set(true);
    this.observationsError.set(false);
    const observationsCurrent = this.late.beginRead('observations');
    this.postpartumService.recentObservations(patient.id, 20).subscribe({
      next: (list) => {
        if (!observationsCurrent()) return;
        this.observations.set(list ?? []);
        this.observationsLoading.set(false);
      },
      error: () => {
        if (!observationsCurrent()) return;
        this.observations.set([]);
        this.observationsLoading.set(false);
        this.observationsError.set(true);
      },
    });
    this.assessmentsLoading.set(true);
    this.assessmentsError.set(false);
    const assessmentsCurrent = this.late.beginRead('assessments');
    this.postpartumService.recentNewbornAssessments(patient.id, 20).subscribe({
      next: (list) => {
        if (!assessmentsCurrent()) return;
        this.assessments.set(list ?? []);
        this.assessmentsLoading.set(false);
      },
      error: () => {
        if (!assessmentsCurrent()) return;
        this.assessments.set([]);
        this.assessmentsLoading.set(false);
        this.assessmentsError.set(true);
      },
    });
    this.loadDeliveries(patient.id);
  }

  // Both loaders drop an answer that is no longer the latest for the patient on screen, on EVERY path:
  // a failed request for the previous patient must not blank the next one's schedule or flag their
  // history as broken, and neither must a read from an earlier opening of the same patient.
  /** True while a read of the schedule is on its way (it has no mark on screen). */
  private scheduleReadPending = false;

  private loadSchedule(patientId: string): void {
    const current = this.late.beginRead('schedule');
    this.scheduleReadPending = true;
    this.postpartumService.schedule(patientId).subscribe({
      next: (schedule) => {
        if (!current()) return;
        this.scheduleReadPending = false;
        this.schedule.set(schedule);
      },
      error: () => {
        if (!current()) return;
        this.scheduleReadPending = false;
        this.schedule.set(null);
      },
    });
  }

  private loadScreenings(patientId: string): void {
    this.screeningsLoading.set(true);
    this.screeningsError.set(false);
    const current = this.late.beginRead('screenings');
    this.screeningService.history(patientId, this.screeningCode(), 20).subscribe({
      next: (list) => {
        if (!current()) return;
        this.screenings.set(list ?? []);
        this.screeningsLoading.set(false);
      },
      error: () => {
        if (!current()) return;
        this.screenings.set([]);
        this.screeningsLoading.set(false);
        this.screeningsError.set(true);
      },
    });
  }

  /**
   * Delivery records hang off labor episodes, so this walks episodes first and
   * fetches the record for each that has one. Errors are swallowed per episode:
   * the selector is an enrichment, and a labor-module hiccup must not block
   * filing a newborn assessment.
   */
  private loadDeliveries(patientId: string): void {
    this.deliveries.set([]);
    const current = this.late.beginRead('deliveries');
    this.laborService.episodes(patientId, 10).subscribe({
      next: (episodes) => {
        if (!current()) return;
        for (const episode of episodes ?? []) {
          if (!episode.deliveryRecorded) continue;
          this.laborService.delivery(patientId, episode.id).subscribe({
            // Guard against a stale response: re-picking a patient while the
            // previous patient's requests are in flight must not put another
            // mother's delivery in the selector — the hospital-only backend
            // check would accept the link, and there is no edit path to undo
            // it. Nor one of an earlier opening of the same mother, twice.
            next: (record) => {
              if (!current()) return;
              this.deliveries.update((list) => [...list, record]);
            },
            error: () => undefined,
          });
        }
      },
      error: () => undefined,
    });
  }

  /**
   * "12 Aug 2026 — Spontaneous vaginal" — enough to tell twins' episodes
   * apart. QA D807: the mode is its translated label, never the raw code.
   */
  deliveryLabel(d: DeliveryRecordResponse): string {
    const when = d.birthDateTime
      ? serverInstant(d.birthDateTime).toLocaleDateString(currentLocale(), inHospitalZone())
      : '';
    const mode = d.deliveryMode ? this.translate.instant('LABOR.MODE_' + d.deliveryMode) : '';
    return [when, mode].filter((part) => part !== '').join(' — ');
  }

  phaseLabelKey(schedule: PostpartumSchedule): string {
    return schedule.phase ? `POSTPARTUM.PHASE_${schedule.phase}` : 'POSTPARTUM.PHASE_UNKNOWN';
  }

  private reportSaved(
    key: string,
    alerts?: readonly { severity: string; message: string }[] | null,
  ): void {
    const saved = this.translate.instant(key);
    if (!alerts?.length) return this.toast.success(saved);
    const summary = [saved, ...alerts.map((a) => a.message)].join(' • ');
    if (hasUrgentAlert(alerts)) this.toast.error(summary);
    else this.toast.info(summary);
  }

  alertClass(severity: string): string {
    switch (severity) {
      case 'URGENT':
        return 'risk-badge risk-high';
      case 'CAUTION':
        return 'risk-badge risk-moderate';
      default:
        return 'risk-badge risk-low';
    }
  }

  /**
   * QA D1631, the shared-patient read-only idiom (#1103): a row another
   * hospital recorded is named as theirs. Judged against the hospital the
   * requests are pinned to; in global view nothing is "elsewhere".
   */
  isForeign(record: { hospitalId?: string | null }): boolean {
    const scope = this.roleContext.effectiveHospitalIdForRequest();
    return !!record.hospitalId && !!scope && record.hospitalId !== scope;
  }

  private actingHospitalId(): string | undefined {
    return this.roleContext.effectiveHospitalIdForRequest() ?? undefined;
  }

  /* ── Observation ── */

  openObservation(): void {
    this.observationForm = { observationTime: nowLocalDatetime() };
    this.showObservationModal.set(true);
    this.observationScope.opened();
  }

  closeObservation(): void {
    this.showObservationModal.set(false);
  }

  submitObservation(): void {
    const patient = this.patient();
    if (!patient) return;
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers()) return;
    this.observationForm.recordedByStaffId = this.auth.getUserProfile()?.staffId ?? undefined;
    // QA D86: without a care plan the backend needs the acting hospital.
    this.observationForm.hospitalId = this.actingHospitalId();
    if (!hasClinicalContent(this.observationForm, OBSERVATION_FINDINGS)) {
      // QA D1151: an empty row is not a check; the vitals it needs are named.
      refuseFields(
        this.host.nativeElement,
        [OBSERVATION_FIELD_IDS['temperatureCelsius']],
        OBSERVATION_IDS,
        this.translate.instant('POSTPARTUM.OBSERVATION_EMPTY'),
      );
      return;
    }
    refuseFields(this.host.nativeElement, [], OBSERVATION_IDS, '');
    const outOfRange = firstOutOfRange(this.observationForm, OBSERVATION_LIMITS);
    if (outOfRange) {
      const message = rangeMessage(outOfRange, this.translate);
      // QA D1306 (round 28): the field is marked, not only a toast.
      refuseFields(
        this.host.nativeElement,
        [OBSERVATION_FIELD_IDS[outOfRange.field]],
        OBSERVATION_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    if (
      bloodPressureReversed(
        this.observationForm.systolicBpMmHg,
        this.observationForm.diastolicBpMmHg,
      )
    ) {
      // QA D1424: 70/120 is a swapped entry, refused where it was typed.
      const message = this.translate.instant('VITAL_LIMITS.BP_ORDER');
      refuseFields(
        this.host.nativeElement,
        [OBSERVATION_FIELD_IDS['diastolicBpMmHg']],
        OBSERVATION_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    const settle = this.late.beginSave(this.observationSaving, this.observationScope, () =>
      this.reloadIfShown(patient.id),
    );
    this.postpartumService
      .createObservation(patient.id, withServerDateTimes(this.observationForm, ['observationTime']))
      .subscribe({
        next: (created) =>
          settle(hasUrgentAlert(created.alerts) ? 'action-needed' : 'saved', () => {
            this.reportSaved('POSTPARTUM.OBSERVATION_SAVED', created.alerts);
            this.closeObservation();
            if (created.schedule) this.schedule.set(created.schedule);
            this.observations.update((list) => [created, ...list]);
            // Third review of #1809: a read still on its way was asked before the save and would put
            // the list back as it was: it is asked again.
            if (this.observationsLoading() || this.scheduleReadPending) this.load();
          }),
        error: (err: unknown) =>
          settle('failed', () => {
            // QA D1446: the fields the refusal names are marked, as on the delivery form.
            this.markServerRefusals(err, OBSERVATION_SERVER_FIELD_IDS, OBSERVATION_IDS);
            this.toast.error(
              labelledRefusalReason(err, this.translate, OBSERVATION_LABELS) ??
                this.translate.instant('POSTPARTUM.OBSERVATION_SAVE_ERROR'),
            );
          }),
      });
  }

  /* ── Newborn assessment ── */

  openAssessment(): void {
    this.assessmentForm = { assessmentTime: nowLocalDatetime() };
    // One recorded delivery is the overwhelmingly common case; preselect it so
    // the linkage happens by default and a clinician only touches the selector
    // for twins or a transferred-in newborn (where "none" is correct).
    const deliveries = this.deliveries();
    if (deliveries.length === 1) {
      this.assessmentForm.deliveryRecordId = deliveries[0].id;
    }
    this.selectedFollowUps = new Set();
    this.showAssessmentModal.set(true);
    this.assessmentScope.opened();
  }

  /**
   * QA D1592: the babies the chosen delivery (or the only one on file)
   * registered as patients. A multiple birth names the baby the assessment
   * is for; it is then recorded on that baby's own chart.
   */
  newbornsOfAssessmentDelivery(): DeliveryNewborn[] {
    const deliveries = this.deliveries();
    const chosen = this.assessmentForm.deliveryRecordId
      ? deliveries.find((d) => d.id === this.assessmentForm.deliveryRecordId)
      : deliveries.length === 1
        ? deliveries[0]
        : undefined;
    return chosen?.newborns ?? [];
  }

  closeAssessment(): void {
    this.showAssessmentModal.set(false);
  }

  toggleFollowUp(action: NewbornFollowUpAction): void {
    if (this.selectedFollowUps.has(action)) this.selectedFollowUps.delete(action);
    else this.selectedFollowUps.add(action);
  }

  submitAssessment(): void {
    const patient = this.patient();
    if (!patient) return;
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers()) return;
    this.assessmentForm.recordedByStaffId = this.auth.getUserProfile()?.staffId ?? undefined;
    this.assessmentForm.followUpActions = [...this.selectedFollowUps];
    this.assessmentForm.hospitalId = this.actingHospitalId();
    if (!hasClinicalContent(this.assessmentForm, NEWBORN_FINDINGS)) {
      // QA D1151: an assessment with no APGAR, vital sign or examination is refused.
      refuseFields(
        this.host.nativeElement,
        [NEWBORN_FIELD_IDS['apgarOneMinute']],
        NEWBORN_IDS,
        this.translate.instant('POSTPARTUM.ASSESSMENT_EMPTY'),
      );
      return;
    }
    refuseFields(this.host.nativeElement, [], NEWBORN_IDS, '');
    if (this.glucoseHasNoUnit()) {
      const message = this.translate.instant('POSTPARTUM.GLUCOSE_UNIT_REQUIRED');
      refuseFields(
        this.host.nativeElement,
        [NEWBORN_FIELD_IDS['glucoseUnit']],
        NEWBORN_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    const outOfRange = firstOutOfRange(this.assessmentForm, NEWBORN_LIMITS);
    if (outOfRange) {
      const message = rangeMessage(outOfRange, this.translate);
      // QA D1306 (round 28): the field is marked, not only a toast.
      refuseFields(
        this.host.nativeElement,
        [NEWBORN_FIELD_IDS[outOfRange.field]],
        NEWBORN_IDS,
        message,
      );
      this.toast.error(message);
      return;
    }
    const settle = this.late.beginSave(this.assessmentSaving, this.assessmentScope, () =>
      this.reloadIfShown(patient.id),
    );
    this.postpartumService
      .createNewbornAssessment(
        patient.id,
        withServerDateTimes(this.assessmentForm, ['assessmentTime']),
      )
      .subscribe({
        next: (created) =>
          settle(hasUrgentAlert(created.alerts) ? 'action-needed' : 'saved', () => {
            this.reportSaved('POSTPARTUM.ASSESSMENT_SAVED', created.alerts);
            this.closeAssessment();
            this.assessments.update((list) => [created, ...list]);
            // A read still on its way was asked before the save: asked again (third review of #1809).
            if (this.assessmentsLoading()) this.load();
          }),
        error: (err: unknown) =>
          settle('failed', () => {
            // QA D1446: the fields the refusal names are marked, as on the delivery form.
            this.markServerRefusals(err, NEWBORN_SERVER_FIELD_IDS, NEWBORN_IDS);
            this.toast.error(
              labelledRefusalReason(err, this.translate, NEWBORN_LABELS) ??
                this.translate.instant('POSTPARTUM.ASSESSMENT_SAVE_ERROR'),
            );
          }),
      });
  }

  readonly glucoseUnits = GLUCOSE_UNITS;
  /** Symbols, the same in every language. */
  readonly glucoseUnitLabels: Readonly<Record<GlucoseUnit, string>> = {
    MG_DL: 'mg/dL',
    MMOL_L: 'mmol/L',
  };

  private glucoseHasNoUnit(): boolean {
    const { glucoseValue, glucoseUnit } = this.assessmentForm;
    return glucoseValue !== undefined && glucoseValue !== null && !glucoseUnit;
  }

  /**
   * QA D1424, D1482: a value outside what the other vitals forms accept, at either end, saves on
   * this form; the reader is asked to check it. The numbers only choose when to ask.
   */
  newbornValueToCheck(
    field: 'temperatureCelsius' | 'heartRateBpm' | 'respiratoryRateBpm' | 'glucose',
  ): boolean {
    const form = this.assessmentForm;
    const outside = (raw: unknown, limit: { min: number; max: number }, read = Number(raw)) =>
      raw !== null && raw !== undefined && raw !== '' && (read > limit.max || read < limit.min);
    if (field === 'temperatureCelsius') {
      return outside(form.temperatureCelsius, VITAL_SIGN_LIMITS.temperatureCelsius);
    }
    if (field === 'heartRateBpm') {
      return outside(form.heartRateBpm, VITAL_SIGN_LIMITS.heartRateBpm);
    }
    if (field === 'respiratoryRateBpm') {
      return outside(form.respirationsPerMin, VITAL_SIGN_LIMITS.respiratoryRateBpm);
    }
    const value = Number(form.glucoseValue);
    return outside(
      form.glucoseValue,
      VITAL_SIGN_LIMITS.bloodGlucoseMgDl,
      form.glucoseUnit === 'MMOL_L' ? glucoseMmolToMgDl(value) : value,
    );
  }

  /** QA D1424: a request to remeasure stands out on the chart; a range notice does not. */
  isNewbornValueCheck(alert: NewbornAlert): boolean {
    return !!alert.code?.startsWith('newborn-check-');
  }

  /** CR-04, CR-05: a danger sign or urgent temperature stands out; its sentence names the provisional pathway. */
  isNewbornDangerSign(alert: NewbornAlert): boolean {
    return (
      alert.type === 'DANGER_SIGN' ||
      alert.code === 'newborn-temperature-who-danger' ||
      alert.code === 'newborn-temperature-critical'
    );
  }

  /**
   * QA D1424: a request to remeasure, or an acceptable-range notice, reads as its sentence on the chart.
   * QA D2581 (r65): so does every other alert, most severe first: the critical heart-rate, breathing
   * and oxygen messages the doctors receive as CRITICAL were hover-only. A range notice (INFO, « not an
   * emergency in itself ») is left out when the same system raised a stronger alert, which it would
   * contradict. The severities are the server's (NewbornAlertRules); nothing is re-judged here.
   */
  newbornAlertsToRead(a: NewbornAssessmentResponse): NewbornAlert[] {
    const alerts = a.alerts ?? [];
    const raised = new Set(
      alerts.filter((alert) => alert.severity !== 'INFO' && alert.type).map((alert) => alert.type),
    );
    return alerts
      .filter((alert) => alert.severity !== 'INFO' || !alert.type || !raised.has(alert.type))
      .slice()
      .sort((x, y) => newbornSeverityRank(x.severity) - newbornSeverityRank(y.severity));
  }

  /**
   * QA D2581 (r65): one chip per system, at its most severe alert. A range notice (INFO) is read as
   * its sentence and never makes a chip: a green « Cardiovasculaire » beside a red one read as normal.
   */
  newbornAlertChips(a: NewbornAssessmentResponse): { type: string; severity: string }[] {
    const bySystem = new Map<string, string>();
    for (const alert of a.alerts ?? []) {
      if (alert.severity === 'INFO' || !alert.type) continue;
      const current = bySystem.get(alert.type);
      if (!current || newbornSeverityRank(alert.severity) < newbornSeverityRank(current)) {
        bySystem.set(alert.type, alert.severity);
      }
    }
    return [...bySystem.entries()]
      .map(([type, severity]) => ({ type, severity }))
      .sort((x, y) => newbornSeverityRank(x.severity) - newbornSeverityRank(y.severity));
  }

  /** QA D2581: a sentence is coloured by its own severity; a range notice stays plain. */
  newbornSentenceClass(alert: NewbornAlert): string {
    if (alert.severity === 'URGENT' || this.isNewbornDangerSign(alert))
      return 'risk-badge risk-high';
    if (alert.severity === 'CAUTION' || this.isNewbornValueCheck(alert)) {
      return 'risk-badge risk-moderate';
    }
    return '';
  }

  readonly newbornDangerSigns = NEWBORN_DANGER_SIGNS;

  /** CR-05: a row where nobody looked says so; it never reads as "absent". */
  anyDangerSignLookedAt(a: NewbornAssessmentResponse): boolean {
    return NEWBORN_DANGER_SIGNS.some(
      (sign) => a[sign.field] === 'PRESENT' || a[sign.field] === 'ABSENT',
    );
  }

  dangerSignObservationKey(observation: NewbornDangerSignObservation | undefined): string {
    if (observation === 'PRESENT') return 'POSTPARTUM.DANGER_PRESENT';
    if (observation === 'ABSENT') return 'POSTPARTUM.DANGER_ABSENT';
    return 'POSTPARTUM.DANGER_NOT_ASSESSED';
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

  apgarSummary(a: NewbornAssessmentResponse): string {
    const parts = [a.apgarOneMinute, a.apgarFiveMinute, a.apgarTenMinute];
    return parts.map((v) => (v === null || v === undefined ? '—' : String(v))).join(' / ');
  }

  /* ── Mental-health screening ── */

  retryScreenings(): void {
    const patient = this.patient();
    if (patient) this.loadScreenings(patient.id);
  }

  /** A safety-item answer nobody on the care team has yet signed off. */
  needsAcknowledgement(r: ProResponse): boolean {
    return r.criticalItemPositive && !r.acknowledgedAt;
  }

  openScreening(event?: Event): void {
    this.dialogOpener = (event?.currentTarget as HTMLElement) ?? null;
    this.screeningAnswers.set({});
    this.screeningNotes = '';
    this.screeningAdministeredAt = nowLocalDatetime();
    this.screeningLanguage = this.translate.getCurrentLang() || '';
    this.showScreeningModal.set(true);
    this.screeningScope.opened();
    this.loadInstrument(this.screeningLanguage);
    this.focusDialogSoon(() => this.screeningDialog()?.nativeElement);
  }

  closeScreening(): void {
    this.showScreeningModal.set(false);
    this.restoreOpenerFocus();
  }

  /**
   * Same instrument, other loaded language. Answers survive the switch: the
   * structure is identical in every language, so item 3 / option 2 means the
   * same thing whichever wording the mother was read.
   */
  changeScreeningLanguage(language: string): void {
    this.screeningLanguage = language;
    this.loadInstrument(language);
  }

  screeningUnanswered(): number[] {
    const instrument = this.screeningInstrument();
    return instrument ? unansweredItems(instrument, this.screeningAnswers()) : [];
  }

  /**
   * The id of the first radio of each item (of `only`, when given) in the
   * screening form — the control a refusal marks for that item.
   */
  private screeningItemIds(instrument: ProInstrumentView, only?: readonly number[]): string[] {
    return instrument.items
      .filter((item) => !only || only.includes(item.itemNo))
      .filter((item) => item.options.length > 0)
      .map((item) => `${SCREENING_ID_PREFIX}-item-${item.itemNo}-opt-${item.options[0].optionNo}`);
  }

  submitScreening(): void {
    const patient = this.patient();
    const instrument = this.screeningInstrument();
    if (!patient || !instrument) return;
    // Every item or nothing: a partial EPDS has no validated cutoff, and the
    // server would refuse it anyway — better to say which ones are missing.
    const missing = this.screeningUnanswered();
    const allItems = this.screeningItemIds(instrument);
    if (missing.length > 0) {
      // QA D1306 (round 28): each unanswered item is marked, not only a toast.
      refuseFields(
        this.host.nativeElement,
        this.screeningItemIds(instrument, missing),
        allItems,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.warning(this.translate.instant('PRO.INCOMPLETE', { items: missing.join(', ') }));
      return;
    }
    refuseFields(this.host.nativeElement, [], allItems, '');
    const settle = this.late.beginSave(this.screeningSaving, this.screeningScope, () =>
      this.reloadIfShown(patient.id),
    );
    this.screeningService
      .record(patient.id, {
        instrumentCode: instrument.code,
        language: instrument.language,
        answers: this.screeningAnswers(),
        // #948 review: wall clock in the picker, UTC on the server (which
        // defaults it to its own UTC now when left empty).
        administeredAt: this.screeningAdministeredAt
          ? toServerDateTime(this.screeningAdministeredAt)
          : undefined,
        notes: this.screeningNotes.trim() || undefined,
      })
      .subscribe({
        next: (created) =>
          // A positive screen, or a safety item answered yes, is to be acted on now.
          settle(
            created.criticalItemPositive || created.screenPositive ? 'action-needed' : 'saved',
            () => {
              this.closeScreening();
              this.screenings.update((list) => [created, ...list]);
              // A read still on its way was asked before the save: asked again (third review of #1809).
              if (this.screeningsLoading()) this.loadScreenings(patient.id);
              this.loadSchedule(patient.id);
              if (created.criticalItemPositive) {
                this.toast.error(this.translate.instant('PRO.SAVED_CRITICAL'));
              } else if (created.screenPositive) {
                this.toast.warning(this.translate.instant('PRO.SAVED_POSITIVE'));
              } else {
                this.toast.success(this.translate.instant('PRO.SAVED'));
              }
            },
          ),
        error: (err: unknown) =>
          settle('failed', () => {
            this.toast.error(refusalReason(err) ?? this.translate.instant('PRO.SAVE_ERROR'));
          }),
      });
  }

  openAcknowledge(r: ProResponse, event?: Event): void {
    this.dialogOpener = (event?.currentTarget as HTMLElement) ?? null;
    this.ackTarget.set(r);
    this.ackNote = '';
    this.showAckModal.set(true);
    this.ackScope.opened();
    this.focusDialogSoon(() => this.ackDialog()?.nativeElement);
  }

  closeAcknowledge(): void {
    this.showAckModal.set(false);
    this.ackTarget.set(null);
    this.restoreOpenerFocus();
  }

  /* ── Dialog focus: move in on open, cycle on Tab, restore on close ── */

  trapTab(event: KeyboardEvent, dialog: HTMLElement): void {
    const focusables = Array.from(
      dialog.querySelectorAll<HTMLElement>(
        'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])',
      ),
    ).filter((el) => !el.hasAttribute('disabled'));
    if (focusables.length === 0) return;
    const first = focusables[0];
    const last = focusables[focusables.length - 1];
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  }

  private focusDialogSoon(resolve: () => HTMLElement | undefined): void {
    // The dialog renders on the next change-detection pass.
    setTimeout(() => resolve()?.focus(), 0);
  }

  private restoreOpenerFocus(): void {
    this.dialogOpener?.focus();
    this.dialogOpener = null;
  }

  submitAcknowledge(): void {
    const patient = this.patient();
    const target = this.ackTarget();
    if (!patient || !target) return;
    if (this.late.refuses(this.ackScope)) return;
    const settle = this.late.beginSave(this.ackSaving, this.ackScope, () =>
      this.reloadIfShown(patient.id),
    );
    this.screeningService.acknowledge(patient.id, target.id, this.ackNote).subscribe({
      next: (updated) =>
        settle('saved', () => {
          this.closeAcknowledge();
          this.screenings.update((list) => list.map((r) => (r.id === updated.id ? updated : r)));
          // A read still on its way was asked before the save: asked again (third review of #1809).
          if (this.screeningsLoading()) this.loadScreenings(patient.id);
          this.loadSchedule(patient.id);
          this.toast.success(this.translate.instant('PRO.ACKNOWLEDGED'));
        }),
      error: (err: unknown) =>
        settle('failed', () => {
          // "Already acknowledged by a colleague" and "reload and retry" are the
          // usual refusals; both mean the row on screen is stale, so re-fetch.
          this.toast.error(refusalReason(err) ?? this.translate.instant('PRO.ACKNOWLEDGE_ERROR'));
          this.loadScreenings(patient.id);
        }),
    });
  }
}

/** QA D2581: the order alerts are read in, most severe first (NewbornAlertSeverity). */
function newbornSeverityRank(severity: string | null | undefined): number {
  switch (severity) {
    case 'URGENT':
      return 0;
    case 'CAUTION':
      return 1;
    case 'INFO':
      return 2;
    default:
      return 3;
  }
}
