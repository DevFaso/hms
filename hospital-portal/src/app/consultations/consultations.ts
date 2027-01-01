import { PersonNamePipe } from '../shared/pipes/person-name.pipe';
import { isOrderCancellable } from '../shared/order-lifecycle';
import { textMatches, rankPeopleByName } from '../shared/person-search';
import { DestroyRef } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  Component,
  computed,
  ElementRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { Subject } from 'rxjs';
import { debounceTime, switchMap } from 'rxjs/operators';
import {
  ConsultationService,
  ConsultationResponse,
  ConsultationRequest,
  ConsultationStats,
  ConsultationType,
  ConsultationUrgency,
} from '../services/consultation.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { StaffService, isPhysician, StaffResponse } from '../services/staff.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { expandRoleEquivalents, roleSatisfies } from '../core/role-equivalence';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { HospitalScopeChipComponent } from '../shared/hospital-scope-chip/hospital-scope-chip.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { serverInstant, toServerDateTime } from '../shared/date-utils';
import { hasValue, missingRequiredMessage } from '../shared/required-fields';
import { refuseFields } from '../shared/forms/invalid-fields';
import { labelledRefusalReason, refusalReason } from '../shared/refusal-reason';
import { PatientSublinePipe } from '../shared/patient-picker/patient-subline';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { AuthorshipService } from '../shared/authorship.service';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { ListEscapeDirective } from '../shared/a11y/list-escape.directive';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
/** Mirrors the @PreAuthorize on GET /consultations/mine. Update both together. */
const CONSULTANT_TAB_ROLES = ['ROLE_DOCTOR', 'ROLE_SUPER_ADMIN'];

@Component({
  selector: 'app-consultations',
  standalone: true,
  imports: [
    DateTimeFieldComponent,
    PatientSafetyHeaderComponent,
    DateTimePipe,
    ListEscapeDirective,
    SubmitGuardDirective,
    PersonNamePipe,
    ModalDialogDirective,
    PatientSublinePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    HospitalScopeChipComponent,
    EnumLabelPipe,
    RoleLabelPipe,
  ],
  templateUrl: './consultations.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './consultations.scss',
})
export class ConsultationsComponent implements OnInit {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly consultService = inject(ConsultationService);
  private readonly authorship = inject(AuthorshipService);
  private readonly hospitalService = inject(HospitalService);
  private readonly patientService = inject(PatientService);
  private readonly staffService = inject(StaffService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly route = inject(ActivatedRoute);
  private readonly scopeUrl = inject(HospitalScopeUrlService);
  private readonly translate = inject(TranslateService);

  /**
   * Cross-tenant: expose super-admin global-view state to the template
   * so the "Hospital" column can be conditionally rendered. We expose
   * the signals (not the booleans) so OnPush change detection picks
   * them up automatically. See docs/super-admin-cross-tenant-design.md.
   */
  protected readonly isSuperAdmin = this.roleContext.isSuperAdmin;
  protected readonly globalView = this.roleContext.globalView;

  /**
   * "Mine" lists consultations where the caller is the CONSULTANT, so it is a
   * doctor-facing tab and the backend guard is SUPER_ADMIN/DOCTOR. The other
   * tabs are a nurse's: ward nurses chase overdue consults and prep the
   * patient, which is why /overdue admits NURSE.
   *
   * roleSatisfies, not hasAnyActiveRole: physicians and surgeons ARE doctors
   * here — JwtTokenProvider adds ROLE_DOCTOR to their authorities, so the
   * backend serves them — and bare membership would hide a working tab from
   * them. Falls back to the full role list when no single active role is set,
   * because activeRole is only assigned for single-role users.
   */
  readonly canSeeMyConsultations = computed(() => {
    const active = this.roleContext.activeRole;
    if (active) {
      return roleSatisfies(CONSULTANT_TAB_ROLES, active);
    }
    return expandRoleEquivalents(this.roleContext.activeRoles).some((role) =>
      CONSULTANT_TAB_ROLES.includes(role),
    );
  });

  consultations = signal<ConsultationResponse[]>([]);
  filtered = signal<ConsultationResponse[]>([]);
  loading = signal(true);
  readonly loadFailed = signal(false);
  private readonly destroyRef = inject(DestroyRef);
  private listRequest = 0;
  searchTerm = '';
  activeTab = signal<'all' | 'pending' | 'active' | 'completed' | 'mine' | 'overdue'>('all');
  selectedConsult = signal<ConsultationResponse | null>(null);

  stats = signal<ConsultationStats | null>(null);
  statsLoading = signal(false);
  readonly statsFailed = signal(false);
  private statsRequest = 0;
  showStats = signal(false);

  hospitals = signal<HospitalResponse[]>([]);

  // Patient picker
  patientQuery = signal('');
  patientSuggestions = signal<PatientResponse[]>([]);
  patientDropdownOpen = signal(false);
  patientSearchLoading = signal(false);
  selectedPatient = signal<PatientResponse | null>(null);
  private readonly patientSearch$ = new Subject<string>();

  /* ── CRUD signals ── */
  showModal = signal(false);
  saving = signal(false);
  form: ConsultationRequest = this.emptyForm();

  showDeleteConfirm = signal(false);
  deletingItem = signal<ConsultationResponse | null>(null);
  deleting = signal(false);
  cancelReason = signal('');

  /* ── Assign modal ── */
  showAssignModal = signal(false);
  assigningItem = signal<ConsultationResponse | null>(null);
  assignStaff = signal<StaffResponse[]>([]);
  assignStaffLoading = signal(false);
  assignConsultantId = signal('');
  assignNote = signal('');
  assigning = signal(false);
  isReassign = signal(false);
  assignSpecialtyFilter = signal('');

  /* ── Schedule modal ── */
  showScheduleModal = signal(false);
  schedulingItem = signal<ConsultationResponse | null>(null);
  scheduling = signal(false);
  scheduleForm = { scheduledAt: '', scheduleNote: '' };

  /* ── Complete modal ── */
  showCompleteModal = signal(false);
  completingItem = signal<ConsultationResponse | null>(null);
  completing = signal(false);
  completeForm = {
    recommendations: '',
    consultantNote: '',
    followUpRequired: false,
    followUpInstructions: '',
  };

  /* ── Decline modal ── */
  showDeclineModal = signal(false);
  decliningItem = signal<ConsultationResponse | null>(null);
  declining = signal(false);
  declineReasonValue = signal('');

  consultationTypes: ConsultationType[] = [
    'OUTPATIENT_CONSULT',
    'INPATIENT_CONSULT',
    'FOLLOW_UP_CONSULT',
    'CURBSIDE_CONSULT',
    'EMERGENCY_CONSULT',
  ];
  urgencies: ConsultationUrgency[] = ['ROUTINE', 'URGENT', 'EMERGENCY', 'STAT'];

  /**
   * Short type labels for the badge and the type <select>. A getter, not a
   * field, so the labels follow a runtime language switch — the template
   * still indexes it as `typeLabel[value]`.
   */
  ngOnInit(): void {
    // Cross-tenant: apply the URL scope BEFORE the first list fetch so
    // the auth interceptor reads the right X-Hospital-Id on initial
    // load (otherwise child-component lifecycle order would let the
    // host fire its first request under the default global-view scope
    // and immediately re-fetch after the chip's ngOnInit). The chip
    // additionally fetches the hospital name for its label.
    // See docs/super-admin-cross-tenant-design.md "URL state".
    this.scopeUrl.applyUrlScopeSync(this.route);
    this.load();
    this.loadAssignedHospitals();
    this.initPatientSearch();
    this.loadStats();
  }

  /**
   * Fired by the chip after the super-admin picks a hospital (or "All").
   * The chip handles the URL round-trip itself; we only need to re-fetch
   * the list and the summary stats under the new scope.
   */
  onScopeChange(_hospitalId: string | null): void {
    this.selectedConsult.set(null);
    this.searchTerm = '';
    this.consultations.set([]);
    this.filtered.set([]);
    this.load();
    this.loadStats();
  }

  emptyForm(): ConsultationRequest {
    return {
      patientId: '',
      hospitalId: '',
      consultationType: 'OUTPATIENT_CONSULT' as ConsultationType,
      specialtyRequested: '',
      reasonForConsult: '',
      urgency: 'ROUTINE' as ConsultationUrgency,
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
        },
      });
    }
  }

  get lockedHospitalName(): string {
    const h = this.hospitals();
    return h.length === 1 ? h[0].name : this.translate.instant('COMMON.NO_HOSPITAL_ASSIGNED');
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
          // ── TENANT ISOLATION: scope patient search to active hospital ──
          const hid = this.patientSearchHospitalId();
          return this.patientService.list(hid, q);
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

  onHospitalChange(hospitalId: string): void {
    this.form.hospitalId = hospitalId;
    this.clearPatient();
    this.patientSuggestions.set([]);
    this.patientDropdownOpen.set(false);
  }

  patientInitials(p: PatientResponse): string {
    return ((p.firstName?.[0] ?? '') + (p.lastName?.[0] ?? '')).toUpperCase() || '?';
  }

  private patientSearchHospitalId(): string | undefined {
    // QA D912 (#967 review): the chip's hospital for a super-admin, not their home one.
    return this.form.hospitalId || this.roleContext.effectiveHospitalIdForRequest() || undefined;
  }

  openCreate(): void {
    this.form = this.emptyForm();
    this.selectedPatient.set(null);
    this.patientQuery.set('');
    // Re-apply locked hospital after emptyForm() reset
    if (this.hospitalLocked) {
      const h = this.hospitals();
      if (h.length === 1) this.form.hospitalId = h[0].id;
    }
    this.showModal.set(true);
  }

  closeModal(): void {
    this.showModal.set(false);
  }

  /** QA D890: the request's required fields, by the label the form shows them under. */
  private static readonly FIELD_LABELS: Readonly<Record<string, string>> = {
    patientId: 'PATIENTS.PATIENT',
    hospitalId: 'ENCOUNTERS.HOSPITAL',
    consultationType: 'CONSULTATIONS.TYPE',
    urgency: 'CONSULTATIONS.URGENCY',
    specialtyRequested: 'CONSULTATIONS.SPECIALTY_REQUESTED',
    reasonForConsult: 'CONSULTATIONS.REASON_FOR_CONSULT',
  };

  submitForm(): void {
    // QA D890: an empty form was posted and answered with a generic toast.
    const required = [
      { id: 'con-patientSearch', labelKey: 'PATIENTS.PATIENT', value: this.form.patientId },
      { id: 'con-hospitalId', labelKey: 'ENCOUNTERS.HOSPITAL', value: this.form.hospitalId },
      { id: 'con-type', labelKey: 'CONSULTATIONS.TYPE', value: this.form.consultationType },
      { id: 'con-urgency', labelKey: 'CONSULTATIONS.URGENCY', value: this.form.urgency },
      {
        id: 'con-specialty',
        labelKey: 'CONSULTATIONS.SPECIALTY_REQUESTED',
        value: this.form.specialtyRequested,
      },
      {
        id: 'con-reason',
        labelKey: 'CONSULTATIONS.REASON_FOR_CONSULT',
        value: this.form.reasonForConsult,
      },
    ];
    const allIds = required.map((f) => f.id);
    const missing = missingRequiredMessage(this.translate, required);
    if (missing) {
      // QA D1306 (round 28): every blank field is marked, not only a toast.
      refuseFields(
        this.host.nativeElement,
        required.filter((f) => !hasValue(f.value)).map((f) => f.id),
        allIds,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(missing);
      return;
    }
    refuseFields(this.host.nativeElement, [], allIds, '');
    this.saving.set(true);
    this.consultService.create(this.form).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('CONSULTATIONS.CREATE_SUCCESS'));
        this.closeModal();
        this.saving.set(false);
        this.reload();
      },
      error: (err: unknown) => {
        this.toast.error(
          labelledRefusalReason(err, this.translate, ConsultationsComponent.FIELD_LABELS) ??
            this.translate.instant('CONSULTATIONS.CREATE_FAILED'),
        );
        this.saving.set(false);
      },
    });
  }

  /**
   * QA D891: after a change the list AND the stat cards are fetched again;
   * the cards kept the counts of the page load until a reload.
   */
  reload(): void {
    this.load();
    this.loadStats();
  }

  /** QA D1081: a consultation request is withdrawn by the clinician who made it. */
  canCancelConsultation(c: ConsultationResponse): boolean {
    return isOrderCancellable(c.status) && this.authorship.isAuthor(c);
  }

  /**
   * QA r129 A-02: each row action is offered to the people the server accepts for it
   * (ConsultationServiceImpl's actor rules), so no button can only fail. Choosing who answers is the
   * requester's call; the consultant's steps are the assigned consultant's.
   */
  isRequester(c: ConsultationResponse): boolean {
    return this.authorship.isUser(c.authorUserId);
  }

  isAssignedConsultant(c: ConsultationResponse): boolean {
    return this.authorship.isUser(c.consultantUserId);
  }

  canAssign(c: ConsultationResponse): boolean {
    return c.status === 'REQUESTED' && this.isRequester(c);
  }

  /** The requester, or the current consultant handing it over to a colleague. */
  canReassign(c: ConsultationResponse): boolean {
    return (
      ['ASSIGNED', 'ACKNOWLEDGED', 'SCHEDULED', 'IN_PROGRESS'].includes(c.status) &&
      (this.isRequester(c) || this.isAssignedConsultant(c))
    );
  }

  canAcknowledge(c: ConsultationResponse): boolean {
    return c.status === 'ASSIGNED' && this.isAssignedConsultant(c);
  }

  canSchedule(c: ConsultationResponse): boolean {
    return (
      ['ASSIGNED', 'ACKNOWLEDGED'].includes(c.status) &&
      (this.isRequester(c) || this.isAssignedConsultant(c))
    );
  }

  canStart(c: ConsultationResponse): boolean {
    return (
      ['ASSIGNED', 'ACKNOWLEDGED', 'SCHEDULED'].includes(c.status) && this.isAssignedConsultant(c)
    );
  }

  canComplete(c: ConsultationResponse): boolean {
    return c.status === 'IN_PROGRESS' && this.isAssignedConsultant(c);
  }

  canDecline(c: ConsultationResponse): boolean {
    return (
      ['ASSIGNED', 'ACKNOWLEDGED', 'SCHEDULED', 'IN_PROGRESS'].includes(c.status) &&
      this.isAssignedConsultant(c)
    );
  }

  confirmCancel(c: ConsultationResponse): void {
    this.deletingItem.set(c);
    this.cancelReason.set('');
    this.showDeleteConfirm.set(true);
  }
  cancelDeleteAction(): void {
    this.showDeleteConfirm.set(false);
    this.deletingItem.set(null);
  }
  executeCancel(): void {
    refuseFields(this.host.nativeElement, [], ['cancel-reason']);
    const reason = this.cancelReason().trim();
    if (!reason) {
      refuseFields(
        this.host.nativeElement,
        ['cancel-reason'],
        ['cancel-reason'],
        this.translate.instant('CONSULTATIONS.CANCEL_REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CONSULTATIONS.CANCEL_REASON_REQUIRED'));
      return;
    }
    this.deleting.set(true);
    this.consultService.cancel(this.deletingItem()!.id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('CONSULTATIONS.CANCEL_SUCCESS'));
        this.cancelDeleteAction();
        this.deleting.set(false);
        this.reload();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('CONSULTATIONS.CANCEL_FAILED'),
        );
        this.deleting.set(false);
      },
    });
  }

  load(): void {
    const request = ++this.listRequest;
    this.loadFailed.set(false);
    this.loading.set(true);
    const tab = this.activeTab();
    const source$ =
      tab === 'mine'
        ? this.consultService.getMine()
        : tab === 'overdue'
          ? this.consultService.getOverdue(
              this.roleContext.effectiveHospitalIdForRequest() ?? undefined,
            )
          : this.consultService.getAll();

    source$.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (list) => {
        if (request !== this.listRequest) return;
        this.consultations.set(Array.isArray(list) ? list : []);
        this.applyFilter();
        this.loading.set(false);
      },
      error: () => {
        if (request !== this.listRequest) return;
        this.loadFailed.set(true);
        this.toast.error(this.translate.instant('CONSULTATIONS.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  loadStats(): void {
    const request = ++this.statsRequest;
    this.stats.set(null);
    this.statsFailed.set(false);
    this.statsLoading.set(true);
    // effectiveHospitalIdForRequest, NOT activeHospitalId: the latter is the
    // JWT primary hospital and is non-null even for a super-admin in global
    // view, so it sent ?hospitalId=<primary> while the chip read "All
    // hospitals" — pinning these two reads to one tenant while every other tab
    // showed all of them. That is the "tile says 12, list shows 3" mismatch the
    // getAllConsultations carve-out exists to prevent, reintroduced by the
    // query param.
    this.consultService
      .getStats(this.roleContext.effectiveHospitalIdForRequest() ?? undefined)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (s) => {
          if (request !== this.statsRequest) return;
          this.stats.set(s);
          this.statsLoading.set(false);
        },
        error: () => {
          if (request !== this.statsRequest) return;
          this.statsFailed.set(true);
          this.statsLoading.set(false);
        },
      });
  }

  setTab(tab: 'all' | 'pending' | 'active' | 'completed' | 'mine' | 'overdue'): void {
    // Hiding the button is presentation; this is the actual gate. Without it a
    // stale signal or a restored tab would still call GET /consultations/mine
    // and render the 403 as an error toast to a nurse who never chose it.
    const allowed = tab !== 'mine' || this.canSeeMyConsultations();
    this.activeTab.set(allowed ? tab : 'all');
    this.load();
  }

  applyFilter(): void {
    let list = this.consultations();
    const tab = this.activeTab();
    if (tab === 'pending') list = list.filter((c) => ['REQUESTED'].includes(c.status));
    else if (tab === 'active')
      list = list.filter((c) =>
        ['ASSIGNED', 'ACKNOWLEDGED', 'SCHEDULED', 'IN_PROGRESS'].includes(c.status),
      );
    else if (tab === 'completed')
      list = list.filter((c) => ['COMPLETED', 'CANCELLED', 'DECLINED'].includes(c.status));
    // 'mine' and 'overdue' come pre-filtered from the API
    const term = this.searchTerm.toLowerCase().trim();
    if (term) {
      list = list.filter(
        (c) =>
          textMatches(c.patientName, term) ||
          (c.specialtyRequested ?? '').toLowerCase().includes(term) ||
          textMatches(c.consultantName, term),
      );
    }
    this.filtered.set(list);
  }

  viewDetail(c: ConsultationResponse): void {
    this.selectedConsult.set(c);
  }
  closeDetail(): void {
    this.selectedConsult.set(null);
  }

  getStatusClass(status: string): string {
    switch (status) {
      case 'REQUESTED':
        return 'status-requested';
      case 'ASSIGNED':
      case 'ACKNOWLEDGED':
      case 'SCHEDULED':
        return 'status-acknowledged';
      case 'IN_PROGRESS':
        return 'status-progress';
      case 'COMPLETED':
        return 'status-completed';
      case 'CANCELLED':
        return 'status-cancelled';
      case 'DECLINED':
        return 'status-cancelled';
      default:
        return '';
    }
  }

  getUrgencyClass(urgency: string): string {
    switch (urgency) {
      case 'STAT':
      case 'EMERGENCY':
        return 'urgency-stat';
      case 'URGENT':
        return 'urgency-urgent';
      case 'ROUTINE':
        return 'urgency-routine';
      default:
        return '';
    }
  }

  /* ── Assign / Reassign ── */
  openAssign(c: ConsultationResponse, isReassign = false): void {
    this.assigningItem.set(c);
    this.isReassign.set(isReassign);
    this.assignConsultantId.set('');
    this.assignNote.set('');
    this.assignSpecialtyFilter.set('');
    this.showAssignModal.set(true);
    this.loadAssignableStaff(c.hospitalId);
  }

  filteredAssignStaff(): StaffResponse[] {
    const filter = this.assignSpecialtyFilter().trim();
    if (!filter) return this.assignStaff();
    return this.assignStaff().filter(
      (s) =>
        textMatches(s.specialization, filter) ||
        textMatches(s.roleName, filter) ||
        textMatches(s.departmentName, filter),
    );
  }

  closeAssignModal(): void {
    this.showAssignModal.set(false);
    this.assigningItem.set(null);
    this.assignStaff.set([]);
  }

  private loadAssignableStaff(hospitalId: string): void {
    this.assignStaffLoading.set(true);
    this.staffService.list(hospitalId).subscribe({
      next: (staff) => {
        // QA D715: the backend accepts only a doctor at this hospital as consultant.
        this.assignStaff.set(staff.filter((s) => s.active && isPhysician(s)));
        this.assignStaffLoading.set(false);
      },
      error: () => {
        this.assignStaffLoading.set(false);
      },
    });
  }

  submitAssign(): void {
    refuseFields(this.host.nativeElement, [], ['assign-consultant', 'assign-note']);
    const consultantId = this.assignConsultantId();
    if (!consultantId) {
      refuseFields(
        this.host.nativeElement,
        ['assign-consultant'],
        ['assign-consultant'],
        this.translate.instant('CONSULTATIONS.CONSULTANT_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CONSULTATIONS.CONSULTANT_REQUIRED'));
      return;
    }
    const item = this.assigningItem()!;
    this.assigning.set(true);
    if (this.isReassign()) {
      const reason = this.assignNote().trim();
      if (!reason) {
        refuseFields(
          this.host.nativeElement,
          ['assign-note'],
          ['assign-note'],
          this.translate.instant('CONSULTATIONS.REASSIGN_REASON_REQUIRED'),
        );
        this.toast.error(this.translate.instant('CONSULTATIONS.REASSIGN_REASON_REQUIRED'));
        this.assigning.set(false);
        return;
      }
      this.consultService.reassign(item.id, consultantId, reason).subscribe({
        next: () => {
          this.toast.success(this.translate.instant('CONSULTATIONS.REASSIGN_SUCCESS'));
          this.closeAssignModal();
          this.assigning.set(false);
          this.reload();
        },
        error: (err: unknown) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('CONSULTATIONS.REASSIGN_FAILED'),
          );
          this.assigning.set(false);
        },
      });
    } else {
      this.consultService.assign(item.id, consultantId, this.assignNote() || undefined).subscribe({
        next: () => {
          this.toast.success(this.translate.instant('CONSULTATIONS.ASSIGN_SUCCESS'));
          this.closeAssignModal();
          this.assigning.set(false);
          this.reload();
        },
        error: (err: unknown) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('CONSULTATIONS.ASSIGN_FAILED'),
          );
          this.assigning.set(false);
        },
      });
    }
  }

  countByGroup(group: string): number {
    if (group === 'total') return this.stats()?.total ?? this.consultations().length;
    if (group === 'pending')
      return (
        this.stats()?.requested ??
        this.consultations().filter((c) => c.status === 'REQUESTED').length
      );
    if (group === 'active')
      return (
        this.stats()?.active ??
        this.consultations().filter((c) =>
          ['ASSIGNED', 'ACKNOWLEDGED', 'SCHEDULED', 'IN_PROGRESS'].includes(c.status),
        ).length
      );
    if (group === 'completed')
      return (
        this.stats()?.completed ??
        this.consultations().filter((c) => c.status === 'COMPLETED').length
      );
    if (group === 'overdue')
      return this.stats()?.overdue ?? this.consultations().filter((c) => this.isOverdue(c)).length;
    return 0;
  }

  hasConsultationRowsInScope(): boolean {
    return (this.stats()?.total ?? this.consultations().length) > 0;
  }

  isOverdue(c: ConsultationResponse): boolean {
    if (!c.slaDueBy) return false;
    if (['COMPLETED', 'CANCELLED', 'DECLINED'].includes(c.status)) return false;
    // #948 review: slaDueBy is a zone-less UTC server time.
    return serverInstant(c.slaDueBy) < new Date();
  }

  getTimelineEvents(c: ConsultationResponse): { label: string; date: string }[] {
    const events: { label: string; date: string }[] = [];
    const label = (key: string): string => this.translate.instant(key);
    if (c.requestedAt)
      events.push({ label: label('CONSULTATIONS.REQUESTED'), date: c.requestedAt });
    if (c.assignedAt) events.push({ label: label('CONSULTATIONS.ASSIGNED'), date: c.assignedAt });
    if (c.acknowledgedAt)
      events.push({ label: label('CONSULTATIONS.ACKNOWLEDGED'), date: c.acknowledgedAt });
    if (c.scheduledAt)
      events.push({ label: label('CONSULTATIONS.SCHEDULED_FOR'), date: c.scheduledAt });
    if (c.startedAt) events.push({ label: label('CONSULTATIONS.STARTED'), date: c.startedAt });
    if (c.completedAt)
      events.push({ label: label('CONSULTATIONS.COMPLETED'), date: c.completedAt });
    if (c.cancelledAt)
      events.push({ label: label('CONSULTATIONS.CANCELLED'), date: c.cancelledAt });
    if (c.declinedAt) events.push({ label: label('CONSULTATIONS.DECLINED'), date: c.declinedAt });
    return events.sort((a, b) => serverInstant(a.date).getTime() - serverInstant(b.date).getTime());
  }

  /* ── Schedule workflow ── */
  openSchedule(c: ConsultationResponse): void {
    this.schedulingItem.set(c);
    this.scheduleForm = { scheduledAt: '', scheduleNote: '' };
    this.showScheduleModal.set(true);
  }

  closeScheduleModal(): void {
    this.showScheduleModal.set(false);
    this.schedulingItem.set(null);
  }

  submitSchedule(): void {
    refuseFields(this.host.nativeElement, [], ['sched-at']);
    if (!this.scheduleForm.scheduledAt) {
      refuseFields(
        this.host.nativeElement,
        ['sched-at'],
        ['sched-at'],
        this.translate.instant('CONSULTATIONS.SCHEDULED_AT_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CONSULTATIONS.SCHEDULED_AT_REQUIRED'));
      return;
    }
    this.scheduling.set(true);
    this.consultService
      .schedule(
        this.schedulingItem()!.id,
        toServerDateTime(this.scheduleForm.scheduledAt), // QA D777/D784: the picker gives local wall time; the server keeps UTC.
        this.scheduleForm.scheduleNote || undefined,
      )
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('CONSULTATIONS.SCHEDULE_SUCCESS'));
          this.closeScheduleModal();
          this.scheduling.set(false);
          this.reload();
        },
        error: (err: unknown) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('CONSULTATIONS.SCHEDULE_FAILED'),
          );
          this.scheduling.set(false);
        },
      });
  }

  /* ── Acknowledge workflow ── */
  acknowledgeConsultation(c: ConsultationResponse): void {
    this.consultService.acknowledge(c.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('CONSULTATIONS.ACK_SUCCESS'));
        this.reload();
      },
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('CONSULTATIONS.ACK_FAILED')),
    });
  }

  /* ── Start workflow ── */
  startConsultation(c: ConsultationResponse): void {
    this.consultService.start(c.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('CONSULTATIONS.START_SUCCESS'));
        this.reload();
      },
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('CONSULTATIONS.START_FAILED'),
        ),
    });
  }

  /* ── Complete workflow ── */
  openComplete(c: ConsultationResponse): void {
    this.completingItem.set(c);
    this.completeForm = {
      recommendations: '',
      consultantNote: '',
      followUpRequired: false,
      followUpInstructions: '',
    };
    this.showCompleteModal.set(true);
  }

  closeCompleteModal(): void {
    this.showCompleteModal.set(false);
    this.completingItem.set(null);
  }

  submitComplete(): void {
    refuseFields(this.host.nativeElement, [], ['complete-recommendations']);
    if (!this.completeForm.recommendations.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['complete-recommendations'],
        ['complete-recommendations'],
        this.translate.instant('CONSULTATIONS.RECOMMENDATIONS_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CONSULTATIONS.RECOMMENDATIONS_REQUIRED'));
      return;
    }
    this.completing.set(true);
    this.consultService
      .complete(this.completingItem()!.id, {
        recommendations: this.completeForm.recommendations,
        consultantNote: this.completeForm.consultantNote || undefined,
        followUpRequired: this.completeForm.followUpRequired,
        followUpInstructions: this.completeForm.followUpInstructions || undefined,
      })
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('CONSULTATIONS.COMPLETE_SUCCESS'));
          this.closeCompleteModal();
          this.completing.set(false);
          this.reload();
        },
        error: (err: unknown) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('CONSULTATIONS.COMPLETE_FAILED'),
          );
          this.completing.set(false);
        },
      });
  }

  /* ── Decline workflow ── */
  openDecline(c: ConsultationResponse): void {
    this.decliningItem.set(c);
    this.declineReasonValue.set('');
    this.showDeclineModal.set(true);
  }

  closeDeclineModal(): void {
    this.showDeclineModal.set(false);
    this.decliningItem.set(null);
  }

  submitDecline(): void {
    refuseFields(this.host.nativeElement, [], ['decline-reason']);
    const reason = this.declineReasonValue().trim();
    if (!reason) {
      refuseFields(
        this.host.nativeElement,
        ['decline-reason'],
        ['decline-reason'],
        this.translate.instant('CONSULTATIONS.DECLINE_REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CONSULTATIONS.DECLINE_REASON_REQUIRED'));
      return;
    }
    this.declining.set(true);
    this.consultService.decline(this.decliningItem()!.id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('CONSULTATIONS.DECLINE_SUCCESS'));
        this.closeDeclineModal();
        this.declining.set(false);
        this.reload();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('CONSULTATIONS.DECLINE_FAILED'),
        );
        this.declining.set(false);
      },
    });
  }
}
