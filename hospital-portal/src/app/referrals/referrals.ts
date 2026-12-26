import { PersonNamePipe } from '../shared/pipes/person-name.pipe';
import { CANCEL_REASON_REQUIRED_KEY, isOrderCancellable } from '../shared/order-lifecycle';
import { refuseFields } from '../shared/forms/invalid-fields';
import { textMatches, rankPeopleByName } from '../shared/person-search';
import { DestroyRef } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  Component,
  ElementRef,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { Subject } from 'rxjs';
import { debounceTime, switchMap } from 'rxjs/operators';
import {
  ReferralService,
  ReferralResponse,
  ReferralRequest,
  DepartmentMinimal,
} from '../services/referral.service';
import {
  HospitalService,
  HospitalResponse,
  HospitalDirectoryEntry,
} from '../services/hospital.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { AuthService } from '../auth/auth.service';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { HospitalScopeChipComponent } from '../shared/hospital-scope-chip/hospital-scope-chip.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ActionKey, actionRoles, SERVICE_RULE_ROLES } from '../core/action-permissions';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { hasValue, missingRequiredMessage } from '../shared/required-fields';
import { labelledRefusalReason } from '../shared/refusal-reason';
import { PatientSublinePipe } from '../shared/patient-picker/patient-subline';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { ListEscapeDirective } from '../shared/a11y/list-escape.directive';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
import { isRecordAbsent } from '../shared/load-failure';
@Component({
  selector: 'app-referrals',
  standalone: true,
  imports: [
    DateTimeFieldComponent,
    DateTimePipe,
    ListEscapeDirective,
    SubmitGuardDirective,
    PersonNamePipe,
    ModalDialogDirective,
    PatientSublinePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    HospitalScopeChipComponent,
    EnumLabelPipe,
  ],
  templateUrl: './referrals.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './referrals.scss',
})
export class ReferralsComponent implements OnInit {
  private readonly referralService = inject(ReferralService);
  private readonly hospitalService = inject(HospitalService);
  private readonly patientService = inject(PatientService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly auth = inject(AuthService);
  private readonly route = inject(ActivatedRoute);
  private readonly scopeUrl = inject(HospitalScopeUrlService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  /** QA D1098: why the referral is cancelled (required, kept on the referral). */
  readonly cancelReason = signal('');
  private readonly router = inject(Router);

  /**
   * QA D998: whether the referral's patient chart opens here. A referral
   * accepted at another hospital does not by itself open the chart there
   * (cross-hospital reads are behind a flag), and opening /patients/<id>
   * used to bounce silently back to the list. The chart is checked first and
   * the reason is shown in the referral instead.
   */
  readonly chartCheck = signal<'idle' | 'checking' | 'unavailable' | 'failed'>('idle');
  /** The chart-access check is in flight (the only reason "Open chart" is disabled). */
  readonly chartChecking = computed(() => this.chartCheck() === 'checking');

  openPatientChart(ref: ReferralResponse): void {
    if (!ref.patientId) return;
    this.chartCheck.set('checking');
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest() ?? undefined;
    this.patientService.getById(ref.patientId, hospitalId).subscribe({
      next: () => {
        this.chartCheck.set('idle');
        this.router.navigate(['/patients', ref.patientId]);
      },
      // QA r121 S-1: only the server's 404 means "not registered here"; any other failure says
      // the check did not get through, and "Open chart" stays there to try again.
      error: (err: unknown) => this.chartCheck.set(isRecordAbsent(err) ? 'unavailable' : 'failed'),
    });
  }

  /** Cross-tenant signals — drive the chip + Hospital column toggle. */
  protected readonly isSuperAdmin = this.roleContext.isSuperAdmin;
  protected readonly globalView = this.roleContext.globalView;

  /**
   * QA D427: only a physician or a midwife may write a referral (POST
   * /referrals refuses a nurse as referrer, QA D319), so nobody else is
   * offered the button the API would refuse.
   */
  protected readonly canWriteReferral = computed(
    () =>
      this.roleContext.hasAnyActiveRole(actionRoles('referralCreate')) &&
      this.roleContext.hasAnyActiveRole([...SERVICE_RULE_ROLES.referralReferrer]),
  );

  /**
   * QA D661: acknowledge, schedule, start, complete, reject and cancel are
   * physician-only at the API, so a nurse or a midwife is never offered a
   * button that ends in a 403.
   */
  protected readonly canAct = computed(() => {
    const allowed = (action: ActionKey) => this.roleContext.hasAnyActiveRole(actionRoles(action));
    return {
      acknowledge: allowed('referralAcknowledge'),
      schedule: allowed('referralSchedule'),
      start: allowed('referralStart'),
      complete: allowed('referralComplete'),
      reject: allowed('referralReject'),
      cancel: allowed('referralCancel'),
    };
  });

  /**
   * QA D775 (D611 sibling): acknowledge, reject, schedule, start and complete
   * belong to the hospital the referral is addressed to (the receiving
   * hospital, or the sending one for an internal referral) —
   * GeneralReferralServiceImpl.requireReceivingSide. The role map alone
   * offered the sender "Prendre en compte" and "Refuser", which ended in 403.
   */
  isReceivingSide(r: ReferralResponse): boolean {
    const active = this.roleContext.effectiveHospitalIdForRequest();
    const target = r.receivingHospitalId || r.hospitalId;
    // QA D955: an internal referral's two sides are one hospital; the
    // receiving steps still belong to someone other than the referrer.
    const staffId = this.auth.getUserProfile()?.staffId;
    const isReferrer = !!staffId && r.referringProviderId === staffId;
    return !!active && !!target && active === target && !isReferrer;
  }

  /** QA D412/D427: a draft is sent by the clinician who wrote it, and only by them. */
  isMyDraft(r: ReferralResponse): boolean {
    const staffId = this.auth.getUserProfile()?.staffId;
    return r.status === 'DRAFT' && !!staffId && r.referringProviderId === staffId;
  }

  referrals = signal<ReferralResponse[]>([]);
  filtered = signal<ReferralResponse[]>([]);
  loading = signal(true);
  readonly loadFailed = signal(false);
  private readonly destroyRef = inject(DestroyRef);
  private listRequest = 0;
  searchTerm = '';
  activeTab = signal<'all' | 'draft' | 'pending' | 'active' | 'completed'>('all');
  selectedReferral = signal<ReferralResponse | null>(null);

  hospitals = signal<HospitalResponse[]>([]);
  /** All hospitals for the destination picker (loaded once) */
  allHospitals = signal<HospitalDirectoryEntry[]>([]);
  sourceDepartments = signal<DepartmentMinimal[]>([]);
  targetDepartments = signal<DepartmentMinimal[]>([]);

  // Patient picker
  patientQuery = signal('');
  patientSuggestions = signal<PatientResponse[]>([]);
  patientDropdownOpen = signal(false);
  patientSearchLoading = signal(false);
  selectedPatient = signal<PatientResponse | null>(null);
  private readonly patientSearch$ = new Subject<string>();

  /* ── CRUD signals ── */
  showModal = signal(false);
  editing = signal(false);
  saving = signal(false);
  form: ReferralRequest = this.emptyForm();

  showDeleteConfirm = signal(false);
  deletingRef = signal<ReferralResponse | null>(null);
  deleting = signal(false);

  /* ── Status transition modals ── */
  showAcknowledgeModal = signal(false);
  acknowledgingRef = signal<ReferralResponse | null>(null);
  acknowledgeNotes = '';
  actionLoading = signal(false);

  showCompleteModal = signal(false);
  completingRef = signal<ReferralResponse | null>(null);
  completeSummary = '';
  completeFollowUp = '';

  showScheduleModal = signal(false);
  schedulingRef = signal<ReferralResponse | null>(null);
  scheduleAppointmentTime = '';
  scheduleLocation = '';

  showRejectModal = signal(false);
  rejectingRef = signal<ReferralResponse | null>(null);
  rejectReason = '';

  urgencies = ['ROUTINE', 'PRIORITY', 'URGENT', 'EMERGENCY'];

  /**
   * Reuses the shared referral-type enum group so the picker reads the same as
   * every referral-type badge. Localised on every read so the options follow a
   * runtime language switch.
   */
  get referralTypes(): { value: string; label: string }[] {
    return ['CONSULTATION', 'SHARED_CARE', 'TRANSFER_OF_CARE'].map((value) => ({
      value,
      label: this.translate.instant(`PORTAL.ENUM.REFERRAL_TYPE.${value}`),
    }));
  }

  /**
   * Target-specialty picker. Localised on every read so the options follow a
   * runtime language switch; the wire value stays the raw enum.
   */
  private static readonly SPECIALTY_VALUES = [
    'GENERAL_PRACTICE',
    'INTERNAL_MEDICINE',
    'FAMILY_MEDICINE',
    'PEDIATRICS',
    'EMERGENCY_MEDICINE',
    'GENERAL_SURGERY',
    'CARDIOTHORACIC_SURGERY',
    'NEUROSURGERY',
    'ORTHOPEDIC_SURGERY',
    'PLASTIC_SURGERY',
    'VASCULAR_SURGERY',
    'UROLOGY',
    'CARDIOLOGY',
    'NEUROLOGY',
    'GASTROENTEROLOGY',
    'PULMONOLOGY',
    'NEPHROLOGY',
    'ENDOCRINOLOGY',
    'RHEUMATOLOGY',
    'HEMATOLOGY',
    'ONCOLOGY',
    'INFECTIOUS_DISEASE',
    'OBSTETRICS_GYNECOLOGY',
    'MATERNAL_FETAL_MEDICINE',
    'REPRODUCTIVE_ENDOCRINOLOGY',
    'MIDWIFERY',
    'OPHTHALMOLOGY',
    'OTOLARYNGOLOGY',
    'AUDIOLOGY',
    'PSYCHIATRY',
    'PSYCHOLOGY',
    'BEHAVIORAL_HEALTH',
    'PHYSICAL_MEDICINE_REHABILITATION',
    'PHYSICAL_THERAPY',
    'OCCUPATIONAL_THERAPY',
    'SPEECH_THERAPY',
    'DERMATOLOGY',
    'ALLERGY_IMMUNOLOGY',
    'RADIOLOGY',
    'INTERVENTIONAL_RADIOLOGY',
    'PATHOLOGY',
    'ANESTHESIOLOGY',
    'PAIN_MANAGEMENT',
    'PALLIATIVE_CARE',
    'NUTRITION_DIETETICS',
    'GENETICS',
    'SLEEP_MEDICINE',
    'GERIATRICS',
    'SPORTS_MEDICINE',
    'WOUND_CARE',
    'OTHER',
  ];

  get specialties(): { value: string; label: string }[] {
    return ReferralsComponent.SPECIALTY_VALUES.map((value) => ({
      value,
      label: this.translate.instant(`REFERRALS.SPECIALTY_OPTION.${value}`),
    }));
  }

  /** The localized specialty name, so a list never shows CARDIOLOGY raw (D121). */
  specialtyLabel(value: string | null | undefined): string {
    if (!value) return '';
    const key = `REFERRALS.SPECIALTY_OPTION.${value}`;
    const label = this.translate.instant(key);
    return label && label !== key ? label : value;
  }

  ngOnInit(): void {
    // Cross-tenant: hydrate URL scope before the first list fetch so
    // the auth interceptor sends the right X-Hospital-Id (or omits it
    // for global view). See docs/super-admin-cross-tenant-design.md.
    this.scopeUrl.applyUrlScopeSync(this.route);

    this.load();
    this.loadAssignedHospitals();
    this.loadAllHospitals();
    this.initPatientSearch();
  }

  /** Re-fetch under the new cross-tenant scope when the chip emits. */
  onScopeChange(_hospitalId: string | null): void {
    this.selectedReferral.set(null);
    this.searchTerm = '';
    this.referrals.set([]);
    this.filtered.set([]);
    this.load();
  }

  emptyForm(): ReferralRequest {
    return {
      patientId: '',
      hospitalId: '',
      receivingHospitalId: '',
      sourceDepartmentId: '',
      referringProviderId: this.auth.getUserProfile()?.staffId ?? '',
      targetSpecialty: '',
      referralReason: '',
      urgency: 'ROUTINE',
      referralType: 'CONSULTATION',
      targetDepartmentId: '',
    };
  }

  /** ── TENANT ISOLATION: only SUPER_ADMIN may choose from all hospitals ── */
  private loadAssignedHospitals(): void {
    if (this.roleContext.isSuperAdmin()) {
      this.hospitalService.list().subscribe((h) => this.hospitals.set(h ?? []));
    } else {
      this.hospitalService.getMyHospitalAsResponse().subscribe({
        next: (h) => {
          this.hospitals.set([h]);
          this.form.hospitalId = h.id;
          this.loadSourceDepartments(h.id);
        },
      });
    }
  }

  /** Load all hospitals for the destination hospital picker */
  private loadAllHospitals(): void {
    this.hospitalService.directory().subscribe({
      next: (h) => this.allHospitals.set(h ?? []),
    });
  }

  /** Load departments for the source hospital */
  loadSourceDepartments(hospitalId: string): void {
    if (!hospitalId) {
      this.sourceDepartments.set([]);
      return;
    }
    this.referralService.getDepartmentsByHospital(hospitalId).subscribe({
      next: (depts) => this.sourceDepartments.set(depts),
      error: () => this.sourceDepartments.set([]),
    });
  }

  /** Load departments for the receiving/destination hospital */
  onReceivingHospitalChange(hospitalId: string): void {
    this.form.receivingHospitalId = hospitalId;
    this.form.targetDepartmentId = '';
    this.targetDepartments.set([]);
    if (!hospitalId) return;
    this.referralService.getDepartmentsByHospital(hospitalId).subscribe({
      next: (depts) => this.targetDepartments.set(depts),
      error: () => this.targetDepartments.set([]),
    });
  }

  /** When source hospital changes (super-admin only) */
  onSourceHospitalChange(hospitalId: string): void {
    this.form.hospitalId = hospitalId;
    this.form.sourceDepartmentId = '';
    this.sourceDepartments.set([]);
    if (hospitalId) this.loadSourceDepartments(hospitalId);
  }

  get lockedHospitalName(): string {
    const h = this.hospitals();
    return h.length === 1 ? h[0].name : this.translate.instant('DEPARTMENTS.NO_HOSPITAL_ASSIGNED');
  }

  get hospitalLocked(): boolean {
    return !this.roleContext.isSuperAdmin();
  }

  initPatientSearch(): void {
    this.patientSearch$
      .pipe(
        debounceTime(220),
        switchMap((q) => {
          this.patientSearchLoading.set(true);
          return this.patientService.list(this.patientSearchHospitalId(), q);
        }),
      )
      .subscribe({
        next: (list) => {
          // QA D1239: ranked by how the name answers the query, then cut.
          this.patientSuggestions.set(rankPeopleByName(list, this.patientQuery()).slice(0, 8));
          this.patientDropdownOpen.set(list.length > 0);
          this.patientSearchLoading.set(false);
        },
        error: () => this.patientSearchLoading.set(false),
      });
  }

  onPatientQueryChange(q: string): void {
    this.patientQuery.set(q);
    if (q.length >= 2) this.patientSearch$.next(q);
    else {
      this.patientSuggestions.set([]);
      this.patientDropdownOpen.set(false);
    }
  }

  selectPatient(p: PatientResponse): void {
    this.selectedPatient.set(p);
    this.form.patientId = p.id;
    this.patientDropdownOpen.set(false);
    this.patientQuery.set('');
  }

  clearPatient(): void {
    this.selectedPatient.set(null);
    this.form.patientId = '';
    this.patientQuery.set('');
  }

  /**
   * QA D912 (#967 review): the hospital whose patients, and whose MRN, the
   * typeahead offers: the form's hospital, else the request scope, which for
   * a super-admin is the hospital the scope chip picked, not their home one.
   */
  private patientSearchHospitalId(): string | undefined {
    return this.form.hospitalId || this.roleContext.effectiveHospitalIdForRequest() || undefined;
  }

  patientInitials(p: PatientResponse): string {
    return ((p.firstName?.[0] ?? '') + (p.lastName?.[0] ?? '')).toUpperCase() || '?';
  }

  openCreate(): void {
    this.form = this.emptyForm();
    this.editing.set(false);
    this.selectedPatient.set(null);
    this.patientQuery.set('');
    this.targetDepartments.set([]);
    // Re-apply locked hospital after emptyForm() reset
    if (this.hospitalLocked) {
      const h = this.hospitals();
      if (h.length === 1) {
        this.form.hospitalId = h[0].id;
        this.loadSourceDepartments(h[0].id);
      }
    }
    this.showModal.set(true);
  }

  closeModal(): void {
    this.showModal.set(false);
  }

  /** QA D890: the referral's required fields, by the label the form shows them under. */
  private static readonly FIELD_LABELS: Readonly<Record<string, string>> = {
    patientId: 'PATIENTS.PATIENT',
    hospitalId: 'REFERRALS.SOURCE_HOSPITAL',
    referringProviderId: 'REFERRALS.REFERRING_PROVIDER',
    targetSpecialty: 'REFERRALS.TARGET_SPECIALTY',
    urgency: 'REFERRALS.URGENCY',
    referralType: 'REFERRALS.REFERRAL_TYPE',
    referralReason: 'REFERRALS.REFERRAL_REASON',
  };

  /** QA D1306 (round 28): the control each required field is entered in (the provider has none). */
  private static readonly FIELD_IDS: Readonly<Record<string, string>> = {
    patientId: 'ref-patientSearch',
    hospitalId: 'ref-hospitalId',
    targetSpecialty: 'ref-specialty',
    urgency: 'ref-urgency',
    referralType: 'ref-type',
    referralReason: 'ref-reason',
  };

  submitForm(): void {
    // QA D890: an empty form was posted, and the refusal named the field
    // "targetSpecialty". The missing fields are named by their labels instead.
    const values = this.form as unknown as Record<string, unknown>;
    const missing = missingRequiredMessage(
      this.translate,
      Object.entries(ReferralsComponent.FIELD_LABELS).map(([field, labelKey]) => ({
        labelKey,
        value: values[field],
      })),
    );
    const allIds = Object.values(ReferralsComponent.FIELD_IDS);
    if (missing) {
      // QA D1306 (round 28): the fields are marked, not only a toast.
      const blankIds = Object.entries(ReferralsComponent.FIELD_IDS)
        .filter(([field]) => !hasValue(values[field]))
        .map(([, id]) => id);
      refuseFields(
        this.host.nativeElement,
        blankIds,
        allIds,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(missing);
      return;
    }
    refuseFields(this.host.nativeElement, [], allIds, '');
    this.saving.set(true);
    this.referralService.create(this.form).subscribe({
      next: () => {
        // QA D2269 (r63): a draft, said to be one, with how to send it.
        this.toast.success(this.translate.instant('REFERRALS.CREATED_DRAFT'));
        this.closeModal();
        this.saving.set(false);
        this.load();
      },
      error: (err: unknown) => {
        // A validation refusal names its fields by their labels; anything
        // else (403 included) keeps the existing refusal text.
        const validation =
          (err as { error?: { error?: unknown } } | null)?.error?.error === 'Validation Failed'
            ? labelledRefusalReason(err, this.translate, ReferralsComponent.FIELD_LABELS)
            : null;
        this.toast.error(validation ?? this.refusal(err, 'REFERRALS.SAVE_FAILED'));
        this.saving.set(false);
      },
    });
  }

  /** QA D611: the refusal of a cancel, shown inside the confirmation dialog. */
  readonly cancelError = signal('');

  /**
   * QA D611 (D509): only the clinician who wrote a referral may cancel it,
   * so nobody else is offered the button the server would refuse.
   */
  canCancel(r: ReferralResponse): boolean {
    const staffId = this.auth.getUserProfile()?.staffId;
    return (
      this.canAct().cancel &&
      isOrderCancellable(r.status) &&
      !!staffId &&
      r.referringProviderId === staffId
    );
  }

  /**
   * The server's own sentence for a refused action, in the caller's
   * language; the opaque access-denied default and transport text are
   * replaced by translated text (a 403 says "not allowed").
   */
  private refusal(err: unknown, failedKey: string): string {
    const e = (err ?? {}) as {
      status?: number;
      error?: { message?: unknown; code?: unknown } | null;
    };
    const msg =
      e.error?.code !== 'ACCESS_DENIED' && typeof e.error?.message === 'string'
        ? e.error.message.trim()
        : '';
    if (msg && msg !== 'Access denied') return msg;
    return this.translate.instant(e.status === 403 ? 'REFERRALS.ACTION_FORBIDDEN' : failedKey);
  }

  confirmCancel(r: ReferralResponse): void {
    this.cancelError.set('');
    this.cancelReason.set('');
    this.deletingRef.set(r);
    this.showDeleteConfirm.set(true);
  }
  cancelDeleteAction(): void {
    this.showDeleteConfirm.set(false);
    this.deletingRef.set(null);
  }
  executeCancel(): void {
    const reason = this.cancelReason().trim();
    if (!reason) {
      // QA D1098: every cancel states why (the server refuses a blank reason too).
      const message = this.translate.instant(CANCEL_REASON_REQUIRED_KEY);
      refuseFields(
        this.host.nativeElement,
        ['referral-cancel-reason'],
        ['referral-cancel-reason'],
        message,
      );
      return;
    }
    this.deleting.set(true);
    this.referralService.cancel(this.deletingRef()!.id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('REFERRALS.CANCEL_SUCCESS'));
        this.cancelDeleteAction();
        this.deleting.set(false);
        this.load();
      },
      error: (err: unknown) => {
        // QA D611: the server's reason, in the open dialog, not a bare toast.
        const reason = this.refusal(err, 'REFERRALS.CANCEL_FAILED');
        this.cancelError.set(reason);
        this.toast.error(reason);
        this.deleting.set(false);
      },
    });
  }

  /* ── Submit DRAFT → SUBMITTED ── */
  submitReferral(r: ReferralResponse): void {
    this.actionLoading.set(true);
    this.referralService.submit(r.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('REFERRALS.SUBMIT_SUCCESS'));
        this.actionLoading.set(false);
        this.load();
        this.closeDetail();
      },
      error: (err: unknown) => {
        this.toast.error(this.refusal(err, 'REFERRALS.SUBMIT_FAILED'));
        this.actionLoading.set(false);
      },
    });
  }

  /* ── Acknowledge SUBMITTED → ACKNOWLEDGED ── */
  openAcknowledge(r: ReferralResponse): void {
    this.acknowledgingRef.set(r);
    this.acknowledgeNotes = '';
    this.showAcknowledgeModal.set(true);
  }
  closeAcknowledgeModal(): void {
    this.showAcknowledgeModal.set(false);
    this.acknowledgingRef.set(null);
  }
  executeAcknowledge(): void {
    const ref = this.acknowledgingRef();
    if (!ref) return;
    const providerId = this.auth.getUserProfile()?.staffId ?? '';
    this.actionLoading.set(true);
    this.referralService.acknowledge(ref.id, this.acknowledgeNotes, providerId).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('REFERRALS.ACKNOWLEDGE_SUCCESS'));
        this.closeAcknowledgeModal();
        this.actionLoading.set(false);
        this.load();
        this.closeDetail();
      },
      error: (err: unknown) => {
        this.toast.error(this.refusal(err, 'REFERRALS.ACKNOWLEDGE_FAILED'));
        this.actionLoading.set(false);
      },
    });
  }

  /* ── Schedule ACKNOWLEDGED → SCHEDULED ── */
  openSchedule(r: ReferralResponse): void {
    this.schedulingRef.set(r);
    this.scheduleAppointmentTime = '';
    this.scheduleLocation = '';
    this.showScheduleModal.set(true);
  }
  closeScheduleModal(): void {
    this.showScheduleModal.set(false);
    this.schedulingRef.set(null);
  }
  executeSchedule(): void {
    const ref = this.schedulingRef();
    if (!ref || !this.scheduleAppointmentTime) return;
    this.actionLoading.set(true);
    this.referralService
      .schedule(
        ref.id,
        // #948 review: kept as the hospital's wall clock, NOT converted to UTC.
        // The server copies it into the booked Appointment's date and start
        // time, which are wall-clock fields (calendar, check-in, reminders,
        // patient emails), so 10:00 must arrive as 10:00.
        this.scheduleAppointmentTime,
        this.scheduleLocation || undefined,
      )
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('REFERRALS.SCHEDULE_SUCCESS'));
          this.closeScheduleModal();
          this.actionLoading.set(false);
          this.load();
          this.closeDetail();
        },
        error: (err: unknown) => {
          this.toast.error(this.refusal(err, 'REFERRALS.SCHEDULE_FAILED'));
          this.actionLoading.set(false);
        },
      });
  }

  /* ── Start ACKNOWLEDGED/SCHEDULED → IN_PROGRESS (direct, no modal) ── */
  startReferral(r: ReferralResponse): void {
    this.actionLoading.set(true);
    this.referralService.start(r.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('REFERRALS.START_SUCCESS'));
        this.actionLoading.set(false);
        this.load();
        this.closeDetail();
      },
      error: (err: unknown) => {
        this.toast.error(this.refusal(err, 'REFERRALS.START_FAILED'));
        this.actionLoading.set(false);
      },
    });
  }

  /* ── Reject SUBMITTED/ACKNOWLEDGED → REJECTED ── */
  openReject(r: ReferralResponse): void {
    this.rejectingRef.set(r);
    this.rejectReason = '';
    this.showRejectModal.set(true);
  }
  closeRejectModal(): void {
    this.showRejectModal.set(false);
    this.rejectingRef.set(null);
  }
  executeReject(): void {
    const ref = this.rejectingRef();
    if (!ref || !this.rejectReason.trim()) return;
    this.actionLoading.set(true);
    this.referralService.reject(ref.id, this.rejectReason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('REFERRALS.REJECT_SUCCESS'));
        this.closeRejectModal();
        this.actionLoading.set(false);
        this.load();
        this.closeDetail();
      },
      error: (err: unknown) => {
        this.toast.error(this.refusal(err, 'REFERRALS.REJECT_FAILED'));
        this.actionLoading.set(false);
      },
    });
  }

  /* ── Complete ACKNOWLEDGED/SCHEDULED/IN_PROGRESS → COMPLETED ── */
  openComplete(r: ReferralResponse): void {
    this.completingRef.set(r);
    this.completeSummary = '';
    this.completeFollowUp = '';
    this.showCompleteModal.set(true);
  }
  closeCompleteModal(): void {
    this.showCompleteModal.set(false);
    this.completingRef.set(null);
  }
  executeComplete(): void {
    const ref = this.completingRef();
    if (!ref) return;
    this.actionLoading.set(true);
    this.referralService.complete(ref.id, this.completeSummary, this.completeFollowUp).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('REFERRALS.COMPLETE_SUCCESS'));
        this.closeCompleteModal();
        this.actionLoading.set(false);
        this.load();
        this.closeDetail();
      },
      error: (err: unknown) => {
        this.toast.error(this.refusal(err, 'REFERRALS.COMPLETE_FAILED'));
        this.actionLoading.set(false);
      },
    });
  }

  load(): void {
    const request = ++this.listRequest;
    this.loadFailed.set(false);
    this.loading.set(true);
    this.referralService
      .getAll()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (list) => {
          if (request !== this.listRequest) return;
          this.referrals.set(Array.isArray(list) ? list : []);
          this.applyFilter();
          this.loading.set(false);
        },
        error: () => {
          if (request !== this.listRequest) return;
          this.loadFailed.set(true);
          this.toast.error(this.translate.instant('REFERRALS.LOAD_FAILED'));
          this.loading.set(false);
        },
      });
  }

  setTab(tab: 'all' | 'draft' | 'pending' | 'active' | 'completed'): void {
    this.activeTab.set(tab);
    this.applyFilter();
  }

  applyFilter(): void {
    let list = this.referrals();
    const tab = this.activeTab();
    if (tab === 'draft') list = list.filter((r) => r.status === 'DRAFT');
    else if (tab === 'pending') list = list.filter((r) => r.status === 'SUBMITTED');
    else if (tab === 'active')
      list = list.filter((r) => ['ACKNOWLEDGED', 'SCHEDULED', 'IN_PROGRESS'].includes(r.status));
    else if (tab === 'completed')
      list = list.filter((r) =>
        ['COMPLETED', 'CANCELLED', 'REJECTED', 'EXPIRED'].includes(r.status),
      );
    const term = this.searchTerm.toLowerCase().trim();
    if (term) {
      list = list.filter(
        (r) =>
          textMatches(r.patientName, term) ||
          (r.targetSpecialty ?? '').toLowerCase().includes(term) ||
          textMatches(r.receivingProviderName, term),
      );
    }
    this.filtered.set(list);
  }

  viewDetail(r: ReferralResponse): void {
    this.chartCheck.set('idle');
    this.selectedReferral.set(r);
  }
  closeDetail(): void {
    this.selectedReferral.set(null);
  }

  getStatusClass(status: string): string {
    switch (status) {
      case 'DRAFT':
        return 'status-draft';
      case 'SUBMITTED':
        return 'status-submitted';
      case 'ACKNOWLEDGED':
      case 'SCHEDULED':
      case 'IN_PROGRESS':
        return 'status-active';
      case 'COMPLETED':
        return 'status-completed';
      case 'CANCELLED':
      case 'REJECTED':
        return 'status-cancelled';
      case 'EXPIRED':
      case 'OVERDUE':
        return 'status-overdue';
      default:
        return '';
    }
  }

  getUrgencyClass(urgency: string): string {
    switch (urgency?.toUpperCase()) {
      case 'STAT':
      case 'EMERGENCY':
        return 'urgency-stat';
      case 'URGENT':
      case 'PRIORITY':
        return 'urgency-urgent';
      default:
        return 'urgency-routine';
    }
  }

  countByGroup(group: string): number {
    if (group === 'draft') return this.referrals().filter((r) => r.status === 'DRAFT').length;
    if (group === 'pending') return this.referrals().filter((r) => r.status === 'SUBMITTED').length;
    if (group === 'active')
      return this.referrals().filter((r) =>
        ['ACKNOWLEDGED', 'SCHEDULED', 'IN_PROGRESS'].includes(r.status),
      ).length;
    if (group === 'completed')
      return this.referrals().filter((r) =>
        ['COMPLETED', 'CANCELLED', 'REJECTED', 'EXPIRED'].includes(r.status),
      ).length;
    return 0;
  }
}
