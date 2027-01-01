import { medicationCatalogLabel } from '../pharmacy/catalog-label';
import { PharmacyEyebrowComponent } from '../shared/pharmacy-eyebrow/pharmacy-eyebrow.component';
import { PersonNamePipe } from '../shared/pipes/person-name.pipe';
import { textMatches, rankPeopleByName } from '../shared/person-search';
import {
  Component,
  computed,
  DestroyRef,
  afterRenderEffect,
  ElementRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HttpErrorResponse } from '@angular/common/http';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { forkJoin, of, Subject, Subscription, timer } from 'rxjs';
import { catchError, debounceTime, distinctUntilChanged, map, switchMap } from 'rxjs/operators';
import {
  PrescriptionService,
  PrescriptionResponse,
  PrescriptionRequest,
  CommunityPharmacyService,
  CommunityPharmacyOption,
  SignPrescriptionBody,
} from '../services/prescription.service';
import {
  DispenseResponse,
  MedicationCatalogItemResponse,
  PharmacyService,
  RoutingDecisionResponse,
} from '../services/pharmacy.service';
import { StaffService, StaffResponse, isClinicalProvider } from '../services/staff.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import {
  EncounterService,
  EncounterResponse,
  isClosedEncounterStatus,
} from '../services/encounter.service';
import { encounterOptionLabel, takeRequestedEncounter } from '../shared/encounter-option-label';
import { allPages, allRows } from '../shared/all-pages';
import { RangePagerComponent } from '../shared/range-pager/range-pager.component';
import { frequencyWritten, unTickedFrequencyVerdict } from '../shared/as-needed-frequency';
import { serverFieldErrors } from '../shared/forms/server-field-errors';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { expandRoleEquivalents, roleSatisfies } from '../core/role-equivalence';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { CdsCardListComponent } from '../shared/cds-card/cds-card.component';
import { CdsCard, CdsSuggestion } from '../shared/cds-card/cds-card.model';
import { HospitalScopeChipComponent } from '../shared/hospital-scope-chip/hospital-scope-chip.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { PrescriptionClarificationComponent } from '../shared/prescription-clarification/prescription-clarification.component';
import { AuthService, isOwnStaffRecord } from '../auth/auth.service';
import { actionRoles } from '../core/action-permissions';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { serverInstant } from '../shared/date-utils';
import { PatientSublinePipe } from '../shared/patient-picker/patient-subline';
import { canonicalRoute } from '../shared/pipes/medication-route.pipe';
import {
  defaultRouteForProduct,
  formOtherRouteOffered,
  productRoutes,
  routeContradictsForm,
  routeContradictsProduct,
} from '../shared/medication-form-routes';
import { PRN_MAX_INTERVAL_HOURS } from '../shared/as-needed-frequency';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { RevealOnShowDirective } from '../shared/a11y/reveal-on-show.directive';
import { isStepUpRefusal } from '../services/step-up';
import { MfaService } from '../auth/mfa.service';
import { refuseFields } from '../shared/forms/invalid-fields';
import { unreadableNumberIn } from '../shared/forms/number-entry';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refusalReason } from '../shared/refusal-reason';
import { PrintLabelService, printFileName } from '../services/print-label.service';
import { ListEscapeDirective, stopEscapeAtOpenList } from '../shared/a11y/list-escape.directive';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { CountUnitPipe } from '../shared/pipes/count-unit.pipe';
import { MedicationRoutePipe } from '../shared/pipes/medication-route.pipe';
import { MedicineWrapPipe } from '../shared/pipes/medicine-wrap.pipe';
import { PartnerSmsConsentComponent } from '../shared/partner-sms-consent/partner-sms-consent.component';
import {
  PartnerSmsConsentForm,
  emptyPartnerSmsConsent,
  partnerSmsConsentComplete,
  partnerSmsConsentPayload,
} from '../shared/partner-sms-consent/partner-sms-consent';
import {
  AllergyHold,
  allergyHoldRefusal,
} from '../shared/allergy-acknowledgement/allergy-acknowledgement';
import { AllergyHoldDialogComponent } from '../shared/allergy-acknowledgement/allergy-hold-dialog.component';
import { AllergyReviewDialogComponent } from '../shared/allergy-acknowledgement/allergy-review-dialog.component';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { DocumentContextService } from '../core/document-context.service';
import {
  DurationUnit,
  PRESCRIBED_DURATION_UNITS,
  TreatmentDurationPipe,
  composeTreatmentDuration,
  isUnitlessDuration,
  parseTreatmentDuration,
} from '../shared/treatment-duration';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
/**
 * The prescriber's list tabs (gap G10).
 *
 * `all` is the only one that is not a status bucket; the other five PARTITION
 * {@link PRESCRIPTION_STATUSES}, so every value the backend enum can send is
 * reachable from exactly one of them. The tabs this page shipped with filtered
 * on three statuses out of seventeen, which meant a prescription the pharmacy
 * had sent back — a refusal, a back order, an unanswered question — was
 * invisible everywhere except the unfiltered list.
 */
export type PrescriptionTab = 'all' | 'draft' | 'attention' | 'inPharmacy' | 'dispensed' | 'closed';

/** Every tab except `all`: the buckets that partition the status enum. */
export type PrescriptionStatusTab = Exclude<PrescriptionTab, 'all'>;

/**
 * Why a prescription is waiting on its PRESCRIBER rather than on the pharmacy,
 * and the key that says so on screen.
 *
 * This list is the definition of the "Needs attention" tab — {@link
 * TAB_BY_STATUS} is built from it rather than repeating it, because the one
 * failure mode that matters here is a status that is flagged in one place and
 * not the other. Each entry is a state the pharmacy has handed BACK: it cannot
 * fill the order as written, and only the prescriber can move it on.
 *
 * `labelKey` is the field name on purpose — check-i18n-referenced-keys.mjs
 * reads it, so a typo fails the gate instead of rendering the raw key.
 */
/** QA D1096: the dose review dialog's reason field. */
const DOSE_REVIEW_REASON_ID = 'rx-dose-review-reason';

/** CANCELLED and DISCONTINUED: the prescriber withdrew the order, which the server treats as final. */
export function isWithdrawnStatus(status: string | null | undefined): boolean {
  return status === 'CANCELLED' || status === 'DISCONTINUED';
}

/**
 * Policy 3 (2026-11-09, provisional): the allergy card a refused signature answers with carries
 * the signature's token behind this prefix (PrescriptionServiceImpl.ALLERGY_KEY_PREFIX). It is sent
 * back with the reason, and it is not a dose exception: the dialog must not call it one.
 */
export function isAllergyAcknowledgementKey(key: string | null | undefined): boolean {
  return !!key && key.startsWith('allergy:');
}

/**
 * QA D1537 review (round 40): a status a signature led to: not a proposal (DRAFT,
 * PENDING_SIGNATURE) and not withdrawn. The server's rule for refusing a return to a proposal
 * (PrescriptionServiceImpl.rejectStatusChangeOnUpdate).
 */
export function isIssuedStatus(status: string | null | undefined): boolean {
  return (
    !!status && status !== 'DRAFT' && status !== 'PENDING_SIGNATURE' && !isWithdrawnStatus(status)
  );
}

export const ATTENTION_REASONS: readonly { status: string; labelKey: string }[] = [
  { status: 'PENDING_CLARIFICATION', labelKey: 'PRESCRIPTIONS.ATTENTION.PENDING_CLARIFICATION' },
  { status: 'TRANSMISSION_FAILED', labelKey: 'PRESCRIPTIONS.ATTENTION.TRANSMISSION_FAILED' },
  { status: 'PARTNER_REJECTED', labelKey: 'PRESCRIPTIONS.ATTENTION.PARTNER_REJECTED' },
  { status: 'PENDING_STOCK', labelKey: 'PRESCRIPTIONS.ATTENTION.PENDING_STOCK' },
];

/**
 * What an unmapped status is called. A value the portal has never heard of
 * lands in "Needs attention" rather than nowhere: a prescription the
 * prescriber cannot see is the defect, and a status this build predates is
 * exactly the case a hard-coded list gets wrong.
 */
export const UNRECOGNISED_STATUS = {
  labelKey: 'PRESCRIPTIONS.ATTENTION.UNRECOGNISED_STATUS',
};

/**
 * Which tab each {@code PrescriptionStatus} falls under.
 *
 * SIGNED and TRANSMITTED sit under "At the pharmacy" because that is where a
 * signed order physically is — in the queue, waiting to be filled.
 * PARTIALLY_FILLED sits there too: the remainder is still the pharmacy's to
 * route, and the prescriber has nothing to do until it comes back.
 * PRINTED_FOR_PATIENT is filed as dispensed, not as attention: the patient is
 * holding the paper and the hospital's part is over.
 */
export const TAB_BY_STATUS: Readonly<Record<string, PrescriptionStatusTab>> = {
  DRAFT: 'draft',
  PENDING_SIGNATURE: 'draft',

  SIGNED: 'inPharmacy',
  TRANSMITTED: 'inPharmacy',
  SENT_TO_PARTNER: 'inPharmacy',
  PARTNER_ACCEPTED: 'inPharmacy',
  PARTIALLY_FILLED: 'inPharmacy',

  DISPENSED: 'dispensed',
  PARTNER_DISPENSED: 'dispensed',
  PRINTED_FOR_PATIENT: 'dispensed',

  CANCELLED: 'closed',
  DISCONTINUED: 'closed',

  ...Object.fromEntries(ATTENTION_REASONS.map((r) => [r.status, 'attention' as const])),
};

/** The tab bar, in render order. */
export const PRESCRIPTION_TABS: readonly { id: PrescriptionTab; labelKey: string }[] = [
  { id: 'all', labelKey: 'COMMON.ALL' },
  { id: 'attention', labelKey: 'PRESCRIPTIONS.TAB.ATTENTION' },
  { id: 'draft', labelKey: 'PRESCRIPTIONS.TAB.DRAFT' },
  { id: 'inPharmacy', labelKey: 'PRESCRIPTIONS.TAB.IN_PHARMACY' },
  { id: 'dispensed', labelKey: 'PRESCRIPTIONS.TAB.DISPENSED' },
  { id: 'closed', labelKey: 'PRESCRIPTIONS.TAB.CLOSED' },
];

/** The prescribed quantity, refused when blank or not positive (QA D1306). */
const RX_QUANTITY_IDS = ['rx-quantity'];
/** QA D2926 (r66): the written refills (server key refillsAllowed), a whole number from 0 to this. */
const RX_REFILLS_IDS = ['rx-refillsAllowed'];
const MAX_WRITTEN_REFILLS = 99;
/** QA round 30: the as-needed order's minimum interval (server key prnMinIntervalHours). */
/** QA D1472: `PRESCRIPTIONS.FREQUENCY_CHOICES`; FrequencyWordingTest reads each in EN, FR and ES. */
const FREQUENCY_CHOICES = [
  'ONCE_DAILY',
  'TWICE_DAILY',
  'THREE_DAILY',
  'FOUR_DAILY',
  'Q4H',
  'Q6H',
  'Q8H',
  'Q12H',
  'MORNING',
  'EVENING',
  'MORNING_EVENING',
  'MORNING_NOON_EVENING',
  'BEDTIME',
  'ALTERNATE_DAYS',
  'WEEKLY',
  'SINGLE_DOSE',
  'CONTINUOUS',
] as const;

/** QA D1440: the server keys of the wording and as-needed refusals, each marked at its own field. */
const RX_WORDING_FIELDS: ReadonlySet<string> = new Set([
  'asNeeded',
  'frequency',
  'frequencyConfirmed',
  'prnMinIntervalHours',
]);
const RX_PRN_INTERVAL_IDS = ['rx-prnMinIntervalHours'];
const RX_FREQUENCY_IDS = ['rx-frequency'];
const RX_ROUTE_IDS = ['rx-route'];
/** QA R108-03: the duration's count (or wording) and its unit. */
const RX_DURATION_IDS = ['rx-duration', 'rx-duration-unit'];

@Component({
  selector: 'app-prescriptions',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    NumberEntryDirective,
    TreatmentDurationPipe,
    PharmacyEyebrowComponent,
    AllergyHoldDialogComponent,
    AllergyReviewDialogComponent,
    PatientSafetyHeaderComponent,
    DateTimePipe,
    ListEscapeDirective,
    RevealOnShowDirective,
    SubmitGuardDirective,
    PersonNamePipe,
    ModalDialogDirective,
    PatientSublinePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    CdsCardListComponent,
    HospitalScopeChipComponent,
    EnumLabelPipe,
    PrescriptionClarificationComponent,
    RangePagerComponent,
    CountUnitPipe,
    MedicationRoutePipe,
    MedicineWrapPipe,
    PartnerSmsConsentComponent,
  ],
  templateUrl: './prescriptions.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './prescriptions.scss',
})
export class PrescriptionsComponent implements OnInit {
  private readonly prescriptionService = inject(PrescriptionService);
  private readonly staffService = inject(StaffService);
  private readonly patientService = inject(PatientService);
  private readonly encounterService = inject(EncounterService);
  /** QA D177: the selected patient's encounters, so the prescription links one by name. */
  readonly patientEncounters = signal<EncounterResponse[]>([]);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly route = inject(ActivatedRoute);
  private readonly communityPharmacyService = inject(CommunityPharmacyService);
  private readonly pharmacyService = inject(PharmacyService);
  private readonly scopeUrl = inject(HospitalScopeUrlService);
  private readonly translate = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly auth = inject(AuthService);
  private readonly mfa = inject(MfaService);
  private readonly printService = inject(PrintLabelService);
  /** Review of #1729: another patient on this page lets the previous patient's documents go. */
  private readonly documentContext = inject(DocumentContextService);
  /** The patient the rows on screen were read for (D1573); null for the hospital's list. */
  private rowsPatientId: string | null = null;
  /** The order whose detail was last shown: a close and reopen of it is no change. */
  private detailSubjectId: string | null = null;

  /**
   * QA D427: the actions the API admits for this caller, so nobody is offered
   * a button that ends in a 403. POST/PUT /prescriptions admit the
   * prescribing roles (a surgeon or physician holds ROLE_DOCTOR by expansion);
   * DELETE is the super-admin's hard delete.
   */
  protected readonly canWrite = computed(
    () =>
      this.capabilities.canWrite('clinicalWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('prescriptionUpdate')),
  );
  /** QA D611/D677: POST /sign and /cosign admit the doctor only. */
  protected readonly canSignRole = computed(
    () =>
      this.capabilities.canWrite('clinicalWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('prescriptionSign')),
  );
  protected readonly canCosignRole = computed(
    () =>
      this.capabilities.canWrite('clinicalWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('prescriptionCosign')),
  );
  /** QA D677: a refused row action, shown translated inside the page. */
  private signingScopeVersion = 0;
  private formSession = 0;
  readonly actionError = signal('');
  readonly signedDoseReview = signal<{
    patientName: string | null;
    medicationName: string | null;
    reviewedAt: string;
    reviewedBy: string | null;
    reason: string | null;
    cards: CdsCard[];
  } | null>(null);
  /**
   * The hard delete of a proposal nobody signed is the platform administrator's
   * own action (DELETE /prescriptions/{id} admits only ROLE_SUPER_ADMIN), not a
   * clinical write: it does not depend on clinicalWrite (#1613 review).
   */
  protected canHardDelete(p: PrescriptionResponse): boolean {
    return (
      this.roleContext.isSuperAdmin() && (p.status === 'DRAFT' || p.status === 'PENDING_SIGNATURE')
    );
  }

  /** Cross-tenant signals — drive the chip + Hospital column toggle. */
  protected readonly isSuperAdmin = this.roleContext.isSuperAdmin;
  protected readonly globalView = this.roleContext.globalView;

  prescriptions = signal<PrescriptionResponse[]>([]);
  filtered = signal<PrescriptionResponse[]>([]);
  loading = signal(true);
  /**
   * The last read of the list failed. Said in the page with a Retry, for as long as it is true:
   * a list that could not be read is not an empty list.
   */
  readonly listLoadFailed = signal(false);
  /**
   * The read that failed was a new search, and the rows on screen are the list from before it
   * (QA D1441 puts them back): the notice says so, it never offers them as the search's results.
   */
  readonly searchRefused = signal(false);
  /** The tab counts could not be read and none is on hand: a dash, never a zero. */
  readonly countsUnread = signal(false);
  private countsRead = false;
  searchTerm = '';
  activeTab = signal<PrescriptionTab>('all');
  protected readonly tabs = PRESCRIPTION_TABS;
  selectedPrescription = signal<PrescriptionResponse | null>(null);

  staffMembers = signal<StaffResponse[]>([]);

  /**
   * Roles `SecurityConfig`'s `GET /staff` matcher admits — first-match-wins
   * and terminal, so this is the whole gate, not a hint.
   *
   * <p>This page's route is WIDER than that matcher: PHARMACIST and, since
   * G9, PHARMACY_VERIFIER may open it and neither may read `/staff`. Firing
   * the request anyway costs them a 403 on page open — silent in the UI
   * (`SILENT_403_PATTERNS` covers `/staff`) but an unhandled error and a
   * frontend-audit row all the same. The list only fills the prescriber
   * dropdown in the create form, which those two roles cannot submit.
   */
  private static readonly STAFF_READ_ROLES = [
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
    'ROLE_LAB_DIRECTOR',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_TECHNICIAN',
    'ROLE_QUALITY_MANAGER',
  ];

  /**
   * Read live, not captured: the active role changes on a scope switch.
   *
   * <p>NOT `hasAnyActiveRole`, which matches the stored role name literally.
   * The list above holds POST-expansion names, and a prescriber's JWT carries
   * `ROLE_PHYSICIAN` or `ROLE_SURGEON` — the backend adds `ROLE_DOCTOR` before
   * its own matcher runs, so those two are served, and a literal check here
   * would leave the create form's prescriber dropdown permanently empty for
   * exactly the people who write prescriptions. `roleSatisfies` /
   * `expandRoleEquivalents` are the shared rule (role audit C2).
   */
  protected readonly canReadStaff = computed(() => {
    const active = this.roleContext.activeRole;
    if (active) {
      return roleSatisfies(PrescriptionsComponent.STAFF_READ_ROLES, active);
    }
    return expandRoleEquivalents(this.roleContext.activeRoles).some((r) =>
      PrescriptionsComponent.STAFF_READ_ROLES.includes(r),
    );
  });

  private loadPrescribers(): void {
    if (!this.canReadStaff()) {
      this.staffMembers.set([]);
      return;
    }
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    this.staffService
      .list()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        // The prescriber of record is the signed-in prescriber: the server
        // refuses an order written under a colleague's name, nurse or not
        // (QA D84, D176). Offering the whole team only led to that refusal.
        next: (s) => {
          if (this.roleContext.effectiveHospitalIdForRequest() !== hospitalId) return;
          const me = this.auth.getUserProfile()?.id;
          const own = (s ?? []).filter((m) => isClinicalProvider(m) && !!me && m.userId === me);
          this.staffMembers.set(own);
          // The form may already be open when the staff request returns.
          if (this.showModal() && !this.editing() && !this.form.staffId && own.length === 1) {
            this.form.staffId = own[0].id;
          }
        },
        // Said out loud rather than rendered as an empty dropdown: a
        // prescriber who cannot find their own name would otherwise assume
        // the list is simply short.
        error: () => this.toast.error(this.translate.instant('STAFF.LOAD_FAILED')),
      });
  }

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
  editingId = signal<string | null>(null);
  private withdrawalSource: { patientId: string; medicationName: string } | null = null;
  form: PrescriptionRequest = this.emptyForm();
  /**
   * QA D1345 (round 30): a create that the server accepted with advisories
   * ("Doublon possible") keeps the dialog open so the cards can be read, but
   * the dialog is no longer a create form: its fields are locked, the Create
   * button is gone and a second press can never post the same order again.
   * Only Close remains. Reset when a form is opened or closed.
   */
  readonly createdWithAdvisories = signal(false);
  /** QA round 30: the longest minimum interval the form accepts, in hours. */
  protected readonly prnMaxIntervalHours = PRN_MAX_INTERVAL_HOURS;

  showDeleteConfirm = signal(false);
  deletingRx = signal<PrescriptionResponse | null>(null);
  deleting = signal(false);
  /** Id of the prescription currently being signed, so only its button spins. */
  signingId = signal<string | null>(null);

  /* ── Pharmacist verification (Tier 2 item 33) ── */
  showVerifyModal = signal(false);
  /** QA D1096: the paediatric dose review dialog. */
  readonly doseReviewTarget = signal<PrescriptionResponse | null>(null);
  readonly doseReviewError = signal('');
  readonly doseReviewSaving = signal(false);
  doseReviewReason = '';
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  verifyTarget = signal<PrescriptionResponse | null>(null);
  verifyNote = '';
  verifying = signal(false);

  /** CDS rule-engine cards from the most recent submit attempt. */
  cdsAdvisories = signal<CdsCard[]>([]);
  /**
   * True when the backend last rejected the submit with a critical CDS
   * advisory. Surfaces the override checkbox in the form.
   */
  cdsCriticalBlocked = signal(false);
  /** Round 18 (QA D935): a hard stop among the cards: no override is offered, the dose must change. */
  readonly cdsHardStop = computed(() => this.cdsAdvisories().some((c) => !!c.hardStop));
  /**
   * The strength alert among the cards: the name states one strength, the catalogue item another.
   * A hard stop too, but its fix is in the card: the ways out it carries, one step each.
   */
  readonly strengthConflictCard = computed(
    () =>
      this.cdsAdvisories().find(
        (c) => !!c.hardStop && (c.uuid ?? '').startsWith('ordered-strength-agreement:'),
      ) ?? null,
  );
  readonly strengthWaysOut = computed(() => this.strengthConflictCard()?.suggestions ?? []);

  /**
   * « Choose another item » was pressed and no item is picked yet: the name the alert was raised
   * on and the item it contradicts. The alert stays, and the order is as it was, until an item is
   * picked from the list.
   */
  readonly choosingOtherItem = signal<{ name: string; itemId: string | null } | null>(null);
  /** An answer to the strength alert is given and the save that checks the order again is not made yet. */
  readonly strengthAnswerPending = signal(false);

  /**
   * One of the three answers to the strength alert, one press each. Only the strength alert goes:
   * every other card stays, and blocks as it did, until the save that follows has run the checks
   * again. That save tells the server which answer it was, for the audit.
   */
  resolveStrengthConflict(way: CdsSuggestion): void {
    const card = this.strengthConflictCard();
    if (!card || this.saving()) return;
    const item = (card.suggestions ?? []).find((s) => s.uuid === 'use-item-strength')?.actions?.[0]
      ?.resource;
    const resource = way.actions?.[0]?.resource ?? {};
    const conflictItemId: string | null = item?.['medicationCatalogItemId'] ?? null;
    if (way.uuid === 'choose-other-item') {
      // The catalogue list opens on the same medicine. The typed name, its item and the alert are
      // left as they are: nothing is answered until an item is picked (selectCatalogItem), and a
      // save before that sends the order the alert was raised on.
      this.choosingOtherItem.set({ name: this.form.medicationName ?? '', itemId: conflictItemId });
      this.searchCatalog(resource['search'] ?? this.form.medicationName ?? '');
      this.host.nativeElement.querySelector<HTMLElement>('#rx-medName')?.focus();
      return;
    }
    this.choosingOtherItem.set(null);
    this.form.strengthConflictName = this.form.medicationName;
    this.form.strengthConflictItemId = conflictItemId;
    this.strengthConflictAnswered(card);
    if (way.uuid === 'use-item-strength' && resource['medicationName']) {
      // The name becomes the item's: a dose written as a count now means the item's strength, so
      // the prescriber reads the dose again before saving.
      this.form.medicationName = resource['medicationName'];
      this.form.medicationCatalogItemId = resource['medicationCatalogItemId'] ?? null;
      this.form.pickedCatalogItemId = null;
      this.form.strengthConflictResolution = 'USE_ITEM_STRENGTH';
      this.toast.info(this.translate.instant('PRESCRIPTIONS.STRENGTH_CONFLICT_USED_ITEM'));
    } else if (way.uuid === 'without-catalogue-item') {
      // The typed name is kept and the order is written with no catalogue item. Saved by the
      // form's own button, which refuses what any save refuses.
      // The one explicit way to leave a picked item: the pick ends here.
      this.form.medicationCatalogItemId = null;
      this.form.pickedCatalogItemId = null;
      this.form.strengthConflictResolution = 'WITHOUT_CATALOGUE_ITEM';
      this.toast.info(this.translate.instant('PRESCRIPTIONS.STRENGTH_CONFLICT_NO_ITEM'));
    }
  }

  /**
   * The strength alert is answered: its card goes, alone. The other cards were raised by the same
   * refused save and nothing has checked the order since, so they stay and the form stays blocked
   * while one of them blocks; the template says they are checked again on saving.
   */
  private strengthConflictAnswered(card: CdsCard): void {
    const others = this.cdsAdvisories().filter((c) => c !== card);
    this.cdsAdvisories.set(others);
    this.strengthAnswerPending.set(true);
    if (!others.some((c) => !!c.hardStop || c.indicator === 'critical')) {
      this.cdsCriticalBlocked.set(false);
    }
  }

  /** The answer to the strength alert is said once, on the save that follows it. */
  private clearStrengthConflictAnswer(): void {
    this.choosingOtherItem.set(null);
    this.strengthAnswerPending.set(false);
    this.form.strengthConflictResolution = undefined;
    this.form.strengthConflictName = undefined;
    this.form.strengthConflictItemId = undefined;
  }

  ngOnInit(): void {
    this.destroyRef.onDestroy(() => clearTimeout(this.searchDelay));
    // Cross-tenant: hydrate URL scope before the first list fetch so
    // the auth interceptor sends the right X-Hospital-Id (or omits it
    // for global view). See docs/super-admin-cross-tenant-design.md.
    this.scopeUrl.applyUrlScopeSync(this.route);

    const params = this.route.snapshot.queryParamMap;
    // D1573: ?patientId= without ?new=1 opens the list on that patient's orders.
    if (params.get('new') !== '1') this.contextPatientId = params.get('patientId');
    this.load();
    // Angular reuses this component when navigation only changes query parameters.
    // Leaving a patient URL must restore the hospital worklist too.
    // load-failure-ok: a change of URL, not a read; the read it starts (load) raises listLoadFailed.
    this.route.queryParamMap
      .pipe(
        map((next) => (next.get('new') === '1' ? null : next.get('patientId'))),
        distinctUntilChanged(),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe((patientId) => {
        if (patientId === this.contextPatientId) return;
        // Review of #1729: ?patientId=A to B is another patient: A's ordonnance still on its
        // way is cancelled, and its blocked-PDF offer let go, before B's list is read.
        this.documentContext.subjectChanged();
        this.contextPatientId = patientId;
        this.searchPatient = null;
        this.searchTerm = '';
        this.listPage.set(0);
        clearTimeout(this.searchDelay);
        this.rowsBeforeSearch = null;
        this.prescriptions.set([]);
        this.filtered.set([]);
        this.load();
      });
    this.loadPrescribers();
    this.initPatientSearch();
    this.initCatalogSearch();
    this.initPharmacyHistory();

    if (params.get('new') === '1') {
      const patientId = params.get('patientId');
      this.openCreate();
      // QA r97 (R97-05): the visit's detail opens the form on its own visit.
      this.requestedEncounterId = params.get('encounterId');
      if (patientId) {
        this.form.patientId = patientId;
        this.patientService.list(this.patientSearchHospitalId(), '').subscribe((list) => {
          const match = list.find((p) => p.id === patientId);
          if (match) this.selectPatient(match);
        });
      }
    }
  }

  // Statuses a human may set directly on the edit form. The wire `value` is the
  // raw enum (preserved for API/DB equality checks); `labelKey` points at the
  // canonical PORTAL.ENUM.PRESCRIPTION_STATUS namespace introduced in
  // feat/i18n-enum-label-pipe-phase1, so this UI no longer carries its own
  // duplicate translation namespace (PR #256 keys removed in Phase 2/3).
  //
  // SIGNED and TRANSMITTED are absent on purpose. SIGNED used to be offered
  // here, which is how "signed" came to mean "somebody picked it from a
  // dropdown" — no signer, no timestamp, no digest. TRANSMITTED followed it
  // out on 2026-08-21: it is a dispensable state, nothing in the backend ever
  // writes it, and the server now refuses both in a create/update body — a
  // workflow status belongs to the workflow that owns it.
  prescriptionStatuses = [
    { value: 'DRAFT', labelKey: 'PORTAL.ENUM.PRESCRIPTION_STATUS.DRAFT' },
    { value: 'PENDING_SIGNATURE', labelKey: 'PORTAL.ENUM.PRESCRIPTION_STATUS.PENDING_SIGNATURE' },
    { value: 'CANCELLED', labelKey: 'PORTAL.ENUM.PRESCRIPTION_STATUS.CANCELLED' },
    { value: 'DISCONTINUED', labelKey: 'PORTAL.ENUM.PRESCRIPTION_STATUS.DISCONTINUED' },
  ];

  /**
   * Withdrawal is final on the server (a CANCELLED or DISCONTINUED order may
   * only move to the other withdrawn state), so editing a withdrawn order
   * offers only those two statuses instead of a reopen that would be refused.
   */
  editingWithdrawn = signal(false);

  /**
   * QA D660 (user decision): a signed prescription keeps its Edit action, but
   * the only change it accepts is a withdrawal (Cancelled or Discontinued)
   * with a reason. Every other field is read-only; the server refuses them.
   */
  editingSigned = signal(false);
  /** QA D1098 class: an order awaiting the pharmacist's clarification was signed. */
  editingClarification = signal(false);
  /**
   * QA D1537 review (round 40): the order being edited was signed, whatever status the pharmacy
   * moved it to (sent, part-filled, at a partner, awaiting stock or a clarification...). The server
   * never puts a signed order back to a draft or to awaiting signature, so the form offers it only
   * the withdrawal statuses, as for SIGNED itself.
   */
  editingIssued = signal(false);

  /** QA D670: the prescriber of record shown on a signed order's withdrawal form. */
  editingPrescriberName = signal('');

  /**
   * Roles that may withdraw a signed prescription someone else wrote (QA
   * D670, coordinator decision): another doctor of the hospital. A nurse or
   * a midwife may withdraw only an order they wrote themselves; admins never
   * reach PUT /prescriptions (E9 #67).
   */
  private static readonly SIGNED_WITHDRAW_ROLES = ['ROLE_DOCTOR'];

  /** QA D678: the statuses where the medication has left the pharmacy. */
  private static readonly DISPENSED_STATUSES: readonly string[] = [
    'DISPENSED',
    'PARTNER_DISPENSED',
  ];

  /**
   * QA D611/D677: the backend signs only for the prescription's own
   * prescriber. When the caller's staff row is known and the row names
   * another prescriber, the button would 403.
   */
  private isOtherPrescriber(p: PrescriptionResponse): boolean {
    const own = this.ownPrescriberStaffId();
    return !!own && !!p.staffId && !this.wroteIt(p);
  }

  /**
   * Policy 2026-11-09: a prescription another hospital wrote is read-only here.
   * The server refuses every write on it (404); the row offers no write action.
   * Judged against the hospital the requests are pinned to (RoleContextService.effectiveHospitalIdForRequest),
   * not the home hospital: a scoped super-admin's selected hospital's own rows are not foreign.
   */
  /**
   * Still to be dispensed, by nobody else yet: the server's PRINTABLE_STATUSES
   * (OrdonnancePdfService). A dispensed, partly filled, partner-held or
   * clarification-pending order has no new ordonnance.
   */
  private static readonly ORDONNANCE_STATUSES = [
    'SIGNED',
    'TRANSMITTED',
    'TRANSMISSION_FAILED',
    'PENDING_STOCK',
    'PARTNER_REJECTED',
  ];

  protected readonly canPrintOrdonnanceRole = computed(() =>
    this.roleContext.hasAnyActiveRole(actionRoles('prescriptionOrdonnance')),
  );

  /**
   * QA D3054 (r68): the ordonnance is the prescriber's own document: offered on
   * their own order of this hospital, while it is still to be dispensed.
   */
  canPrintOrdonnance(p: PrescriptionResponse): boolean {
    return (
      this.canPrintOrdonnanceRole() &&
      !this.isForeign(p) &&
      this.wroteIt(p) &&
      !!p.status &&
      PrescriptionsComponent.ORDONNANCE_STATUSES.includes(p.status)
    );
  }

  printOrdonnance(p: PrescriptionResponse): void {
    this.printService
      .printPdf(this.prescriptionService.getOrdonnancePdf(p.id), printFileName('ordonnance', p.id))
      .subscribe({
        error: (err: unknown) =>
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PRESCRIPTIONS.ORDONNANCE_FAILED'),
          ),
      });
  }

  isForeign(p: PrescriptionResponse): boolean {
    // The hospital the requests are pinned to: a scoped super-admin's selected hospital, a
    // staff member's own; null in global view, where no row is "elsewhere".
    const scope = this.roleContext.effectiveHospitalIdForRequest();
    return !!p.hospitalId && !!scope && p.hospitalId !== scope;
  }

  /**
   * QA D660/D670: the Edit action a row offers. A withdrawn order is
   * read-only, every field; a signed one only to whoever may withdraw it.
   */
  canEditRow(p: PrescriptionResponse): boolean {
    if (!this.capabilities.canWrite('clinicalWrite')) return false;
    if (isWithdrawnStatus(p.status)) return false;
    // QA D678: a dispensed order is history; every PUT there answers 400.
    if (PrescriptionsComponent.DISPENSED_STATUSES.includes(p.status)) return false;
    if (p.status !== 'SIGNED') {
      // QA D611/D677: a DRAFT or PENDING_SIGNATURE order is rewritten only by
      // its own prescriber. The server keeps the prescriber of record and
      // refuses anyone else ("the prescriber must be you"), another doctor
      // included, so a nurse or midwife offered Edit on a doctor's draft
      // failed every save. An order with no prescriber on file stays open.
      if (!this.canWrite()) return false;
      return !p.staffId || this.wroteIt(p);
    }
    if (this.wroteIt(p)) return true;
    return expandRoleEquivalents(this.roleContext.activeRoles).some((r) =>
      PrescriptionsComponent.SIGNED_WITHDRAW_ROLES.includes(r),
    );
  }

  statusOptions(): { value: string; labelKey: string }[] {
    if (!this.editing()) {
      // A new order cannot be born withdrawn: offering Cancelled or
      // Discontinued at creation recorded an order nobody ever placed (D129).
      return this.prescriptionStatuses.filter((s) => !isWithdrawnStatus(s.value));
    }
    if (!this.editingWithdrawn() && !this.editingSigned() && !this.editingIssued()) {
      return this.prescriptionStatuses;
    }
    return this.prescriptionStatuses.filter((s) => isWithdrawnStatus(s.value));
  }

  /** D109: administration routes the prescriber picks from (codes the MAR compares). */
  readonly routes: readonly string[] = ['PO', 'IV', 'IM', 'SC', 'SL', 'PR', 'TOP', 'INH', 'NEB'];

  // ── QA R108-03: the treatment duration is written as a count and its unit ──

  /** The units the form offers, then « autre (texte libre) » for wording such as « en continu ». */
  protected readonly durationUnits = PRESCRIBED_DURATION_UNITS;
  protected readonly durationUnitKeys: Readonly<Record<string, string>> = {
    DAY: 'PRESCRIPTIONS.DURATION_UNITS.DAY',
    WEEK: 'PRESCRIPTIONS.DURATION_UNITS.WEEK',
    MONTH: 'PRESCRIPTIONS.DURATION_UNITS.MONTH',
  };
  protected durationCount: number | null = null;
  protected durationUnit: DurationUnit | 'TEXT' = 'DAY';
  protected durationText = '';
  /** An edit sends the stored text back unless the prescriber changed the duration (a signed order compares it). */
  private durationTouched = false;

  /** The duration fields as the stored text opens them: « 5 jours » is 5 + days; anything else is wording. */
  private openDuration(stored: string | null | undefined): void {
    const parsed = parseTreatmentDuration(stored);
    this.durationTouched = false;
    if (
      parsed?.kind === 'count' &&
      (PRESCRIBED_DURATION_UNITS as readonly string[]).includes(parsed.unit)
    ) {
      this.durationCount = parsed.count;
      this.durationUnit = parsed.unit;
      this.durationText = '';
      return;
    }
    this.durationCount = null;
    this.durationUnit = parsed ? 'TEXT' : 'DAY';
    this.durationText = parsed ? (stored ?? '').trim() : '';
  }

  onDurationChange(): void {
    this.durationTouched = true;
    this.formError.set('');
  }

  /** The text the order carries: a count and unit (« 3 days »), the prescriber's wording, or none. */
  private writtenDuration(): string {
    if (!this.durationTouched) return this.form.duration ?? '';
    if (this.durationUnit === 'TEXT') return this.durationText.trim();
    const count = Number(this.durationCount);
    return this.durationCount === null || !Number.isInteger(count) || count < 1
      ? ''
      : composeTreatmentDuration(count, this.durationUnit);
  }

  /**
   * Whether a number field holds text the browser cannot read as a number ("1e"): its value and model are then
   * empty, the same as a field left blank, and only `validity.badInput` tells the two apart (the shared check).
   */
  private unreadableNumber(id: string): boolean {
    return unreadableNumberIn(this.host.nativeElement, id);
  }

  /** A count typed without its unit (as wording), or a count that is not a whole number of at least one. */
  private durationInvalid(): boolean {
    if (!this.durationTouched || this.editingSigned()) return false;
    if (this.durationUnit === 'TEXT') return isUnitlessDuration(this.durationText);
    // "1e" reads as an empty count: refused, not sent as no duration (review of #1711).
    if (this.durationCount === null || (this.durationCount as unknown) === '') {
      return this.unreadableNumber('rx-duration');
    }
    const count = Number(this.durationCount);
    return !Number.isInteger(count) || count < 1 || count > 9999;
  }

  emptyForm(): PrescriptionRequest {
    return {
      patientId: '',
      medicationName: '',
      dosage: '',
      frequency: '',
      asNeeded: false,
      prnMinIntervalHours: null,
      route: 'PO',
      duration: '',
      quantity: null,
      quantityUnit: '',
      refillsAllowed: 0,
      notes: '',
      status: 'DRAFT',
    };
  }

  // ── QA D2926 (r66): the refills a prescriber writes on an order ──

  readonly maxWrittenRefills = MAX_WRITTEN_REFILLS;

  /** The order being edited is a controlled substance (ticked, or flagged by the catalogue). */
  private readonly editingControlled = signal(false);

  /** A controlled substance carries no refill: every further supply needs a new prescription. */
  refillsControlled(): boolean {
    return !!this.pickedCatalogItem()?.controlled || this.editingControlled();
  }

  /** Written before the signature: a signed or issued order keeps the number it was signed with. */
  refillsLocked(): boolean {
    return this.editingSigned() || this.editingIssued() || this.refillsControlled();
  }

  refillsHintKey(): string {
    if (this.refillsControlled()) return 'PRESCRIPTIONS.REFILLS_CONTROLLED_HINT';
    if (this.editingSigned() || this.editingIssued()) return 'PRESCRIPTIONS.REFILLS_LOCKED_HINT';
    return 'PRESCRIPTIONS.REFILLS_ALLOWED_HINT';
  }

  /** What the form sends: none for a controlled drug, a whole number from 0 to the maximum, or null when it is neither. */
  private writtenRefills(): number | null {
    if (this.refillsControlled()) return 0;
    const raw = this.form.refillsAllowed;
    // "1e" reads as an empty field: refused, not sent as no refills (review of #1711).
    if (raw == null || `${raw}`.trim() === '')
      return this.unreadableNumber('rx-refillsAllowed') ? null : 0;
    const refills = Number(raw);
    return Number.isInteger(refills) && refills >= 0 && refills <= MAX_WRITTEN_REFILLS
      ? refills
      : null;
  }

  /**
   * QA D922/D935: the hospital's catalogue items matching the typed name. A
   * pick sends its id, so the catalogue's controlled flag and paediatric
   * ceiling apply to the order (the server resolves a typed name too).
   */
  readonly catalogOptions = signal<MedicationCatalogItemResponse[]>([]);
  readonly catalogSearchState = signal<'idle' | 'loading' | 'ready' | 'error'>('idle');
  private readonly catalogSearch$ = new Subject<string>();

  initCatalogSearch(): void {
    this.catalogSearch$
      .pipe(
        switchMap((q) =>
          q.length < 2
            ? of({ items: [] as MedicationCatalogItemResponse[], state: 'idle' as const })
            : timer(250).pipe(
                switchMap(() => this.pharmacyService.searchMedications(q, 0, 15)),
                map((page) => page.content ?? []),
                map((items) => ({ items, state: 'ready' as const })),
                catchError(() =>
                  of({ items: [] as MedicationCatalogItemResponse[], state: 'error' as const }),
                ),
              ),
        ),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe(({ items, state }) => {
        this.catalogActiveIndex.set(-1);
        this.catalogDismissed.set(false);
        this.catalogOptions.set(items);
        this.catalogSearchState.set(state);
      });
  }

  /**
   * The text a catalogue option puts in the medication field: name, strength
   * and form, so a tablet and a syrup of the same name and strength (one of
   * them perhaps controlled) read apart in the list.
   */
  catalogLabel(item: MedicationCatalogItemResponse): string {
    return medicationCatalogLabel(this.translate, item);
  }

  /** Index of the option the keyboard is on in the medicine list; -1 for none. */
  readonly catalogActiveIndex = signal(-1);

  /** Escape hides the popup without discarding the results; ArrowDown shows it again. */
  readonly catalogDismissed = signal(false);

  /** Keep the keyboard's option in view; focus stays on the input. */
  private readonly scrollActiveCatalogOption = afterRenderEffect(() => {
    const id = this.catalogActiveOptionId();
    if (id) document.getElementById(id)?.scrollIntoView?.({ block: 'nearest' });
  });

  /** The list is shown while there are results, nothing is picked and it was not dismissed. */
  catalogListOpen(): boolean {
    return (
      !this.editingSigned() &&
      // While another item is being chosen the list shows over the item still picked.
      (!this.pickedCatalogItem() || !!this.choosingOtherItem()) &&
      !this.catalogDismissed() &&
      this.catalogOptions().length > 0
    );
  }

  /** The DOM id of the active option, for aria-activedescendant. */
  catalogActiveOptionId(): string | null {
    const item = this.catalogListOpen() ? this.catalogOptions()[this.catalogActiveIndex()] : null;
    return item ? `rx-catalog-option-${item.id}` : null;
  }

  /** WAI-ARIA combobox keys: arrows move, Enter picks by id, Escape closes. */
  onCatalogKeydown(event: KeyboardEvent): void {
    if (event.isComposing) return;
    if (
      this.catalogDismissed() &&
      event.key === 'ArrowDown' &&
      !this.editingSigned() &&
      !this.pickedCatalogItem() &&
      this.catalogOptions().length > 0
    ) {
      event.preventDefault();
      this.catalogDismissed.set(false);
      this.catalogActiveIndex.set(0);
      return;
    }
    if (!this.catalogListOpen()) return;
    const count = this.catalogOptions().length;
    const active = this.catalogActiveIndex();
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      this.catalogActiveIndex.set(active + 1 >= count ? 0 : active + 1);
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      this.catalogActiveIndex.set(active <= 0 ? count - 1 : active - 1);
    } else if (event.key === 'Enter' && active >= 0) {
      event.preventDefault();
      this.selectCatalogItem(this.catalogOptions()[active].id);
    } else if (event.key === 'Escape') {
      // QA r99: the list is open here, so the key closes the list only; the
      // dialog around the field (and its form) never sees it.
      stopEscapeAtOpenList(event, true);
      this.catalogActiveIndex.set(-1);
      this.catalogDismissed.set(true);
    }
  }

  /** The picked catalogue item, when the field holds one option's text exactly. */
  readonly pickedCatalogItem = signal<MedicationCatalogItemResponse | null>(null);

  /**
   * QA R101-02: the form of the catalogue product the order names: the picked
   * item's, or on an edit the saved order's own (`medicationForm`), so a draft
   * reopened keeps its route guidance. Null once the medicine is typed again.
   */
  readonly productForm = signal<string | null>(null);

  /** Review of #1671: the picked product's recorded route; it wins over its form. Unknown on an edit. */
  readonly productRoute = signal<string | null>(null);

  /**
   * QA R101-02: the routes the product is given by (its recorded route, or
   * IV, IM, SC for an injectable), offered first; an empty list for a form
   * given by a route outside the families; null when the order names no
   * catalogue product or nothing says.
   */
  readonly formRoutes = computed(() => productRoutes(this.productForm(), this.productRoute()));

  /** The other routes, still offered: the server then asks for the reason. */
  readonly otherRoutes = computed(() => {
    const fitting = this.formRoutes();
    return fitting ? this.routes.filter((r) => !fitting.includes(r)) : this.routes;
  });

  /** The chosen route is not one the picked product can be given by (its recorded route, or its form). */
  routeMismatch(): boolean {
    return routeContradictsProduct(this.form.route, this.productForm(), this.productRoute());
  }

  /**
   * Review of #1671: the mismatch is one the server's alert raises (the form's
   * family), so the save asks for a reason; otherwise the warning only asks to
   * check the route.
   */
  routeMismatchAsksReason(): boolean {
    return routeContradictsForm(this.form.route, this.productForm());
  }

  /** The picked product's form names its routes and none is chosen yet. */
  routeChoiceMissing(): boolean {
    const fitting = this.formRoutes();
    if (!fitting || this.form.route) return false;
    // A form given by a route the list does not offer (a vaginal tablet, eye drops) may stay
    // unrecorded rather than be forced onto a wrong route (review of #1671 round 5).
    return fitting.length > 0 || formOtherRouteOffered(this.productForm());
  }

  /** A visible catalogue result carries its own ID even when labels collide. */
  selectCatalogItem(id: string): void {
    const picked = this.catalogOptions().find((item) => item.id === id);
    if (!picked || this.editingSigned()) return;
    this.form.medicationName = this.catalogLabel(picked);
    this.form.medicationCatalogItemId = picked.id;
    this.form.pickedCatalogItemId = null;
    this.form.catalogPickGivenUp = undefined;
    // QA R101-02: the route starts from the product (its recorded route, else its form), never on PO
    // for an injectable; an incompatible current route is cleared (review of #1671).
    this.form.route = defaultRouteForProduct(picked.form, picked.route, this.form.route);
    this.editingControlled.set(false);
    this.pickedCatalogItem.set(picked);
    this.productForm.set(picked.form ?? null);
    // The code the server reads, never the stored text (QA D1025).
    this.productRoute.set(canonicalRoute(picked.route));
    this.catalogActiveIndex.set(-1);
    this.catalogOptions.set([]);
    this.catalogSearch$.next('');
    this.answerStrengthConflictWith(picked.id);
  }

  /**
   * An item picked while « choose another item » is open answers the strength alert: another item
   * is that answer; the item of the alert itself, whose own name is now the order's, is « use the
   * item's strength ». Either way the server is told on the save, and judges the new pair itself.
   */
  private answerStrengthConflictWith(pickedId: string): void {
    const choosing = this.choosingOtherItem();
    if (!choosing) return;
    this.choosingOtherItem.set(null);
    this.form.strengthConflictName = choosing.name;
    this.form.strengthConflictItemId = choosing.itemId;
    const sameItem = pickedId === choosing.itemId;
    this.form.strengthConflictResolution = sameItem ? 'USE_ITEM_STRENGTH' : 'CHOOSE_OTHER_ITEM';
    const card = this.strengthConflictCard();
    if (card) this.strengthConflictAnswered(card);
    if (sameItem) {
      this.toast.info(this.translate.instant('PRESCRIPTIONS.STRENGTH_CONFLICT_USED_ITEM'));
    }
  }

  onMedicationNameChange(value: string): void {
    this.form.medicationName = value;
    // Cancel in-flight searches and remove stale choices at the keystroke, before the debounce.
    this.editingControlled.set(false);
    this.pickedCatalogItem.set(null);
    this.productForm.set(null);
    this.productRoute.set(null);
    // QA R117-RT-G-4: the item goes from the form (its label, its form and its route no longer
    // describe what is typed), but the pick is not dropped: the server is told which item the name
    // was edited after, keeps the order on it while the name still names it, and raises the
    // strength alert when the name now contradicts it. « Paracétamol 500 mg » picked and renamed
    // « 1 g » was saved with no item and no alert.
    if (this.form.medicationCatalogItemId) {
      this.form.pickedCatalogItemId = this.form.medicationCatalogItemId;
    }
    this.form.medicationCatalogItemId = null;
    // A name erased whole is an order started again: nothing of the earlier pick is left on the form.
    if (!value.trim()) {
      this.form.pickedCatalogItemId = null;
    }
    // A name typed again is a new order: no answer to the strength alert survives it.
    this.form.strengthConflictResolution = undefined;
    this.choosingOtherItem.set(null);
    this.searchCatalog(value);
  }

  /** Opens the catalogue list on a text; the order's name and item are not touched. */
  private searchCatalog(value: string): void {
    this.catalogActiveIndex.set(-1);
    this.catalogDismissed.set(false);
    this.catalogOptions.set([]);
    const query = (value ?? '').trim();
    this.catalogSearchState.set(query.length >= 2 ? 'loading' : 'idle');
    this.catalogSearch$.next(query);
  }

  initPatientSearch(): void {
    this.patientSearch$
      .pipe(
        debounceTime(220),
        switchMap((q) => {
          this.patientSearchLoading.set(true);
          // ── TENANT ISOLATION: scope patient search to the request's hospital ──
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
    if (this.form.patientId !== p.id) this.form.encounterId = undefined;
    this.selectedPatient.set(p);
    this.form.patientId = p.id;
    this.patientDropdownOpen.set(false);
    this.patientQuery.set('');
    this.loadPatientEncounters(p.id);
  }

  clearPatient(): void {
    this.encounterRequestId++;
    this.selectedPatient.set(null);
    this.form.patientId = '';
    this.patientQuery.set('');
    this.form.encounterId = undefined;
    this.patientEncounters.set([]);
  }

  /** QA r97 (R97-05): the visit `?encounterId=` asked for, until the patient's visits are read. */
  private requestedEncounterId: string | null = null;

  /** QA D177: the encounters a prescription may be linked to, newest first. */
  private encounterRequestId = 0;

  private loadPatientEncounters(patientId: string): void {
    const requestId = ++this.encounterRequestId;
    this.patientEncounters.set([]);
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest() ?? undefined;
    this.encounterService.list({ patientId, hospitalId }).subscribe({
      next: (list) => {
        if (
          this.encounterRequestId !== requestId ||
          this.form.patientId !== patientId ||
          (this.roleContext.effectiveHospitalIdForRequest() ?? undefined) !== hospitalId
        )
          return;
        const open =
          // QA D739 (r10 re-test 3): a completed or cancelled encounter
          // cannot take a new order (the server refuses it), so it is not
          // offered. An edit keeps its own encounter as "linked encounter".
          list
            .filter((e) => !isClosedEncounterStatus(e.status))
            .sort((a, b) => (b.encounterDate ?? '').localeCompare(a.encounterDate ?? ''));
        this.patientEncounters.set(open);
        // QA r97 (R97-05): the visit the link named is chosen first, once, when the patient has it open.
        const requested = takeRequestedEncounter(this.requestedEncounterId, open);
        this.requestedEncounterId = null;
        if (requested) this.form.encounterId = requested;
        // Do not guess between concurrent visits or overwrite an explicit selection.
        if (!this.editing() && !this.form.encounterId && open.length === 1) {
          this.form.encounterId = open[0].id;
        }
      },
      error: () => {
        if (
          this.encounterRequestId === requestId &&
          this.form.patientId === patientId &&
          (this.roleContext.effectiveHospitalIdForRequest() ?? undefined) === hospitalId
        ) {
          this.patientEncounters.set([]);
        }
      },
    });
  }

  hasEncounterOption(id: string): boolean {
    return this.patientEncounters().some((e) => e.id === id);
  }

  /**
   * QA D177: the date and department of an encounter, for the picker (the
   * type is a pipe). QA D1309: and its time, so same-day visits differ.
   */
  encounterLabel(e: EncounterResponse): string {
    return encounterOptionLabel(e);
  }

  /**
   * QA D912 (#967 review): the hospital whose patients, and whose MRN, the
   * typeahead offers: the request scope, which for a super-admin is the
   * hospital the scope chip picked, not their home hospital.
   */
  private patientSearchHospitalId(): string | undefined {
    return this.roleContext.effectiveHospitalIdForRequest() ?? undefined;
  }

  patientInitials(p: PatientResponse): string {
    return ((p.firstName?.[0] ?? '') + (p.lastName?.[0] ?? '')).toUpperCase() || '?';
  }

  /** The caller's own staff row at this hospital, if they are in the prescriber list. */
  ownPrescriberStaffId(): string {
    const userId = this.auth.getUserProfile()?.id;
    if (!userId) return '';
    return this.staffMembers().find((s) => s.userId === userId)?.id ?? '';
  }

  /** The server says so (it knows every record of the caller); an older one is read by the records of the session. */
  private wroteIt(p: PrescriptionResponse): boolean {
    return p.writtenByCaller ?? this.isMine(p.staffId);
  }

  private signedIt(p: PrescriptionResponse): boolean {
    return p.signedByCaller ?? this.isMine(p.signedByStaffId);
  }

  /** Written or signed under any of the caller's staff records: theirs may have moved to another hospital since. */
  private isMine(staffId: string | null | undefined): boolean {
    return (
      (!!staffId && staffId === this.ownPrescriberStaffId()) ||
      isOwnStaffRecord(this.auth.getUserProfile(), staffId)
    );
  }

  openCreate(): void {
    this.formSession++;
    this.saving.set(false);
    this.encounterRequestId++;
    this.resetWordingAnswer();
    this.frequencyBeforeEdit = undefined;
    this.frequencyStored = '';
    this.form = this.emptyForm();
    this.openDuration('');
    this.createdWithAdvisories.set(false);
    this.resetCatalogPick();
    // QA D123: a clinician prescribing opens the form with THEMSELVES as the
    // prescriber, instead of an empty choice in a list of colleagues.
    this.form.staffId = this.ownPrescriberStaffId();
    this.editing.set(false);
    this.editingId.set(null);
    this.withdrawalSource = null;
    this.editingWithdrawn.set(false);
    this.editingSigned.set(false);
    this.editingClarification.set(false);
    this.editingIssued.set(false);
    this.editingControlled.set(false);
    this.selectedPatient.set(null);
    this.patientQuery.set('');
    this.formError.set('');
    this.showModal.set(true);
  }

  openEdit(p: PrescriptionResponse): void {
    this.resetWordingAnswer();
    // QA D660: a withdrawn order is read-only, every field; the server
    // refuses any edit of it, so no form is opened on one.
    if (isWithdrawnStatus(p.status)) return;
    this.resetCatalogPick();
    this.formSession++;
    this.saving.set(false);
    this.createdWithAdvisories.set(false);
    // A ticked order: unticking it writes its frequency as a fixed schedule, so the hint speaks.
    this.frequencyBeforeEdit = p.asNeeded ? undefined : (p.frequency ?? '');
    this.frequencyStored = p.frequency ?? '';
    this.form = {
      patientId: p.patientId ?? '',
      staffId: p.staffId ?? '',
      encounterId: p.encounterId,
      medicationName: p.medicationName ?? '',
      dosage: p.dosage ?? '',
      frequency: p.frequency ?? '',
      // QA D1378: the prescriber's explicit "as needed" tick, and its minimum interval.
      asNeeded: !!p.asNeeded,
      prnMinIntervalHours: p.prnMinIntervalHours ?? null,
      // QA D950: a stored "ORAL" opens on the form's own PO option.
      route: canonicalRoute(p.route) ?? p.route ?? '',
      duration: p.duration ?? '',
      quantity: p.quantity ?? null,
      quantityUnit: p.quantityUnit ?? '',
      refillsAllowed: p.refillsAllowed ?? 0,
      notes: p.notes ?? '',
      status: (p.status as PrescriptionRequest['status']) ?? 'DRAFT',
      takeHome: !!p.takeHome,
      smsSensitive: !!p.smsSensitive,
      medicationCatalogItemId: p.medicationCatalogItemId ?? null,
    };
    this.openDuration(p.duration);
    // QA R101-02: the linked product's form, so the route warning and the
    // required choice hold on a reopened draft as on a fresh pick.
    this.productForm.set(p.medicationCatalogItemId ? (p.medicationForm ?? null) : null);
    this.selectedPatient.set({
      id: p.patientId ?? '',
      firstName: p.patientFullName?.split(' ')[0] ?? '',
      lastName: p.patientFullName?.split(' ').slice(1).join(' ') ?? '',
      // QA D912: the row has no MRN; its contact details keep the chip's fallback.
      email: p.patientEmail,
      phoneNumberPrimary: p.patientPhone,
    } as PatientResponse);
    this.patientEncounters.set([]);
    if (p.patientId) this.loadPatientEncounters(p.patientId);
    this.editing.set(true);
    this.editingId.set(p.id);
    this.withdrawalSource = {
      patientId: p.patientId ?? '',
      medicationName: p.medicationName ?? '',
    };
    this.editingWithdrawn.set(isWithdrawnStatus(p.status));
    const signed = p.status === 'SIGNED';
    this.editingSigned.set(signed);
    this.editingClarification.set(p.status === 'PENDING_CLARIFICATION');
    this.editingIssued.set(isIssuedStatus(p.status));
    // QA D2926 (r66): a controlled order (ticked, or flagged by the catalogue) carries no refill.
    this.editingControlled.set(!!p.controlledSubstance);
    this.editingPrescriberName.set(p.staffFullName ?? '');
    if (signed) {
      // No withdrawal is pre-selected: the prescriber chooses one, deliberately.
      this.form.status = undefined;
      this.form.withdrawalReason = '';
    }
    this.formError.set('');
    this.showModal.set(true);
  }

  /**
   * QA D660 / D1098 class: the withdrawal reason is asked of a signed order,
   * and of an order awaiting clarification (signed before the pharmacist's
   * question) once Cancelled or Discontinued is chosen; the server refuses
   * either withdrawal without it.
   */
  withdrawalReasonShown(): boolean {
    return (
      this.editingSigned() || (this.editingClarification() && isWithdrawnStatus(this.form.status))
    );
  }

  isWithdrawing(): boolean {
    return this.editing() && isWithdrawnStatus(this.form.status);
  }

  private saveWithdrawal(): void {
    if (this.saving() || !this.withdrawalSource || !this.editingId()) return;
    const body: PrescriptionRequest = {
      patientId: this.withdrawalSource.patientId,
      medicationName: this.withdrawalSource.medicationName,
      status: this.form.status,
      withdrawalReason: this.form.withdrawalReason,
    };
    this.saving.set(true);
    const scope = this.signingScopeVersion;
    const session = this.formSession;
    const current = () => scope === this.signingScopeVersion && session === this.formSession;
    this.prescriptionService.update(this.editingId()!, body).subscribe({
      next: () => {
        if (scope !== this.signingScopeVersion) return;
        this.load();
        if (session !== this.formSession) return;
        this.saving.set(false);
        this.toast.success(
          this.translate.instant(
            body.status === 'CANCELLED' ? 'PRESCRIPTIONS.CANCELLED_OK' : 'PRESCRIPTIONS.STOPPED_OK',
          ),
        );
        this.closeModal();
      },
      error: (err: unknown) => {
        if (!current()) return;
        this.saving.set(false);
        const reason =
          this.extractErrorMessage(err) || this.refusalText(err, 'PRESCRIPTIONS.TOAST.SAVE_FAILED');
        this.formError.set(reason);
        this.toast.error(reason);
      },
    });
  }

  /** QA D660: what the Save button waits for on a signed prescription. */
  signedWithdrawalIncomplete(): boolean {
    if (this.editingClarification()) {
      return isWithdrawnStatus(this.form.status) && !this.form.withdrawalReason?.trim();
    }
    return (
      this.editingSigned() &&
      (!isWithdrawnStatus(this.form.status) || !this.form.withdrawalReason?.trim())
    );
  }

  closeModal(): void {
    this.formSession++;
    this.saving.set(false);
    this.resetWordingAnswer();
    this.showModal.set(false);
    this.createdWithAdvisories.set(false);
    this.formError.set('');
    this.resetCdsState();
    this.resetCatalogPick();
  }

  /** Drop the old form's pick, visible options and pending searches. */
  private resetCatalogPick(): void {
    this.pickedCatalogItem.set(null);
    this.productForm.set(null);
    this.productRoute.set(null);
    this.catalogOptions.set([]);
    this.catalogSearch$.next('');
  }

  /**
   * QA D660: the server's refusal of a save, shown inside the open modal in
   * the caller's language (a 403 used to replace the page with /error/403
   * and lose the form; a 400 showed only in a toast).
   */
  private blockedSaveToast?: number;

  protected readonly formError = signal('');

  /**
   * QA round 30 / QA D1378 (round 32): the minimum interval is asked of an
   * order the prescriber TICKS as needed, never guessed from the frequency
   * text (round 32 found ~45 wordings a word list missed). A conditional
   * frequency written without the tick is refused by the server on
   * `asNeeded` (its safety net), and the shared interceptor marks the box.
   */
  prnIntervalShown(): boolean {
    return !!this.form.asNeeded;
  }

  /** QA D1378: unticking "as needed" drops the interval (the server refuses one on an order not ticked). */
  onAsNeededChange(checked: boolean): void {
    this.form.asNeeded = checked;
    if (!checked) {
      this.form.prnMinIntervalHours = null;
    }
    // QA D1419: the tick answers the question too.
    this.form.frequencyConfirmed = false;
    this.resetWordingAnswer();
    // QA D1406: the tick answers the refusal; its banner does not outlive the answer.
    this.formError.set('');
  }

  /** QA D1406: so does a new frequency. */
  onFrequencyChange(value: string): void {
    this.form.frequency = value;
    this.formError.set('');
    // QA D1419: a new wording is a new question; the old answer does not carry over.
    this.form.frequencyConfirmed = false;
    this.frequencyConfirmAsked.set(false);
    this.wordingRefused.set(false);
  }

  /** QA D1472: the schedules the form offers: each reads as a schedule in every language, and never asks. */
  protected readonly frequencyChoices = FREQUENCY_CHOICES;

  /** QA D1419: the server asked about this wording: the prescriber may confirm it, here. */
  readonly frequencyConfirmAsked = signal(false);

  /** QA D1440: the server's own sentence stands at the marked field, so the hint gives way to it. */
  private readonly wordingRefused = signal(false);

  private resetWordingAnswer(): void {
    this.frequencyConfirmAsked.set(false);
    this.wordingRefused.set(false);
  }

  /**
   * QA D1419 / D1440: a refusal of the wording or of the as-needed part. The
   * shared interceptor marks its field with the server's sentence (the checkbox
   * appears first, this tick); a banner, a toast and the hint would only say the
   * same sentence three more times, the toast over the Create button.
   *
   * @return whether the field says it all
   */
  private answerWordingRefusal(err: unknown): boolean {
    const fields = [...serverFieldErrors(err).keys()];
    // Asked whatever else the refusal names: the box must be there for the interceptor to mark.
    this.frequencyConfirmAsked.set(fields.includes('frequencyConfirmed'));
    if (fields.length === 0 || !fields.every((f) => RX_WORDING_FIELDS.has(f))) return false;
    this.wordingRefused.set(true);
    return true;
  }

  /**
   * QA D1391 / D1395: what the server will answer about this wording, under the
   * field, before the round trip (the mirror of its one rule). A hint: the
   * server decides. Not for a ticked order, and not for a frequency an edit
   * leaves as it was.
   */
  frequencyHintKey(): string | null {
    if (this.form.asNeeded || this.frequencyBeforeEdit === this.form.frequency) return null;
    if (this.wordingRefused()) return null;
    const verdict = unTickedFrequencyVerdict(this.form.frequency);
    if (verdict === 'FIXED') return null;
    return verdict === 'CONDITIONAL'
      ? 'PRESCRIPTIONS.FREQUENCY_READS_AS_NEEDED'
      : 'PRESCRIPTIONS.FREQUENCY_UNREADABLE';
  }

  /** The frequency the order being edited already carries (no hint about it). */
  private frequencyBeforeEdit: string | null | undefined = undefined;

  /** QA D1491: what the order carries; an older order written with none stays editable as it is. */
  private frequencyStored = '';

  /** QA D1491: a new order states its frequency, and an edit does not empty one (the server refuses both). */
  private frequencyMissing(): boolean {
    if (this.editingSigned() || frequencyWritten(this.form.frequency)) return false;
    return !this.editing() || frequencyWritten(this.frequencyStored);
  }

  /** QA round 30: a whole number of hours from 1 to the maximum. */
  private prnIntervalValid(): boolean {
    const hours = Number(this.form.prnMinIntervalHours);
    return Number.isInteger(hours) && hours >= 1 && hours <= PRN_MAX_INTERVAL_HOURS;
  }

  submitForm(): void {
    // QA D1345: a created order is never posted again from the same dialog.
    if (this.saving() || this.createdWithAdvisories()) return;
    this.formError.set('');
    if (this.isWithdrawing() && this.withdrawalSource) {
      this.saveWithdrawal();
      return;
    }
    if (this.frequencyMissing()) {
      const message = this.translate.instant('PRESCRIPTIONS.FREQUENCY_REQUIRED');
      refuseFields(this.host.nativeElement, RX_FREQUENCY_IDS, RX_FREQUENCY_IDS, message);
      this.formError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], RX_FREQUENCY_IDS, '');
    // QA R101-02: a product whose form names its routes (an injectable: IV, IM
    // or SC) is not saved with no route chosen.
    if (!this.editingSigned() && this.routeChoiceMissing()) {
      const message = this.translate.instant('PRESCRIPTIONS.ROUTE_REQUIRED_FOR_FORM');
      refuseFields(this.host.nativeElement, RX_ROUTE_IDS, RX_ROUTE_IDS, message);
      this.formError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], RX_ROUTE_IDS, '');
    // QA D706: a new prescription states the quantity to hand over; the
    // pharmacy caps the dispense at it (the server refuses it too).
    const qty = this.form.quantity;
    if (!this.editing() && (qty == null || !(Number(qty) > 0))) {
      // QA D1306 (round 28): the quantity is marked, not only the banner.
      const message = this.translate.instant('PRESCRIPTIONS.PRESCRIBED_QUANTITY_REQUIRED');
      refuseFields(this.host.nativeElement, RX_QUANTITY_IDS, RX_QUANTITY_IDS, message);
      this.formError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], RX_QUANTITY_IDS, '');
    // QA round 30: an as-needed order states its minimum interval (a signed
    // order only accepts its withdrawal, so it is not asked there).
    if (!this.editingSigned() && this.prnIntervalShown() && !this.prnIntervalValid()) {
      const message = this.translate.instant('PRESCRIPTIONS.PRN_MIN_INTERVAL_REQUIRED');
      refuseFields(this.host.nativeElement, RX_PRN_INTERVAL_IDS, RX_PRN_INTERVAL_IDS, message);
      this.formError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], RX_PRN_INTERVAL_IDS, '');
    // QA D2926 (r66): the written refills are a whole number from 0 to the maximum (a signed or
    // issued order echoes the number it carries, which the server leaves as it is).
    const refills = this.writtenRefills();
    if (!this.refillsLocked() && refills === null) {
      const message = this.translate.instant('PRESCRIPTIONS.REFILLS_ALLOWED_INVALID', {
        max: MAX_WRITTEN_REFILLS,
      });
      refuseFields(this.host.nativeElement, RX_REFILLS_IDS, RX_REFILLS_IDS, message);
      this.formError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], RX_REFILLS_IDS, '');
    // QA R108-03: « 3 » alone says nothing of days or weeks; the server refuses it too.
    if (this.durationInvalid()) {
      const message = this.translate.instant('PRESCRIPTIONS.DURATION_UNIT_REQUIRED');
      refuseFields(this.host.nativeElement, RX_DURATION_IDS, RX_DURATION_IDS, message);
      this.formError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], RX_DURATION_IDS, '');
    this.saving.set(true);
    const body: PrescriptionRequest = {
      ...this.form,
      duration: this.writtenDuration(),
      refillsAllowed: this.editingSigned() || this.editingIssued() ? undefined : (refills ?? 0),
      asNeeded: !!this.form.asNeeded,
      prnMinIntervalHours: this.prnIntervalShown() ? this.form.prnMinIntervalHours : null,
      frequencyConfirmed:
        !this.form.asNeeded && this.frequencyConfirmAsked() && !!this.form.frequencyConfirmed,
    };
    const op = this.editing()
      ? this.prescriptionService.update(this.editingId()!, body)
      : this.prescriptionService.create(body);
    const session = this.formSession;
    const scope = this.signingScopeVersion;
    const current = () => session === this.formSession && scope === this.signingScopeVersion;
    op.subscribe({
      next: (saved) => {
        if (scope !== this.signingScopeVersion) return;
        this.load();
        if (session !== this.formSession) return;
        const advisories = saved?.cdsAdvisories ?? [];
        this.cdsAdvisories.set(advisories);
        if (this.cdsCriticalBlocked() && this.blockedSaveToast != null) {
          this.toast.dismiss(this.blockedSaveToast);
        }
        this.blockedSaveToast = undefined;
        this.cdsCriticalBlocked.set(false);
        this.clearStrengthConflictAnswer();
        this.toast.success(
          this.translate.instant(
            this.editing() ? 'PRESCRIPTIONS.TOAST.UPDATED' : 'PRESCRIPTIONS.TOAST.CREATED',
          ),
        );
        this.saving.set(false);
        // Only auto-close when there is nothing for the clinician to
        // see; otherwise the closeModal() reset would erase the
        // warning/info cards we just attached.
        if (advisories.length === 0) {
          this.closeModal();
        } else if (!this.editing()) {
          // QA D1345: the order exists now. The dialog stays to show the
          // cards, locked, with Close as its only button: a second press of
          // Create posted a duplicate order. QA R117-D-02: focus goes to the
          // cards (appRevealOnShow), not past them to Close.
          this.createdWithAdvisories.set(true);
        }
      },
      error: (err) => {
        if (!current()) return;
        const cards = this.extractCdsCards(err);
        if (cards.length === 0 && this.answerWordingRefusal(err)) {
          this.saving.set(false);
          return;
        }
        if (cards.length > 0) {
          // Stay in the modal — backend has signalled a critical
          // block. Render the structured cards verbatim and expose
          // the forceOverride checkbox for re-submission.
          this.cdsAdvisories.set(cards);
          this.cdsCriticalBlocked.set(true);
          // Checked again and refused: whatever was answered or being chosen is behind us.
          this.choosingOtherItem.set(null);
          this.strengthAnswerPending.set(false);
          const message =
            this.extractErrorMessage(err) ||
            this.translate.instant('PRESCRIPTIONS.TOAST.SAVE_FAILED');
          this.toast.error(message);
          this.blockedSaveToast = this.toast
            .toasts?.()
            .find((t) => t.type === 'error' && t.message === message)?.id;
        } else {
          // The server's reason (e.g. "the prescriber must be you", QA D176)
          // in the caller's language; a 403 says "not allowed", anything else
          // the generic text, only as a fallback.
          let reason =
            this.extractErrorMessage(err) ||
            this.refusalText(err, 'PRESCRIPTIONS.TOAST.SAVE_FAILED');
          // Review of #1819: the edited name no longer agrees with the item picked before the
          // edit. The server refused the save and said why; the prescriber is told here that the
          // pick is off the order, so the next save is the name as it is now written, or an item
          // picked again. Never dropped without this.
          if (this.pickRefused(err)) {
            this.form.pickedCatalogItemId = null;
            // Said to the server on the next save: on an edit it would otherwise take the stored
            // order's item for the pick again, and refuse the same save for ever.
            this.form.catalogPickGivenUp = true;
            reason = `${reason} ${this.translate.instant('PRESCRIPTIONS.PICK_NO_LONGER_ON_ORDER')}`;
          }
          this.formError.set(reason);
          this.toast.error(reason);
        }
        this.saving.set(false);
      },
    });
  }

  /** Whether the server refused the save on the item picked before the name was edited. */
  private pickRefused(err: unknown): boolean {
    const fields = (err as { error?: { fieldErrors?: Record<string, unknown> } } | null)?.error
      ?.fieldErrors;
    return !!fields && typeof fields === 'object' && 'pickedCatalogItemId' in fields;
  }

  /** Cleared when the modal closes so a stale advisory does not leak between rxes. */
  resetCdsState(): void {
    this.cdsAdvisories.set([]);
    this.cdsCriticalBlocked.set(false);
    this.form.forceOverride = undefined;
    this.form.overrideReason = undefined;
    this.clearStrengthConflictAnswer();
  }

  /** Allow the clinician to dismiss non-blocking advisories without re-submitting. */
  dismissAdvisories(): void {
    this.resetCdsState();
    this.closeModal();
  }

  /**
   * The backend's own sentence for a refusal, or '' when there is none worth
   * showing. Never HttpErrorResponse.message ("Http failure response for
   * ...: 403 Forbidden" — English, technical; D53/D54), and never the opaque
   * "Access denied" default (now localized, so recognised by its ACCESS_DENIED
   * code), which the caller replaces with translated text.
   */
  private extractErrorMessage(err: unknown): string {
    if (err && typeof err === 'object') {
      const e = err as { error?: { message?: unknown; code?: unknown } | null };
      if (e.error?.code === 'ACCESS_DENIED') {
        return '';
      }
      const msg = e.error && typeof e.error.message === 'string' ? e.error.message.trim() : '';
      return msg === 'Access denied' ? '' : msg;
    }
    return '';
  }

  /** Translated fallback for a refused action: a 403 says "not allowed", anything else "failed". */
  private refusalText(err: unknown, failedKey: string): string {
    const status = (err as { status?: number } | null)?.status;
    return this.translate.instant(
      status === 403 ? 'PRESCRIPTIONS.TOAST.ACTION_FORBIDDEN' : failedKey,
    );
  }

  /**
   * Pulls the structured `cdsAdvisories` array off the error response
   * body. The backend `CdsCriticalBlockException` handler returns
   * `{ message, cdsAdvisories: CdsCard[], ... }` with status 400.
   */
  private extractCdsCards(err: unknown): CdsCard[] {
    if (!err || typeof err !== 'object') return [];
    const body = (err as { error?: { cdsAdvisories?: CdsCard[] } }).error;
    return body?.cdsAdvisories ?? [];
  }

  confirmDelete(p: PrescriptionResponse): void {
    if (!this.canHardDelete(p)) return;
    this.deletingRx.set(p);
    this.showDeleteConfirm.set(true);
  }
  cancelDelete(): void {
    this.showDeleteConfirm.set(false);
    this.deletingRx.set(null);
  }
  executeDelete(): void {
    const target = this.deletingRx();
    if (!target || !this.canHardDelete(target)) return;
    this.deleting.set(true);
    this.prescriptionService.delete(target.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PRESCRIPTIONS.TOAST.DELETED'));
        this.cancelDelete();
        this.deleting.set(false);
        this.load();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PRESCRIPTIONS.TOAST.DELETE_FAILED'),
        );
        this.deleting.set(false);
      },
    });
  }

  /**
   * Only a prescription still awaiting a signature can be signed, and only its
   * own prescriber may do it. The backend is the real check — it compares the
   * caller against the prescribing clinician, which no template expression can
   * — so this is presentation only: it hides a button that would 403.
   */
  canSign(p: PrescriptionResponse): boolean {
    // QA D934: a nurse's or midwife's draft is signed by a doctor of the hospital.
    if (!this.canSignRole() || (this.isOtherPrescriber(p) && !p.awaitingPhysicianSignature)) {
      return false;
    }
    return p.status === 'DRAFT' || p.status === 'PENDING_SIGNATURE';
  }

  /**
   * SMS dispatch hands a prescription to an outside pharmacy and moves it to
   * SENT_TO_PARTNER; the backend refuses any other state (400), so the button
   * is only offered where the call can succeed. The list mirrors the backend's
   * DISPATCHABLE_STATUSES exactly: a refusal, a back order, and a pharmacy that
   * has gone quiet on an offer must all leave the clinician free to send the
   * prescription somewhere else. Re-sending supersedes the previous offer.
   * TRANSMISSION_FAILED is the retry: the last SMS never reached a pharmacy.
   */
  canDispatchSms(p: PrescriptionResponse): boolean {
    if (p.smsSensitive || !this.capabilities.canWrite('clinicalWrite')) return false;
    return (
      p.status === 'SIGNED' ||
      p.status === 'TRANSMITTED' ||
      p.status === 'PARTNER_REJECTED' ||
      p.status === 'PENDING_STOCK' ||
      p.status === 'SENT_TO_PARTNER' ||
      p.status === 'TRANSMISSION_FAILED'
    );
  }

  /**
   * A co-sign is offered while the prescription is still signable and the
   * declared requirement is unmet. Whether the CALLER may co-sign (a second
   * prescriber, not the prescription's own) is the backend's check — the row
   * doesn't carry enough to decide it here, so the refusal surfaces verbatim.
   */
  canCosign(p: PrescriptionResponse): boolean {
    if (!this.canCosignRole()) return false;
    if (this.wroteIt(p)) return false;
    return (
      !!p.requiresCosign &&
      !p.cosignedAt &&
      (p.status === 'DRAFT' || p.status === 'PENDING_SIGNATURE')
    );
  }

  cosignPrescription(p: PrescriptionResponse): void {
    if (this.signingId()) return;
    this.actionError.set('');
    const scope = this.signingScopeVersion;
    const current = () => scope === this.signingScopeVersion && this.signingId() === p.id;
    this.signingId.set(p.id);
    this.prescriptionService.cosign(p.id).subscribe({
      next: () => {
        if (!current()) return;
        this.toast.success(this.translate.instant('PRESCRIPTIONS.TOAST.COSIGNED'));
        this.signingId.set(null);
        this.load();
      },
      error: (err: unknown) => {
        if (!current()) return;
        const msg = this.extractErrorMessage(err);
        const text = msg || this.refusalText(err, 'PRESCRIPTIONS.TOAST.COSIGN_FAILED');
        this.actionError.set(text);
        this.toast.error(text);
        this.signingId.set(null);
      },
    });
  }

  /* ── Pharmacist verification (Tier 2 item 33) ───────────────────────── */

  /**
   * Roles the backend's `/pharmacist-verify` endpoint admits. Kept as one
   * named list rather than pasted at each call site: the recurring defect in
   * this codebase is copies of a role list drifting apart (#523).
   */
  private static readonly VERIFIER_ROLES = [
    'ROLE_PHARMACIST',
    'ROLE_PHARMACY_VERIFIER',
    'ROLE_SUPER_ADMIN',
  ];

  /**
   * Offered when the prescription is in scope for the gate, nobody has
   * verified the version currently on the row, and it has reached a state
   * worth verifying — a draft is still freely rewritable, and the edit would
   * clear the verification the moment it happened.
   *
   * <p>Whether the CALLER may verify is still the backend's call: it refuses
   * the prescribing clinician even when they hold a pharmacist role, and the
   * row does not carry the prescriber's user id to decide that here. The role
   * check below only hides a button that would certainly 403; the
   * self-verification refusal surfaces verbatim.
   */
  canPharmacistVerify(p: PrescriptionResponse): boolean {
    return (
      this.capabilities.canWrite('clinicalWrite') &&
      !!p.requiresPharmacistVerification &&
      !p.pharmacistVerifiedAt &&
      (p.status === 'SIGNED' || p.status === 'TRANSMITTED') &&
      this.roleContext.hasAnyActiveRole(PrescriptionsComponent.VERIFIER_ROLES)
    );
  }

  /* ── Paediatric dose review (round 19, QA D1096) ───────────────────── */

  /** Pharmacists (the verify roles) and physicians may record the review. */
  private static readonly DOSE_REVIEWER_ROLES = [
    ...PrescriptionsComponent.VERIFIER_ROLES,
    'ROLE_DOCTOR',
  ];

  /** The order waits for its paediatric dose review: the row says so to everyone. */
  awaitsDoseReview(p: PrescriptionResponse): boolean {
    return (
      !!p.pediatricDoseReviewRequired && !p.pediatricDoseReviewedAt && !isWithdrawnStatus(p.status)
    );
  }

  /**
   * Offered to a pharmacist or a physician on an order awaiting its review,
   * never to its own prescriber (the server refuses that too, with a reason).
   */
  canRecordDoseReview(p: PrescriptionResponse): boolean {
    if (!this.capabilities.canWrite('clinicalWrite')) return false;
    if (!this.awaitsDoseReview(p)) return false;
    if (this.wroteIt(p)) return false;
    // CR-01: the signer of an urgent exception is not its second pair of eyes.
    if (p.pediatricDoseUrgentExceptionAt && this.signedIt(p)) return false;
    return this.roleContext.hasAnyActiveRole(PrescriptionsComponent.DOSE_REVIEWER_ROLES);
  }

  /**
   * QA r126 A-02: the reviewer's patient band. A pharmacist or a physician reads the chart's safety header; the
   * pharmacy verifier is refused that read and gets the order's strip (age, sex, weight, allergies), as on the
   * dispense form.
   */
  reviewReadsChart(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_PHARMACIST',
      'ROLE_DOCTOR',
      'ROLE_SUPER_ADMIN',
    ]);
  }

  openDoseReview(p: PrescriptionResponse): void {
    this.doseReviewTarget.set(p);
    this.doseReviewReason = '';
    this.doseReviewError.set('');
  }

  closeDoseReview(): void {
    this.doseReviewTarget.set(null);
    this.doseReviewReason = '';
    this.doseReviewError.set('');
  }

  /**
   * The submit button stays enabled: a missing reason is said in the dialog
   * (QA D1089 class - a disabled button never shows its message), and every
   * server refusal (own order, not a pharmacist or physician) is shown there.
   */
  submitDoseReview(): void {
    const target = this.doseReviewTarget();
    if (!target || this.doseReviewSaving()) return;
    if (!this.doseReviewReason.trim()) {
      // QA D1143: said once, under the reason box (the dialog-level alert is
      // kept for the server's refusals), not twice.
      this.doseReviewError.set('');
      refuseFields(
        this.host.nativeElement,
        [DOSE_REVIEW_REASON_ID],
        [DOSE_REVIEW_REASON_ID],
        this.translate.instant('PRESCRIPTIONS.DOSE_REVIEW.REASON_REQUIRED'),
      );
      return;
    }
    refuseFields(this.host.nativeElement, [], [DOSE_REVIEW_REASON_ID], '');
    this.doseReviewSaving.set(true);
    this.prescriptionService.recordPediatricDoseReview(target.id, this.doseReviewReason).subscribe({
      next: () => {
        this.doseReviewSaving.set(false);
        this.toast.success(this.translate.instant('PRESCRIPTIONS.DOSE_REVIEW.RECORDED'));
        this.closeDoseReview();
        this.load();
      },
      error: (err: unknown) => {
        this.doseReviewSaving.set(false);
        this.doseReviewError.set(
          this.extractErrorMessage(err) ||
            this.refusalText(err, 'PRESCRIPTIONS.DOSE_REVIEW.FAILED'),
        );
      },
    });
  }

  openVerifyModal(p: PrescriptionResponse): void {
    this.verifyTarget.set(p);
    this.verifyNote = '';
    this.showVerifyModal.set(true);
  }

  closeVerifyModal(): void {
    this.showVerifyModal.set(false);
    this.verifyTarget.set(null);
    this.verifyNote = '';
  }

  /**
   * QA D1555 / Policy 4: the patient's current allergies stop the drug (an allergy recorded after the
   * order was signed included). The server held the action for an authorized prescriber's review: its
   * card and who was notified. The pharmacist's own reason never releases it.
   */
  readonly allergyHold = signal<AllergyHold | null>(null);

  /**
   * Policy 4 (pending clinical approval): the order whose allergy conflict the prescriber reviews,
   * or null. Offered on a signed order of this hospital to the roles POST /allergy-review admits; the
   * server decides who may review (a prescriber of the order's hospital) and whether a conflict exists.
   */
  readonly allergyReviewFor = signal<string | null>(null);

  private readonly canReviewAllergyRole = computed(() =>
    this.roleContext.hasAnyActiveRole(actionRoles('prescriptionAllergyReview')),
  );

  /**
   * QA D2264 (r63): the review was offered on every issued order, so a dose
   * exception (`allergyOverride` false, no allergy at all) showed « Revoir le
   * conflit allergique » and a button that only closed the drawer. Offered
   * now when the order passed an allergy alert, or when the server reports a
   * conflict it meets now (an allergy recorded after signing).
   */
  canReviewAllergy(p: PrescriptionResponse): boolean {
    return (
      this.canReviewAllergyRole() &&
      !this.isForeign(p) &&
      isIssuedStatus(p.status) &&
      (p.allergyOverride === true || this.allergyConflictFound()[p.id] === true)
    );
  }

  /** QA D2264: prescription id → the server found an allergy conflict on it now. */
  readonly allergyConflictFound = signal<Record<string, boolean>>({});

  private checkAllergyConflict(p: PrescriptionResponse): void {
    if (
      !this.canReviewAllergyRole() ||
      this.isForeign(p) ||
      !isIssuedStatus(p.status) ||
      p.allergyOverride === true ||
      p.id in this.allergyConflictFound()
    ) {
      return;
    }
    this.prescriptionService.getAllergyConflict(p.id).subscribe({
      next: (c) =>
        this.allergyConflictFound.update((found) => ({ ...found, [p.id]: c?.conflict === true })),
      error: () => {
        /* no button: the order holds no conflict we can show */
      },
    });
  }

  onAllergyReviewed(): void {
    this.allergyReviewFor.set(null);
    this.toast.success(this.translate.instant('ALLERGY_REVIEW.RECORDED'));
    this.load();
  }

  submitPharmacistVerify(): void {
    const target = this.verifyTarget();
    if (!target || this.verifying()) return;
    this.verifying.set(true);
    this.prescriptionService.pharmacistVerify(target.id, this.verifyNote).subscribe({
      next: () => {
        this.verifying.set(false);
        this.toast.success(this.translate.instant('PRESCRIPTIONS.TOAST.PHARMACIST_VERIFIED'));
        this.closeVerifyModal();
        this.load();
      },
      error: (err: unknown) => {
        // The refusals are all things the pharmacist must read: already
        // verified, not yours to verify, wrong status. Collapsing them into
        // one string would leave them with no idea what to do next — the
        // same reason signPrescription surfaces its message verbatim.
        this.verifying.set(false);
        const allergy = allergyHoldRefusal(err);
        if (allergy) {
          this.allergyHold.set(allergy);
          return;
        }
        const msg = this.extractErrorMessage(err);
        this.toast.error(
          msg || this.refusalText(err, 'PRESCRIPTIONS.TOAST.PHARMACIST_VERIFY_FAILED'),
        );
      },
    });
  }

  /**
   * Round 18: the order a controlled-drug signature is being re-authenticated
   * for, and what the prescriber types: their TOTP code when an authenticator
   * is enrolled, else their password. Cleared after every attempt that ends
   * the dialog, so nothing is kept between signatures.
   */
  readonly signReauthTarget = signal<PrescriptionResponse | null>(null);
  readonly signReauthUsesCode = signal(false);
  readonly signReauthError = signal('');
  signReauthSecret = '';
  /** Round 18: the sign dialog asks for the re-authentication (a controlled drug, or a step-up refusal). */
  readonly signNeedsSecret = signal(false);
  /**
   * QA D1183 (round 23, portal half): the critical allergy cards the server
   * answered the signature with (a documented allergy covers the drug, or
   * "Vérification des allergies impossible" for a drug name it cannot place
   * while the patient has a drug-class allergy). Signing then needs the
   * prescriber's reason, sent as `allergyOverrideReason`; without this the
   * order could never be signed.
   */
  readonly signAllergyCards = signal<CdsCard[]>([]);
  /** The same dialog, for a card that is not an allergy alone: it must not be called one. */
  readonly signAlertIsCritical = computed(() =>
    this.signAllergyCards().some((c) => !!c.reasonAtSignature),
  );
  /** CR-02: the dialog is for an explicit prescribing exception, which a reason answers with its token. */
  readonly signAlertIsException = computed(() =>
    this.signAllergyCards().some(
      (c) => !!c.exceptionKey && !isAllergyAcknowledgementKey(c.exceptionKey),
    ),
  );
  /** A child's dose above the limit: the prescriber decides alone, and may mark it urgent so the review follows. */
  readonly signAlertIsAboveLimit = computed(() =>
    this.signAllergyCards().some(
      (c) =>
        c.indicator === 'critical' &&
        !!c.exceptionKey &&
        !isAllergyAcknowledgementKey(c.exceptionKey),
    ),
  );
  signAllergyReason = '';
  /** CR-01: this attempt is the prescriber's urgent exception to the second-person dose review. */
  readonly signUrgent = signal(false);

  /** CR-01: offered where the review is what holds the signature; the server says whether it may be used. */
  canSignUrgently(p: PrescriptionResponse): boolean {
    return this.canSign(p) && !!p.pediatricDoseReviewRequired && !p.pediatricDoseReviewedAt;
  }

  signUrgently(p: PrescriptionResponse): void {
    if (this.signingId()) return;
    this.signUrgent.set(true);
    this.doSign(p, { urgentDoseException: true });
  }

  signPrescription(p: PrescriptionResponse): void {
    if (this.signingId()) return;
    if (p.controlledSubstance) {
      this.openSignReauth(p);
      return;
    }
    if (p.routeFormMismatch) {
      this.openSignRouteNotice(p);
      return;
    }
    this.doSign(p);
  }

  /**
   * QA R101-02: an order whose route does not fit the product's form is signed
   * from the dialog, which shows the route and the warning first; no secret is
   * asked for it.
   */
  private openSignRouteNotice(p: PrescriptionResponse): void {
    this.actionError.set('');
    this.signReauthSecret = '';
    this.signReauthError.set('');
    this.signNeedsSecret.set(false);
    this.signReauthTarget.set(p);
  }

  openSignReauth(p: PrescriptionResponse): void {
    this.actionError.set('');
    this.signReauthSecret = '';
    this.signReauthError.set('');
    this.signReauthUsesCode.set(false);
    this.signNeedsSecret.set(true);
    this.signReauthTarget.set(p);
    this.mfa.getStatus().subscribe({
      next: (status) => this.signReauthUsesCode.set(!!status?.mfaEnabled),
      error: () => this.signReauthUsesCode.set(false),
    });
  }

  /** QA D1183: the sign dialog with the allergy cards and the reason (and the secret again for a controlled drug). */
  private openSignAllergy(p: PrescriptionResponse, cards: CdsCard[]): void {
    const needsSecret = this.signNeedsSecret() || !!p.controlledSubstance;
    if (needsSecret && !this.signReauthTarget()) {
      this.openSignReauth(p);
    }
    this.signReauthSecret = '';
    this.signReauthError.set('');
    this.signAllergyReason = '';
    this.signAllergyCards.set(cards);
    this.signNeedsSecret.set(needsSecret);
    this.signReauthTarget.set(p);
  }

  closeSignReauth(): void {
    this.signReauthSecret = '';
    this.signReauthError.set('');
    this.signAllergyReason = '';
    this.signAllergyCards.set([]);
    this.signNeedsSecret.set(false);
    this.signReauthTarget.set(null);
    this.signUrgent.set(false);
  }

  /** What the sign dialog still lacks before it can send. */
  signDialogIncomplete(): boolean {
    return (
      (this.signNeedsSecret() && !this.signReauthSecret.trim()) ||
      (this.signAllergyCards().length > 0 && !this.signAllergyReason.trim())
    );
  }

  submitSignReauth(): void {
    const target = this.signReauthTarget();
    if (!target || this.signDialogIncomplete() || this.signingId()) return;
    const body: SignPrescriptionBody = {};
    if (this.signUrgent()) body.urgentDoseException = true;
    if (this.signNeedsSecret()) {
      const secret = this.signReauthSecret;
      if (this.signReauthUsesCode()) body.mfaCode = secret.trim();
      else body.password = secret;
    }
    if (this.signAllergyCards().length > 0) {
      body.allergyOverrideReason = this.signAllergyReason.trim();
      const token = this.signAllergyCards().find((c) => !!c.exceptionKey)?.exceptionKey;
      if (token) body.doseExceptionToken = token;
    }
    this.doSign(target, body);
  }

  private doSign(p: PrescriptionResponse, body?: SignPrescriptionBody): void {
    this.actionError.set('');
    this.signedDoseReview.set(null);
    const scopeVersion = this.signingScopeVersion;
    this.signingId.set(p.id);
    const signed$ = body
      ? this.prescriptionService.sign(p.id, body)
      : this.prescriptionService.sign(p.id);
    signed$.subscribe({
      next: (signed) => {
        if (scopeVersion !== this.signingScopeVersion || this.signingId() !== p.id) return;
        this.toast.success(this.translate.instant('PRESCRIPTIONS.TOAST.SIGNED'));
        this.closeSignReauth();
        // QA D793: the signature repeats the non-blocking advisories (a
        // beta-lactam cross-reactivity), already in the reader's language.
        const reviewedCards = signed?.pediatricDoseReviewedAt
          ? (signed.cdsAdvisories ?? []).filter(
              (card) =>
                card.reviewRequired === true &&
                card.indicator === 'warning' &&
                !card.hardStop &&
                !card.reasonAtSignature,
            )
          : [];
        if (signed?.pediatricDoseReviewedAt) {
          this.signedDoseReview.set({
            patientName: signed.patientFullName?.trim() || null,
            medicationName:
              signed.medicationDisplayName?.trim() || signed.medicationName?.trim() || null,
            reviewedAt: signed.pediatricDoseReviewedAt,
            reviewedBy: signed.pediatricDoseReviewedByName ?? null,
            reason: signed.pediatricDoseReviewReason ?? null,
            cards: reviewedCards,
          });
        }
        for (const card of signed?.cdsAdvisories ?? []) {
          if (card.indicator !== 'info' && !reviewedCards.includes(card)) {
            this.toast.warning(card.summary);
          }
        }
        this.signingId.set(null);
        this.load();
      },
      error: (err: unknown) => {
        if (scopeVersion !== this.signingScopeVersion || this.signingId() !== p.id) return;
        // The backend refuses for reasons the user needs to see verbatim — not
        // your prescription, controlled substance missing two-factor, co-sign
        // outstanding. Collapsing those into one generic string would leave a
        // prescriber with no idea what to do next.
        const msg = this.extractErrorMessage(err);
        this.signingId.set(null);
        // QA D1183 (round 23): the allergy stop at the signature answers with
        // its critical cards; the dialog shows them and asks for the reason.
        const cards = this.extractCdsCards(err);
        if (cards.length > 0 && !body?.allergyOverrideReason) {
          this.openSignAllergy(p, cards);
          return;
        }
        // CR-02: the order or its findings changed under the exception: the current cards, the
        // reason asked again, and the server's sentence saying why.
        if (cards.some((c) => !!c.exceptionKey)) {
          this.openSignAllergy(p, cards);
          this.signReauthError.set(msg);
          return;
        }
        // Round 18: a refused re-authentication (missing, wrong, locked) is
        // shown in the sign dialog, which opens if the list did not know the
        // drug was controlled; the secret typed is cleared either way.
        if (err instanceof HttpErrorResponse && isStepUpRefusal(err)) {
          this.signReauthSecret = '';
          if (!this.signReauthTarget()) {
            this.openSignReauth(p);
          }
          this.signNeedsSecret.set(true);
          this.signReauthError.set(
            msg || this.translate.instant('PRESCRIPTIONS.SIGN_REAUTH.FAILED'),
          );
          return;
        }
        const text = msg || this.refusalText(err, 'PRESCRIPTIONS.TOAST.SIGN_FAILED');
        this.closeSignReauth();
        this.actionError.set(text);
        this.toast.error(text);
        // QA D1142: a business refusal (400) can leave state behind on the
        // order — one saved before the paediatric dose-review gate is now
        // flagged as awaiting its review — so that row is read again and the
        // reviewer's "Record the dose review" action appears on it.
        if (err instanceof HttpErrorResponse && err.status === 400) {
          this.refreshRow(p.id);
        }
      },
    });
  }

  /**
   * Re-fetch under the new cross-tenant scope when the chip emits.
   *
   * <p>The prescriber list comes too. `canReadStaff` is read live precisely so
   * that a scope switch can change the answer, and it only ever ran at
   * `ngOnInit`: someone who opened the page as a pharmacist and switched to
   * their doctor role kept the empty prescriber dropdown they started with,
   * because nothing re-asked.
   */
  onScopeChange(_hospitalId: string | null): void {
    this.dispatchCheck++;
    this.privacyTarget.set(null);
    this.markingSensitive.set(false);
    this.closeDispatchModal();
    this.signingScopeVersion++;
    this.signingId.set(null);
    this.closeSignReauth();
    if (this.withdrawalSource || this.saving()) this.closeModal();
    this.signedDoseReview.set(null);
    this.searchPatient = null;
    this.listPage.set(0);
    // Nor its counts: a counts read that fails after the change shows a dash.
    this.countsRead = false;
    // Never another hospital's rows under the new chip, even while it reads or if it fails.
    clearTimeout(this.searchDelay);
    this.rowsBeforeSearch = null;
    this.prescriptions.set([]);
    this.filtered.set([]);
    this.wholeTabRead = false;
    this.load();
    this.loadPrescribers();
  }

  /** Re-reads one order and puts it back in place (the rest of the page is untouched). */
  private refreshRow(id: string): void {
    // load-failure-ok: a quiet re-read of one row already shown, after a write whose refusal is
    // said; a failed one leaves the list as it was, and the list's own read has the failure state.
    this.prescriptionService
      .getById(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (fresh) => {
          if (!fresh?.id) return;
          this.prescriptions.update((rows) => rows.map((r) => (r.id === fresh.id ? fresh : r)));
          this.applyFilter();
        },
        // The refusal is already shown; a failed re-read changes nothing.
        error: () => undefined,
      });
  }

  /** The list read in flight, so a newer `load` supersedes it (see `load`). */
  private listLoad: Subscription | null = null;
  /** The tab counts read in flight. */
  private countsLoad: Subscription | null = null;

  /**
   * QA D1412: rows on one page of the list. The page read every order of the
   * tenant (17 requests, 11 s to the first row, 3250 table rows, 54000 DOM
   * nodes) so its tabs and its search could be computed here. It now shows one
   * page from the server with the server's total, as the chart review does
   * (QA D1380), and every row stays reachable: QA D1347's every-count-is-whole
   * still holds, because each count IS the server's total for that tab.
   */
  static readonly PAGE_ROWS = 50;
  protected readonly pageRows = PrescriptionsComponent.PAGE_ROWS;
  /** The page of the list on screen. */
  readonly listPage = signal(0);
  /** The server's count of the rows the current tab holds, or the search's matches. */
  readonly listTotal = signal(0);
  /** True while `prescriptions` holds the WHOLE tab, read for the search box. */
  private wholeTabRead = false;
  /** QA D1441: the rows a search hid while it reads, shown again if the read fails. */
  private rowsBeforeSearch: { rows: PrescriptionResponse[]; total: number; page: number } | null =
    null;
  /** That read is in flight: the keystrokes meanwhile are applied when it lands. */
  private wholeTabLoading = false;
  /** The list holds a status this build does not know: "Needs attention" is read whole, and narrowed here. */
  private unmappedStatuses = false;

  /** QA D1314: how long the search box waits for the next keystroke before it asks the server. */
  static readonly SEARCH_DELAY_MS = 250;
  private searchDelay: ReturnType<typeof setTimeout> | undefined;

  /** What only the whole tab can answer: a status with no name to ask for. */
  private needsWholeTab(): boolean {
    return this.unmappedStatuses && this.activeTab() === 'attention';
  }

  /** The statuses of a tab (none: every status). */
  private tabStatuses(tab: PrescriptionTab): string[] {
    if (tab === 'all') return [];
    return Object.keys(TAB_BY_STATUS).filter((status) => TAB_BY_STATUS[status] === tab);
  }

  load(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    this.loadCounts();
    this.loadRows();
  }

  /**
   * QA D1347 / D1412: each count is the server's total for that tab, read with
   * the smallest page: never a count of the rows on hand.
   */
  private loadCounts(): void {
    this.countsLoad?.unsubscribe();
    const ids: PrescriptionTab[] = [
      'all',
      'draft',
      'attention',
      'inPharmacy',
      'dispensed',
      'closed',
    ];
    this.countsLoad = forkJoin(
      ids.map((tab) =>
        this.prescriptionService
          .page({ statuses: this.tabStatuses(tab) }, 0, 1)
          .pipe(map((slice) => slice?.totalElements ?? 0)),
      ),
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (totals) => {
          const count = Object.fromEntries(ids.map((tab, i) => [tab, totals[i]])) as Record<
            PrescriptionTab,
            number
          >;
          // A status this build has never heard of cannot be asked for by name,
          // and it belongs in "Needs attention" (gap G10: never out of the
          // list), so that tab's count is whatever the other tabs leave.
          const rest = count.all - count.draft - count.inPharmacy - count.dispensed - count.closed;
          const unmapped = Math.max(0, rest - count.attention);
          this.tabTotals.set({ ...count, attention: Math.max(rest, count.attention) });
          this.countsRead = true;
          this.countsUnread.set(false);
          const change = unmapped > 0 !== this.unmappedStatuses;
          this.unmappedStatuses = unmapped > 0;
          if (change && this.activeTab() === 'attention') this.loadRows();
        },
        error: () => {
          this.countsUnread.set(!this.countsRead);
          this.toast.error(this.translate.instant('PRESCRIPTIONS.TOAST.LOAD_FAILED'));
        },
      });
  }

  /** The rows on screen: one server page, or the whole tab while the search box is in use. */
  private loadRows(page = this.listPage()): void {
    this.loading.set(true);
    // A reload (a scope switch, a dispatch, a tab) can overtake the read before
    // it. The older read is cancelled: finishing last, it would put the
    // previous hospital's or a stale list back on screen.
    this.listLoad?.unsubscribe();
    this.wholeTabLoading = false;
    const statuses = this.tabStatuses(this.activeTab());
    if (this.needsWholeTab()) {
      // A status this build has no name for cannot be asked for, so the tab is
      // read once and narrowed here. A read that fails is said out loud and
      // leaves the list as it was: never a partial list.
      this.wholeTabLoading = true;
      this.setRowsPatient(null);
      this.listLoad = this.prescriptionService
        .list({ statuses: [] })
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe({
          next: (rows) => {
            this.loading.set(false);
            this.listLoadFailed.set(false);
            this.searchRefused.set(false);
            this.wholeTabLoading = false;
            this.wholeTabRead = true;
            this.prescriptions.set(Array.isArray(rows) ? rows : []);
            this.applyFilter();
          },
          error: () => this.refuseLoad(),
        });
      return;
    }
    // QA D1314: the search box asks the server for one page of matches. It read
    // every row of the tab into the browser (42 to 90 s on 15,800 rows, about
    // 3 GB allocated on the server, per search) and filtered them here.
    // D1573: a list filtered to one patient (the URL's patientId, or a search that names
    // exactly one) is read by patient, so the patient's signed orders from the other
    // hospitals appear too, read-only. The hospital's own list never holds them.
    const term = this.searchTerm.trim();
    if (page === 0 || this.searchPatient?.term !== term) this.searchPatient = null;
    if (this.contextPatientId && !term) {
      this.loadPatientRows(this.contextPatientId, statuses, page);
      return;
    }
    if (this.searchPatient) {
      this.loadPatientRows(this.searchPatient.patientId, statuses, page);
      return;
    }
    this.setRowsPatient(null);
    this.listLoad = this.prescriptionService
      .page({ statuses, search: this.searchTerm }, page, PrescriptionsComponent.PAGE_ROWS)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (slice) => {
          const rows = slice?.content ?? [];
          if (term && page === 0) {
            // One page cannot establish that all matches belong to one patient.
            const named =
              slice.totalElements === rows.length ? this.singlePatientNamedBy(rows, term) : null;
            if (named) {
              this.loadPatientRows(named, statuses, 0);
              return;
            }
            if (rows.length === 0) {
              this.resolvePatientByTerm(term, statuses);
              return;
            }
          }
          // The last row of the last page went (a withdrawal elsewhere): show the page before.
          if (rows.length === 0 && page > 0) {
            this.loadRows(page - 1);
            return;
          }
          this.loading.set(false);
          this.listLoadFailed.set(false);
          this.searchRefused.set(false);
          this.wholeTabRead = false;
          this.rowsBeforeSearch = null;
          // Only now: a move that fails leaves the pager on the rows still shown.
          this.listPage.set(page);
          this.prescriptions.set(rows);
          this.listTotal.set(slice?.totalElements ?? rows.length);
          this.applyFilter();
        },
        error: () => this.refuseLoad(),
      });
  }

  /** D1573: the patient the URL pinned the list to (`?patientId=`), if any. */
  private contextPatientId: string | null = null;
  /** Keep a resolved search on the same patient's cross-hospital list when paging. */
  private searchPatient: { term: string; patientId: string } | null = null;

  /**
   * The one patient every row belongs to AND the term names (a drug or prescriber
   * search that happens to hit one patient's rows must stay a drug search).
   */
  private singlePatientNamedBy(rows: PrescriptionResponse[], term: string): string | null {
    const fold = (v: string | undefined): string =>
      (v ?? '')
        .normalize('NFD')
        .replace(/[\u0300-\u036f]/g, '')
        .toLowerCase();
    const needle = fold(term).trim();
    if (rows.length === 0 || !needle) return null;
    const ids = new Set(rows.map((r) => r.patientId ?? ''));
    if (ids.size !== 1 || ids.has('')) return null;
    return rows.every((r) => fold(r.patientFullName).includes(needle)) ? [...ids][0] : null;
  }

  /**
   * D1573: a search with no match here can still name a patient whose orders were
   * signed elsewhere. Exactly one patient answering the term makes the list theirs.
   */
  private resolvePatientByTerm(term: string, statuses: string[]): void {
    // Of this route's readers, pharmacy verifiers cannot GET /patients. Avoid
    // that request: its 403 is handled by the global interceptor before a catch here.
    const active = this.roleContext.activeRole;
    const roles = expandRoleEquivalents(active ? [active] : this.roleContext.activeRoles);
    if (
      !roles.some((role) =>
        [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_PHARMACIST',
          'ROLE_SUPER_ADMIN',
        ].includes(role),
      )
    ) {
      this.showRows([], 0, 0);
      return;
    }
    this.listLoad = this.patientService
      .list(this.patientSearchHospitalId(), term)
      .pipe(
        // This lookup only enriches a successful, empty prescription search.
        catchError(() => of<PatientResponse[]>([])),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (patients) => {
          if (patients?.length === 1 && patients[0].id) {
            this.loadPatientRows(patients[0].id, statuses, 0);
            return;
          }
          this.showRows([], 0, 0);
        },
        error: () => this.refuseLoad(),
      });
  }

  /**
   * The patient the rows on screen are read for, null for the hospital's list. Every change goes
   * through here. Review of #1729: a search that names another patient is another patient on this
   * page, and going back to the hospital's list (the search cleared, the whole tab read) leaves
   * the patient: that patient's ordonnance, offered or still on its way, is let go either way.
   */
  private setRowsPatient(patientId: string | null): void {
    if (patientId === this.rowsPatientId) return;
    this.rowsPatientId = patientId;
    this.documentContext.subjectChanged();
  }

  /** D1573: every order of one patient across the hospitals the caller may read, one page shown. */
  private loadPatientRows(patientId: string, statuses: string[], page: number): void {
    const term = this.searchTerm.trim();
    if (term) this.searchPatient = { term, patientId };
    this.setRowsPatient(patientId);
    this.listLoad?.unsubscribe();
    this.listLoad = this.prescriptionService
      .list({ patientId, statuses })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (all) => {
          const rows = Array.isArray(all) ? all : [];
          const size = PrescriptionsComponent.PAGE_ROWS;
          const shown = Math.min(page, Math.max(0, Math.ceil(rows.length / size) - 1));
          this.showRows(rows.slice(shown * size, (shown + 1) * size), rows.length, shown);
        },
        error: () => this.refuseLoad(),
      });
  }

  private showRows(rows: PrescriptionResponse[], total: number, page: number): void {
    this.loading.set(false);
    this.listLoadFailed.set(false);
    this.searchRefused.set(false);
    this.wholeTabRead = false;
    this.rowsBeforeSearch = null;
    this.listPage.set(page);
    this.prescriptions.set(rows);
    this.listTotal.set(total);
    this.filtered.set(rows);
  }

  private refuseLoad(): void {
    this.loading.set(false);
    this.listLoadFailed.set(true);
    this.wholeTabLoading = false;
    // QA D1441: a read that fails leaves the list as it was: the rows the search hid come back.
    if (this.rowsBeforeSearch) {
      this.filtered.set(this.rowsBeforeSearch.rows);
      this.listTotal.set(this.rowsBeforeSearch.total);
      this.listPage.set(this.rowsBeforeSearch.page);
      this.rowsBeforeSearch = null;
      this.searchRefused.set(true);
    }
    this.toast.error(this.translate.instant('PRESCRIPTIONS.TOAST.LOAD_FAILED'));
  }

  /**
   * « Réessayer » of the list. After a search that could not be read, the rows on screen are the
   * list from before it, on whatever page it was: the retry asks for the search again, from its
   * first page, and those rows step aside as they did for the search itself.
   */
  retryList(): void {
    if (!this.searchRefused()) {
      this.load();
      return;
    }
    this.capabilities.refresh();
    this.loadCounts();
    if (this.filtered().length > 0) {
      this.rowsBeforeSearch = {
        rows: this.filtered(),
        total: this.listTotal(),
        page: this.listPage(),
      };
    }
    this.filtered.set([]);
    this.loadRows(0);
  }

  setTab(tab: PrescriptionTab): void {
    this.activeTab.set(tab);
    clearTimeout(this.searchDelay);
    this.rowsBeforeSearch = null;
    this.listPage.set(0);
    this.wholeTabRead = false;
    this.wholeTabLoading = false;
    // Never the last tab's rows under this tab's label, even if the read fails.
    this.prescriptions.set([]);
    this.filtered.set([]);
    this.loadRows();
  }

  /** QA D1412: the pager's move: the server reads the page, unless the whole tab is on hand. */
  onListPage(page: number): void {
    if (this.needsWholeTab()) {
      this.listPage.set(page);
      this.applyFilter();
    } else {
      this.loadRows(page);
    }
  }

  /**
   * Which bucket a status belongs to (gap G10). An unmapped or absent status
   * falls into "Needs attention" rather than out of the list altogether — a
   * prescription nobody can see is worse than one filed under the wrong tab,
   * and that is the failure this whole change exists to remove.
   */
  tabForStatus(status: string | null | undefined): PrescriptionStatusTab {
    if (!status) return 'attention';
    return TAB_BY_STATUS[status] ?? 'attention';
  }

  /** QA D1412: the server's count of each tab. */
  private readonly tabTotals = signal<Record<PrescriptionTab, number>>({
    all: 0,
    draft: 0,
    attention: 0,
    inPharmacy: 0,
    dispensed: 0,
    closed: 0,
  });

  /** How many prescriptions the tab holds, before the search box narrows it. */
  countInTab(tab: PrescriptionTab): number | string {
    // A count that was never read is not zero.
    if (this.countsUnread()) return '—';
    return this.tabTotals()[tab];
  }

  /** True while the prescriber, not the pharmacy, is the one holding this up. */
  needsAttention(p: PrescriptionResponse): boolean {
    return this.tabForStatus(p.status) === 'attention';
  }

  /**
   * The translation key that says WHY, or null when nothing is waiting on the
   * prescriber. Never the raw status.
   */
  attentionReasonKey(p: PrescriptionResponse): string | null {
    if (!this.needsAttention(p)) return null;
    const match = ATTENTION_REASONS.find((r) => r.status === p.status);
    return match ? match.labelKey : UNRECOGNISED_STATUS.labelKey;
  }

  /** The search box: `(input)` here. Starting or clearing a search changes what is read. */
  onSearchInput(): void {
    const pageShown = this.listPage();
    this.listPage.set(0);
    if (this.needsWholeTab()) {
      this.applyFilter();
      return;
    }
    // QA D1441: until the answer is known the rows on screen say nothing about
    // this search: they go, and the list says it is searching.
    if (this.filtered().length > 0) {
      this.rowsBeforeSearch = { rows: this.filtered(), total: this.listTotal(), page: pageShown };
    }
    this.filtered.set([]);
    this.loading.set(true);
    this.listLoad?.unsubscribe();
    clearTimeout(this.searchDelay);
    this.searchDelay = setTimeout(() => this.loadRows(0), PrescriptionsComponent.SEARCH_DELAY_MS);
  }

  applyFilter(): void {
    const term = this.searchTerm.toLowerCase().trim();
    // A row re-read in place may have left the tab (a signature, a withdrawal).
    const tab = this.activeTab();
    const inTab = this.prescriptions().filter(
      (p) => tab === 'all' || this.tabForStatus(p.status) === tab,
    );
    if (!this.needsWholeTab()) {
      // The whole tab was on hand and is not needed any more.
      if (this.wholeTabRead) {
        this.loadRows();
      } else if (inTab.length === 0 && this.prescriptions().length > 0) {
        // The page's only row left the tab: re-read, the tab may hold others.
        this.load();
      } else {
        this.filtered.set(inTab);
      }
      return;
    }
    if (!this.wholeTabRead) {
      // QA D1441: until the answer is known the page's rows say nothing about this
      // search: they go, and the list says it is searching.
      if (this.filtered().length > 0) {
        this.rowsBeforeSearch = {
          rows: this.filtered(),
          total: this.listTotal(),
          page: this.listPage(),
        };
      }
      this.filtered.set([]);
      if (!this.wholeTabLoading) this.loadRows();
      return;
    }
    this.rowsBeforeSearch = null;
    const matches = term
      ? inTab.filter(
          (p) =>
            textMatches(p.patientFullName, term) ||
            textMatches(p.medicationName, term) ||
            textMatches(p.staffFullName, term),
        )
      : inTab;
    this.listTotal.set(matches.length);
    // A row went while on the last page of the matches: show the page that is left.
    const lastPage = Math.max(0, Math.ceil(matches.length / PrescriptionsComponent.PAGE_ROWS) - 1);
    if (this.listPage() > lastPage) this.listPage.set(lastPage);
    const from = this.listPage() * PrescriptionsComponent.PAGE_ROWS;
    this.filtered.set(matches.slice(from, from + PrescriptionsComponent.PAGE_ROWS));
  }

  /* ── Pharmacy state + history (gaps G7 / G11) ─────────────────── */

  /**
   * Roles BOTH history endpoints admit — the intersection of
   * `DispenseController#listByPrescription` and
   * `StockOutRoutingController#listByPrescription`, which happen to agree.
   *
   * <p>The prescriptions ROUTE is wider than that: it also admits NURSE,
   * MIDWIFE and ADMIN. Rendering the panel for them would fire two requests
   * that 403 and leave an error box on a page they opened for something else,
   * so the panel is absent for those three rather than broken.
   */
  private static readonly HISTORY_ROLES = [
    'ROLE_DOCTOR',
    'ROLE_PHARMACIST',
    'ROLE_PHARMACY_VERIFIER',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
  ];

  /**
   * Read live off the role signal rather than captured at construction: the
   * active role set changes under a hospital-scope switch, and a panel gated
   * on a constructor snapshot keeps the answer it was born with.
   *
   * <p>No global-view exception any more. Both history services used to open
   * with `roleValidator.requireActiveHospitalId()` and dereference its result,
   * which is **null** for a super-admin in global view — two 500s on a page
   * that is explicitly cross-tenant, so this panel used to decline to fire the
   * calls and ask for a hospital instead. #740 fixed that at the source: the
   * reads now treat that caller the way the rest of the read surface does (no
   * hospital, no narrowing), so the message would suppress a panel the backend
   * is willing to serve. The panel is read-only — no routing WRITE lives in
   * it, and #740 deliberately kept those refusing without a scope.
   */
  protected readonly canReadPharmacyHistory = computed(() =>
    this.roleContext.hasAnyActiveRole(PrescriptionsComponent.HISTORY_ROLES),
  );

  dispenseHistory = signal<DispenseResponse[]>([]);
  routingHistory = signal<RoutingDecisionResponse[]>([]);
  historyLoading = signal(false);

  /**
   * Tracked per half. The two endpoints fail independently, and a transient
   * 500 on the routing decisions used to discard a fill list that had loaded
   * perfectly well — on a controlled drug the fills are the half that matters
   * most. Nothing is swallowed either way: whichever half is missing says so.
   */
  dispenseError = signal(false);
  routingError = signal(false);

  /**
   * True when the server holds more fills than the page that was fetched, so
   * the list cannot be summed. See {@link #fillsAreCountable}.
   */
  private readonly dispensesTruncated = signal(false);

  /** Both halves gone: the panel has nothing but the failure to report. */
  readonly historyError = computed(() => this.dispenseError() && this.routingError());

  /** One half loaded, the other did not — render what arrived AND say so. */
  readonly historyPartialError = computed(
    () => (this.dispenseError() || this.routingError()) && !this.historyError(),
  );

  /**
   * True when this prescription can have a pharmacy history at all. A draft
   * has never been dispensable, so opening one must not cost two requests.
   */
  hasPharmacyHistory(p: PrescriptionResponse): boolean {
    return this.tabForStatus(p.status) !== 'draft';
  }

  /** True when the response carries anything about where the order went. */
  hasPharmacyState(p: PrescriptionResponse): boolean {
    return !!(p.pharmacyName || p.dispatchedAt || p.lastPharmacyEvent);
  }

  /**
   * Whether the dispatch columns still describe where the order IS.
   *
   * <p>`clearPharmacy` nulls the three pharmacy columns on a refusal and on a
   * no-show, but leaves `dispatchChannel`, `dispatchStatus` and `dispatchedAt`
   * exactly as the SMS path wrote them. Rendered flatly, a PARTNER_REJECTED
   * order therefore reads "Dispatched — SMS — Sent" with no pharmacy beside
   * it: a live, successful dispatch, for an order that is back in the
   * hospital's queue. The columns are still worth showing — they are the last
   * thing that happened — so they are labelled as past instead of suppressed.
   *
   * <p>A re-route is the same trap one step further on, and worse:
   * `routeToPartner` sets the three pharmacy columns to the NEW partner and
   * never touches the dispatch ones, so "Held by B / Dispatched T1 / SMS Sent"
   * would say B had been SMS'd at a time that belongs to A. Only
   * `PrescriptionSmsDispatchServiceImpl` writes those columns, so a routing
   * decision taken after `dispatchedAt` means they describe a previous
   * destination. (`dispatchReference` on the response DTO would settle it
   * outright — flagged to the coordinator.)
   */
  dispatchIsCurrent(p: PrescriptionResponse): boolean {
    if (!p.pharmacyName || !p.dispatchedAt) return false;
    const decision = this.routingHistory()[0];
    if (!decision) return true;
    return eventTime(decision.decidedAt, decision.createdAt) <= eventTime(p.dispatchedAt, null);
  }

  /**
   * The pharmacist's question and the prescriber's answer, once either exists.
   *
   * <p>Checked separately from {@link #hasPharmacyState} because
   * `resolveClarification` restores the status the prescription held BEFORE
   * the query — often SIGNED, which is not a pharmacy-owned status, so
   * `lastPharmacyEvent` goes back to null. Keying the section off the pharmacy
   * columns alone made the exchange disappear from the prescriber's screen the
   * moment they answered it.
   */
  hasClarificationExchange(p: PrescriptionResponse): boolean {
    return !!(p.clarificationReason || p.clarificationResponse);
  }

  /**
   * Whether the "Pharmacy and dispatch" block has anything to say. Two of the
   * facts in it — the refusing partner and the outstanding quantity — come out
   * of the history rather than off the prescription, so a PARTIALLY_FILLED row
   * whose pharmacy columns are empty still has a remainder worth showing.
   */
  showPharmacySection(p: PrescriptionResponse): boolean {
    return (
      this.hasPharmacyState(p) ||
      this.needsAttention(p) ||
      this.hasClarificationExchange(p) ||
      !!this.outstandingQuantity() ||
      !!this.lastRefusedBy()
    );
  }

  /**
   * The partner that refused this order.
   *
   * <p>`StockOutRoutingServiceImpl` clears the prescription's own pharmacy
   * columns on a refusal, so the name is only recoverable from the routing
   * decisions — which is why this is a computed over the history and not a
   * field. Mirrors the backend's `lastRefusedBy` guard exactly: the row must
   * be PARTNER_REJECTED and the LATEST decision must be the partner refusal,
   * or a re-route since would make this the wrong pharmacy.
   */
  readonly lastRefusedBy = computed<string | null>(() => {
    const rx = this.selectedPrescription();
    if (!rx || rx.status !== 'PARTNER_REJECTED') return null;
    const latest = this.routingHistory()[0];
    if (!latest || latest.routingType !== 'PARTNER' || latest.status !== 'REJECTED') return null;
    return latest.targetPharmacyName ?? null;
  });

  /**
   * The remainder the SERVER computed, taken off the latest routing
   * decision's `remainingQuantity`
   * (`FillAccounting.remaining` at the moment that routing was decided).
   *
   * <p>It is not derived from the dispense rows, and an earlier draft of this
   * that summed `requested − dispensed` across them was wrong: the backend
   * records each fill as a NEW Dispense row and compares the SUM of
   * `quantityDispensed` against the lifetime expected quantity
   * (`updatePrescriptionStatusFromHistory`). A 10-of-30 partial followed by a
   * 20-of-20 second fill completes the order, but the first row's shortfall of
   * 20 stays in any per-row sum forever — so a DISPENSED prescription would
   * have gone on claiming 20 tablets were owed.
   *
   * <p>Two guards, because the server's number is a snapshot, not a live
   * balance. The first is the tab bucket rather than a list of status names:
   * everything under `dispensed` or `closed` is finished with the hospital,
   * and `printForPatient` writes a `remainingQuantity` on its PRINT decision
   * and creates no dispense row at all — so a printed prescription would have
   * gone on claiming a remainder forever, with no fill able to clear it.
   * The second is a LIVE fill recorded after the decision, which makes the
   * decision's remainder stale; a cancelled fill is skipped, because the
   * backend excludes it from the dispensed total too, and letting one hide a
   * real remainder is the opposite of the caution this comment argues for.
   *
   * <p>In both cases this returns null and the row is simply absent — the
   * per-fill "dispensed / requested" column below still shows what happened.
   */
  private readonly routingSnapshotRemainder = computed<number | null>(() => {
    const decision = this.routingHistory()[0];
    const remaining = decision?.remainingQuantity;
    if (remaining == null || remaining <= 0) return null;
    const fill = this.dispenseHistory().find(isCountableFill);
    if (
      fill &&
      eventTime(fill.dispensedAt, fill.createdAt) >
        eventTime(decision.decidedAt, decision.createdAt)
    ) {
      return null;
    }
    return remaining;
  });

  /**
   * The expected LIFETIME quantity of the order (gap G13):
   * `quantity * (1 + refillsUsed)`, which is the arithmetic
   * `DispenseServiceImpl.updatePrescriptionStatusFromHistory` runs. Null when
   * the row carries no quantity — the column is nullable and pre-dates the
   * pharmacy module, so a legacy order has none and the snapshot below is
   * still the only answer available.
   */
  private readonly expectedQuantity = computed<number | null>(() => {
    const rx = this.selectedPrescription();
    const ordered = rx?.quantity;
    if (ordered == null || ordered <= 0) return null;
    const refillsUsed = rx?.refillsUsed ?? 0;
    return ordered * (1 + Math.max(0, refillsUsed));
  });

  /**
   * What the prescription still owes.
   *
   * <p>Computed off the prescription itself now that the response carries
   * `quantity` and `refillsUsed` (gap G13): expected lifetime quantity minus
   * the sum of the fills that were not cancelled — the same comparison the
   * backend makes when it decides between PARTIALLY_FILLED and DISPENSED.
   * That is a LIVE balance, where {@link #routingSnapshotRemainder} is the
   * figure a routing decision froze at the moment it was taken, and it needed
   * two guards to stay honest afterwards.
   *
   * <p>The snapshot is still the fallback, for three cases it is the only
   * answer to: a row with no `quantity` on it, a fill list that failed to
   * load (where "expected minus nothing" would claim the whole order is
   * owed), and an order nothing has been filled against yet — a back order,
   * where the remainder the pharmacy recorded is on the routing decision.
   * The tab-bucket guard applies to both — everything under `dispensed` or
   * `closed` is finished with the hospital, and `printForPatient` writes a
   * `remainingQuantity` and creates no dispense row at all, so a printed
   * prescription would otherwise claim a remainder forever with no fill able
   * to clear it.
   *
   * <p>Rounded to two decimals: the quantity column is `numeric(12,2)` and
   * the subtraction is in binary floating point, so 30 − 10.1 must not render
   * as 19.899999999999999.
   */
  readonly outstandingQuantity = computed<number | null>(() => {
    const rx = this.selectedPrescription();
    if (!rx) return null;
    const bucket = this.tabForStatus(rx.status);
    if (bucket === 'dispensed' || bucket === 'closed') return null;

    const expected = this.expectedQuantity();
    if (expected != null && !this.dispenseError() && this.fillsAreCountable()) {
      const dispensed = this.countableFills().reduce(
        (sum, d) => sum + (d.quantityDispensed ?? 0),
        0,
      );
      // Only once something HAS been filled. "Nothing dispensed yet" is not a
      // remainder the prescriber needs told: it is the whole order, it would
      // appear on every signed prescription, and it would flash onto the
      // panel while the fill list was still in flight. A back order with no
      // fill still reports one — through the routing snapshot below, which is
      // where the pharmacy actually recorded it.
      if (dispensed > 0) {
        const remaining = Math.round((expected - dispensed) * 100) / 100;
        if (remaining === 0) return null;
        // A NEGATIVE balance means the two halves disagree: the fills are
        // fetched when the panel opens, `quantity`/`refillsUsed` came with
        // the list, and a refill approved and filled in between leaves the
        // row's `refillsUsed` behind. Reporting "nothing owed" there would
        // hide a real remainder, so the server's own figure is used instead.
        if (remaining > 0) return remaining;
      }
    }
    return this.routingSnapshotRemainder();
  });

  /**
   * The fills that count against the order: everything neither cancelled nor
   * PENDING. A PENDING row is a fill prepared and waiting for collection
   * (G15): nothing has been handed over yet, and the backend leaves it out
   * of the dispensed total too.
   */
  private readonly countableFills = computed(() => this.dispenseHistory().filter(isCountableFill));

  /**
   * Whether the fills can be SUBTRACTED from the ordered quantity at all.
   *
   * <p>Two ways they cannot, and both make the live balance wrong rather than
   * merely imprecise, so both send it back to the routing snapshot.
   *
   * <p>The list is PAGED. `initPharmacyHistory` reads every page (QA D1347,
   * round 30), but if the server counts more fills than it served, summing
   * what arrived understates what has been dispensed and therefore overstates
   * what is owed, and unlike the snapshot this figure reads as an
   * authoritative balance. `dispensesTruncated` compares the server's
   * `totalElements` with the rows read.
   *
   * <p>And a fill records its OWN unit. A 200 ml syrup dispensed as 2 bottles
   * would be subtracted as "200 − 2 = 198", then labelled "ml". The backend
   * makes the same unitless comparison, but only to pick a status threshold;
   * this is the first place the number is printed to a clinician.
   */
  private readonly fillsAreCountable = computed<boolean>(() => {
    if (this.dispensesTruncated()) return false;
    const orderUnit = this.selectedPrescription()?.quantityUnit?.trim().toLowerCase();
    // A fill that declares no unit is taken to be in the order's. A fill that
    // declares one the order does not — including an order that declares none
    // at all, which is the legacy row this whole fallback exists for — is not
    // subtractable, and licensing it there would be the "200 ml dispensed as
    // 2 bottles" failure by another route.
    return this.countableFills().every((d) => {
      const fillUnit = d.unit?.trim().toLowerCase();
      return !fillUnit || fillUnit === orderUnit;
    });
  });

  /**
   * The unit the remainder is counted in — "comprimés", "flacons". It is the
   * ORDER's unit, so it labels the routing snapshot just as correctly as the
   * computed balance: both are quantities of the same prescription. Null when
   * the row carries no unit, and the number then renders bare, as it always
   * did.
   */
  readonly outstandingQuantityUnit = computed<string | null>(
    () => this.selectedPrescription()?.quantityUnit?.trim() || null,
  );

  /**
   * Refills granted and left (gap G13). Rendered only when the prescriber
   * actually granted one: "0 of 0" on the great majority of orders would be
   * a row of noise on every detail panel.
   */
  hasRefills(p: PrescriptionResponse): boolean {
    // `refillsRemaining` is nullable. "0 of 2 remaining" for a row that does
    // not say how many are left presents unknown as none, which is the
    // confident-wrong number the rest of this panel works to avoid.
    return (p.refillsAllowed ?? 0) > 0 && p.refillsRemaining != null;
  }

  viewDetail(p: PrescriptionResponse): void {
    // Review of #1729: another order in the detail panel lets the previous one's ordonnance go.
    if (this.detailSubjectId !== p.id) this.documentContext.subjectChanged();
    this.detailSubjectId = p.id;
    this.selectedPrescription.set(p);
    this.loadPharmacyHistory(p);
    this.checkAllergyConflict(p);
  }

  closeDetail(): void {
    this.selectedPrescription.set(null);
    this.dispenseHistory.set([]);
    this.routingHistory.set([]);
    this.historyLoadedFor = null;
    this.historyLoading.set(false);
    this.dispenseError.set(false);
    this.routingError.set(false);
    this.dispensesTruncated.set(false);
  }

  private readonly historyRequest$ = new Subject<string>();

  /**
   * One stream for both histories.
   *
   * <p>`switchMap` so that opening prescription B while A is still in flight
   * cancels A: the detail panel is a full-screen overlay, so the user always
   * closes one before opening the next, and on a slow link A's fills were
   * landing in the signals while B's panel was on screen — one patient's
   * dispense records rendered under another's order.
   *
   * <p>The id is carried through and re-checked on arrival as well, because
   * `switchMap` cannot cancel what never emitted: opening a DRAFT fires no
   * request at all, and closing the panel fires none either, so an earlier
   * response would still have arrived and populated a panel that is showing
   * something else (or nothing).
   *
   * <p>`catchError` sits INSIDE the `switchMap` on purpose — on the outer
   * pipe it would complete the stream and the panel would never load again
   * for the rest of the session.
   */
  private initPharmacyHistory(): void {
    this.historyRequest$
      .pipe(
        switchMap((prescriptionId) =>
          forkJoin({
            // Each arm collapses its own failure to null so the other still
            // arrives; forkJoin is otherwise all-or-nothing.
            //
            // QA D1347 (round 30): EVERY fill and EVERY routing decision, all
            // pages. Past the paging helper's ceiling the arm FAILS (null), so
            // the half says it did not load — never a partial fill list summed
            // into a balance.
            dispenses: allPages<DispenseResponse>((page, size) =>
              this.pharmacyService
                .listDispensesByPrescription(prescriptionId, page, size, 'dispensedAt,desc')
                .pipe(map((res) => res?.data)),
            ).pipe(catchError(() => of(null))),
            routings: allRows<RoutingDecisionResponse>((page, size) =>
              this.pharmacyService
                .listRoutingDecisionsByPrescription(prescriptionId, page, size, [
                  'decidedAt,desc',
                  'id,desc',
                ])
                .pipe(map((res) => res?.data)),
            ).pipe(catchError(() => of(null))),
          }).pipe(
            map((res) => ({
              prescriptionId,
              dispenseFailed: res.dispenses === null,
              routingFailed: res.routings === null,
              // Every page is read, so this is false unless the server counted
              // more fills than it served (one recorded between two page
              // reads): the remainder is then taken from the routing snapshot
              // rather than summed from a list known to be short.
              dispensesTruncated: (res.dispenses?.total ?? 0) > (res.dispenses?.rows.length ?? 0),
              dispenses: [...(res.dispenses?.rows ?? [])].sort(
                (a, b) =>
                  eventTime(b.dispensedAt, b.createdAt) - eventTime(a.dispensedAt, a.createdAt),
              ),
              routings: [...(res.routings ?? [])].sort(
                (a, b) => eventTime(b.decidedAt, b.createdAt) - eventTime(a.decidedAt, a.createdAt),
              ),
            })),
            // Belt and braces: each arm already swallows its own failure into
            // a null, so this only fires on something neither arm produced.
            catchError(() =>
              of({
                prescriptionId,
                dispenseFailed: true,
                routingFailed: true,
                dispensesTruncated: false,
                dispenses: [] as DispenseResponse[],
                routings: [] as RoutingDecisionResponse[],
              }),
            ),
          ),
        ),
        // Navigating away with the panel open otherwise leaves the requests
        // running and this subscription writing signals on a dead component.
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe((res) => {
        if (this.selectedPrescription()?.id !== res.prescriptionId) return;
        // Only overwrite a half that actually came back. A retry whose OTHER
        // half fails this time must not take away rows the prescriber could
        // read a second ago.
        if (!res.dispenseFailed) {
          this.dispenseHistory.set(res.dispenses);
          this.dispensesTruncated.set(res.dispensesTruncated);
        }
        if (!res.routingFailed) this.routingHistory.set(res.routings);
        // A refusal or an outage is an explicit error state — never "no fills
        // recorded", which is the one thing a prescriber must not be told
        // wrongly about a controlled drug.
        this.dispenseError.set(res.dispenseFailed);
        this.routingError.set(res.routingFailed);
        this.historyLoading.set(false);
      });
  }

  /** The prescription the loaded history belongs to, so a RETRY is not a swap. */
  private historyLoadedFor: string | null = null;

  loadPharmacyHistory(p: PrescriptionResponse): void {
    if (this.historyLoadedFor !== p.id) {
      this.dispenseHistory.set([]);
      this.routingHistory.set([]);
      this.dispensesTruncated.set(false);
      this.historyLoadedFor = p.id;
    }
    this.dispenseError.set(false);
    this.routingError.set(false);
    if (!this.canReadPharmacyHistory() || !this.hasPharmacyHistory(p)) {
      this.historyLoading.set(false);
      return;
    }
    this.historyLoading.set(true);
    this.historyRequest$.next(p.id);
  }

  retryPharmacyHistory(): void {
    const rx = this.selectedPrescription();
    if (rx) this.loadPharmacyHistory(rx);
  }

  /* ── SMS dispatch ────────────────────────────────────────── */
  showDispatchModal = signal(false);
  dispatchTarget = signal<PrescriptionResponse | null>(null);
  pharmacyOptions = signal<CommunityPharmacyOption[]>([]);
  dispatchPharmacyId = '';
  dispatchNote = '';
  dispatching = signal(false);
  /** K4-M3 rule (a): the patient's consent to the chosen pharmacy, read aloud and attested. */
  dispatchConsent = signal<PartnerSmsConsentForm>(emptyPartnerSmsConsent());

  dispatchConsentComplete(): boolean {
    return partnerSmsConsentComplete(this.dispatchConsent());
  }

  dispatchPharmacyName(): string | null {
    return this.pharmacyOptions().find((o) => o.id === this.dispatchPharmacyId)?.name ?? null;
  }

  /** Consent is per pharmacy: another choice is another consent, so the ticks start again. */
  onDispatchPharmacyChange(id: string): void {
    this.dispatchPharmacyId = id;
    this.dispatchConsent.set(emptyPartnerSmsConsent());
  }

  readonly privacyTarget = signal<string | null>(null);
  readonly markingSensitive = signal(false);
  private dispatchCheck = 0;

  canMarkSensitive(p: PrescriptionResponse): boolean {
    return (
      !p.smsSensitive &&
      this.canSignRole() &&
      (!this.isOtherPrescriber(p) || this.signedIt(p)) &&
      (this.canDispatchSms(p) || p.status === 'PARTNER_ACCEPTED')
    );
  }

  markSensitive(p: PrescriptionResponse): void {
    if (!this.canMarkSensitive(p) || this.privacyTarget() !== p.id || this.markingSensitive())
      return;
    const scope = this.signingScopeVersion;
    this.markingSensitive.set(true);
    this.dispatchCheck++;
    this.prescriptionService.markSmsSensitive(p.id).subscribe({
      next: () => {
        if (scope !== this.signingScopeVersion) return;
        this.markingSensitive.set(false);
        this.privacyTarget.set(null);
        this.closeDispatchModal();
        this.load();
        this.toast.success(this.translate.instant('PRESCRIPTIONS.TOAST.UPDATED'));
      },
      error: (err: unknown) => {
        if (scope !== this.signingScopeVersion) return;
        this.markingSensitive.set(false);
        this.toast.error(this.refusalText(err, 'PRESCRIPTIONS.TOAST.SAVE_FAILED'));
      },
    });
  }

  openDispatchModal(p: PrescriptionResponse): void {
    if (!this.canDispatchSms(p)) return;
    const check = ++this.dispatchCheck;
    this.prescriptionService.smsEligible(p.id).subscribe({
      next: (eligible) => {
        if (check !== this.dispatchCheck || !this.canDispatchSms(p)) return;
        if (eligible) this.showConsent(p);
        else this.toast.error(this.translate.instant('PRESCRIPTIONS.SMS_UNAVAILABLE'));
      },
      error: (err: unknown) => {
        if (check === this.dispatchCheck)
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PRESCRIPTIONS.SMS_UNAVAILABLE'),
          );
      },
    });
  }

  private showConsent(p: PrescriptionResponse): void {
    this.dispatchTarget.set(p);
    this.dispatchPharmacyId = '';
    this.dispatchNote = '';
    this.dispatchConsent.set(emptyPartnerSmsConsent());
    this.showDispatchModal.set(true);
    const hospitalId = this.roleContext.activeHospitalId ?? undefined;
    this.communityPharmacyService.list(hospitalId).subscribe({
      next: (list) => this.pharmacyOptions.set(list ?? []),
      error: () => this.pharmacyOptions.set([]),
    });
  }

  closeDispatchModal(): void {
    this.showDispatchModal.set(false);
    this.dispatchTarget.set(null);
    this.dispatchPharmacyId = '';
    this.dispatchNote = '';
    this.dispatchConsent.set(emptyPartnerSmsConsent());
  }

  submitDispatch(): void {
    const target = this.dispatchTarget();
    if (
      !target ||
      !this.canDispatchSms(target) ||
      !this.dispatchPharmacyId ||
      !this.dispatchConsentComplete() ||
      this.dispatching()
    )
      return;
    this.dispatching.set(true);
    this.prescriptionService
      .dispatchSms(
        target.id,
        this.dispatchPharmacyId,
        this.dispatchNote || undefined,
        partnerSmsConsentPayload(this.dispatchConsent()),
      )
      .subscribe({
        next: (result) => {
          this.dispatching.set(false);
          this.toast.success(
            this.translate.instant('PRESCRIPTIONS.TOAST.SMS_SENT', {
              pharmacy: result.pharmacyName,
            }),
          );
          // The dispatch moved the prescription to SENT_TO_PARTNER. Without a
          // reload the row keeps its old status AND its SMS button, and a
          // second click supersedes the decision just made — a second SMS, and
          // the token the first pharmacy is holding stops working.
          this.load();
          this.closeDispatchModal();
        },
        error: (err) => {
          this.dispatching.set(false);
          const allergy = allergyHoldRefusal(err);
          if (allergy) {
            this.allergyHold.set(allergy);
            return;
          }
          const msg = err?.error?.message || 'Could not dispatch the prescription SMS';
          this.toast.error(msg);
          // A refused SMS is recorded server-side (TRANSMISSION_FAILED, unless
          // another pharmacy still holds the order): reload so the row shows
          // it. The modal stays open for a retry or another pharmacy.
          this.load();
        },
      });
  }

  /**
   * One badge colour per TAB, so the badge and the tab cannot disagree.
   *
   * <p>The eleven pharmacy-owned statuses used to fall through to `''` and
   * render as unstyled text beside the four that had a badge. The obvious fix
   * — a seventeen-case switch — was worse than it looked: it put
   * `TRANSMITTED` (sitting untouched in the pharmacy queue) in the same green
   * as `DISPENSED`, and `PARTNER_REJECTED` (a live order the prescriber must
   * re-route) in the same red as `CANCELLED`. A prescriber scanning a list of
   * controlled drugs reads colour before text.
   *
   * <p>Deriving the class from `tabForStatus` makes that impossible by
   * construction, and a new status inherits its bucket's colour rather than
   * rendering unstyled. Five buckets, five distinct colours the stylesheet
   * already defines — no new pairs for axe to check.
   */
  private static readonly TAB_BADGE_CLASS: Readonly<Record<PrescriptionStatusTab, string>> = {
    draft: 'status-draft',
    attention: 'status-pending',
    inPharmacy: 'status-active',
    dispensed: 'status-completed',
    closed: 'status-cancelled',
  };

  getStatusClass(status?: string): string {
    return PrescriptionsComponent.TAB_BADGE_CLASS[this.tabForStatus(status)];
  }
}

/**
 * Newest first, tolerating a row whose primary timestamp is missing. An
 * unparseable or absent pair sorts last rather than throwing NaN through the
 * comparator and scrambling the order.
 */
function eventTime(primary?: string | null, fallback?: string | null): number {
  const raw = primary ?? fallback;
  if (!raw) return 0;
  // #948 review: a zone-less UTC server time (daysWaiting counts from it).
  const parsed = serverInstant(raw).getTime();
  return Number.isNaN(parsed) ? 0 : parsed;
}

/**
 * A fill that counts against the order: neither cancelled nor PENDING (a fill
 * prepared and waiting for collection, G15 — nothing has been handed over).
 */
function isCountableFill(d: DispenseResponse): boolean {
  return d.status !== 'CANCELLED' && d.status !== 'PENDING';
}
