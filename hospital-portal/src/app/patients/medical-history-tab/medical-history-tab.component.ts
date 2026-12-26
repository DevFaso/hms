import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import {
  ElementRef,
  Component,
  Input,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import {
  MedicalHistoryService,
  FamilyHistoryRequest,
  FamilyHistoryResponse,
  ImmunizationRequest,
  ImmunizationResponse,
  SocialHistoryRequest,
  SocialHistoryResponse,
} from '../../services/medical-history.service';
import { AuthService } from '../../auth/auth.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { PEV_VACCINES, pevCvx } from './pev-cvx';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { hasClinicalContent } from '../../shared/forms/clinical-content';
import { refusalReason } from '../../shared/refusal-reason';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { DashPipe } from '../../shared/pipes/dash.pipe';
import { missingRequiredMessage } from '../../shared/required-fields';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { injectUnreadableNumberCheck } from '../../shared/forms/number-entry';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';
/** QA D1425: the vaccination form's fields checked before sending. */
const IMMUNIZATION_CHECKED_IDS = ['im-display', 'im-date', 'im-dose', 'im-total', 'im-next-due'];

/** QA D1148: what a social-history version records; one of them is required. */
const SOCIAL_CONTENT_FIELDS = [
  'tobaccoUse',
  'tobaccoType',
  'tobaccoPacksPerDay',
  'alcoholUse',
  'alcoholFrequency',
  'alcoholDrinksPerWeek',
  'recreationalDrugUse',
  'drugTypesUsed',
  'exerciseFrequency',
  'dietType',
  'occupation',
  'employmentStatus',
  'livingArrangement',
  'housingStability',
  'preferredLanguage',
  'interpreterNeeded',
  'feelsSafeAtHome',
  'abuseHistory',
  'socialIsolationRisk',
  'stressLevel',
  'mentalHealthSupport',
  'additionalNotes',
] as const;
type HistorySection = 'social' | 'family' | 'immunizations';
type FamilyFilter = 'all' | 'genetic' | 'screening-needed';

/**
 * Staff-facing structured medical history (social / family / immunizations)
 * against /medical-history. Reads are limited to DOCTOR/NURSE/MIDWIFE/
 * LAB_SCIENTIST/PHARMACIST on the backend — admins can only delete, so this
 * tab is hidden from them entirely.
 */
@Component({
  selector: 'app-medical-history-tab',
  standalone: true,
  imports: [
    NumberEntryDirective,
    DateFieldDirective,
    DateTimePipe,
    DashPipe,
    KeyLabelPipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    EnumLabelPipe,
  ],
  templateUrl: './medical-history-tab.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './medical-history-tab.component.scss',
})
export class MedicalHistoryTabComponent implements OnInit {
  @Input({ required: true }) patientId = '';

  /** Refuses a number field holding text the browser cannot read (shared/forms/number-entry.ts). */
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly historyService = inject(MedicalHistoryService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject(ElementRef<HTMLElement>);

  /** Social/family writes; immunization writes additionally allow PHARMACIST. */
  readonly canEditSocialFamily = computed(
    () =>
      !!this.hospitalId() &&
      this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE']),
  );
  readonly canEditImmunizations = computed(
    () =>
      !!this.hospitalId() &&
      this.roleContext.hasAnyActiveRole([
        'ROLE_DOCTOR',
        'ROLE_NURSE',
        'ROLE_MIDWIFE',
        'ROLE_PHARMACIST',
      ]),
  );
  /** mark-reminder-sent ∩ read roles. */
  readonly canMarkReminder = computed(
    () => !!this.hospitalId() && this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_NURSE']),
  );

  /**
   * QA r120 D-3: an entry is changed at the hospital that recorded it; the server refuses the save
   * anywhere else. The comparison is on the id; a row with no hospital id is local, as in the chart.
   */
  isRecordedElsewhere(row: { hospitalId?: string }): boolean {
    const mine = this.hospitalId();
    return !!row.hospitalId && !!mine && row.hospitalId !== mine;
  }

  canChangeFamily(row: { hospitalId?: string }): boolean {
    return this.canEditSocialFamily() && !this.isRecordedElsewhere(row);
  }

  canChangeImmunization(row: { hospitalId?: string }): boolean {
    return this.canEditImmunizations() && !this.isRecordedElsewhere(row);
  }

  canMarkReminderFor(row: { hospitalId?: string }): boolean {
    return this.canMarkReminder() && !this.isRecordedElsewhere(row);
  }

  section = signal<HistorySection>('social');

  /* ── Social ── */
  currentSocial = signal<SocialHistoryResponse | null>(null);
  socialVersions = signal<SocialHistoryResponse[]>([]);
  socialLoading = signal(false);
  showSocialModal = signal(false);
  socialSaving = signal(false);
  /**
   * Values offered for the patient's preferred language.
   *
   * <p>Stored as the IETF tag so the backend can act on it: PatientLanguage
   * routes reminders by exactly these. Bambara, Dioula and Moore are offered
   * without a message bundle behind them — recording the need is the only way
   * anyone finds out a bundle is worth commissioning, and the backend falls
   * back to the hospital's configured language for them rather than dropping
   * the message.
   */
  readonly preferredLanguages: string[] = ['fr', 'en', 'es', 'bm', 'dyu', 'mos'];

  socialForm: SocialHistoryRequest = this.emptySocialForm();

  /* ── Family ── */
  familyFilter = signal<FamilyFilter>('all');
  familyEntries = signal<FamilyHistoryResponse[]>([]);
  familyLoading = signal(false);
  showFamilyModal = signal(false);
  editingFamilyId = signal<string | null>(null);
  familySaving = signal(false);
  familyForm: FamilyHistoryRequest = this.emptyFamilyForm();

  /* ── Immunizations ── */
  immunizations = signal<ImmunizationResponse[]>([]);
  immunizationsLoading = signal(false);
  showImmunizationModal = signal(false);
  editingImmunizationId = signal<string | null>(null);
  immunizationSaving = signal(false);
  immunizationForm: ImmunizationRequest = this.emptyImmunizationForm();
  reminderBusyId = signal<string | null>(null);

  /** Soft-deleted rows come back from the API — filter them here. */
  readonly activeImmunizations = computed(() =>
    this.immunizations().filter((i) => i.active !== false),
  );
  readonly overdueCount = computed(
    () => this.activeImmunizations().filter((i) => this.isOverdue(i)).length,
  );

  ngOnInit(): void {
    this.loadSection();
  }

  setSection(section: HistorySection): void {
    this.section.set(section);
    this.loadSection();
  }

  private loadSection(): void {
    switch (this.section()) {
      case 'social':
        this.loadSocial();
        break;
      case 'family':
        this.loadFamily();
        break;
      case 'immunizations':
        this.loadImmunizations();
        break;
    }
  }

  private hospitalId(): string {
    return this.roleContext.effectiveHospitalIdForRequest() ?? '';
  }

  private todayIso(): string {
    const d = new Date();
    const pad = (n: number): string => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  }

  /* ── Social ── */

  loadSocial(): void {
    this.socialLoading.set(true);
    this.historyService.currentSocialHistory(this.patientId).subscribe({
      next: (current) => {
        // None: an empty body (QA D1082 class: 204 No Content), read as null.
        this.currentSocial.set(current && current.id ? current : null);
        this.socialLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('MED_HISTORY.SOCIAL_LOAD_ERROR'));
        this.socialLoading.set(false);
      },
    });
    this.historyService.socialHistoryForPatient(this.patientId).subscribe({
      next: (versions) => this.socialVersions.set(versions ?? []),
      error: () => this.socialVersions.set([]),
    });
  }

  emptySocialForm(): SocialHistoryRequest {
    return { patientId: '', hospitalId: '', recordedDate: this.todayIso() };
  }

  openSocialForm(): void {
    const current = this.currentSocial();
    // Spread the full current record so unedited fields survive the new
    // version — the backend "create" supersedes the previous record.
    this.socialForm = current
      ? {
          ...current,
          patientId: this.patientId,
          hospitalId: this.hospitalId(),
          recordedDate: this.todayIso(),
        }
      : {
          ...this.emptySocialForm(),
          patientId: this.patientId,
          hospitalId: this.hospitalId(),
        };
    this.showSocialModal.set(true);
  }

  closeSocialModal(): void {
    this.showSocialModal.set(false);
  }

  submitSocial(): void {
    if (!this.hospitalId()) return;
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers()) return;
    if (!this.socialForm.patientId || !this.socialForm.recordedDate) return;
    if (!hasClinicalContent(this.socialForm, SOCIAL_CONTENT_FIELDS)) {
      // QA D1148: an empty version was stored and superseded the record.
      refuseFields(
        this.host.nativeElement,
        ['sh-occupation'],
        ['sh-occupation'],
        this.translate.instant('MED_HISTORY.SOCIAL_EMPTY'),
      );
      return;
    }
    refuseFields(this.host.nativeElement, [], ['sh-occupation'], '');
    this.socialForm.recordedByStaffId = this.auth.getUserProfile()?.staffId ?? undefined;
    this.socialSaving.set(true);
    this.historyService.createSocialHistory(this.socialForm).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('MED_HISTORY.SOCIAL_SAVED'));
        this.socialSaving.set(false);
        this.closeSocialModal();
        this.loadSocial();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('MED_HISTORY.SOCIAL_SAVE_ERROR'),
        );
        this.socialSaving.set(false);
      },
    });
  }

  /* ── Family ── */

  setFamilyFilter(filter: FamilyFilter): void {
    this.familyFilter.set(filter);
    this.loadFamily();
  }

  loadFamily(): void {
    this.familyLoading.set(true);
    const filter = this.familyFilter();
    const source =
      filter === 'genetic'
        ? this.historyService.geneticFamilyHistory(this.patientId)
        : filter === 'screening-needed'
          ? this.historyService.screeningNeededFamilyHistory(this.patientId)
          : this.historyService.familyHistoryForPatient(this.patientId);
    source.subscribe({
      next: (entries) => {
        this.familyEntries.set((entries ?? []).filter((e) => e.active !== false));
        this.familyLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('MED_HISTORY.FAMILY_LOAD_ERROR'));
        this.familyLoading.set(false);
      },
    });
  }

  emptyFamilyForm(): FamilyHistoryRequest {
    return {
      patientId: '',
      hospitalId: '',
      recordedDate: this.todayIso(),
      relationship: '',
      conditionDisplay: '',
    };
  }

  openCreateFamily(): void {
    this.familyForm = {
      ...this.emptyFamilyForm(),
      patientId: this.patientId,
      hospitalId: this.hospitalId(),
    };
    this.editingFamilyId.set(null);
    this.showFamilyModal.set(true);
  }

  openEditFamily(entry: FamilyHistoryResponse): void {
    if (this.isRecordedElsewhere(entry)) return;
    // PUT is a full replace — round-trip the complete record.
    this.familyForm = {
      ...entry,
      patientId: entry.patientId,
      hospitalId: entry.hospitalId ?? this.hospitalId(),
      recordedDate: entry.recordedDate ?? this.todayIso(),
      relationship: entry.relationship ?? '',
      conditionDisplay: entry.conditionDisplay ?? '',
    };
    this.editingFamilyId.set(entry.id);
    this.showFamilyModal.set(true);
  }

  closeFamilyModal(): void {
    this.showFamilyModal.set(false);
  }

  submitFamily(): void {
    if (!this.hospitalId()) return;
    const form = this.familyForm;
    if (!form.relationship.trim() || !form.conditionDisplay.trim()) {
      // QA D1358: name the blank fields, not a fixed list.
      this.toast.error(
        missingRequiredMessage(this.translate, [
          { labelKey: 'MED_HISTORY.RELATIONSHIP', value: form.relationship },
          { labelKey: 'MED_HISTORY.CONDITION', value: form.conditionDisplay },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED'),
      );
      return;
    }
    form.recordedByStaffId = this.auth.getUserProfile()?.staffId ?? form.recordedByStaffId;
    this.familySaving.set(true);
    const editingId = this.editingFamilyId();
    const op = editingId
      ? this.historyService.updateFamilyHistory(editingId, form)
      : this.historyService.createFamilyHistory(form);
    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(
            editingId ? 'MED_HISTORY.FAMILY_UPDATED' : 'MED_HISTORY.FAMILY_CREATED',
          ),
        );
        this.familySaving.set(false);
        this.closeFamilyModal();
        this.loadFamily();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('MED_HISTORY.FAMILY_SAVE_ERROR'),
        );
        this.familySaving.set(false);
      },
    });
  }

  /* ── Immunizations ── */

  loadImmunizations(): void {
    this.immunizationsLoading.set(true);
    this.historyService.immunizationsForPatient(this.patientId).subscribe({
      next: (list) => {
        this.immunizations.set(list ?? []);
        this.immunizationsLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('MED_HISTORY.IMMUNIZATIONS_LOAD_ERROR'));
        this.immunizationsLoading.set(false);
      },
    });
  }

  /** The persisted overdue flag is stale — compute from nextDoseDueDate. */
  isOverdue(immunization: ImmunizationResponse): boolean {
    if (!immunization.nextDoseDueDate) return false;
    return immunization.nextDoseDueDate < this.todayIso();
  }

  /**
   * QA D1003: the Burkina Faso EPI (PEV) vaccines, offered by name so the
   * vaccine is chosen rather than typed. Choosing one fills its verified CVX
   * code (pev-cvx.ts); the code stays optional and editable.
   */
  readonly pevVaccines = PEV_VACCINES;
  readonly immunizationSources = [
    'GIVEN_HERE',
    'VACCINATION_CARD',
    'EXTERNAL_RECORD',
    'PATIENT_REPORT',
  ];

  /** A source this form writes, which has a label; a legacy free-text source is shown as typed. */
  isKnownSource(source: string | null | undefined): boolean {
    return !!source && this.immunizationSources.includes(source);
  }

  /** A dose dated before today is a transcription unless the clinician says otherwise. */
  onImmunizationDateChange(date: string): void {
    this.immunizationForm.administrationDate = date;
    if (!this.immunizationSourceTouched) {
      this.immunizationForm.sourceOfRecord =
        date && date < this.todayIso() ? 'VACCINATION_CARD' : 'GIVEN_HERE';
    }
  }

  onImmunizationSourceChange(source: string): void {
    this.immunizationSourceTouched = true;
    this.immunizationForm.sourceOfRecord = source;
  }

  private immunizationSourceTouched = false;

  emptyImmunizationForm(): ImmunizationRequest {
    return {
      patientId: '',
      hospitalId: '',
      vaccineCode: '',
      vaccineDisplay: '',
      administrationDate: this.todayIso(),
      // Uppercase COMPLETED is load-bearing for backend reminders/exports.
      status: 'COMPLETED',
      sourceOfRecord: 'GIVEN_HERE',
    };
  }

  openCreateImmunization(): void {
    this.editedImmunization = null;
    this.immunizationForm = {
      ...this.emptyImmunizationForm(),
      patientId: this.patientId,
      hospitalId: this.hospitalId(),
    };
    this.immunizationSourceTouched = false;
    this.autoFilledCvx = null;
    this.editingImmunizationId.set(null);
    this.showImmunizationModal.set(true);
  }

  /** QA D1425: the row an edit echoes; a value it does not change is not judged. */
  private editedImmunization: ImmunizationResponse | null = null;

  /**
   * QA D1425: a dose records a day that happened. A row stored with a later date
   * keeps it when edited on its other fields, so that date stays selectable.
   */
  immunizationDateMax(): string {
    const today = this.todayIso();
    const stored = this.editedImmunization?.administrationDate;
    return stored && stored > today ? stored : today;
  }

  /** QA D1425: the field to refuse before sending, as the server would (the birth date is the server's). */
  private immunizationProblem(): { id: string; messageKey: string } | null {
    const form = this.immunizationForm;
    const stored = this.editedImmunization;
    const date = form.administrationDate;
    const becomesCompleted =
      !!stored?.status && form.status === 'COMPLETED' && stored.status !== 'COMPLETED';
    if (
      (date !== stored?.administrationDate || becomesCompleted) &&
      date > this.todayIso() &&
      form.status !== 'DEFERRED'
    ) {
      return { id: 'im-date', messageKey: 'MED_HISTORY.IMM_DATE_FUTURE' };
    }
    const dose = this.filledNumber(form.doseNumber);
    const series = this.filledNumber(form.totalDosesInSeries);
    const doseChanged = !stored || dose !== this.filledNumber(stored.doseNumber);
    const seriesChanged = !stored || series !== this.filledNumber(stored.totalDosesInSeries);
    if (dose !== null && dose < 1 && doseChanged) {
      return { id: 'im-dose', messageKey: 'MED_HISTORY.IMM_DOSE_BELOW_ONE' };
    }
    if (series !== null && series < 1 && seriesChanged) {
      return { id: 'im-total', messageKey: 'MED_HISTORY.IMM_SERIES_BELOW_ONE' };
    }
    if (dose !== null && series !== null && dose > series && (doseChanged || seriesChanged)) {
      return { id: 'im-dose', messageKey: 'MED_HISTORY.IMM_DOSE_ABOVE_SERIES' };
    }
    const next = form.nextDoseDueDate;
    if (
      next &&
      next < date &&
      (date !== stored?.administrationDate || next !== stored?.nextDoseDueDate)
    ) {
      return { id: 'im-next-due', messageKey: 'MED_HISTORY.IMM_NEXT_BEFORE_DOSE' };
    }
    return null;
  }

  private filledNumber(value: number | string | null | undefined): number | null {
    return value === null || value === undefined || value === '' ? null : Number(value);
  }

  openEditImmunization(immunization: ImmunizationResponse): void {
    if (this.isRecordedElsewhere(immunization)) return;
    this.editedImmunization = immunization;
    // PUT is a full replace — round-trip the complete record.
    this.immunizationForm = {
      ...immunization,
      patientId: immunization.patientId,
      hospitalId: immunization.hospitalId ?? this.hospitalId(),
      vaccineCode: immunization.vaccineCode ?? '',
      vaccineDisplay: immunization.vaccineDisplay ?? '',
      administrationDate: immunization.administrationDate ?? this.todayIso(),
      status: immunization.status ?? 'COMPLETED',
      // Review of #971: a dose recorded with no source stays without one (the
      // server then keeps what is stored); it is never presumed given here.
      sourceOfRecord: immunization.sourceOfRecord ?? '',
    };
    this.immunizationSourceTouched = true;
    this.autoFilledCvx = null;
    this.editingImmunizationId.set(immunization.id);
    this.showImmunizationModal.set(true);
  }

  /**
   * QA D1003 (round 17): a PEV vaccine chosen by name fills its CVX code from
   * the verified table (pev-cvx.ts). Any other vaccine takes the code an
   * earlier dose of the same vaccine in this chart carries, when there is
   * one. A code the clinician typed is never overwritten; one this method
   * filled is replaced when the vaccine changes, and cleared when the new
   * vaccine has no code, so a stale code never travels with another vaccine.
   */
  onVaccineChosen(display: string): void {
    this.immunizationForm.vaccineDisplay = display;
    const current = this.immunizationForm.vaccineCode?.trim() ?? '';
    if (current && current !== this.autoFilledCvx) return;
    const filled = pevCvx(this.pevVaccineNamed(display)) ?? this.earlierDoseCode(display);
    this.immunizationForm.vaccineCode = filled ?? '';
    this.autoFilledCvx = filled ?? null;
  }

  /** The CVX code the form filled itself, or null when the clinician typed it (or none). */
  private autoFilledCvx: string | null = null;

  /** The PEV vaccine whose label (in the reader's language) or key the text names. */
  private pevVaccineNamed(display: string): string | undefined {
    const name = (display ?? '').trim().toLocaleLowerCase();
    if (!name) return undefined;
    return this.pevVaccines.find(
      (v) =>
        v.toLocaleLowerCase() === name ||
        String(this.translate.instant('MED_HISTORY.PEV.' + v))
          .trim()
          .toLocaleLowerCase() === name,
    );
  }

  /** The code an earlier dose of the same vaccine in this chart carries. */
  private earlierDoseCode(display: string): string | undefined {
    const name = (display ?? '').trim().toLocaleLowerCase();
    if (!name) return undefined;
    const earlier = this.immunizations().find(
      (i) =>
        (i.vaccineDisplay ?? '').trim().toLocaleLowerCase() === name && !!i.vaccineCode?.trim(),
    );
    return earlier?.vaccineCode?.trim() || undefined;
  }

  closeImmunizationModal(): void {
    this.showImmunizationModal.set(false);
  }

  submitImmunization(): void {
    if (!this.hospitalId()) return;
    const form = this.immunizationForm;
    // QA D1003: the CVX code is optional (a PEV vaccine may have none).
    if (!form.vaccineDisplay.trim() || !form.administrationDate) {
      // QA D1358: name the blank fields, not a fixed list.
      const message =
        missingRequiredMessage(this.translate, [
          { labelKey: 'MED_HISTORY.VACCINE', value: form.vaccineDisplay },
          { labelKey: 'MED_HISTORY.ADMINISTERED', value: form.administrationDate },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED');
      const blank = [
        ...(form.vaccineDisplay.trim() ? [] : ['im-display']),
        ...(form.administrationDate ? [] : ['im-date']),
      ];
      refuseFields(this.host.nativeElement, blank, IMMUNIZATION_CHECKED_IDS, message);
      this.toast.error(message);
      return;
    }
    const problem = this.immunizationProblem();
    if (problem) {
      const message = this.translate.instant(problem.messageKey);
      refuseFields(this.host.nativeElement, [problem.id], IMMUNIZATION_CHECKED_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], IMMUNIZATION_CHECKED_IDS, '');
    // QA D1003: only a dose given here is credited to the clinician recording
    // it, and only when it is recorded: an edit keeps the dose's vaccinator.
    if (form.sourceOfRecord && form.sourceOfRecord !== 'GIVEN_HERE') {
      form.administeredByStaffId = undefined;
    } else if (!this.editingImmunizationId() && form.sourceOfRecord === 'GIVEN_HERE') {
      form.administeredByStaffId = this.auth.getUserProfile()?.staffId ?? undefined;
    }
    if (!form.sourceOfRecord) {
      form.sourceOfRecord = undefined;
    }
    this.immunizationSaving.set(true);
    const editingId = this.editingImmunizationId();
    const op = editingId
      ? this.historyService.updateImmunization(editingId, form)
      : this.historyService.createImmunization(form);
    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(
            editingId ? 'MED_HISTORY.IMMUNIZATION_UPDATED' : 'MED_HISTORY.IMMUNIZATION_CREATED',
          ),
        );
        this.immunizationSaving.set(false);
        this.closeImmunizationModal();
        this.loadImmunizations();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('MED_HISTORY.IMMUNIZATION_SAVE_ERROR'),
        );
        this.immunizationSaving.set(false);
      },
    });
  }

  markReminderSent(immunization: ImmunizationResponse): void {
    if (!this.hospitalId() || this.isRecordedElsewhere(immunization)) return;
    this.reminderBusyId.set(immunization.id);
    this.historyService.markReminderSent(immunization.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('MED_HISTORY.REMINDER_MARKED'));
        this.reminderBusyId.set(null);
        // Endpoint returns an empty body — refetch for the updated flags.
        this.loadImmunizations();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('MED_HISTORY.REMINDER_ERROR'),
        );
        this.reminderBusyId.set(null);
      },
    });
  }

  doseLabel(immunization: ImmunizationResponse): string {
    if (!immunization.doseNumber) return '—';
    return immunization.totalDosesInSeries
      ? `${immunization.doseNumber} / ${immunization.totalDosesInSeries}`
      : `${immunization.doseNumber}`;
  }
}
