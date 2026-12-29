import { FrontDeskVisitHistoryComponent } from './front-desk-visit-history/front-desk-visit-history.component';
import { finalize } from 'rxjs';
import { RevealOnArrivalDirective } from '../shared/a11y/reveal-on-arrival.directive';
import { LocaleNumberPipe } from '../shared/pipes/lab-value.pipe';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { glucoseFromMgDl, glucoseMgDlToMmol } from '../shared/glucose-units';
import { formatDecimal } from '../shared/i18n/app-locale';
import {
  Component,
  computed,
  inject,
  OnInit,
  signal,
  viewChild,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { saveBlob } from '../shared/download-file';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { DeathDisputeDialogComponent } from '../mortality/death-dispute-dialog.component';
import { VoidedDeathClosuresBannerComponent } from '../mortality/voided-death-closures-banner.component';
import { SafeguardingBannerComponent } from './safeguarding-banner/safeguarding-banner.component';
import { OrderReviewPanelComponent } from './order-review-panel/order-review-panel.component';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { PatientService, PatientResponse } from '../services/patient.service';
import { contactsWithheld } from './contacts-withheld';
import { VitalSignService, VitalSignResponse } from '../services/vital-sign.service';
import { EncounterService, EncounterResponse } from '../services/encounter.service';
import { AppointmentService, AppointmentResponse } from '../services/appointment.service';
import { blobRefusalReason } from '../shared/blob-refusal';
import { ToastService } from '../core/toast.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { isHospitalIdShape } from '../core/hospital-scope-gate.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { PatientChartComponent } from './patient-chart/patient-chart.component';
import { ActiveMedicationsSummaryComponent } from './active-medications/active-medications-summary.component';
import { SourceHospitalChipComponent } from '../shared/source-hospital-chip/source-hospital-chip.component';
import { mixesHospitals } from '../shared/source-hospital-chip/mixes-hospitals';
import {
  APPOINTMENT_VIEW_ROLES,
  CHART_REVIEW_VIEW_ROLES,
  isFrontDeskOnly,
  CHART_VIEW_ROLES,
  ENCOUNTER_VIEW_ROLES,
  STORYBOARD_VIEW_ROLES,
  VITALS_VIEW_ROLES,
  VOIDED_CLOSURES_VIEW_ROLES,
  SAFEGUARDING_VIEW_ROLES,
  canInvokeCds,
} from './patient-chart/chart-access';
import { AdvanceDirectivesTabComponent } from './advance-directives/advance-directives-tab.component';
import { DIRECTIVE_ROLES } from './advance-directives/directive-access';
import { GrowthChartTabComponent } from './growth-chart/growth-chart-tab.component';
import { FluidBalanceTabComponent } from './fluid-balance/fluid-balance-tab.component';
import { MicroTabComponent } from './micro/micro-tab.component';
import { PatientPhotoComponent } from './patient-photo/patient-photo.component';
import { PrintLabelService, printFileName } from '../services/print-label.service';
import { PatientChannelPreferencesComponent } from './channel-preferences/patient-channel-preferences.component';
import { GuardianAccessComponent } from './guardian-access/guardian-access.component';
import { CoverageTabComponent } from './coverage-tab/coverage-tab.component';
import { DocumentsTabComponent } from './documents-tab/documents-tab.component';
import { HospitalScopeChipComponent } from '../shared/hospital-scope-chip/hospital-scope-chip.component';
import { MedicalHistoryTabComponent } from './medical-history-tab/medical-history-tab.component';
import { BpaPanelComponent } from './bpa-panel/bpa-panel.component';
import { StoryboardBannerComponent } from './storyboard-banner/storyboard-banner.component';
import { ChartReviewComponent } from './chart-review/chart-review.component';
import { BreakGlassBannerComponent } from './break-glass-banner/break-glass-banner.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { serverDateOrInstant } from '../shared/date-utils';
import { ClockTimePipe } from '../shared/pipes/clock-time.pipe';
import { NursingNotesPanelComponent } from '../encounters/nursing-notes-panel/nursing-notes-panel.component';
import { NursingNoteService } from '../services/nursing-note.service';
import { PatientDemographicsEditComponent } from './patient-demographics-edit/patient-demographics-edit.component';
import { isGrowthAge } from '../shared/patient-measures';
import { refusalReason, refusedFieldReasons } from '../shared/refusal-reason';
import { refuseFields } from '../shared/forms/invalid-fields';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { PhonePipe } from '../shared/pipes/phone.pipe';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { ElapsedPipe } from '../shared/pipes/elapsed.pipe';
import { NationalUniqueIdViewComponent } from './national-unique-id-view.component';
import { NationalHealthCodeViewComponent } from './national-health-code-view.component';
import { RuleStatusComponent } from '../shared/rule-status/rule-status.component';
import { PatientPortalActivationComponent } from './portal-activation/patient-portal-activation.component';
import { BloodGroupStatusComponent } from '../shared/blood-group-status/blood-group-status.component';
import { hasBloodGroupContent } from '../shared/blood-group-status/blood-group-status';
import { ChartReview, ChartReviewService } from '../services/chart-review.service';
import { NurseStationRecordAction, PatientRecordTab, RECORD_TAB_CREATE } from './record-tab-create';
import { isRecordAbsent } from '../shared/load-failure';

/** The chart-restriction reason box: the server names it `reason` in a 400. */
const RESTRICTION_REASON_FIELD = 'restriction-reason';

type SectionKey = 'overview' | 'clinical' | 'documents' | 'care' | 'administration';

type TabKey = PatientRecordTab;

@Component({
  selector: 'app-patient-detail',
  standalone: true,
  imports: [
    RevealOnArrivalDirective,
    FrontDeskVisitHistoryComponent,
    BloodGroupStatusComponent,
    PatientPortalActivationComponent,
    RuleStatusComponent,
    DateTimePipe,
    ElapsedPipe,
    DashPipe,
    PhonePipe,
    SubmitGuardDirective,
    LocaleNumberPipe,
    MeasurePipe,
    NursingNotesPanelComponent,
    ClockTimePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    DeathDisputeDialogComponent,
    VoidedDeathClosuresBannerComponent,
    SafeguardingBannerComponent,
    OrderReviewPanelComponent,
    RouterLink,
    TranslatePipe,
    PatientChartComponent,
    ActiveMedicationsSummaryComponent,
    AdvanceDirectivesTabComponent,
    GrowthChartTabComponent,
    FluidBalanceTabComponent,
    MicroTabComponent,
    PatientPhotoComponent,
    CoverageTabComponent,
    PatientChannelPreferencesComponent,
    GuardianAccessComponent,
    DocumentsTabComponent,
    HospitalScopeChipComponent,
    MedicalHistoryTabComponent,
    BpaPanelComponent,
    StoryboardBannerComponent,
    ChartReviewComponent,
    SourceHospitalChipComponent,
    BreakGlassBannerComponent,
    EnumLabelPipe,
    PatientDemographicsEditComponent,
    NationalUniqueIdViewComponent,
    NationalHealthCodeViewComponent,
  ],
  templateUrl: './patient-detail.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './patient-detail.scss',
})
export class PatientDetailComponent implements OnInit {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly patientService = inject(PatientService);
  private readonly vitalService = inject(VitalSignService);
  private readonly encounterService = inject(EncounterService);
  private readonly chartReviewService = inject(ChartReviewService);
  private readonly appointmentService = inject(AppointmentService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  protected readonly permissions = inject(PermissionService);
  /** QA D4950: the header's blood line shows for a group or for a flag from another hospital. */
  protected readonly hasBloodGroupContent = hasBloodGroupContent;
  private readonly roleContext = inject(RoleContextService);
  /**
   * r96: a platform administrator holding no role at the hospital reads the record; its identity,
   * photo and access restriction are changed by a role held there (the server decides).
   */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly printService = inject(PrintLabelService);
  // Optional: a few specs build the component outside a view (no ElementRef there).
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });

  patient = signal<PatientResponse | null>(null);
  private refreshTabAfterScope = false;
  private tabAwaitingPatient = false;
  loading = signal(true);
  activeTab = signal<TabKey>('overview');
  /** QA R109-05: the tab a link named (`?tab=`), until it is scrolled into view and focused. */
  readonly arrivalTab = signal<TabKey | null>(null);
  /** The section button stands for the link's tab when its section shows no sub-tabs. */
  readonly arrivalSection = computed<SectionKey | null>(() =>
    this.arrivalTab() !== null && this.sectionTabs().length <= 1 ? this.activeSection() : null,
  );
  /**
   * Arrival from « Vérifier les coordonnées du patient » (/patient-notifications):
   * ?tab=administration&focus=verify&channel=SMS opens the recipient-verification card,
   * focused, with that channel highlighted. Cleared when another tab is chosen.
   */
  readonly verifyOnArrival = signal(false);
  readonly verifyChannel = signal<'SMS' | 'EMAIL' | null>(null);

  readonly sections: { key: SectionKey; label: string; icon: string }[] = [
    { key: 'overview', label: 'PATIENTS.SUMMARY', icon: 'space_dashboard' },
    { key: 'clinical', label: 'PATIENTS.CLINICAL_RECORD', icon: 'clinical_notes' },
    { key: 'documents', label: 'PATIENT_DOCUMENTS.TAB', icon: 'folder_open' },
    { key: 'care', label: 'PATIENTS.CARE_PATHWAY', icon: 'event_note' },
    { key: 'administration', label: 'PATIENTS.ADMINISTRATION', icon: 'admin_panel_settings' },
  ];

  readonly navigationTabs = computed(() => {
    // `fullLabel`: the words behind a tab whose label is an abbreviation (tooltip and accessible name).
    const tabs: {
      key: TabKey;
      section: SectionKey;
      label: string;
      visible: boolean;
      fullLabel?: string;
    }[] = [
      { key: 'overview', section: 'overview', label: 'PATIENTS.SUMMARY', visible: true },
      { key: 'medical', section: 'clinical', label: 'PATIENTS.MEDICAL', visible: true },
      { key: 'chart', section: 'clinical', label: 'CHART.TAB', visible: this.canViewChart() },
      {
        key: 'med-history',
        section: 'clinical',
        label: 'MED_HISTORY.TAB',
        visible: this.canViewMedHistory(),
      },
      {
        key: 'vitals',
        section: 'clinical',
        label: 'PATIENTS.VITALS',
        visible: this.canViewVitals(),
      },
      { key: 'growth', section: 'clinical', label: 'GROWTH.TAB', visible: this.showGrowthTab() },
      {
        key: 'fluid-balance',
        section: 'clinical',
        label: 'FLUID_BALANCE.TAB',
        fullLabel: 'FLUID_BALANCE.TAB_FULL',
        visible: this.canViewFluidBalance(),
      },
      { key: 'micro', section: 'clinical', label: 'MICRO.TAB', visible: this.canViewMicro() },
      {
        // QA D2583 (r65): the nursing care notes, with their addenda, on the chart itself.
        key: 'nursing-notes',
        section: 'clinical',
        label: 'NURSING_NOTES.TAB',
        visible: this.canReadNursingNotes(),
      },
      {
        key: 'chart-review',
        section: 'clinical',
        label: 'CHART_REVIEW.TAB_LABEL',
        visible: this.canViewChartReview(),
      },
      {
        key: 'directives',
        section: 'clinical',
        label: 'DIRECTIVES.TAB_LABEL',
        visible: this.canViewDirectives(),
      },
      {
        key: 'documents',
        section: 'documents',
        label: 'PATIENT_DOCUMENTS.TAB',
        visible: this.canViewDocuments(),
      },
      {
        key: 'encounters',
        section: 'care',
        label: 'PATIENTS.ENCOUNTERS_TAB',
        visible: this.canViewEncounters(),
      },
      {
        key: 'appointments',
        section: 'care',
        label: 'PATIENTS.APPOINTMENTS_TAB',
        visible: this.canViewAppointments(),
      },
      {
        key: 'administration',
        section: 'administration',
        label: 'PATIENTS.HOSPITAL_INFO',
        visible: true,
      },
      {
        key: 'coverage',
        section: 'administration',
        label: 'COVERAGE.TAB',
        visible: this.canViewCoverage(),
      },
    ];
    return tabs.filter((tab) => tab.visible);
  });

  readonly activeSection = computed<SectionKey>(() => {
    return this.navigationTabs().find((tab) => tab.key === this.activeTab())?.section ?? 'overview';
  });

  sectionVisible(section: SectionKey): boolean {
    return this.navigationTabs().some((tab) => tab.section === section);
  }

  readonly sectionTabs = computed(() => {
    return this.navigationTabs().filter((tab) => tab.section === this.activeSection());
  });

  setSection(section: SectionKey): void {
    const first = this.navigationTabs().find((tab) => tab.section === section);
    if (first) this.setTab(first.key);
  }

  /* Sub-tab data */
  vitals = signal<VitalSignResponse[]>([]);
  vitalsLoading = signal(false);
  /** QA D504 — other hospitals' vitals are held back by the patient's opt-out. */
  vitalsWithheld = signal(false);
  encounters = signal<EncounterResponse[]>([]);
  encountersLoading = signal(false);
  /** QA D504 — other hospitals' encounters are held back by the patient's opt-out. */
  encountersWithheld = signal(false);
  /**
   * QA R116-P5-10: with no visit at this hospital, the visits other hospitals share (the chart review's count),
   * so « Aucune consultation » points to them instead of reading as « never seen ». 0 when none or not readable.
   */
  otherHospitalEncounters = signal(0);
  appointments = signal<AppointmentResponse[]>([]);
  /** QA r125: the journey lists hold rows of more than one hospital, so every row names its own. */
  readonly encountersMixed = computed(() => mixesHospitals(this.encounters()));
  readonly appointmentsMixed = computed(() => mixesHospitals(this.appointments()));
  appointmentsLoading = signal(false);

  /** The route's patient id; read by the template for the restricted-chart prompt (E8 #54). */
  patientId = '';

  /**
   * QA D1036 / D926: the full name with the middle name, each part once and
   * single-spaced. The header and "Full name" showed first and last only.
   */
  fullName(p: Pick<PatientResponse, 'firstName' | 'middleName' | 'lastName'>): string {
    return [p.firstName, p.middleName, p.lastName]
      .map((part) => (part ?? '').trim())
      .filter((part) => part !== '')
      .join(' ');
  }

  ngOnInit(): void {
    // Opening the record also re-asks for the write capabilities after a failed load.
    this.capabilities.refresh();
    const hospitalId = this.route.snapshot.queryParamMap?.get('hospitalId');
    if (this.roleContext.isSuperAdmin() && isHospitalIdShape(hospitalId)) {
      this.roleContext.scopeToHospital(hospitalId);
    }
    const id = this.route.snapshot.paramMap.get('id');
    if (!id) {
      this.router.navigate(['/patients']);
      return;
    }
    this.patientId = id;
    this.loadPatient(id);
    // QA D6008: back from the nurse station's form, the record reopens on the tab it left.
    const tab = this.route.snapshot.queryParamMap?.get('tab');
    if (tab && this.navigationTabs().some((t) => t.key === tab)) {
      if (tab === 'administration') this.readVerifyArrival();
      this.setTab(tab as TabKey);
      // The verification card a link points at takes the focus itself.
      if (!this.verifyOnArrival()) this.arrivalTab.set(tab as TabKey);
    }
  }

  /** ?focus=verify&channel=SMS|EMAIL — anything else is ignored. */
  private readVerifyArrival(): void {
    const query = this.route.snapshot.queryParamMap;
    if (query?.get('focus') !== 'verify') return;
    const channel = query.get('channel');
    this.verifyOnArrival.set(true);
    this.verifyChannel.set(channel === 'SMS' || channel === 'EMAIL' ? channel : null);
  }

  /**
   * QA D6008: the vitals and care-note tabs offer their create action to the roles
   * RECORD_TAB_CREATE lists (the server's create gate, for the roles the form is open to).
   */
  canCreateIn(tab: TabKey): boolean {
    const create = RECORD_TAB_CREATE[tab];
    return !!create && this.roleContext.hasAnyActiveRole([...create.roles]);
  }

  /**
   * The nurse station's own form for this patient (no copy of it here): the station opens
   * it from the query and comes back to this tab after. Only ids travel in the URL.
   */
  nurseStationQuery(action: NurseStationRecordAction, tab: TabKey): Record<string, string> {
    const scope = this.recordHospitalQuery();
    const hospitalSuffix = scope ? `&hospitalId=${encodeURIComponent(scope.hospitalId)}` : '';
    return {
      record: action,
      patientId: this.patientId,
      returnTo: `/patients/${this.patientId}?tab=${tab}${hospitalSuffix}`,
      ...(scope ?? {}),
    };
  }

  recordHospitalQuery(): { hospitalId: string } | null {
    const hospitalId = this.scopedHospitalId();
    return this.roleContext.isSuperAdmin() && isHospitalIdShape(hospitalId) ? { hospitalId } : null;
  }

  /** Emergency access follows the selected scope, not the account's primary hospital. */
  currentHospitalId(): string | null {
    return this.scopedHospitalId();
  }

  /** E9 #64 — the break-glass banner, so a restricted line can open its declaration. */
  private readonly breakGlass = viewChild(BreakGlassBannerComponent);

  /**
   * E9 #64 — bumped when a break-the-glass session is declared or ends. The
   * storyboard and the chart take it as an input and re-read on it: what
   * they withhold depends on the session.
   */
  readonly accessEpoch = signal(0);

  /** "Ouvrir avec motif" on any restricted line: one declaration, one reason. */
  openRestrictedRows(): void {
    this.breakGlass()?.openDeclare();
  }

  onBreakGlassSessionChanged(): void {
    this.accessEpoch.update((n) => n + 1);
    // E8 #54: a session declared from the restricted prompt opens the chart.
    if (this.restricted()) this.loadPatient(this.patientId);
  }

  /**
   * The hospital this page's requests are scoped to: the hospital the user
   * actually picked, not `activeHospitalId`, which is the JWT primary and stays
   * non-null even when the chip reads "All hospitals".
   *
   * Sending the primary here is what let the chart header and the storyboard
   * answer about one hospital while the FHIR export — which reads the
   * X-Hospital-Id the interceptor derives from this same signal — answered
   * about another, on one page, for one patient.
   */
  scopedHospitalId(): string | null {
    return this.roleContext.effectiveHospitalIdForRequest() ?? null;
  }

  /**
   * QA PR12: the hospital the record's embedded panels read with. The selected scope when there
   * is one; otherwise, for a platform super-admin, the hospital the patient is registered at,
   * which the record already knows. A panel given this never asks for a hospital the record has
   * (`scripts/lib/record-hospital-context.test.mjs` holds every such panel to it).
   */
  recordHospitalId(): string | null {
    const scoped = this.scopedHospitalId();
    if (scoped) return scoped;
    if (!this.roleContext.isSuperAdmin()) return null;
    const registered = this.patient()?.hospitalId;
    return isHospitalIdShape(registered) && registered !== '00000000-0000-0000-0000-000000000000'
      ? registered
      : null;
  }

  /** E8 #54 — the chart is restricted and the caller holds no live session: the page shows the declaration prompt. */
  readonly restricted = signal(false);
  /**
   * QA D998: a chart that does not open here (not registered at this
   * hospital, or no longer there) is explained on this page. A toast followed
   * by a redirect to the list was lost with the navigation, so the user saw
   * the list with no word on why.
   */
  readonly unavailable = signal(false);
  /**
   * QA r121 S-1: the chart could not be read (no connection, a timeout, a server error, a refusal).
   * Nothing is known about the record, so nothing is said about registering: the page offers to
   * try again. Only the server's 404 means "not at this hospital" ({@link unavailable}).
   */
  readonly loadFailed = signal(false);
  /** The server's own reason when it refused the read (a 4xx with a message); else the general text. */
  readonly loadFailureReason = signal<string | null>(null);

  /** The urgent dispute of a recorded death: a doctor here; the server asks the role at this hospital. */
  showDeathDispute = signal(false);

  canDisputeDeath(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR']);
  }

  onDeathDisputed(): void {
    this.showDeathDispute.set(false);
    this.loadPatient(this.patientId);
  }

  loadPatient(id: string): void {
    this.loading.set(true);
    this.restricted.set(false);
    this.unavailable.set(false);
    this.loadFailed.set(false);
    this.loadFailureReason.set(null);
    const hospitalId = this.scopedHospitalId() ?? undefined;
    const scopeRevision = this.roleContext.scopeRevision;
    this.patientService.getById(id, hospitalId).subscribe({
      next: (p) => {
        const registeredHospital = p.hospitalId;
        if (
          !hospitalId &&
          this.roleContext.isSuperAdmin() &&
          this.roleContext.scopeRevision === scopeRevision &&
          !this.scopedHospitalId() &&
          isHospitalIdShape(registeredHospital) &&
          registeredHospital !== '00000000-0000-0000-0000-000000000000'
        ) {
          this.roleContext.scopeToHospital(registeredHospital);
          this.refreshTabAfterScope = true;
          void this.router.navigate([], {
            relativeTo: this.route,
            queryParams: { hospitalId: registeredHospital },
            queryParamsHandling: 'merge',
            replaceUrl: true,
          });
          this.loadPatient(id);
          return;
        }
        this.patient.set(p);
        this.loading.set(false);
        if (
          this.tabAwaitingPatient ||
          (this.refreshTabAfterScope && hospitalId && this.scopedHospitalId() === hospitalId)
        ) {
          this.refreshTabAfterScope = false;
          this.tabAwaitingPatient = false;
          this.setTab(this.activeTab());
        }
      },
      error: (err: HttpErrorResponse) => {
        this.loading.set(false);
        if (err.status === 403 && err.error?.code === 'CHART_RESTRICTED') {
          // Loud by design: a restricted chart is not a missing one.
          this.restricted.set(true);
          return;
        }
        if (isRecordAbsent(err)) {
          this.unavailable.set(true);
          return;
        }
        this.loadFailureReason.set(refusalReason(err));
        this.loadFailed.set(true);
      },
    });
  }

  /** QA r121 S-1: the same read again, from the "could not load" state. */
  retryLoadPatient(): void {
    this.loadPatient(this.patientId);
  }

  /** Restricting a chart is the hospital administrator's act (E8 #54). */
  canManageRestriction(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']);
  }

  /**
   * r96: the restriction is read by the administrators; applying or lifting it needs a role held at the hospital,
   * of the record's home organisation (the server refuses another organisation's).
   */
  canChangeRestriction(): boolean {
    return (
      this.capabilities.canWrite('patientRecordWrite') &&
      this.canManageRestriction() &&
      this.patient()?.demographicsEditable !== false
    );
  }

  /** r96: "Modifier" and the history entry open the identity form only for a role held at the hospital. */
  openDemographicsEdit(): void {
    if (!this.capabilities.canWrite('patientRecordWrite')) return;
    this.editingDemographics.set(true);
  }

  readonly restrictionReason = signal('');
  readonly restrictionSubmitting = signal(false);

  setChartRestriction(restricted: boolean): void {
    if (!this.canChangeRestriction()) return;
    const p = this.patient();
    if (!p || this.restrictionSubmitting()) return;
    const reason = this.restrictionReason().trim();
    if (restricted && reason.length < 5) {
      const message = this.translate.instant('PATIENTS.CHART_RESTRICTION_REASON_REQUIRED');
      refuseFields(
        this.host?.nativeElement,
        [RESTRICTION_REASON_FIELD],
        [RESTRICTION_REASON_FIELD],
        message,
      );
      this.toast.error(message);
      return;
    }
    refuseFields(this.host?.nativeElement, [], [RESTRICTION_REASON_FIELD], '');
    this.restrictionSubmitting.set(true);
    this.patientService
      .setChartRestriction(p.id, restricted, restricted ? reason : undefined)
      .subscribe({
        next: (updated) => {
          this.patient.set(updated);
          this.restrictionReason.set('');
          this.restrictionSubmitting.set(false);
          this.toast.success(
            this.translate.instant(
              restricted
                ? 'PATIENTS.CHART_RESTRICTION_APPLIED'
                : 'PATIENTS.CHART_RESTRICTION_LIFTED',
            ),
          );
        },
        error: (err: HttpErrorResponse) => {
          this.restrictionSubmitting.set(false);
          // A 400 that names the reason is shown on the field, not only in a toast.
          const named = refusedFieldReasons(err, { reason: RESTRICTION_REASON_FIELD });
          if (named.length) {
            refuseFields(
              this.host?.nativeElement,
              named.map(([id, message]) => ({ id, message })),
              [RESTRICTION_REASON_FIELD],
            );
          }
          this.toast.error(
            err?.error?.message ?? this.translate.instant('PATIENTS.CHART_RESTRICTION_FAILED'),
          );
        },
      });
  }

  /** Mirrors PatientVitalSignController's READ list.
   *
   *  Was hasPermission('Update Vital Signs') — a WRITE permission gating a
   *  READ tab, which is exactly the trap canViewGrowth() below documents. It
   *  hid the vitals tab from every read-only role, including the consulting
   *  clinicians the backend admits since audit decision D7. */
  canViewVitals(): boolean {
    return this.roleContext.hasAnyActiveRole(VITALS_VIEW_ROLES);
  }

  /**
   * The staff vitals reads refuse a request with no hospital scope (a
   * super-admin in global view): they used to answer with every hospital's
   * vitals, gated by nothing and disclosed to no one. The tab declines to
   * read without one, as the chart's Labs section does.
   */
  vitalsScoped(): boolean {
    return this.scopedHospitalId() != null;
  }

  /** QA D927: only the roles `GET /nurse/notes` admits load the panel (a refused read would leave the page). */
  canReadNursingNotes(): boolean {
    return this.roleContext.hasAnyActiveRole(NursingNoteService.READER_ROLES);
  }

  /** Mirrors EncounterController's list READ gate — likewise not the
   *  'Create Encounters' write permission it used to check. */
  canViewEncounters(): boolean {
    return this.roleContext.hasAnyActiveRole(ENCOUNTER_VIEW_ROLES);
  }
  /** Mirrors AppointmentController's per-patient READ gate (E9 #69). */
  canViewAppointments(): boolean {
    return this.roleContext.hasAnyActiveRole(APPOINTMENT_VIEW_ROLES);
  }

  /** Chart Review is its own backend (ChartReviewController) with its own,
   *  broader list — the lab and pharmacy roles read the longitudinal record
   *  without being able to open encounters. Gating both tabs on one flag hid
   *  that difference. */
  canViewChartReview(): boolean {
    return this.roleContext.hasAnyActiveRole(CHART_REVIEW_VIEW_ROLES);
  }

  /**
   * RCPT-CLIN (user decision 2026-11-06): the front desk reads no clinical
   * content. The server refuses the storyboard and removes allergies and the
   * history from the patient it answers; this hides what would otherwise read
   * as "none recorded", a false statement about the patient.
   */
  isFrontDeskOnly(): boolean {
    return isFrontDeskOnly((roles) => this.roleContext.hasAnyActiveRole(roles));
  }

  /** Mirrors GrowthChartController's @PreAuthorize list exactly — NOT the
   *  'Update Vital Signs' write permission the vitals tab uses, because a
   *  read-only chart gated on a write permission locks out read-only roles. */
  canViewGrowth(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_DOCTOR',
      'ROLE_SUPER_ADMIN',
    ]);
  }

  /** Mirrors IntakeOutputController's @PreAuthorize list exactly. */
  canViewFluidBalance(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_DOCTOR',
      'ROLE_SUPER_ADMIN',
    ]);
  }

  /* ── Address history (Tier 2 #38) ── */
  addressHistoryLoaded = signal(false);
  addressHistory = signal<import('../services/patient.service').PatientAddressHistoryEntry[]>([]);

  loadAddressHistory(): void {
    this.patientService.addressHistory(this.patientId).subscribe({
      next: (entries) => {
        this.addressHistory.set(entries);
        this.addressHistoryLoaded.set(true);
      },
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PATIENTS.ADDRESS_HISTORY_FAILED'),
        ),
    });
  }

  /* ── FHIR record download (Tier 2 #44) ── */
  recordDownloadLoading = signal(false);

  /** Mirrors PatientRecordExportController.EXPORT_ROLES exactly — a full
   *  record export is a wider disclosure than a chart tab, so the
   *  receptionist chart roles do not carry over. */
  canDownloadRecord(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_DOCTOR',
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_SUPER_ADMIN',
    ]);
  }

  downloadRecord(): void {
    if (this.recordDownloadLoading()) return;
    this.recordDownloadLoading.set(true);
    this.patientService
      .downloadRecordPdf(this.patientId)
      // Review of #1729: a read cancelled by a change of subject completes without a value.
      .pipe(finalize(() => this.recordDownloadLoading.set(false)))
      .subscribe({
        next: (blob) => {
          this.recordDownloadLoading.set(false);
          // QA D1009: named by the MRN the user can read, not the patient's database id.
          saveBlob(blob, `patient-record-${this.patient()?.mrn || 'export'}.pdf`);
        },
        error: (err: HttpErrorResponse) => {
          this.recordDownloadLoading.set(false);
          this.reportDownloadFailure(err);
        },
      });
  }

  /**
   * The request is a `blob` download, so an error body arrives as a Blob and
   * never as parsed JSON — reading `err.error.message` yields undefined and
   * the operator is left with "could not be downloaded" for every cause.
   * The overwhelmingly common failure is a scope mismatch (the chart page
   * lets a super admin open any patient, while the export stays scoped to
   * the active hospital), and that one has a remedy the user can act on:
   * switch hospital with the scope picker.
   */
  private reportDownloadFailure(err: HttpErrorResponse): void {
    const fallback =
      err.status === 404
        ? 'PATIENTS.DOWNLOAD_RECORD_WRONG_HOSPITAL'
        : 'PATIENTS.DOWNLOAD_RECORD_FAILED';
    // The server's own wording when it sent one: it names the remedy.
    void blobRefusalReason(err).then((reason) =>
      this.toast.error(reason ?? this.translate.instant(fallback)),
    );
  }

  /* ── Wristband printing (P3 #23b) ── */
  wristbandLoading = signal(false);

  /** Mirrors PrintLabelController.WRISTBAND_ROLES exactly. */
  canPrintWristband(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_RECEPTIONIST',
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_DOCTOR',
      'ROLE_SUPER_ADMIN',
    ]);
  }

  printWristband(): void {
    if (this.wristbandLoading()) return;
    this.wristbandLoading.set(true);
    this.printService
      .printPdf(
        this.printService.getWristbandPdf(this.patientId),
        printFileName('bracelet', this.patientId),
      )
      // Review of #1729: a read cancelled by a change of subject completes without a value.
      .pipe(finalize(() => this.wristbandLoading.set(false)))
      .subscribe({
        next: () => {
          this.wristbandLoading.set(false);
        },
        error: (err: unknown) => {
          this.wristbandLoading.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PATIENTS.WRISTBAND_FAILED'),
          );
        },
      });
  }

  /** QA D926: the demographics edit dialog is open. */
  editingDemographics = signal(false);

  /** QA r70 D3206: mirrors PatientPortalActivationController's roles (the service scopes them to this hospital). */
  canHandOverPortalCode(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_RECEPTIONIST', 'ROLE_HOSPITAL_ADMIN']);
  }

  /**
   * QA r70 D3223: the roles the server lets write the clinical fields (PatientServiceImpl#writesClinicalFields):
   * the personal history is recorded from the chart by a doctor, nurse or midwife.
   */
  writesClinicalFields(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE']);
  }

  /** QA D926: mirrors PATCH /patients/{id}'s @PreAuthorize list. */
  canEditDemographics(): boolean {
    if (!this.capabilities.canWrite('patientRecordWrite')) return false;
    return this.roleContext.hasAnyActiveRole([
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_RECEPTIONIST',
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_DOCTOR',
      'ROLE_SUPER_ADMIN',
    ]);
  }

  /** QA D926: the corrected chart replaces the shown one. */
  onDemographicsSaved(updated: PatientResponse): void {
    const current = this.patient();
    this.patient.set(current ? { ...current, ...updated } : updated);
    this.editingDemographics.set(false);
  }

  /** Mirrors PatientPhotoController.WRITE_ROLES exactly (P3 #21). */
  canEditPhoto(): boolean {
    if (!this.capabilities.canWrite('patientRecordWrite')) return false;
    // The photo belongs to the identity, which only the home organisation of the record changes.
    if (this.patient()?.demographicsEditable === false) return false;
    return this.roleContext.hasAnyActiveRole([
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_RECEPTIONIST',
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_DOCTOR',
      'ROLE_SUPER_ADMIN',
    ]);
  }

  /** Mirrors PatientMicroCultureController's @PreAuthorize list exactly —
   *  PHARMACIST included deliberately (susceptibilities drive stewardship). */
  canViewMicro(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_DOCTOR',
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_SUPER_ADMIN',
      'ROLE_LAB_SCIENTIST',
      'ROLE_LAB_TECHNICIAN',
      'ROLE_LAB_MANAGER',
      'ROLE_LAB_DIRECTOR',
      'ROLE_QUALITY_MANAGER',
      'ROLE_PHARMACIST',
    ]);
  }

  /** Growth charts are a pediatric surface (WHO/CDC curves stop at 19); the
   *  tab hides for adults rather than rendering a lifetime weight log. */
  showGrowthTab(): boolean {
    if (!this.canViewGrowth()) return false;
    // QA D1077: one rule for every growth surface (shared/patient-measures).
    return isGrowthAge(this.patient()?.dateOfBirth);
  }

  /** Whether the current user can view the structured Chart tab (roles that can
   *  access at least one of allergies / diagnoses / chart updates). */
  canViewChart(): boolean {
    return this.roleContext.hasAnyActiveRole(CHART_VIEW_ROLES);
  }

  /**
   * The Best-Practice Advisory panel POSTs to /cds-services on load, which the
   * backend admits for CDS_CLINICIAN_ROLES only. Reception, admins, the lab
   * bench and the consulting clinicians open this page too; for them the
   * panel is not rendered at all.
   */
  canSeeBpaPanel(): boolean {
    return canInvokeCds(this.roleContext);
  }

  /** QA D1524: the voided-death banner, for the roles GET .../voided-closures admits. */
  canSeeVoidedClosures(): boolean {
    return this.roleContext.hasAnyActiveRole(VOIDED_CLOSURES_VIEW_ROLES);
  }

  /** r53: the child-protection vigilance banner, for the roles GET /safeguarding/patients/{id}/reviews admits. */
  canSeeSafeguarding(): boolean {
    return this.roleContext.hasAnyActiveRole(SAFEGUARDING_VIEW_ROLES);
  }

  /** QA D1524: the storyboard banner, for the roles GET /patients/{id}/storyboard admits. */
  canSeeStoryboard(): boolean {
    return this.roleContext.hasAnyActiveRole(STORYBOARD_VIEW_ROLES);
  }

  /** Insurance endpoints grant HOSPITAL_ADMIN/RECEPTIONIST/NURSE/DOCTOR only
   *  (no SUPER_ADMIN on the backend), so the Coverage tab mirrors that. */
  canViewCoverage(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_RECEPTIONIST',
      'ROLE_NURSE',
      'ROLE_DOCTOR',
    ]);
  }

  /**
   * The scope the Documents tab's list was loaded for.
   *
   * The tab is hospital-pinned (the backend reads through the hospital the
   * patient is registered at). The chart has no scope selector of its own, so
   * the tab hosts the cross-tenant chip and forwards the selection; a change
   * re-fetches under the new X-Hospital-Id.
   *
   * DERIVED from the live scope, not a signal the chip writes into.
   *
   * `DocumentsTabComponent` reloads only when this input actually changes, and
   * the value itself is never sent — the interceptor scopes the request — so
   * the input has to track whatever the interceptor will send or the two drift
   * apart. A `null` seed did that immediately (the chip's "All hospitals"
   * emitted null, matched the seed, reloaded nothing, and the chip then read
   * "all" over the pinned hospital's documents); a value captured once at
   * construction does it more slowly, as soon as anything else moves the
   * scope while the chart is open. The chip mutates `RoleContextService`
   * BEFORE it emits, so reading the service covers the chip's own picks too,
   * and its `scopeChange` output is no longer needed here.
   */
  readonly documentsScope = computed(() => this.scopedHospitalId());
  /** QA R109-03: the emergency contact is held by the patient's home facility, not missing. */
  readonly contactsWithheld = computed(() => contactsWithheld(this.patient()));

  /** Mirrors PatientDocumentStaffController.READ_ROLES: the roles that read every
   *  type of upload, no lab roles, no pharmacy (QA D112), never ROLE_PATIENT
   *  (their reads stay on /me). */
  static readonly DOCUMENT_CLINICAL_ROLES = [
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
  ];

  /** QA D1599: the front desk opens insurance papers only (ACCESS_ROLES minus the above). */
  static readonly DOCUMENT_INSURANCE_ROLES = ['ROLE_RECEPTIONIST'];

  canViewDocuments(): boolean {
    return this.roleContext.hasAnyActiveRole([
      ...PatientDetailComponent.DOCUMENT_CLINICAL_ROLES,
      ...PatientDetailComponent.DOCUMENT_INSURANCE_ROLES,
    ]);
  }

  /** The tab is the insurance-only view unless the active role reads every type. */
  documentsInsuranceOnly(): boolean {
    return !this.roleContext.hasAnyActiveRole(PatientDetailComponent.DOCUMENT_CLINICAL_ROLES);
  }

  /** Backend reads on /medical-history exclude admins (they may only delete). */
  canViewMedHistory(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_DOCTOR',
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_LAB_SCIENTIST',
      'ROLE_PHARMACIST',
    ]);
  }

  /** Mirrors AdvanceDirectiveController.CLINICAL_ROLES via DIRECTIVE_ROLES. */
  canViewDirectives(): boolean {
    return this.roleContext.hasAnyActiveRole(DIRECTIVE_ROLES);
  }

  setTab(tab: TabKey): void {
    if (tab !== 'administration') {
      this.verifyOnArrival.set(false);
      this.verifyChannel.set(null);
    }
    this.activeTab.set(tab);
    if (this.roleContext.isSuperAdmin() && this.loading() && !this.scopedHospitalId()) {
      this.tabAwaitingPatient = true;
      return;
    }
    if (
      tab === 'vitals' &&
      this.canViewVitals() &&
      this.vitalsScoped() &&
      this.vitals().length === 0
    )
      this.loadVitals();
    if (tab === 'encounters' && this.canViewEncounters() && this.encounters().length === 0)
      this.loadEncounters();
    if (tab === 'appointments' && this.canViewAppointments() && this.appointments().length === 0)
      this.loadAppointments();
  }

  private loadVitals(): void {
    this.vitalsLoading.set(true);
    this.vitalService.getRecent(this.patientId).subscribe({
      next: (result) => {
        this.vitals.set(result.items);
        this.vitalsWithheld.set(result.withheld);
        this.vitalsLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('PATIENTS.VITALS_LOAD_FAILED'));
        this.vitalsLoading.set(false);
      },
    });
  }

  private loadEncounters(): void {
    this.encountersLoading.set(true);
    this.encounterService.listForPatient(this.patientId).subscribe({
      next: (result) => {
        this.encounters.set(result.items);
        this.encountersWithheld.set(result.withheld);
        this.encountersLoading.set(false);
        this.otherHospitalEncounters.set(0);
        if (result.items.length === 0 && this.canViewChartReview()) this.countSharedEncounters();
      },
      error: () => {
        this.toast.error(this.translate.instant('PATIENTS.ENCOUNTERS_LOAD_FAILED'));
        this.encountersLoading.set(false);
      },
    });
  }

  /** QA R116-P5-10: how many of the visits the chart review lists were recorded at another hospital. */
  private countSharedEncounters(): void {
    this.chartReviewService
      .getChartReview(this.patientId, this.recordHospitalId(), 100, 'ENCOUNTERS')
      .subscribe({
        next: (chart) => this.otherHospitalEncounters.set(sharedEncounterCount(chart)),
        error: () => this.otherHospitalEncounters.set(0),
      });
  }

  private loadAppointments(): void {
    this.appointmentsLoading.set(true);
    this.appointmentService.list({ patientId: this.patientId }).subscribe({
      next: (a) => {
        this.appointments.set(a);
        this.appointmentsLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('PATIENTS.APPOINTMENTS_LOAD_FAILED'));
        this.appointmentsLoading.set(false);
      },
    });
  }

  // ── Helpers ──────────────────────────────────────────────────────────────

  getInitials(p: PatientResponse): string {
    return `${p.firstName?.charAt(0) ?? ''}${p.lastName?.charAt(0) ?? ''}`.toUpperCase();
  }

  getAge(dob?: string, now: Date = new Date()): string {
    if (!dob) return '—';
    const birth = serverDateOrInstant(dob);
    // QA r81 D4114: a newborn read « 0 ans »; under a month in days, under two years in months.
    let months = (now.getFullYear() - birth.getFullYear()) * 12 + now.getMonth() - birth.getMonth();
    if (now.getDate() < birth.getDate()) months--;
    const singular = (n: number) =>
      n === 1 ||
      (n === 0 && (this.translate.getCurrentLang() || 'fr').toLowerCase().startsWith('fr'));
    if (months < 1) {
      const days = Math.max(0, Math.floor((now.getTime() - birth.getTime()) / 86_400_000));
      return this.translate.instant(singular(days) ? 'PATIENTS.AGE_DAY' : 'PATIENTS.AGE_DAYS', {
        count: days,
      });
    }
    if (months < 24) {
      return this.translate.instant(
        singular(months) ? 'PATIENTS.AGE_MONTH' : 'PATIENTS.AGE_MONTHS',
        {
          count: months,
        },
      );
    }
    let age = now.getFullYear() - birth.getFullYear();
    if (
      now.getMonth() < birth.getMonth() ||
      (now.getMonth() === birth.getMonth() && now.getDate() < birth.getDate())
    ) {
      age--;
    }
    return this.translate.instant(age === 1 ? 'PATIENTS.AGE_YEAR' : 'PATIENTS.AGE_YEARS', {
      count: age,
    });
  }

  /** True for a real measurement, including 0 — but not null/undefined.
   *  (A missing JSON key parses to undefined, which `=== null` misses; that
   *  exact gap once hid this tab's wire mismatch behind "sparse data".) */
  /** QA D530: glucose shown in mmol/L, the unit the lab reports. */
  glucoseMmol(mgDl: number | null | undefined): string {
    return mgDl == null ? '' : formatDecimal(glucoseMgDlToMmol(mgDl), 1);
  }

  /** QA D6100: and in g/L, the other unit French laboratories report glycaemia in. */
  glucoseGramsPerLitre(mgDl: number | null | undefined): string {
    return mgDl == null ? '' : formatDecimal(glucoseFromMgDl(mgDl, 'G_L'), 2);
  }

  hasValue(value: number | null | undefined): boolean {
    return value !== null && value !== undefined;
  }

  hasNoMetrics(v: VitalSignResponse): boolean {
    return [
      v.heartRateBpm,
      v.systolicBpMmHg,
      v.diastolicBpMmHg,
      v.temperatureCelsius,
      v.spo2Percent,
      v.respiratoryRateBpm,
      v.bloodGlucoseMgDl,
      v.weightKg,
      v.heightCm,
      v.headCircumferenceCm,
    ].every((value) => !this.hasValue(value));
  }

  getEncounterStatusClass(status: string): string {
    switch (status) {
      case 'COMPLETED':
        return 'status-badge completed';
      case 'SCHEDULED':
      case 'ARRIVED':
      case 'IN_PROGRESS':
        return 'status-badge scheduled';
      case 'CANCELLED':
      case 'LEFT_WITHOUT_BEING_SEEN':
        return 'status-badge cancelled';
      default:
        return 'status-badge';
    }
  }

  getApptStatusClass(status: string): string {
    switch (status) {
      case 'COMPLETED':
        return 'status-badge completed';
      case 'SCHEDULED':
      case 'CONFIRMED':
        return 'status-badge scheduled';
      case 'CANCELLED':
      case 'NO_SHOW':
        return 'status-badge cancelled';
      case 'IN_PROGRESS':
        return 'status-badge in-progress';
      default:
        return 'status-badge';
    }
  }
}

/**
 * QA R116-P5-10 (Rex review of #1778): how many visits the chart review holds from other hospitals. The page
 * carries at most its first rows, so the count is the server's total less the reader's own rows on the page
 * (called when this hospital lists no visit, so none of its own lies beyond the page).
 */
export function sharedEncounterCount(chart: ChartReview | null | undefined): number {
  if (!chart?.hospitalId) return 0;
  const rows = chart.encounters ?? [];
  const foreignOnPage = rows.filter(
    (e) => !!e.hospitalId && e.hospitalId !== chart.hospitalId,
  ).length;
  // The reader's own rows, and any row naming no hospital, are never counted as another hospital's.
  const notForeignOnPage = rows.length - foreignOnPage;
  const total = chart.totals?.encounters;
  return typeof total === 'number'
    ? Math.max(foreignOnPage, total - notForeignOnPage)
    : foreignOnPage;
}
