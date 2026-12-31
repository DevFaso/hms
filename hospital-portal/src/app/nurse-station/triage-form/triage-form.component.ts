import { ClinicalRulesService } from '../../services/clinical-rules.service';
import { RoleContextService } from '../../core/role-context.service';
import { refusalReason } from '../../shared/refusal-reason';
import {
  announceNewbornWarning,
  announcePostpartumWarning,
  announceHypertensionWarning,
  announceMaternalWarning,
} from '../../shared/newborn-vital-alerts';
import { OrganDamageSymptomsComponent } from '../../shared/organ-damage-symptoms/organ-damage-symptoms.component';
import { OrganDamageSymptom } from '../../shared/organ-damage-symptoms';
import { MaternalConcernsComponent } from '../../shared/maternal-concerns/maternal-concerns.component';
import { MaternalConcern } from '../../shared/maternal-concerns';
import {
  Component,
  EventEmitter,
  Input,
  Output,
  inject,
  signal,
  computed,
  ChangeDetectionStrategy,
  DestroyRef,
  ElementRef,
} from '@angular/core';
import { firstImplausibleVital, type VitalSignField } from '../../shared/vital-sign-limits';
import { refuseFields, type FieldRefusal } from '../../shared/forms/invalid-fields';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  EncounterService,
  EncounterResponse,
  TriageSubmissionRequest,
  TriageSubmissionResponse,
} from '../../services/encounter.service';
import { ToastService } from '../../core/toast.service';
import { RovingFocusDirective } from '../../shared/a11y/roving-focus.directive';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import { escapeDiscardConfirmed } from '../../shared/a11y/escape-keeps-typed-text';
import { PatientService } from '../../services/patient.service';
import { offersFundalHeight, offersMaternalConcerns } from '../../shared/patient-measures';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';
import { unreadableNumberIn } from '../../shared/forms/number-entry';
type ConsciousnessOption = 'ALERT' | 'NEW_CONFUSION' | 'VOICE' | 'PAIN' | 'UNRESPONSIVE';

/** Each bounded reading of the form and the id of its input. */
const TRIAGE_VITAL_INPUTS: readonly (readonly [VitalSignField, string])[] = [
  ['temperatureCelsius', 'temperature'],
  ['heartRateBpm', 'heartRate'],
  ['respiratoryRateBpm', 'respiratoryRate'],
  ['systolicBpMmHg', 'systolicBp'],
  ['diastolicBpMmHg', 'diastolicBp'],
  ['spo2Percent', 'spo2'],
  ['weightKg', 'weight'],
  ['heightCm', 'height'],
];
const TRIAGE_VITAL_IDS = TRIAGE_VITAL_INPUTS.map(([, id]) => id);
/** The inputs of the vital signs {@link TriageFormComponent.hasVitalSign} reads (one of them is required). */
const REQUIRED_VITAL_IDS = TRIAGE_VITAL_IDS.slice(0, 6);

@Component({
  selector: 'app-triage-form',
  standalone: true,
  imports: [
    NumberEntryDirective,
    SubmitGuardDirective,
    OrganDamageSymptomsComponent,
    MaternalConcernsComponent,
    CommonModule,
    FormsModule,
    TranslatePipe,
    RovingFocusDirective,
    ModalDialogDirective,
  ],
  templateUrl: './triage-form.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './triage-form.component.scss',
})
export class TriageFormComponent {
  /**
   * QA D179: the chief complaint given at check-in is carried into the form,
   * so the nurse confirms or refines it instead of retyping it.
   */
  @Input() set encounter(value: EncounterResponse | null) {
    this._encounter = value;
    this.loadPatientSex(value);
    if (value?.chiefComplaint && !this.chiefComplaint()) {
      this.chiefComplaint.set(value.chiefComplaint);
    }
  }
  get encounter(): EncounterResponse | null {
    return this._encounter;
  }
  private _encounter: EncounterResponse | null = null;
  @Output() dismissed = new EventEmitter<void>();
  @Output() triageCompleted = new EventEmitter<TriageSubmissionResponse>();

  private readonly encounterService = inject(EncounterService);
  private readonly patientService = inject(PatientService);

  /**
   * QA D1077: the patient's recorded sex, read once per encounter. A fundal
   * height is not offered (nor sent) for a patient recorded as male.
   */
  readonly patientGender = signal<string | null>(null);
  readonly showFundalHeight = computed(() => offersFundalHeight(this.patientGender()));
  /**
   * The « Grossesse ou post-partum » block is offered unless the patient is recorded male; never
   * hidden on age (the form does not know of a pregnancy or postpartum record: review of #1948).
   */
  readonly showMaternalConcerns = computed(() => offersMaternalConcerns(this.patientGender()));

  private loadPatientSex(value: EncounterResponse | null): void {
    this.patientGender.set(null);
    if (!value?.patientId) return;
    const asked = value.patientId;
    this.patientService
      .getById(asked, value.hospitalId || undefined)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (p) => {
          if (this._encounter?.patientId === asked) {
            this.patientGender.set(p?.gender ?? null);
            this.dropWhatIsNoLongerOffered();
          }
        },
        // Unknown sex keeps the field: the server refuses it for a male patient.
        error: () => undefined,
      });
  }

  /**
   * QA r128: what was ticked or typed before the patient's sex was read does not stay behind a block
   * the form then hides (it counted as an answer, and was sent). The save filters it again.
   */
  private dropWhatIsNoLongerOffered(): void {
    if (!this.showMaternalConcerns()) this.maternalConcerns.set([]);
    if (!this.showFundalHeight()) this.fundalHeightCm.set(null);
  }

  /** The maternal concerns the save sends: none from a block the form does not show. */
  private offeredMaternalConcerns(): MaternalConcern[] {
    return this.showMaternalConcerns() ? this.maternalConcerns() : [];
  }
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly clinicalRules = inject(ClinicalRulesService);
  private readonly ruleScope = inject(RoleContextService);
  /**
   * V356: a warning's « provisoire » sentence follows this hospital's sign-off of its rule (« validée le … »).
   * The hospital's statuses are read once, as the page opens; until then the fixed wording stays.
   */
  private readonly ruleStatus = (ruleKey: string): string | null =>
    this.clinicalRules.statusSentence(
      this.ruleScope.effectiveHospitalIdForRequest(),
      ruleKey,
      this.translate,
    );
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /* ── Vital signs ────────────────────────── */
  temperatureCelsius = signal<number | null>(null);
  heartRateBpm = signal<number | null>(null);
  respiratoryRateBpm = signal<number | null>(null);
  systolicBpMmHg = signal<number | null>(null);
  diastolicBpMmHg = signal<number | null>(null);
  spo2Percent = signal<number | null>(null);
  weightKg = signal<number | null>(null);
  heightCm = signal<number | null>(null);
  painScale = signal<number | null>(null);
  /** r54 (provisional): the optional organ-damage signs, read by the server's severe-pressure rule. */
  organDamageSymptoms = signal<OrganDamageSymptom[]>([]);
  /** Policy 2026-11-20 (provisional): the maternal score's optional additional concerns, read by the server. */
  maternalConcerns = signal<MaternalConcern[]>([]);
  /** QA D1031: the antenatal fundal height, in cm (optional). */
  fundalHeightCm = signal<number | null>(null);

  /* ── NEWS2 parameters (P3 #25b) ─────────── */
  onOxygen = signal(false);
  consciousnessLevel = signal<ConsciousnessOption | ''>('');
  readonly consciousnessOptions: ConsciousnessOption[] = [
    'ALERT',
    'NEW_CONFUSION',
    'VOICE',
    'PAIN',
    'UNRESPONSIVE',
  ];

  /* ── Clinical assessment ────────────────── */
  chiefComplaint = signal('');
  /** QA D1158: never preset (an untouched form reached the doctor as ESI 3); the nurse picks it. */
  esiScore = signal<number | null>(null);
  fallRisk = signal(false);
  fallRiskScore = signal<number | null>(null);

  /* ── Rooming ────────────────────────────── */
  roomAssignment = signal('');

  /* ── UI state ───────────────────────────── */
  saving = signal(false);

  /**
   * Localised once at construction. Kept as a stable array (not a getter) because
   * the template tracks each option by identity; the form is re-created per
   * encounter, so a language switch is picked up on the next open.
   */
  private readonly destroyRef = inject(DestroyRef);

  /**
   * Built once, then rebuilt only when ngx-translate reports a language (or a
   * late-arriving translation file) — never inside change detection, so the
   * array keeps its identity for the template's tracking and a first paint
   * ahead of the language file does not freeze raw keys for the form's life.
   */
  private esiOptionsCache = this.buildEsiOptions();

  get esiOptions(): { value: number; label: string }[] {
    return this.esiOptionsCache;
  }

  private buildEsiOptions(): { value: number; label: string }[] {
    return [1, 2, 3, 4, 5].map((value) => ({
      value,
      label: this.translate.instant(`TRIAGE.ESI_OPTION_${value}`) as string,
    }));
  }

  constructor() {
    // V356: the hospital's rule statuses, for the warnings' « provisoire » sentences.
    this.clinicalRules.ensureLoaded(this.ruleScope.effectiveHospitalIdForRequest());
    this.translate.onLangChange
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => (this.esiOptionsCache = this.buildEsiOptions()));
  }

  /**
   * Review of #971: Escape closes the dialog only while nothing has been
   * typed; once vitals are entered it would throw them away, so it is ignored
   * (the Close button still closes).
   */
  onEscape(): void {
    // QA D1285: "Abandonner le texte" sends the Escape on; it closes, whatever was entered.
    if (escapeDiscardConfirmed() || !this.hasEntries()) this.dismissed.emit();
  }

  hasEntries(): boolean {
    const vitals = [
      this.temperatureCelsius(),
      this.heartRateBpm(),
      this.respiratoryRateBpm(),
      this.systolicBpMmHg(),
      this.diastolicBpMmHg(),
      this.spo2Percent(),
      this.weightKg(),
      this.heightCm(),
      this.painScale(),
      this.fundalHeightCm(),
      this.fallRiskScore(),
    ];
    return (
      vitals.some((v) => v !== null) ||
      !!this.consciousnessLevel() ||
      this.organDamageSymptoms().length > 0 ||
      this.maternalConcerns().length > 0 ||
      this.onOxygen() ||
      this.fallRisk() ||
      !!this.roomAssignment().trim() ||
      this.chiefComplaint().trim() !== (this.encounter?.chiefComplaint ?? '').trim()
    );
  }

  /** QA D1158: a triage records at least one measured vital sign. */
  hasVitalSign(): boolean {
    return [
      this.temperatureCelsius(),
      this.heartRateBpm(),
      this.respiratoryRateBpm(),
      this.systolicBpMmHg(),
      this.diastolicBpMmHg(),
      this.spo2Percent(),
    ].some((v) => v !== null && v !== undefined && `${v}`.trim() !== '');
  }

  private esiChosen(): boolean {
    const esi = this.esiScore();
    return esi !== null && esi >= 1 && esi <= 5;
  }

  get canSubmit(): boolean {
    return !!this.encounter?.id && this.esiChosen() && this.hasVitalSign() && !this.saving();
  }

  /**
   * QA D1158: why "Soumettre le triage" refuses, for the submit guard.
   * QA D1277 (D1256 class, round 27): every gap on the FIRST press. The rule
   * "at least one vital sign" is returned first and the guard names the blank
   * ESI with it ("Champs obligatoires manquants : Score ESI. Saisissez au
   * moins un signe vital…"); it used to say the ESI alone, and the vital-sign
   * rule only on the next press.
   */
  submitBlockReason(): string | boolean {
    if (!this.hasVitalSign() && !this.vitalUnreadable())
      return this.translate.instant('TRIAGE.VITAL_REQUIRED') as string;
    return !this.encounter?.id || !this.esiChosen();
  }

  /**
   * QA R110 (R110-04 class): a vital sign typed as text that is not a number ("37e") is a reading the
   * nurse gave, refused as not a number by the shared check; the triage does not also say "enter at least
   * one vital sign" for it (one message at a time).
   */
  private vitalUnreadable(): boolean {
    return REQUIRED_VITAL_IDS.some((id) => unreadableNumberIn(this.host.nativeElement, id));
  }

  /** The fields the submit guard marks, matching {@link submitBlockReason}: each blank one. */
  submitGuardFieldIds(): string[] {
    return [
      ...(this.esiChosen() ? [] : ['esiScore']),
      ...(this.hasVitalSign() || this.vitalUnreadable() ? [] : ['temperature']),
    ];
  }

  private boundedReadings(): Partial<Record<VitalSignField, number | null>> {
    return {
      temperatureCelsius: this.temperatureCelsius(),
      heartRateBpm: this.heartRateBpm(),
      respiratoryRateBpm: this.respiratoryRateBpm(),
      systolicBpMmHg: this.systolicBpMmHg(),
      diastolicBpMmHg: this.diastolicBpMmHg(),
      spo2Percent: this.spo2Percent(),
      weightKg: this.weightKg(),
      heightCm: this.heightCm(),
    };
  }

  /** Each reading outside its bounds, with its own "between min and max" message. */
  private implausibleRefusals(
    readings: Partial<Record<VitalSignField, number | null>>,
  ): FieldRefusal[] {
    return TRIAGE_VITAL_INPUTS.flatMap(([field, id]) => {
      const limit = firstImplausibleVital({ [field]: readings[field] });
      if (!limit) return [];
      const message = this.translate.instant(limit.messageKey, {
        min: limit.min,
        max: limit.max,
      });
      return [{ id, message }];
    });
  }

  submit(): void {
    if (!this.encounter?.id) {
      this.toast.error(this.translate.instant('TRIAGE.NO_ENCOUNTER_SELECTED'));
      return;
    }
    const esiScore = this.esiScore();
    // QA D1158: the submit guard says why first; nothing empty is ever sent.
    if (esiScore === null || !this.hasVitalSign()) return;

    const readings = this.boundedReadings();
    const implausible = firstImplausibleVital(readings);
    if (implausible) {
      // QA D1306 (round 28): every implausible reading is marked, not only a toast.
      refuseFields(this.host.nativeElement, this.implausibleRefusals(readings), TRIAGE_VITAL_IDS);
      this.toast.error(
        this.translate.instant(implausible.messageKey, {
          min: implausible.min,
          max: implausible.max,
        }),
      );
      return;
    }
    refuseFields(this.host.nativeElement, [], TRIAGE_VITAL_IDS, '');

    this.saving.set(true);

    const request: TriageSubmissionRequest = {
      esiScore,
      chiefComplaint: this.chiefComplaint() || undefined,
      temperatureCelsius: this.temperatureCelsius() ?? undefined,
      heartRateBpm: this.heartRateBpm() ?? undefined,
      respiratoryRateBpm: this.respiratoryRateBpm() ?? undefined,
      systolicBpMmHg: this.systolicBpMmHg() ?? undefined,
      diastolicBpMmHg: this.diastolicBpMmHg() ?? undefined,
      spo2Percent: this.spo2Percent() ?? undefined,
      weightKg: this.weightKg() ?? undefined,
      heightCm: this.heightCm() ?? undefined,
      onOxygen: this.onOxygen(),
      consciousnessLevel: this.consciousnessLevel() || undefined,
      painScale: this.painScale() ?? undefined,
      organDamageSymptoms: this.organDamageSymptoms().length
        ? this.organDamageSymptoms()
        : undefined,
      // QA r128: a concern ticked before the patient was read as male is hidden, so it is not sent.
      maternalConcerns: this.offeredMaternalConcerns().length
        ? this.offeredMaternalConcerns()
        : undefined,
      fundalHeightCm: this.showFundalHeight() ? (this.fundalHeightCm() ?? undefined) : undefined,
      fallRisk: this.fallRisk() || undefined,
      fallRiskScore: this.fallRiskScore() ?? undefined,
      roomAssignment: this.roomAssignment() || undefined,
    };

    this.encounterService.submitTriage(this.encounter.id, request).subscribe({
      next: (response) => {
        this.saving.set(false);
        this.toast.success(this.translate.instant('TRIAGE.COMPLETED'));
        // QA D1564: a newborn's triage set is judged against the newborn bands; saved, and warned.
        announceNewbornWarning(
          response?.newbornAlerts,
          this.toast,
          this.translate,
          this.encounter?.patientFullName || this.encounter?.patientName,
          this.ruleStatus,
        );
        // QA D1890: a mother's severe pressure after birth; saved, and warned (URGENT).
        announcePostpartumWarning(
          response?.postpartumAlerts,
          this.toast,
          this.translate,
          this.encounter?.patientFullName || this.encounter?.patientName,
          this.ruleStatus,
        );
        // r54: an adult's severe pressure; saved, and warned (a recheck; URGENT with a sign of organ damage).
        announceHypertensionWarning(
          response?.hypertensionAlerts,
          this.toast,
          this.translate,
          this.encounter?.patientFullName || this.encounter?.patientName,
          this.ruleStatus,
        );
        // Policy 2026-11-20 (provisional): a pregnant or postpartum woman's maternal early warning; saved, and warned.
        announceMaternalWarning(
          response?.maternalAlerts,
          this.toast,
          this.translate,
          this.encounter?.patientFullName || this.encounter?.patientName,
          this.ruleStatus,
        );
        this.triageCompleted.emit(response);
      },
      error: (err) => {
        this.saving.set(false);
        const msg = refusalReason(err) ?? this.translate.instant('TRIAGE.SUBMIT_FAILED');
        this.toast.error(msg);
      },
    });
  }
}
