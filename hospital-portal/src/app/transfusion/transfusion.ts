import { personName } from '../shared/pipes/person-name.pipe';
import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { RevealOnArrivalDirective } from '../shared/a11y/reveal-on-arrival.directive';
import {
  Component,
  DestroyRef,
  ElementRef,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { isOrderCancellable } from '../shared/order-lifecycle';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { ActivatedRoute } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import {
  AboGroup,
  AntibodyScreenResult,
  AntibodyStatusResponse,
  AntibodyWorkupStatus,
  BloodProductType,
  BloodStockLevel,
  BloodUnitResponse,
  BloodUnitReturnOutcome,
  BloodUnitStatus,
  EmergencyReleaseOptions,
  OPositiveRule,
  PatientBloodGroupResponse,
  PatientInformedStatus,
  RhFactor,
  BEDSIDE_IDENTITY_METHODS,
  BedsideIdentityMethod,
  TransfusionAdministrationResponse,
  TransfusionReactionSeverity,
  TransfusionReactionType,
  TransfusionRequestResponse,
  TransfusionRequestStatus,
  TransfusionService,
  TransfusionUrgency,
  VerifierCandidate,
  VitalUrgencyLevel,
} from '../services/transfusion.service';
import { PatientResponse, PatientService } from '../services/patient.service';
import { takeBloodRequestPatient } from '../shared/blood-request-handoff';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { finalize } from 'rxjs';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { nowLocalDatetime, toServerDateTime } from '../shared/date-utils';
import { refusalReason } from '../shared/refusal-reason';
import { BackdropCloseDirective } from '../shared/a11y/backdrop-close.directive';
import { PreviousReactionsComponent } from '../shared/previous-reactions/previous-reactions.component';
import { GroupKnownElsewhereComponent } from '../shared/group-known-elsewhere/group-known-elsewhere.component';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { AuthorshipService } from '../shared/authorship.service';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { ReasonDialogComponent } from '../shared/reason-dialog/reason-dialog.component';
import { ConfirmDialogComponent } from '../shared/confirm-dialog/confirm-dialog.component';
import { focusWhenRendered } from '../shared/a11y/focus-when-rendered';
import { FocusOnRenderDirective } from '../shared/a11y/focus-on-render.directive';
import { OPositiveReleasesComponent } from './o-positive-releases/o-positive-releases.component';
import { IncompatibleReleasesComponent } from './incompatible-releases/incompatible-releases.component';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { LocalDayService } from '../shared/local-day.service';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
import { injectUnreadableNumberCheck } from '../shared/forms/number-entry';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
type Tab = 'requests' | 'units' | 'opositive' | 'incompatible';
/** QA r117: the vital signs asked at the bedside before a unit is started. */
type VitalKey = 'temperature' | 'heartRate' | 'systolic' | 'diastolic' | 'respiratoryRate' | 'spo2';

/**
 * Blood bank workbench (Tier 2 item 28) — the first and only caller of every
 * `/transfusions` endpoint.
 *
 * <p>Compatibility is NEVER decided here. The backend owns the ABO/Rh rules and
 * this page reports what it says: a second implementation of that rule in
 * TypeScript would be one that can silently drift from the one that matters.
 */
@Component({
  selector: 'app-transfusion',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    NumberEntryDirective,
    RevealOnArrivalDirective,
    DateTimeFieldComponent,
    DateFieldDirective,
    FormControlStyleDirective,
    FocusOnRenderDirective,
    ConfirmDialogComponent,
    ReasonDialogComponent,
    SubmitGuardDirective,
    ModalDialogDirective,
    BackdropCloseDirective,
    MeasurePipe,
    ServerTimePipe,
    DateTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    PatientPickerComponent,
    OPositiveReleasesComponent,
    PreviousReactionsComponent,
    GroupKnownElsewhereComponent,
    IncompatibleReleasesComponent,
  ],
  templateUrl: './transfusion.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './transfusion.scss',
})
export class TransfusionComponent implements OnInit {
  /** Refuses a number field holding text the browser cannot read (shared/forms/number-entry.ts). */
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly destroyRef = inject(DestroyRef);
  private readonly authorship = inject(AuthorshipService);
  private readonly transfusion = inject(TransfusionService);
  private readonly patients = inject(PatientService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly route = inject(ActivatedRoute);

  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  tab = signal<Tab>('requests');
  /** QA R109-05: the tab a link named (`?tab=units`), until it is scrolled into view and focused. */
  readonly arrivalTab = signal<Tab | null>(null);
  loading = signal(false);
  /** QA r117: the last read failed; said as such with a retry, never as an empty list. */
  readonly requestsLoadFailed = signal(false);
  /** Only the latest read's answer is applied; an older one landing late changes nothing. */
  private requestsRequest = 0;
  /** The status filter the requests / units on screen answer; a failed read of another drops them. */
  private requestsView: string | null = null;
  private unitsView: string | null = null;
  readonly unitsLoadFailed = signal(false);

  requests = signal<TransfusionRequestResponse[]>([]);
  requestStatusFilter = signal<TransfusionRequestStatus | ''>('');
  selectedRequest = signal<TransfusionRequestResponse | null>(null);

  units = signal<BloodUnitResponse[]>([]);
  readonly levels = signal<BloodStockLevel[]>([]);
  private unitRequest = 0;
  /** "Fetched for the current scope" — an empty list is a valid answer, not "not loaded yet". */
  readonly requestsLoaded = signal(false);
  readonly unitsLoaded = signal(false);
  unitStatusFilter = signal<BloodUnitStatus | ''>('');
  assignableUnits = signal<BloodUnitResponse[]>([]);

  /* ── Positive antibody screen (QA D3351, provisional rule) ── */

  /** Only the hospital's biologist records the antibody (TransfusionController#recordAntibodyWorkup). */
  readonly canRecordAntibody = this.roleContext.hasAnyActiveRoleExactly(['ROLE_LAB_DIRECTOR']);
  readonly vitalUrgencyLevels: VitalUrgencyLevel[] = ['UVI', 'UV'];
  antibodyStatus = signal<AntibodyStatusResponse | null>(null);
  showAntibodyModal = signal(false);
  antibodySubmitting = signal(false);
  antibodyForm = this.emptyAntibodyForm();

  /**
   * What is known of the antibodies of the patient picked on the request form, at this hospital or another:
   * the flag follows the patient, so it is read on its own, with or without a blood group on record here.
   */
  requestAntibody = signal<AntibodyStatusResponse | null>(null);
  /** QA D4151: the i18n key of a severe reaction's type on record (never the raw enum). */
  severeReactionTypeKey(known: AntibodyStatusResponse): string {
    return `TRANSFUSION.REACTION_${known.severeTransfusionReactionType ?? 'OTHER'}`;
  }

  /** The patient of the request being written is allo-immunised, by the group read here or by the patient's flag. */
  get requestPatientAlloImmunised(): boolean {
    return !!this.patientGroup()?.alloImmunised || !!this.requestAntibody()?.alloImmunised;
  }

  /** The request being written is a red-cell emergency for an allo-immunised patient: it is declared. */
  get needsVitalUrgency(): boolean {
    return (
      this.requestPatientAlloImmunised &&
      this.requestForm.urgency === 'EMERGENCY' &&
      this.isRedCells(this.requestForm.productType)
    );
  }

  /** The declaration is complete, or not asked for. */
  get vitalUrgencyDeclared(): boolean {
    return (
      !this.needsVitalUrgency ||
      (!!this.requestForm.vitalUrgencyLevel &&
        !!this.requestForm.vitalUrgencyReason.trim() &&
        this.requestForm.preTransfusionSampleDrawn)
    );
  }

  /** A compatible result on red cells for an allo-immunised patient carries the four attestations. */
  get crossmatchNeedsCompatibilisation(): boolean {
    const request = this.selectedRequest();
    return !!request?.alloImmunised && !!this.crossmatchForm.compatible && !this.lateResultUnit();
  }

  get crossmatchCompatibilised(): boolean {
    return (
      !this.crossmatchNeedsCompatibilisation ||
      (!!this.crossmatchForm.sampleCollectedAt &&
        this.crossmatchForm.antiglobulinMethod &&
        this.crossmatchForm.antigenNegative &&
        this.crossmatchForm.rhKellMatched)
    );
  }

  private isRedCells(product: BloodProductType): boolean {
    return product === 'PACKED_RED_CELLS' || product === 'WHOLE_BLOOD';
  }

  private emptyAntibodyForm() {
    return {
      status: 'IDENTIFIED' as AntibodyWorkupStatus,
      antibodySpecificities: '',
      referralCentre: '',
      decisionReason: '',
      notes: '',
    };
  }

  /** The flag and the biologist's records of the open request's patient. */
  private loadAntibodyStatus(patientId: string): void {
    this.transfusion.getAntibodyStatus(patientId).subscribe({
      next: (status) => {
        if (this.selectedRequest()?.patientId === patientId) this.antibodyStatus.set(status);
      },
      error: () => this.antibodyStatus.set(null),
    });
  }

  openAntibodyWorkup(): void {
    this.antibodyForm = this.emptyAntibodyForm();
    this.showAntibodyModal.set(true);
  }

  get antibodyFormComplete(): boolean {
    return this.antibodyForm.status === 'IDENTIFIED'
      ? !!this.antibodyForm.antibodySpecificities.trim()
      : !!this.antibodyForm.referralCentre.trim() && !!this.antibodyForm.decisionReason.trim();
  }

  submitAntibodyWorkup(): void {
    const request = this.selectedRequest();
    if (!request || !this.antibodyFormComplete || this.antibodySubmitting()) return;
    const referred = this.antibodyForm.status === 'REFERRED';
    this.antibodySubmitting.set(true);
    this.transfusion
      .recordAntibodyWorkup({
        patientId: request.patientId,
        status: this.antibodyForm.status,
        antibodySpecificities: referred
          ? undefined
          : this.antibodyForm.antibodySpecificities.trim(),
        referralCentre: referred ? this.antibodyForm.referralCentre.trim() : undefined,
        decisionReason: referred ? this.antibodyForm.decisionReason.trim() : undefined,
        transfusionRequestId: referred ? request.id : undefined,
        notes: this.antibodyForm.notes.trim() || undefined,
      })
      .subscribe({
        next: (status) => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.ANTIBODY_RECORDED'));
          this.antibodySubmitting.set(false);
          this.showAntibodyModal.set(false);
          this.antibodyStatus.set(status);
          this.refreshSelected();
        },
        error: (err: unknown) => {
          this.refused(err, 'TRANSFUSION.ANTIBODY_ERROR');
          this.antibodySubmitting.set(false);
        },
      });
  }

  /* ── Role gates: mirror TransfusionController exactly ── */
  readonly canRequest = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_SURGEON',
    'ROLE_MIDWIFE',
  ]);
  readonly canLab = this.roleContext.hasAnyActiveRole([
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_TECHNICIAN',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_DIRECTOR',
  ]);
  /**
   * QA D2120 review: receiving and discarding a unit are blood-bank stock, which the super-admin
   * keeps (TransfusionController#receiveUnit/#discardUnit are not clinical acts); every other
   * lab action is clinical and stays with {@link canLab}.
   */
  readonly canStock = this.roleContext.hasAnyActiveRole([
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_TECHNICIAN',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_DIRECTOR',
    'ROLE_SUPER_ADMIN',
  ]);
  readonly canBedside = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_SURGEON',
    'ROLE_MIDWIFE',
    'ROLE_NURSE',
  ]);

  readonly aboGroups: AboGroup[] = ['A', 'B', 'AB', 'O'];
  readonly rhFactors: RhFactor[] = ['POSITIVE', 'NEGATIVE'];
  readonly screenResults: AntibodyScreenResult[] = ['NEGATIVE', 'POSITIVE', 'NOT_DONE'];
  readonly productTypes: BloodProductType[] = [
    'WHOLE_BLOOD',
    'PACKED_RED_CELLS',
    'FRESH_FROZEN_PLASMA',
    'PLATELETS',
    'CRYOPRECIPITATE',
  ];
  readonly urgencies: TransfusionUrgency[] = ['ROUTINE', 'URGENT', 'EMERGENCY'];
  readonly requestStatuses: TransfusionRequestStatus[] = [
    'REQUESTED',
    'CROSSMATCHED',
    'ISSUED',
    'COMPLETED',
    'CANCELLED',
  ];
  readonly unitStatuses: BloodUnitStatus[] = [
    'AVAILABLE',
    'CROSSMATCHED',
    'ISSUED',
    'TRANSFUSED',
    'RETURNED',
    'DISCARDED',
    'EXPIRED',
    // QA D4160: a reaction's bag, kept as evidence.
    'QUARANTINED',
  ];
  readonly reactionTypes: TransfusionReactionType[] = [
    'FEBRILE_NON_HEMOLYTIC',
    'ACUTE_HEMOLYTIC',
    'DELAYED_HEMOLYTIC',
    'ALLERGIC',
    'ANAPHYLACTIC',
    'TACO',
    'TRALI',
    'SEPTIC',
    'HYPOTENSIVE',
    'OTHER',
  ];
  readonly reactionSeverities: TransfusionReactionSeverity[] = [
    'MILD',
    'MODERATE',
    'SEVERE',
    'LIFE_THREATENING',
  ];

  /* ── Request modal ── */
  showRequestModal = signal(false);
  requestSubmitting = signal(false);
  selectedPatient = signal<PatientResponse | null>(null);
  patientGroup = signal<PatientBloodGroupResponse | null>(null);
  requestForm = this.emptyRequestForm();

  /* ── Type & screen modal ── */
  showGroupModal = signal(false);
  groupSubmitting = signal(false);
  groupForm = this.emptyGroupForm();
  groupPatientName = signal('');
  groupNeedsPatient = signal(false);
  groupPickerPatient = signal<PatientResponse | null>(null);
  /** QA r70 D3221: the chart's (declared) group of the patient being typed; a cross-check, never a default. */
  groupDeclared = signal<string | null>(null);

  /* ── Unit modal ── */
  showUnitModal = signal(false);
  unitSubmitting = signal(false);
  unitForm = this.emptyUnitForm();

  /* ── Crossmatch modal ── */
  showCrossmatchModal = signal(false);
  crossmatchSubmitting = signal(false);
  /** Set when the form records a late result on a bag whose transfusion ended. */
  lateResultUnit = signal<string | null>(null);
  crossmatchForm = this.emptyCrossmatchForm();

  /* ── Bedside modals ── */
  showHangModal = signal(false);
  hangSubmitting = signal(false);
  hangForm = this.emptyHangForm('');
  /** QA r117: the unit being hung, shown beside the patient so the check has something to compare. */
  hangUnit = signal<BloodUnitResponse | null>(null);
  readonly identityMethods = BEDSIDE_IDENTITY_METHODS;
  /** The plausibility bounds every vitals form uses (the server's VitalSignLimits). */
  readonly vitalLimits = {
    temperature: { min: 25, max: 44 },
    heartRate: { min: 20, max: 300 },
    systolic: { min: 40, max: 300 },
    diastolic: { min: 20, max: 200 },
    respiratoryRate: { min: 4, max: 80 },
    spo2: { min: 0, max: 100 },
  } as const;

  /**
   * QA r117: what the server refused stays on the screen until it is dismissed or the action succeeds. A toast
   * alone was gone in six seconds, and the panel went on showing the decision the server had just refused.
   */
  readonly refusal = signal<string | null>(null);

  /** Shows a refusal where it stays, and reads the open request again: what was refused may have changed it. */
  private refused(err: unknown, fallbackKey: string): void {
    const message = refusalReason(err) ?? this.translate.instant(fallbackKey);
    this.refusal.set(message);
    this.toast.error(message);
    if (this.selectedRequest()) this.refreshSelected();
  }

  dismissRefusal(): void {
    this.refusal.set(null);
  }
  /** QA CX-008: colleagues the server accepts as the second check; a staff id was typed by hand. */
  verifierCandidates = signal<VerifierCandidate[]>([]);
  verifierCandidatesFailed = signal(false);

  showReactionModal = signal(false);
  reactionSubmitting = signal(false);
  reactionTarget = signal<string | null>(null);
  reactionForm = this.emptyReactionForm();

  /* ── The open request's administrations (QA CX-008) ── */
  administrations = signal<TransfusionAdministrationResponse[]>([]);
  /** Until 'loaded' nothing says a bag is not already hung, so "hang" is not offered. */
  administrationsState = signal<'loading' | 'loaded' | 'failed'>('loading');

  /**
   * QA D3906: the server refused a bag beyond the units requested. The « ajouter une unité » step asks, with
   * the server's reason, and sends the same issue again with the step taken; it never blocks the bag.
   */
  addUnitPrompt = signal<{ message: string | null; retry: () => void } | null>(null);

  /** Whether a refusal is the « units requested » check, which the « ajouter une unité » step answers. */
  private beyondRequested(err: unknown): boolean {
    return (err as { error?: { field?: string } } | null)?.error?.field === 'additionalUnit';
  }

  confirmAddUnit(): void {
    const prompt = this.addUnitPrompt();
    this.addUnitPrompt.set(null);
    prompt?.retry();
  }

  completingAdministration = signal<TransfusionAdministrationResponse | null>(null);
  completeBusy = signal(false);
  completeVolumeMl: number | null = null;

  /** QA r117: the most that can have been given is what the bag held (the general ceiling when unrecorded). */
  completeMaxMl(administration: TransfusionAdministrationResponse): number {
    return administration.unitVolumeMl ?? this.maxUnitVolumeMl;
  }

  /** A volume typed is more than 0 and at most the bag's; left empty it is simply not recorded. */
  completeVolumeInvalid(administration: TransfusionAdministrationResponse): boolean {
    const volume = this.completeVolumeMl;
    return volume != null && (volume <= 0 || volume > this.completeMaxMl(administration));
  }

  stoppingAdministration = signal<TransfusionAdministrationResponse | null>(null);
  stopBusy = signal(false);

  ngOnInit(): void {
    // The stock alert in the in-basket opens this screen on the stock (?tab=units).
    if (this.route.snapshot.queryParamMap.get('tab') === 'units') {
      this.setTab('units');
      this.arrivalTab.set('units');
      return;
    }
    this.loadRequests();
    this.openRequestHandedOver();
  }

  /**
   * QA D3220: « Demander du sang » on the labour card, the post-partum watch or the prescription dialog
   * lands here with its patient in the navigation state. The request form opens with that patient picked
   * (their group, type and screen and antibody flag read as for a patient picked by hand); a patient that
   * cannot be read leaves the form open for the picker, never a silent nothing.
   */
  private openRequestHandedOver(): void {
    const patientId = takeBloodRequestPatient();
    if (!patientId || !this.canRequest) return;
    this.openNewRequest();
    this.patients
      .getById(patientId)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (patient) => {
          if (this.showRequestModal() && !this.requestForm.patientId) this.onPatientPicked(patient);
        },
        error: (err: unknown) => this.refused(err, 'TRANSFUSION.HANDOVER_PATIENT_FAILED'),
      });
  }

  setTab(tab: Tab): void {
    this.tab.set(tab);
    // Each tab fetches lazily and once per scope; a scope change resets both.
    if (tab === 'units' && !this.unitsLoaded()) {
      this.loadUnits();
    }
    if (tab === 'requests' && !this.requestsLoaded()) {
      this.loadRequests();
    }
  }

  /* ── Requests ── */

  loadRequests(): void {
    const request = ++this.requestsRequest;
    this.loading.set(true);
    const filter = this.requestStatusFilter();
    this.transfusion
      .listRequests(filter || undefined)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => {
          if (request === this.requestsRequest) this.loading.set(false);
        }),
      )
      .subscribe({
        next: (list) => {
          if (request !== this.requestsRequest) return;
          this.requests.set(list ?? []);
          this.requestsView = filter;
          this.requestsLoaded.set(true);
          this.requestsLoadFailed.set(false);
          this.loading.set(false);
        },
        error: () => {
          if (request !== this.requestsRequest) return;
          // QA r117: the requests of the same filter stay, marked as possibly out of date; those
          // of another filter go.
          if (filter !== this.requestsView) this.requests.set([]);
          this.requestsLoadFailed.set(true);
          this.toast.error(this.translate.instant('TRANSFUSION.LOAD_ERROR'));
          this.loading.set(false);
        },
      });
  }

  onRequestStatusFilter(status: string): void {
    this.requestStatusFilter.set(status as TransfusionRequestStatus | '');
    // Review of #1822: rows a failed refresh kept belong to the filter before; they are not shown
    // under the new one while its read is on its way.
    if (this.requestStatusFilter() !== this.requestsView) {
      this.requests.set([]);
      this.requestsLoadFailed.set(false);
    }
    this.loadRequests();
  }

  openRequest(request: TransfusionRequestResponse): void {
    // Always re-fetch: the list projection carries no units or crossmatches,
    // so rendering the panel from it would show an empty workup for a request
    // that has one.
    this.transfusion.getRequest(request.id).subscribe({
      next: (full) => this.showRequest(full),
      error: () => this.toast.error(this.translate.instant('TRANSFUSION.LOAD_ERROR')),
    });
  }

  closeRequest(): void {
    this.refusal.set(null);
    this.selectedRequest.set(null);
    this.administrations.set([]);
  }

  private showRequest(request: TransfusionRequestResponse, thenFocus = false): void {
    // Another request's running bag must not sit under this one's header.
    if (this.selectedRequest()?.id !== request.id) {
      this.administrations.set([]);
    }
    this.selectedRequest.set(request);
    // QA D3351: the biologist's records are read only for a patient the rule holds.
    this.antibodyStatus.set(null);
    if (request.alloImmunised) this.loadAntibodyStatus(request.patientId);
    this.loadAdministrations(thenFocus);
  }

  /**
   * QA CX-008: what is running on the open request. The server lists them by
   * patient, the open request keeps its own. An answer that arrives after the
   * panel moved to another request is dropped.
   */
  loadAdministrations(thenFocus = false): void {
    const request = this.selectedRequest();
    if (!request) return;
    this.administrationsState.set('loading');
    this.transfusion
      .listAdministrationsForPatient(request.patientId)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (list) => {
          if (this.selectedRequest()?.id !== request.id) return;
          this.administrations.set((list ?? []).filter((a) => a.requestId === request.id));
          this.administrationsState.set('loaded');
          if (thenFocus) {
            focusWhenRendered(this.host.nativeElement, '#tx-administrations-heading');
          }
        },
        error: () => {
          if (this.selectedRequest()?.id !== request.id) return;
          // No stale actions: what these cards offer may already have ended.
          this.administrations.set([]);
          this.administrationsState.set('failed');
        },
      });
  }

  openNewRequest(): void {
    this.requestForm = this.emptyRequestForm();
    this.selectedPatient.set(null);
    this.patientGroup.set(null);
    this.requestAntibody.set(null);
    this.showRequestModal.set(true);
  }

  closeNewRequest(): void {
    this.showRequestModal.set(false);
  }

  onPatientPicked(patient: PatientResponse | null): void {
    this.selectedPatient.set(patient);
    this.requestForm.patientId = patient?.id ?? '';
    this.patientGroup.set(null);
    this.requestAntibody.set(null);
    if (!patient) return;
    // The allo-immunisation flag follows the patient: asked for on its own, so it shows for a patient with
    // no type and screen at this hospital yet (the emergency request that needs the declaration).
    // Review of #1300: every answer is checked against the patient still picked. A late answer (or a late
    // failure) for the previous patient never fills, or clears, the form of the one picked since.
    const stillPicked = () => this.requestForm.patientId === patient.id;
    this.transfusion.getAntibodyStatus(patient.id).subscribe({
      next: (status) => {
        if (stillPicked()) this.requestAntibody.set(status);
      },
      error: () => {
        if (stillPicked()) this.requestAntibody.set(null);
      },
    });
    // Surface the standing type and screen before the clinician commits, so a
    // missing or lapsed one is visible here rather than as a 400 on submit.
    // QA D3352: no type and screen yet is a 204, read as null.
    this.transfusion.getCurrentBloodGroup(patient.id).subscribe({
      next: (group) => {
        if (stillPicked()) this.patientGroup.set(group ?? null);
      },
      error: () => {
        if (stillPicked()) this.patientGroup.set(null);
      },
    });
  }

  submitRequest(): void {
    if (!this.requestForm.patientId || !this.vitalUrgencyDeclared) return;
    const declared = this.needsVitalUrgency;
    this.requestSubmitting.set(true);
    this.transfusion
      .createRequest({
        patientId: this.requestForm.patientId,
        productType: this.requestForm.productType,
        unitsRequested: this.requestForm.unitsRequested,
        indication: this.requestForm.indication.trim(),
        urgency: this.requestForm.urgency,
        notes: this.requestForm.notes.trim() || undefined,
        // QA D3351: the declaration of a vital emergency, sent only when it was asked for.
        ...(declared && this.requestForm.vitalUrgencyLevel
          ? {
              vitalUrgencyLevel: this.requestForm.vitalUrgencyLevel,
              vitalUrgencyReason: this.requestForm.vitalUrgencyReason.trim(),
              preTransfusionSampleDrawn: true,
            }
          : {}),
      })
      .subscribe({
        next: (created) => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.REQUEST_CREATED'));
          this.requestSubmitting.set(false);
          this.showRequestModal.set(false);
          this.showRequest(created);
          this.loadRequests();
        },
        error: (err: unknown) => {
          // QA D885: the server's reason, in the caller's language.
          this.refused(err, 'TRANSFUSION.REQUEST_ERROR');
          this.requestSubmitting.set(false);
        },
      });
  }

  /** QA D1081: a transfusion request is cancelled by the clinician who asked for it. */
  canCancelRequest(r: TransfusionRequestResponse): boolean {
    return this.canRequest && isOrderCancellable(r.status) && this.authorship.isAuthor(r);
  }

  /** QA D1201: the request being cancelled; the shared reason dialog asks why. */
  cancellingRequest = signal<TransfusionRequestResponse | null>(null);
  cancelRequestBusy = signal(false);

  cancelRequest(request: TransfusionRequestResponse): void {
    this.cancellingRequest.set(request);
  }

  confirmCancelRequest(request: TransfusionRequestResponse, reason: string): void {
    if (this.cancelRequestBusy()) return;
    this.cancelRequestBusy.set(true);
    this.transfusion.cancelRequest(request.id, reason).subscribe({
      next: (updated) => {
        this.refusal.set(null);
        this.toast.success(this.translate.instant('TRANSFUSION.REQUEST_CANCELLED'));
        // QA D4178: a bag that had been issued stays out of stock; the laboratory is asked for it.
        const out = (updated?.units ?? []).filter((u) => u.awaitingReturn).length;
        if (out > 0) {
          this.toast.warning(
            this.translate.instant(
              out === 1 ? 'TRANSFUSION.RETURN.BAGS_OUT_ONE' : 'TRANSFUSION.RETURN.BAGS_OUT_MANY',
              { count: out },
            ),
          );
        }
        this.cancelRequestBusy.set(false);
        this.cancellingRequest.set(null);
        this.showRequest(updated);
        this.loadRequests();
      },
      error: (err: unknown) => {
        this.cancelRequestBusy.set(false);
        this.refused(err, 'TRANSFUSION.CANCEL_ERROR');
      },
    });
  }

  /* ── Type and screen ── */

  openGroupModal(): void {
    const patient = this.selectedPatient();
    this.groupPatientName.set(patient ? personName(patient) : '');
    this.resetGroupFor(this.selectedPatient()?.id ?? '', this.selectedPatient()?.bloodType);
    this.showGroupModal.set(true);
  }

  /**
   * QA CX-011: a repeat screen is lab work, and the lab raises no requests, so
   * the form inside "new request" was out of its reach. From an open request it
   * screens that request's patient, whichever patient the request form last held.
   */
  openGroupModalForRequest(request: TransfusionRequestResponse): void {
    this.groupPatientName.set(request.patientName ?? '');
    this.resetGroupFor(request.patientId, request.patientDeclaredBloodType);
    this.showGroupModal.set(true);
  }

  /** From the page: the laboratory picks the patient in the form. */
  openGroupModalForAnyPatient(): void {
    this.groupPickerPatient.set(null);
    this.resetGroupFor('');
    this.showGroupModal.set(true);
  }

  private resetGroupFor(patientId: string, declared?: string | null): void {
    this.groupForm = this.emptyGroupForm();
    this.groupForm.patientId = patientId;
    this.groupNeedsPatient.set(!patientId);
    this.groupDeclared.set(declared || null);
  }

  onGroupPatientPicked(patient: PatientResponse | null): void {
    this.groupPickerPatient.set(patient);
    this.groupForm.patientId = patient?.id ?? '';
    this.groupDeclared.set(patient?.bloodType || null);
  }

  /** « O+ », « AB- »: the lab's ABO and Rh written the way the chart writes a group. */
  labGroupCode(abo?: AboGroup | '' | null, rh?: RhFactor | '' | null): string {
    if (!abo || !rh) return '';
    return `${abo}${rh === 'POSITIVE' ? '+' : '-'}`;
  }

  /**
   * QA r70 D3221: the chart's declared group and a lab-typed one disagree. Nothing is reconciled automatically
   * (the lab's group stands for the crossmatch); the screen says so, so somebody checks the identity and the chart.
   */
  groupsDisagree(
    declared: string | null | undefined,
    abo?: AboGroup | '' | null,
    rh?: RhFactor | '' | null,
  ): boolean {
    const typed = this.labGroupCode(abo, rh);
    if (!declared || !typed) return false;
    const chart = declared.trim().toUpperCase().replace('−', '-');
    return chart !== typed;
  }

  closeGroupModal(): void {
    this.showGroupModal.set(false);
  }

  submitGroup(): void {
    const { patientId, aboGroup, rhFactor, antibodyScreen } = this.groupForm;
    if (!patientId || !aboGroup || !rhFactor || !antibodyScreen) return;
    this.groupSubmitting.set(true);
    this.transfusion
      .recordBloodGroup({
        patientId,
        aboGroup,
        rhFactor,
        antibodyScreen,
        antibodyDetail: this.groupForm.antibodyDetail.trim() || undefined,
        correctionReason: this.groupForm.correctionReason.trim() || undefined,
        notes: this.groupForm.notes.trim() || undefined,
      })
      .subscribe({
        next: (group) => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.GROUP_RECORDED'));
          this.groupSubmitting.set(false);
          this.showGroupModal.set(false);
          this.patientGroup.set(group);
          // The open request now stands on this screen: its banner and group follow.
          this.refreshSelected();
        },
        error: (err: unknown) => {
          // The backend refuses a silent group change without a correction
          // reason; the message is the useful part (QA D885: now in the
          // caller's language), so it is shown, with a generic fallback.
          this.refused(err, 'TRANSFUSION.GROUP_ERROR');
          this.groupSubmitting.set(false);
        },
      });
  }

  /* ── Units ── */

  loadUnits(): void {
    const request = ++this.unitRequest;
    this.levels.set([]);
    this.transfusion
      .stockLevels()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (levels) => {
          if (request === this.unitRequest) this.levels.set(levels);
        },
        error: () => {
          if (request === this.unitRequest)
            this.toast.error(this.translate.instant('TRANSFUSION.LOAD_ERROR'));
        },
      });
    this.loading.set(true);
    const filter = this.unitStatusFilter();
    this.transfusion
      .listUnits(filter || undefined)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => {
          if (request === this.unitRequest) this.loading.set(false);
        }),
      )
      .subscribe({
        next: (list) => {
          if (request !== this.unitRequest) return;
          this.units.set(list ?? []);
          this.unitsView = filter;
          this.unitsLoaded.set(true);
          this.unitsLoadFailed.set(false);
        },
        error: () => {
          if (request !== this.unitRequest) return;
          // QA r117: the units of the same filter stay, marked as possibly out of date; those of
          // another filter go.
          if (filter !== this.unitsView) this.units.set([]);
          this.unitsLoadFailed.set(true);
          this.toast.error(this.translate.instant('TRANSFUSION.LOAD_ERROR'));
        },
      });
  }

  onUnitStatusFilter(status: string): void {
    this.unitStatusFilter.set(status as BloodUnitStatus | '');
    if (this.unitStatusFilter() !== this.unitsView) {
      this.units.set([]);
      this.unitsLoadFailed.set(false);
    }
    this.loadUnits();
  }

  /**
   * QA D858/D883/D884: the pickers stop at today / now and the counts at what
   * the server accepts, so the common slip is caught before it is sent. The
   * server still refuses it on its own (these are hints, not the rule).
   */
  readonly maxUnitsPerRequest = 20;
  readonly maxUnitVolumeMl = 1000;
  private readonly clock = inject(LocalDayService);
  get maxCollectedOn(): string {
    return this.clock.today();
  }
  maxOnsetAt = nowLocalDatetime();

  openUnitModal(): void {
    this.clock.refresh();
    this.unitForm = this.emptyUnitForm();
    this.showUnitModal.set(true);
  }

  closeUnitModal(): void {
    this.showUnitModal.set(false);
  }

  submitUnit(): void {
    const { productType, aboGroup, rhFactor } = this.unitForm;
    if (!productType || !aboGroup || !rhFactor) return;
    this.unitSubmitting.set(true);
    this.transfusion
      .receiveUnit({
        unitNumber: this.unitForm.unitNumber.trim(),
        productType,
        aboGroup,
        rhFactor,
        volumeMl: this.unitForm.volumeMl || undefined,
        collectedOn: this.unitForm.collectedOn || undefined,
        expiresOn: this.unitForm.expiresOn,
        source: this.unitForm.source.trim() || undefined,
      })
      .subscribe({
        next: () => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.UNIT_RECEIVED'));
          this.unitSubmitting.set(false);
          this.showUnitModal.set(false);
          this.loadUnits();
        },
        error: (err: unknown) => {
          // QA D885: the server's reason, in the caller's language.
          this.refused(err, 'TRANSFUSION.UNIT_ERROR');
          this.unitSubmitting.set(false);
        },
      });
  }

  /** QA D1201: the unit being discarded; the shared reason dialog asks why. */
  discardingUnit = signal<BloodUnitResponse | null>(null);
  discardBusy = signal(false);

  discardUnit(unit: BloodUnitResponse): void {
    this.discardingUnit.set(unit);
  }

  /**
   * QA D4178: a bag that was issued has left the laboratory. It is neither written off from this list
   * nor put back by a cancelled request: the laboratory records its return, and what it found.
   */
  isOutOfTheLab(unit: BloodUnitResponse): boolean {
    return unit.status === 'ISSUED';
  }

  /** The laboratory records the return of a bag that is out. */
  canRecordReturn(unit: BloodUnitResponse): boolean {
    return this.canLab && this.isOutOfTheLab(unit);
  }

  /** A bag still in the laboratory's stock can be written off; one that is out cannot. */
  canDiscard(unit: BloodUnitResponse): boolean {
    return (
      this.canStock &&
      unit.status !== 'TRANSFUSED' &&
      unit.status !== 'DISCARDED' &&
      !this.isOutOfTheLab(unit)
    );
  }

  returningUnit = signal<BloodUnitResponse | null>(null);
  returnBusy = signal(false);
  returnForm: {
    outcome: BloodUnitReturnOutcome | '';
    coldChainKept: boolean;
    bagIntact: boolean;
    note: string;
  } = { outcome: '', coldChainKept: false, bagIntact: false, note: '' };
  readonly returnOutcomes: readonly BloodUnitReturnOutcome[] = [
    'FIT_FOR_STOCK',
    'UNFIT_DESTROYED',
    'NOT_RECOVERED',
  ];

  openReturn(unit: BloodUnitResponse): void {
    this.returnForm = { outcome: '', coldChainKept: false, bagIntact: false, note: '' };
    this.returningUnit.set(unit);
  }

  closeReturn(): void {
    this.returningUnit.set(null);
  }

  /** Back in stock takes the two statements; out of stock takes what was found. */
  returnIncomplete(): boolean {
    const form = this.returnForm;
    if (!form.outcome) return true;
    if (form.outcome === 'FIT_FOR_STOCK') return !form.coldChainKept || !form.bagIntact;
    return !form.note.trim();
  }

  /** The fields the guard marks when the return is sent incomplete. */
  returnMissingFields(): string[] {
    const form = this.returnForm;
    if (!form.outcome) return ['return-outcome-FIT_FOR_STOCK'];
    if (form.outcome === 'FIT_FOR_STOCK') {
      return [
        ...(form.coldChainKept ? [] : ['return-cold-chain']),
        ...(form.bagIntact ? [] : ['return-intact']),
      ];
    }
    return ['return-note'];
  }

  submitReturn(): void {
    const unit = this.returningUnit();
    if (!unit || this.returnBusy() || this.returnIncomplete() || !this.returnForm.outcome) return;
    const fit = this.returnForm.outcome === 'FIT_FOR_STOCK';
    this.returnBusy.set(true);
    this.transfusion
      .recordUnitReturn(unit.id, {
        outcome: this.returnForm.outcome,
        coldChainKept: fit ? this.returnForm.coldChainKept : undefined,
        bagIntact: fit ? this.returnForm.bagIntact : undefined,
        note: this.returnForm.note.trim() || undefined,
      })
      .subscribe({
        next: () => {
          this.refusal.set(null);
          this.toast.success(
            this.translate.instant(
              fit ? 'TRANSFUSION.RETURN.DONE_RESTOCKED' : 'TRANSFUSION.RETURN.DONE_OUT',
            ),
          );
          this.returnBusy.set(false);
          this.returningUnit.set(null);
          this.loadUnits();
        },
        error: (err: unknown) => {
          this.returnBusy.set(false);
          this.refused(err, 'TRANSFUSION.RETURN.ERROR');
        },
      });
  }

  confirmDiscardUnit(unit: BloodUnitResponse, reason: string): void {
    if (this.discardBusy()) return;
    this.discardBusy.set(true);
    this.transfusion.discardUnit(unit.id, reason).subscribe({
      next: () => {
        this.refusal.set(null);
        this.toast.success(this.translate.instant('TRANSFUSION.UNIT_DISCARDED'));
        this.discardBusy.set(false);
        this.discardingUnit.set(null);
        this.loadUnits();
      },
      error: (err: unknown) => {
        this.discardBusy.set(false);
        this.refused(err, 'TRANSFUSION.DISCARD_ERROR');
      },
    });
  }

  /* ── Crossmatch and issue ── */

  /** @param unitId QA r117: the bag whose invalidated crossmatch is being done again, already chosen. */
  openCrossmatch(unitId = ''): void {
    this.lateResultUnit.set(null);
    this.crossmatchForm = { ...this.emptyCrossmatchForm(), bloodUnitId: unitId };
    // QA CX-011: a bag this request already holds can be crossmatched again, and a
    // refused issue tells the lab to. The stock list does not hold it. That includes
    // a bag already running: an emergency bag goes up before its crossmatch, and the
    // result still has to reach the clinician.
    const held = (this.selectedRequest()?.units ?? []).filter(
      (u) => u.status === 'CROSSMATCHED' || u.status === 'ISSUED',
    );
    this.assignableUnits.set(held);
    this.transfusion.listAssignableUnits(this.selectedRequest()?.id).subscribe({
      next: (list) =>
        this.assignableUnits.set([
          ...held,
          ...(list ?? []).filter((u) => !held.some((h) => h.id === u.id)),
        ]),
      error: () => this.assignableUnits.set(held),
    });
    this.showCrossmatchModal.set(true);
  }

  closeCrossmatch(): void {
    this.showCrossmatchModal.set(false);
  }

  /**
   * A bag whose transfusion ended can still be found incompatible, on a closed request too:
   * the server records it and tells the requester and the nurse. It takes nothing else.
   */
  canRecordLateResult(administration: TransfusionAdministrationResponse): boolean {
    return (
      this.canLab &&
      !this.isInProgress(administration) &&
      administration.crossmatch?.compatible !== false
    );
  }

  openLateResult(administration: TransfusionAdministrationResponse): void {
    this.crossmatchForm = {
      ...this.emptyCrossmatchForm(),
      bloodUnitId: administration.bloodUnitId,
      compatible: false,
    };
    this.lateResultUnit.set(administration.unitNumber);
    this.showCrossmatchModal.set(true);
  }

  submitCrossmatch(): void {
    const request = this.selectedRequest();
    const compatible = this.crossmatchForm.compatible;
    if (!request || !this.crossmatchForm.bloodUnitId || compatible === null) return;
    // QA D1507: an incompatible crossmatch records why.
    if (!compatible && !this.crossmatchForm.incompatibilityReason.trim()) return;
    if (!this.crossmatchCompatibilised) return;
    const attested = this.crossmatchNeedsCompatibilisation;
    this.crossmatchSubmitting.set(true);
    this.transfusion
      .recordCrossmatch(request.id, {
        bloodUnitId: this.crossmatchForm.bloodUnitId,
        compatible,
        method: this.crossmatchForm.method.trim() || undefined,
        incompatibilityReason: this.crossmatchForm.incompatibilityReason.trim() || undefined,
        // QA D3351: sent only for an allo-immunised patient; every other result keeps its payload.
        ...(attested
          ? {
              sampleCollectedAt: toServerDateTime(this.crossmatchForm.sampleCollectedAt),
              antiglobulinMethod: true,
              antigenNegative: true,
              rhKellMatched: true,
            }
          : {}),
      })
      .subscribe({
        next: () => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.CROSSMATCH_RECORDED'));
          this.crossmatchSubmitting.set(false);
          this.showCrossmatchModal.set(false);
          this.refreshSelected();
        },
        error: (err: unknown) => {
          // The most important failure here is the ABO/Rh refusal. It carries
          // the groups involved, so the operator is told what to look at.
          this.refused(err, 'TRANSFUSION.CROSSMATCH_ERROR');
          this.crossmatchSubmitting.set(false);
        },
      });
  }

  /* ── Emergency release (QA CX-008; user-supplied guidance 2026-11-06) ── */

  /** The server's rules for the open request; this page holds no copy of them. */
  emergencyOptions = signal<EmergencyReleaseOptions | null>(null);
  showEmergencyModal = signal(false);
  emergencySubmitting = signal(false);
  emergencyUnitId = '';
  emergencyReason = '';
  emergencyAuthoriserId = '';
  emergencyNegativeStated = false;
  /** V380: no physician can be reached: the bag still goes out, the laboratory director is alerted. */
  emergencyUnreachable = false;
  /** V380: the physician's order was verbal (the default): it is countersigned. */
  emergencyVerbalOrder = true;
  /** V380: the biologist deciding with the physician, for a patient with a known antibody. */
  emergencyBiologistId = '';
  /** Incompatible O positive release: the physician who ordered O positive, when not the authoriser. */
  emergencyOrderingId = '';
  /** V381, every incompatible release: why this bag, and whether the patient was told. */
  incompatibleChoiceReason = '';
  incompatiblePatientInformed: PatientInformedStatus | '' = '';
  /** V381, the hospital's fallback: no physician can be reached, and who was called. */
  incompatibleUnreachable = false;
  incompatibleUnreachableReason = '';
  readonly patientInformedStatuses: PatientInformedStatus[] = [
    'PATIENT_INFORMED',
    'FAMILY_INFORMED',
    'NOT_POSSIBLE',
  ];

  /** V380: what the O positive authority rule says for the open request; the server still decides. */
  positiveRule() {
    return this.emergencyOptions()?.positiveRule ?? null;
  }

  /** The O positive decision belongs to a named physician who is not the person issuing. */
  emergencyPhysicianTier(): boolean {
    const rule = this.positiveRule();
    return this.emergencyDecisionRequired() && !!rule && !rule.issuerMayDecide;
  }

  /** Who the form offers as deciding: physicians only outside the low-risk tier, never the caller. */
  emergencyDeciders(): VerifierCandidate[] {
    const options = this.emergencyOptions();
    if (!options) return [];
    const rule = options.positiveRule;
    return rule && !rule.issuerMayDecide ? rule.physicians : options.deciders;
  }

  /** A name is needed unless no physician can be reached: that statement releases the bag too. */
  emergencyNameMissing(): boolean {
    if (this.emergencyPhysicianTier() && this.emergencyUnreachable) return false;
    return !this.emergencyAuthoriserId;
  }

  /** What the submit button waits for. Nothing here waits for a person who cannot be reached. */
  emergencyFormIncomplete(): boolean {
    return (
      !this.emergencyUnitId ||
      (this.emergencyDecisionRequired() &&
        (this.emergencyNameMissing() || !this.emergencyReason.trim())) ||
      (this.emergencyStatementRequired() && !this.emergencyNegativeStated)
    );
  }

  /**
   * V380: the bag picked on the incompatible form is O positive and the patient is outside the low-risk tier:
   * the form also asks how the order was given and, for a known antibody, the biologist. Null otherwise.
   */
  incompatiblePositiveTier(): OPositiveRule | null {
    const options = this.emergencyOptions();
    const rule = options?.positiveRule;
    const bag = options?.incompatibleUnits.find((u) => u.id === this.emergencyUnitId);
    const positive = bag?.aboGroup === 'O' && bag.rhFactor === 'POSITIVE';
    return positive && rule && !rule.issuerMayDecide ? rule : null;
  }

  onEmergencyUnreachableChanged(): void {
    if (this.emergencyUnreachable) this.emergencyAuthoriserId = '';
  }

  /** The server's uncrossmatched release had no way in: a bag only reached the row by a crossmatch. */
  canReleaseInEmergency(request: TransfusionRequestResponse): boolean {
    return (
      this.canLab &&
      request.urgency === 'EMERGENCY' &&
      // O is the universal red cell donor, not a universal plasma or platelet donor.
      (request.productType === 'PACKED_RED_CELLS' || request.productType === 'WHOLE_BLOOD') &&
      request.status !== 'COMPLETED' &&
      request.status !== 'CANCELLED'
    );
  }

  /** The bag picked needs a reason and a name before the server releases it. */
  emergencyDecisionRequired(): boolean {
    return !!this.emergencyOptions()?.units.find((u) => u.id === this.emergencyUnitId)
      ?.decisionRequired;
  }

  /** QA r125 I-01: the RhD of the bag picked, for the warning of a patient known RhD negative elsewhere. */
  emergencyUnitRh(): string | null {
    const options = this.emergencyOptions();
    const id = this.emergencyUnitId;
    return (
      options?.units.find((u) => u.id === id)?.rhFactor ??
      options?.incompatibleUnits.find((u) => u.id === id)?.rhFactor ??
      null
    );
  }

  /** The bag picked goes out ahead of O negative the system shows: a statement first. */
  emergencyStatementRequired(): boolean {
    const options = this.emergencyOptions();
    const id = this.emergencyUnitId;
    return !!(
      options?.units.find((u) => u.id === id)?.statementRequired ||
      options?.incompatibleUnits.find((u) => u.id === id)?.statementRequired
    );
  }

  /** The unit numbers the form names beside the statement. */
  negativeStockNumbers(): string {
    return (this.emergencyOptions()?.negativeStock ?? []).map((u) => u.unitNumber).join(', ');
  }

  /** A refusal can mean the stock moved: the form asks for what the server now asks. */
  private refreshEmergencyOptions(request: TransfusionRequestResponse): void {
    this.transfusion.emergencyReleaseOptions(request.id).subscribe({
      next: (options) => {
        if (this.selectedRequest()?.id !== request.id) return;
        // A statement is about the bags it named: another list asks again.
        const before = (this.emergencyOptions()?.negativeStock ?? []).map((u) => u.id).join();
        if (before !== options.negativeStock.map((u) => u.id).join()) {
          this.emergencyNegativeStated = false;
        }
        this.emergencyOptions.set(options);
      },
      // The form keeps what it has: the server still decides on the next submit.
      error: () => this.toast.error(this.translate.instant('TRANSFUSION.LOAD_ERROR')),
    });
  }

  /** A statement is made for one bag: picking another asks again. */
  onEmergencyUnitPicked(): void {
    this.emergencyNegativeStated = false;
  }

  private loadEmergencyOptions(request: TransfusionRequestResponse): void {
    this.emergencyNegativeStated = false;
    this.emergencyUnitId = '';
    this.emergencyReason = '';
    this.emergencyAuthoriserId = '';
    this.emergencyUnreachable = false;
    this.emergencyVerbalOrder = true;
    this.emergencyBiologistId = '';
    this.emergencyOrderingId = '';
    this.incompatibleChoiceReason = '';
    this.incompatiblePatientInformed = '';
    this.incompatibleUnreachable = false;
    this.incompatibleUnreachableReason = '';
    this.emergencyOptions.set(null);
    this.transfusion.emergencyReleaseOptions(request.id).subscribe({
      // A late answer for a request the panel has left is dropped.
      next: (options) => {
        if (this.selectedRequest()?.id === request.id) this.emergencyOptions.set(options);
      },
      error: () => this.toast.error(this.translate.instant('TRANSFUSION.LOAD_ERROR')),
    });
  }

  openEmergencyRelease(request: TransfusionRequestResponse): void {
    this.loadEmergencyOptions(request);
    this.showEmergencyModal.set(true);
  }

  closeEmergencyRelease(): void {
    this.showEmergencyModal.set(false);
  }

  submitEmergencyRelease(additionalUnit = false): void {
    const request = this.selectedRequest();
    if (!request || !this.emergencyUnitId || this.emergencySubmitting()) return;
    const documented = this.emergencyDecisionRequired();
    if (documented && (!this.emergencyReason.trim() || this.emergencyNameMissing())) return;
    const stating = this.emergencyStatementRequired();
    if (stating && !this.emergencyNegativeStated) return;
    const physicianTier = this.emergencyPhysicianTier();
    this.emergencySubmitting.set(true);
    const release = documented
      ? this.transfusion.emergencyRelease(request.id, {
          bloodUnitId: this.emergencyUnitId,
          releaseType: 'O_POSITIVE_DECISION',
          reason: this.emergencyReason.trim(),
          ...(this.emergencyAuthoriserId ? { authoriserUserId: this.emergencyAuthoriserId } : {}),
          ...(stating ? { negativeUnobtainable: true } : {}),
          // V380: outside the low-risk tier the order is a physician's, or nobody could be reached.
          ...(physicianTier && !this.emergencyAuthoriserId ? { physicianUnreachable: true } : {}),
          ...(physicianTier && this.emergencyAuthoriserId
            ? { verbalOrder: this.emergencyVerbalOrder }
            : {}),
          ...(physicianTier && this.emergencyBiologistId
            ? { biologistUserId: this.emergencyBiologistId }
            : {}),
          ...(additionalUnit ? { additionalUnit: true } : {}),
        })
      : this.transfusion.issueUnit(request.id, this.emergencyUnitId, additionalUnit);
    release.subscribe({
      next: () => {
        this.refusal.set(null);
        this.toast.success(this.translate.instant('TRANSFUSION.UNIT_ISSUED'));
        this.emergencySubmitting.set(false);
        this.showEmergencyModal.set(false);
        this.refreshSelected();
      },
      error: (err: unknown) => {
        this.emergencySubmitting.set(false);
        if (!additionalUnit && this.beyondRequested(err)) {
          this.addUnitPrompt.set({
            message: refusalReason(err),
            retry: () => this.submitEmergencyRelease(true),
          });
          return;
        }
        this.refused(err, 'TRANSFUSION.ISSUE_ERROR');
        this.refreshEmergencyOptions(request);
      },
    });
  }

  /* ── Emergency release, serologically incompatible ── */

  showIncompatibleModal = signal(false);
  incompatibleSubmitting = signal(false);

  /** A separate action: only a bag with an incompatible result on this request can take it. */
  canReleaseIncompatible(request: TransfusionRequestResponse): boolean {
    return (
      this.canReleaseInEmergency(request) &&
      (request.crossmatches ?? []).some((c) => c.compatible === false)
    );
  }

  openIncompatibleRelease(request: TransfusionRequestResponse): void {
    this.loadEmergencyOptions(request);
    this.showIncompatibleModal.set(true);
  }

  closeIncompatibleRelease(): void {
    this.showIncompatibleModal.set(false);
  }

  /**
   * V381: the hospital switched on « Libération incompatible sans médecin joignable » and the caller holds a role
   * it allows to declare it. Otherwise a named physician is required, as before; the server decides either way.
   */
  incompatibleFallbackOffered(): boolean {
    const rule = this.emergencyOptions()?.incompatibleRule;
    return !!rule && rule.fallbackEnabled && rule.callerMayDeclare;
  }

  /** The fallback is in use on this form: nobody is named, the declaration and its reason stand in. */
  incompatibleDeclaring(): boolean {
    return this.incompatibleFallbackOffered() && this.incompatibleUnreachable;
  }

  onIncompatibleUnreachableChanged(): void {
    if (this.incompatibleUnreachable) this.emergencyAuthoriserId = '';
  }

  /** The bag picked on the incompatible form, with what the server says of it. */
  incompatibleUnitPicked() {
    return (
      this.emergencyOptions()?.incompatibleUnits.find((u) => u.id === this.emergencyUnitId) ?? null
    );
  }

  /** With no physician reachable only the least incompatible bag goes out: the form says so before the server does. */
  incompatibleNotLeast(): boolean {
    const bag = this.incompatibleUnitPicked();
    return this.incompatibleDeclaring() && !!bag && bag.leastIncompatible === false;
  }

  /** What the submit button waits for. On the fallback it waits for no person. */
  incompatibleFormIncomplete(): boolean {
    const declaring = this.incompatibleDeclaring();
    return (
      !this.emergencyUnitId ||
      !this.emergencyReason.trim() ||
      !this.incompatibleChoiceReason.trim() ||
      !this.incompatiblePatientInformed ||
      (declaring ? !this.incompatibleUnreachableReason.trim() : !this.emergencyAuthoriserId) ||
      (this.emergencyStatementRequired() && !this.emergencyNegativeStated)
    );
  }

  submitIncompatibleRelease(additionalUnit = false): void {
    const request = this.selectedRequest();
    if (!request || this.incompatibleFormIncomplete() || this.incompatibleSubmitting()) {
      return;
    }
    const stating = this.emergencyStatementRequired();
    const declaring = this.incompatibleDeclaring();
    const positiveTier = this.incompatiblePositiveTier();
    this.incompatibleSubmitting.set(true);
    this.transfusion
      .emergencyRelease(request.id, {
        bloodUnitId: this.emergencyUnitId,
        releaseType: 'SEROLOGICALLY_INCOMPATIBLE',
        reason: this.emergencyReason.trim(),
        unitChoiceReason: this.incompatibleChoiceReason.trim(),
        patientInformation: this.incompatiblePatientInformed as PatientInformedStatus,
        // V381: a named physician, or (where the hospital enabled it) the declaration that none can be reached.
        ...(declaring
          ? {
              physicianUnreachable: true,
              unreachableReason: this.incompatibleUnreachableReason.trim(),
            }
          : { authoriserUserId: this.emergencyAuthoriserId }),
        ...(stating ? { negativeUnobtainable: true } : {}),
        // V380: an O positive bag for a patient at risk records how the order was given, and the biologist.
        ...(positiveTier ? { verbalOrder: this.emergencyVerbalOrder } : {}),
        ...(positiveTier && this.emergencyBiologistId
          ? { biologistUserId: this.emergencyBiologistId }
          : {}),
        // Who authorises the incompatible release and who ordered O positive are two names, each kept.
        ...(positiveTier &&
        this.emergencyOrderingId &&
        this.emergencyOrderingId !== this.emergencyAuthoriserId
          ? { orderingPhysicianUserId: this.emergencyOrderingId }
          : {}),
        ...(additionalUnit ? { additionalUnit: true } : {}),
      })
      .subscribe({
        next: () => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.UNIT_ISSUED'));
          this.incompatibleSubmitting.set(false);
          this.showIncompatibleModal.set(false);
          this.refreshSelected();
        },
        error: (err: unknown) => {
          this.incompatibleSubmitting.set(false);
          if (!additionalUnit && this.beyondRequested(err)) {
            this.addUnitPrompt.set({
              message: refusalReason(err),
              retry: () => this.submitIncompatibleRelease(true),
            });
            return;
          }
          this.refused(err, 'TRANSFUSION.ISSUE_ERROR');
          this.refreshEmergencyOptions(request);
        },
      });
  }

  readonly issuing = signal<{ requestId: string; unit: BloodUnitResponse; patient: string } | null>(
    null,
  );

  askIssue(unit: BloodUnitResponse): void {
    const request = this.selectedRequest();
    if (!request || !request.patientName || this.crossmatchBlocks(unit.id)) return;
    this.issuing.set({ requestId: request.id, unit, patient: request.patientName });
  }

  confirmIssue(): void {
    const pending = this.issuing();
    this.issuing.set(null);
    const request = this.selectedRequest();
    if (
      !pending ||
      !request ||
      request.id !== pending.requestId ||
      request.patientName !== pending.patient
    )
      return;
    const unit = request.units.find((u) => u.id === pending.unit.id);
    if (
      unit?.status === 'CROSSMATCHED' &&
      unit.aboGroup === pending.unit.aboGroup &&
      unit.rhFactor === pending.unit.rhFactor &&
      unit.unitNumber === pending.unit.unitNumber &&
      !this.crossmatchBlocks(unit.id)
    )
      this.issueUnit(unit);
  }

  issueUnit(unit: BloodUnitResponse, additionalUnit = false): void {
    const request = this.selectedRequest();
    if (!request) return;
    this.transfusion.issueUnit(request.id, unit.id, additionalUnit).subscribe({
      next: () => {
        this.refusal.set(null);
        this.toast.success(this.translate.instant('TRANSFUSION.UNIT_ISSUED'));
        this.refreshSelected();
      },
      error: (err: unknown) => {
        if (!additionalUnit && this.beyondRequested(err)) {
          this.addUnitPrompt.set({
            message: refusalReason(err),
            retry: () => this.issueUnit(unit, true),
          });
          return;
        }
        this.refused(err, 'TRANSFUSION.ISSUE_ERROR');
      },
    });
  }

  /* ── Bedside ── */

  openHang(unit: BloodUnitResponse): void {
    // QA r117: nothing is chosen for the nurse: « Scan du bracelet » was prefilled with no scan made.
    this.hangForm = this.emptyHangForm(unit.id);
    this.hangUnit.set(unit);
    this.refusal.set(null);
    this.verifierCandidatesFailed.set(false);
    this.transfusion
      .listVerifierCandidates()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (list) => this.verifierCandidates.set(list ?? []),
        error: () => {
          this.verifierCandidates.set([]);
          this.verifierCandidatesFailed.set(true);
        },
      });
    this.showHangModal.set(true);
  }

  closeHang(): void {
    this.showHangModal.set(false);
    this.hangUnit.set(null);
    // QA D4141: a colleague's code or password never outlives the dialog it was typed in.
    this.hangForm.verifierSecret = '';
  }

  /**
   * QA D4141: the second check is confirmed by the second checker, with their own factor. What
   * the chosen colleague types: the code of their authenticator, or their password; a colleague
   * with neither cannot confirm, and another one is chosen.
   */
  hangVerifierMethod(): 'TOTP' | 'PASSWORD' | 'UNAVAILABLE' | null {
    const chosen = this.verifierCandidates().find(
      (c) => c.userId === this.hangForm.verifiedByUserId,
    );
    return chosen ? (chosen.confirmationMethod ?? 'PASSWORD') : null;
  }

  /** The chosen colleague changed: what the previous one typed is not theirs. */
  onHangVerifierChange(): void {
    this.hangForm.verifierSecret = '';
  }

  private emptyHangForm(bloodUnitId: string) {
    return {
      bloodUnitId,
      verifiedByUserId: '',
      verifierSecret: '',
      verificationMethod: '' as BedsideIdentityMethod | '',
      identityConfirmed: false,
      temperature: null as number | null,
      heartRate: null as number | null,
      systolic: null as number | null,
      diastolic: null as number | null,
      respiratoryRate: null as number | null,
      spo2: null as number | null,
    };
  }

  /** A vital sign was taken (the server leaves an untaken one out, or sends null). */
  given(value: number | null | undefined): boolean {
    return value !== null && value !== undefined;
  }

  /** The identity check as chosen (a transfusion recorded before r117 carries free text, shown as typed). */
  identityMethodLabel(method: string): string {
    return (BEDSIDE_IDENTITY_METHODS as readonly string[]).includes(method)
      ? this.translate.instant('TRANSFUSION.IDENTITY_METHOD.' + method)
      : method;
  }

  /** QA r117: no vital sign typed before the start. A warning that stays on the transfusion, never a refusal. */
  hangVitalsMissing(): boolean {
    const f = this.hangForm;
    return [f.temperature, f.heartRate, f.systolic, f.diastolic, f.respiratoryRate, f.spo2].every(
      (value) => value == null,
    );
  }

  /** The vital signs typed that no patient can present with: a typing slip, refused as the server refuses it. */
  hangVitalsOutOfBounds(): VitalKey[] {
    const f = this.hangForm;
    const limits = this.vitalLimits;
    return (Object.keys(limits) as VitalKey[]).filter((key) => {
      const value = f[key];
      return value != null && (value < limits[key].min || value > limits[key].max);
    });
  }

  /** A diastolic pressure at or above the systolic one is a swapped entry. */
  hangPressureSwapped(): boolean {
    const { systolic, diastolic } = this.hangForm;
    return systolic != null && diastolic != null && diastolic >= systolic;
  }

  temperatureTooPrecise(): boolean {
    const value = this.hangForm.temperature;
    return value != null && !Number.isInteger(value * 10);
  }

  hangVitalsInvalid(): boolean {
    return (
      this.temperatureTooPrecise() ||
      this.hangVitalsOutOfBounds().length > 0 ||
      this.hangPressureSwapped()
    );
  }

  hangIncomplete(): boolean {
    return (
      !this.hangForm.verificationMethod ||
      !this.hangForm.identityConfirmed ||
      this.hangVitalsInvalid() ||
      !this.hangForm.verifiedByUserId ||
      this.hangVerifierMethod() === 'UNAVAILABLE' ||
      !this.hangForm.verifierSecret
    );
  }

  submitHang(): void {
    const request = this.selectedRequest();
    if (!request || this.hangIncomplete()) return;
    this.hangSubmitting.set(true);
    const verifierSecret = this.hangForm.verifierSecret;
    // Sent once: whatever the answer, the field is emptied (a code is spent, a password is not kept).
    this.hangForm.verifierSecret = '';
    this.transfusion
      .startAdministration({
        requestId: request.id,
        bloodUnitId: this.hangForm.bloodUnitId,
        verifiedByUserId: this.hangForm.verifiedByUserId.trim(),
        verifierSecret,
        verificationMethod: this.hangForm.verificationMethod || undefined,
        identityConfirmed: this.hangForm.identityConfirmed,
        baselineTemperatureCelsius: this.hangForm.temperature ?? undefined,
        baselineHeartRateBpm: this.hangForm.heartRate ?? undefined,
        baselineSystolicBpMmHg: this.hangForm.systolic ?? undefined,
        baselineDiastolicBpMmHg: this.hangForm.diastolic ?? undefined,
        baselineRespiratoryRateBpm: this.hangForm.respiratoryRate ?? undefined,
        baselineSpo2Percent: this.hangForm.spo2 ?? undefined,
      })
      .subscribe({
        next: () => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.HUNG'));
          this.hangSubmitting.set(false);
          this.showHangModal.set(false);
          this.refreshSelected();
        },
        error: (err: unknown) => {
          // QA D885: the server's reason, in the caller's language.
          this.refused(err, 'TRANSFUSION.HANG_ERROR');
          this.hangSubmitting.set(false);
        },
      });
  }

  openReaction(administrationId: string): void {
    this.maxOnsetAt = nowLocalDatetime();
    this.reactionForm = this.emptyReactionForm();
    // QA CX-008: an emergency path. The nurse reports what she sees now and can
    // move the time back; she should not have to set the clock first.
    this.reactionForm.onsetAt = this.maxOnsetAt;
    this.reactionTarget.set(administrationId);
    this.showReactionModal.set(true);
  }

  closeReaction(): void {
    this.showReactionModal.set(false);
    this.reactionTarget.set(null);
  }

  submitReaction(): void {
    const administrationId = this.reactionTarget();
    const { reactionType, severity } = this.reactionForm;
    if (!administrationId || !reactionType || !severity) return;
    if (!this.reactionForm.signsSymptoms.trim()) return;
    this.reactionSubmitting.set(true);
    this.transfusion
      .recordReaction(administrationId, {
        reactionType,
        severity,
        onsetAt: toServerDateTime(this.reactionForm.onsetAt), // QA D777/D784: the picker gives local wall time; the server keeps UTC.
        signsSymptoms: this.reactionForm.signsSymptoms.trim(),
        actionsTaken: this.reactionForm.actionsTaken.trim() || undefined,
        unitReturnedToLab: this.reactionForm.unitReturnedToLab,
      })
      .subscribe({
        next: () => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.REACTION_RECORDED'));
          this.reactionSubmitting.set(false);
          this.closeReaction();
          this.refreshSelected(true);
        },
        error: (err: unknown) => {
          // QA D885: the server's reason, in the caller's language.
          this.refused(err, 'TRANSFUSION.REACTION_ERROR');
          this.reactionSubmitting.set(false);
        },
      });
  }

  /* ── A transfusion in progress (QA CX-008) ── */

  isInProgress(administration: TransfusionAdministrationResponse): boolean {
    return administration.status === 'IN_PROGRESS';
  }

  openComplete(administration: TransfusionAdministrationResponse): void {
    this.completeVolumeMl = null;
    this.completingAdministration.set(administration);
  }

  confirmComplete(administration: TransfusionAdministrationResponse): void {
    if (this.completeBusy()) return;
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers()) return;
    // QA r117: ending is final; an impossible volume is refused here as the server refuses it.
    if (this.completeVolumeInvalid(administration)) return;
    this.completeBusy.set(true);
    this.transfusion
      .completeAdministration(administration.id, this.completeVolumeMl ?? undefined)
      .subscribe({
        next: () => {
          this.refusal.set(null);
          this.toast.success(this.translate.instant('TRANSFUSION.ADMIN_COMPLETED'));
          this.completeBusy.set(false);
          this.completingAdministration.set(null);
          this.refreshSelected(true);
        },
        error: (err: unknown) => {
          this.completeBusy.set(false);
          this.refused(err, 'TRANSFUSION.ADMIN_COMPLETE_ERROR');
          // A colleague may have ended it: the cards say so.
          this.loadAdministrations();
        },
      });
  }

  openStop(administration: TransfusionAdministrationResponse): void {
    this.stoppingAdministration.set(administration);
  }

  confirmStop(administration: TransfusionAdministrationResponse, reason: string): void {
    if (this.stopBusy()) return;
    this.stopBusy.set(true);
    this.transfusion.stopAdministration(administration.id, reason).subscribe({
      next: () => {
        this.refusal.set(null);
        this.toast.success(this.translate.instant('TRANSFUSION.ADMIN_STOPPED'));
        this.stopBusy.set(false);
        this.stoppingAdministration.set(null);
        this.refreshSelected(true);
      },
      error: (err: unknown) => {
        this.stopBusy.set(false);
        this.refused(err, 'TRANSFUSION.ADMIN_STOP_ERROR');
        this.loadAdministrations();
      },
    });
  }

  /* ── Derived ── */

  /** Units on this request that the lab may still release to the ward. */
  readonly issuableUnits = computed(() =>
    (this.selectedRequest()?.units ?? []).filter((u) => u.status === 'CROSSMATCHED'),
  );

  /** Units already at the bedside, waiting to be hung. */
  readonly hangableUnits = computed(() =>
    (this.selectedRequest()?.units ?? []).filter(
      (u) => u.status === 'ISSUED' && !this.administrationOf(u.id),
    ),
  );

  administrationOf(unitId: string): TransfusionAdministrationResponse | undefined {
    return this.administrations().find((a) => a.bloodUnitId === unitId);
  }

  /** QA CX-008: a bag is hung once. The server refuses a second, so it is not offered. */
  canHang(unit: BloodUnitResponse): boolean {
    return (
      this.canBedside &&
      unit.status === 'ISSUED' &&
      this.administrationsState() === 'loaded' &&
      !this.administrationOf(unit.id)
    );
  }

  /**
   * QA r117: the crossmatch of this bag was invalidated by the server (the patient's group was corrected, or
   * antibodies were found, after it) and no emergency release has let the bag out since. It is shown as to be
   * redone and nothing is offered on it. A bag released since the mark keeps its bedside start, as the server
   * allows it. Both facts are read from the server, never recomputed here.
   */
  requestNeedsRepeat(): boolean {
    const request = this.selectedRequest();
    return (
      request?.status === 'CROSSMATCHED' &&
      !!request.units?.some(
        (unit) => unit.status === 'CROSSMATCHED' && this.crossmatchBlocks(unit.id),
      )
    );
  }

  crossmatchBlocks(unitId: string): boolean {
    const crossmatch = this.crossmatchFor(unitId);
    return !!crossmatch?.invalidatedAt && !crossmatch.releasedSinceInvalidation;
  }

  /** A bag on the open request found incompatible while it is running. Nothing stops it: the clinician decides. */
  runningIncompatible(): TransfusionAdministrationResponse[] {
    return this.administrations().filter(
      (a) => this.isInProgress(a) && a.crossmatch?.compatible === false,
    );
  }

  crossmatchFor(unitId: string) {
    return (this.selectedRequest()?.crossmatches ?? []).find((c) => c.bloodUnitId === unitId);
  }

  unitStatusLabel(unit: BloodUnitResponse): string {
    return unit.expired && unit.status === 'AVAILABLE'
      ? 'TRANSFUSION.EXPIRED'
      : `TRANSFUSION.UNIT_STATUS_${unit.status}`;
  }

  statusClass(status: string): string {
    switch (status) {
      case 'COMPLETED':
      case 'TRANSFUSED':
      case 'AVAILABLE':
        return 'status-completed';
      case 'REQUESTED':
      case 'RETURNED':
        return 'status-preliminary';
      case 'CROSSMATCHED':
      case 'ISSUED':
      case 'QUARANTINED':
        return 'status-progress';
      case 'CANCELLED':
      case 'DISCARDED':
      case 'EXPIRED':
        return 'status-cancelled';
      default:
        return '';
    }
  }

  urgencyClass(urgency: TransfusionUrgency): string {
    switch (urgency) {
      case 'EMERGENCY':
        return 'urgency-emergency';
      case 'URGENT':
        return 'urgency-urgent';
      default:
        return 'urgency-routine';
    }
  }

  private refreshSelected(thenFocus = false): void {
    const current = this.selectedRequest();
    if (!current) return;
    this.transfusion.getRequest(current.id).subscribe({
      next: (full) => {
        // The panel was closed while this was on its way: it stays closed.
        if (this.selectedRequest()?.id === current.id) {
          this.showRequest(full, thenFocus);
        }
        this.loadRequests();
      },
      error: () => this.toast.error(this.translate.instant('TRANSFUSION.LOAD_ERROR')),
    });
  }

  private emptyRequestForm() {
    return {
      patientId: '',
      productType: 'PACKED_RED_CELLS' as BloodProductType,
      unitsRequested: 1,
      indication: '',
      urgency: 'ROUTINE' as TransfusionUrgency,
      notes: '',
      vitalUrgencyLevel: '' as VitalUrgencyLevel | '',
      vitalUrgencyReason: '',
      preTransfusionSampleDrawn: false,
    };
  }

  // QA R117-I-12: a finding (a group, a screen, a crossmatch, a reaction, a bag's label) starts empty. One already
  // chosen reads as found, and is saved by whoever does not look.
  private emptyCrossmatchForm() {
    return {
      bloodUnitId: '',
      compatible: null as boolean | null,
      method: '',
      incompatibilityReason: '',
      sampleCollectedAt: '',
      antiglobulinMethod: false,
      antigenNegative: false,
      rhKellMatched: false,
    };
  }

  private emptyGroupForm() {
    return {
      patientId: '',
      aboGroup: '' as AboGroup | '',
      rhFactor: '' as RhFactor | '',
      antibodyScreen: '' as AntibodyScreenResult | '',
      antibodyDetail: '',
      correctionReason: '',
      notes: '',
    };
  }

  private emptyUnitForm() {
    return {
      unitNumber: '',
      productType: '' as BloodProductType | '',
      aboGroup: '' as AboGroup | '',
      rhFactor: '' as RhFactor | '',
      volumeMl: 0,
      collectedOn: '',
      expiresOn: '',
      source: '',
    };
  }

  private emptyReactionForm() {
    return {
      reactionType: '' as TransfusionReactionType | '',
      severity: '' as TransfusionReactionSeverity | '',
      onsetAt: '',
      signsSymptoms: '',
      actionsTaken: '',
      unitReturnedToLab: true,
    };
  }
}
