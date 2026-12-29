import { serverDateOrInstant } from '../shared/date-utils';
import { exactDecimal, wholeContainers, wholeFrancs } from './decimal-quantity';
import { MedicationLabelPipe } from './catalog-label';
import { PharmacyEyebrowComponent } from '../shared/pharmacy-eyebrow/pharmacy-eyebrow.component';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
import { HospitalOfPipe } from '../shared/hospital-names/hospital-of.pipe';
import { allRows } from '../shared/all-pages';
import { refusalReason } from '../shared/refusal-reason';
import { InlineSubFormDirective } from '../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../shared/a11y/inline-discard-ask.component';
import {
  Component,
  computed,
  inject,
  ElementRef,
  OnDestroy,
  OnInit,
  signal,
  ChangeDetectionStrategy,
  viewChild,
  LOCALE_ID,
} from '@angular/core';
import { focusFirstInvalid, refuseFields } from '../shared/forms/invalid-fields';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  MonoTypeOperatorFunction,
  NEVER,
  firstValueFrom,
  Subscription,
  map,
  takeUntil,
} from 'rxjs';
import { ToastService } from '../core/toast.service';
import { DocumentContextService } from '../core/document-context.service';
import {
  PharmacyService,
  PharmacyResponse,
  InventoryItemResponse,
  DispenseRequest,
  DispenseResponse,
  WorkQueuePrescription,
  RefillDecisionStatus,
  StockLotResponse,
  READY_CANCEL_REASONS,
  ReadyCancelReason,
  CANCEL_STOCK_CONDITIONS,
  ReturnedStockCondition,
  QueueClaimFilter,
  WorkQueueClaim,
  StockWitnessCandidate,
} from '../services/pharmacy.service';
import { AuthService } from '../auth/auth.service';
import { PrintLabelService, printFileName } from '../services/print-label.service';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { MedicationRoutePipe } from '../shared/pipes/medication-route.pipe';
import { CountUnitPipe } from '../shared/pipes/count-unit.pipe';
import { OfflineDispenseQueueService } from './offline-dispense-queue.service';
import { QueueClaimCoordinatorService, QueueClaimPage } from './queue-claim-coordinator.service';
import { PrescriptionClarificationComponent } from '../shared/prescription-clarification/prescription-clarification.component';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { PersonNamePipe, personName } from '../shared/pipes/person-name.pipe';
import { serverInstant } from '../shared/date-utils';
import { DialogFocusDirective } from '../shared/a11y/dialog-focus.directive';
import { earlierLotWithStock, fefoAllocation, FefoPart, fefoFirstLot } from './fefo-lots';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { joinReasons } from '../shared/required-fields';
import { focusWhenRendered } from '../shared/a11y/focus-when-rendered';
import {
  AllergyHold,
  allergyHoldRefusal,
} from '../shared/allergy-acknowledgement/allergy-acknowledgement';
import { AllergyHoldDialogComponent } from '../shared/allergy-acknowledgement/allergy-hold-dialog.component';
import { AllergyReviewStateComponent } from '../shared/allergy-acknowledgement/allergy-review-state.component';
import { PatientIdLineComponent } from '../shared/patient-id-line/patient-id-line.component';
import { DateTimePipe, displayDate } from '../shared/pipes/date-time.pipe';
import { CdsCardListComponent } from '../shared/cds-card/cds-card.component';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { CfaPipe } from '../shared/pipes/cfa.pipe';
import { KeyLabelPipe } from '../shared/pipes/key-label.pipe';
import { PluralKeyPipe, pluralKey } from '../shared/i18n/plural-key';
import { BillingDeferralChoiceComponent } from './billing-deferral-choice';
import { BillingDeferralChoice } from '../services/billing-deferral.service';
import { DispensePaymentStatus, PharmacyMoneyService } from '../services/pharmacy-money.service';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';

/** The viewer's local calendar date as YYYY-MM-DD (not the UTC one). */
function localIsoDate(d: Date): string {
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const dd = String(d.getDate()).padStart(2, '0');
  return `${d.getFullYear()}-${mm}-${dd}`;
}

/**
 * Why a work-queue row is not a plain fill, keyed by the backend's
 * `attentionReason`. The projection reports ONE reason by precedence
 * (status, then an outstanding back order, then a clarification), so this
 * map is exhaustive over that single value — "the prescriber has answered"
 * is reported separately, on `clarificationResolvedAt`, because resolving a
 * clarification restores the status the question was asked from and would
 * otherwise be masked by it.
 *
 * `labelKey` is the field name on purpose — check-i18n-referenced-keys.mjs
 * reads it, so a typo fails the gate instead of rendering the raw key.
 */
export const QUEUE_ATTENTION_REASONS: readonly { reason: string; labelKey: string }[] = [
  // QA D1555: the patient's current allergies stop the drug; the first reason, about the patient.
  { reason: 'ALLERGY', labelKey: 'PHARMACY.ATTENTION.ALLERGY' },
  { reason: 'PENDING_STOCK', labelKey: 'PHARMACY.ATTENTION.PENDING_STOCK' },
  { reason: 'PARTNER_REJECTED', labelKey: 'PHARMACY.ATTENTION.PARTNER_REJECTED' },
  { reason: 'TRANSMISSION_FAILED', labelKey: 'PHARMACY.ATTENTION.TRANSMISSION_FAILED' },
  { reason: 'PARTNER_ACCEPTED', labelKey: 'PHARMACY.ATTENTION.PARTNER_ACCEPTED' },
  { reason: 'BACK_ORDER_OUTSTANDING', labelKey: 'PHARMACY.ATTENTION.BACK_ORDER_OUTSTANDING' },
  { reason: 'CLARIFICATION_RESOLVED', labelKey: 'PHARMACY.ATTENTION.CLARIFICATION_RESOLVED' },
  // G15: a prepared fill nobody has come for. Lowest precedence; carries
  // the number of days it has waited.
  { reason: 'READY_UNCOLLECTED', labelKey: 'PHARMACY.ATTENTION.READY_UNCOLLECTED' },
];

const DAY_MS = 24 * 60 * 60 * 1000;

/** QA D2319: the pause after the last keystroke before the queue is searched. */
const QUEUE_SEARCH_DELAY_MS = 300;

/** G13: how often the queue refreshes while the tab is visible (claims change under us). */
export const QUEUE_POLL_MS = 60_000;

/** G13: after a refused claim, the row's state is looked up in pages of this size... */
const QUEUE_LOOKUP_PAGE_SIZE = 100;
/** ...and at most this many pages. */
const QUEUE_LOOKUP_MAX_PAGES = 10;

/** G13: the remembered claim filter, a per-viewer convenience. */
const CLAIM_FILTER_STORAGE_KEY = 'hms.pharmacy.queueClaimFilter';

/** G13: the claim filters, in the order the control shows them. */
export const QUEUE_CLAIM_FILTERS: readonly { value: QueueClaimFilter; labelKey: string }[] = [
  { value: 'ALL', labelKey: 'PHARMACY.QUEUE_CLAIM.FILTER.ALL' },
  { value: 'MINE', labelKey: 'PHARMACY.QUEUE_CLAIM.FILTER.MINE' },
  { value: 'UNCLAIMED', labelKey: 'PHARMACY.QUEUE_CLAIM.FILTER.UNCLAIMED' },
];

function readStoredClaimFilter(): QueueClaimFilter {
  try {
    const stored = globalThis.localStorage?.getItem(CLAIM_FILTER_STORAGE_KEY);
    return stored === 'MINE' || stored === 'UNCLAIMED' ? stored : 'ALL';
  } catch {
    return 'ALL';
  }
}

function storeClaimFilter(filter: QueueClaimFilter): void {
  try {
    globalThis.localStorage?.setItem(CLAIM_FILTER_STORAGE_KEY, filter);
  } catch {
    // storage unavailable (private window, blocked site data): not remembered
  }
}

/** Newest first; a missing or unparseable time sorts last. */
function eventTime(primary?: string | null, fallback?: string | null): number {
  const raw = primary ?? fallback;
  if (!raw) return 0;
  // #948 review: a zone-less UTC server time (daysWaiting counts from it).
  const parsed = serverInstant(raw).getTime();
  return Number.isNaN(parsed) ? 0 : parsed;
}

/** The reason whose label already says the prescriber answered. */
const CLARIFICATION_RESOLVED_LABEL_KEY = 'PHARMACY.ATTENTION.CLARIFICATION_RESOLVED';

/**
 * A reason this build has never heard of still flags the row. A row the
 * pharmacist should look at is the point; a value added to the backend after
 * this build shipped is exactly the case a hard-coded list gets wrong.
 */
export const UNRECOGNISED_ATTENTION = {
  labelKey: 'PHARMACY.ATTENTION.UNRECOGNISED',
};

/**
 * QA D1163: whether a lot can fill the open order (an infant "1 flacon" order
 * was filled from a tablet lot). QA D3949 (r77): the panel compared the units
 * itself and refused « plaquette » against « plaquette de 10 comprimés », a lot
 * the server accepts. The server now decides each lot of the dispensable-lots
 * read by the fill's own rule (`unitFits`); the panel compares no unit. A lot
 * the server sends no answer for stays offered: the fill's check is the control.
 */
export function lotFitsOrderUnit(lot: Pick<StockLotResponse, 'unitFits'>): boolean {
  return lot.unitFits !== false;
}

import { PackSizeStepComponent } from './pack-size-step/pack-size-step.component';
import { WitnessConfirmComponent } from './witness-confirm/witness-confirm.component';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
import { unreadableNumberIn } from '../shared/forms/number-entry';
@Component({
  selector: 'app-dispensing',
  standalone: true,
  imports: [
    NumberEntryDirective,
    MedicationLabelPipe,
    MedicationRoutePipe,
    PharmacyEyebrowComponent,
    ListLoadFailedComponent,
    HospitalOfPipe,
    PackSizeStepComponent,
    WitnessConfirmComponent,
    CountUnitPipe,
    PatientSafetyHeaderComponent,
    SubmitGuardDirective,
    ServerTimePipe,
    PersonNamePipe,
    PatientIdLineComponent,
    DateTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    PrescriptionClarificationComponent,
    DialogFocusDirective,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
    AllergyHoldDialogComponent,
    AllergyReviewStateComponent,
    CdsCardListComponent,
    CfaPipe,
    KeyLabelPipe,
    BillingDeferralChoiceComponent,
    PluralKeyPipe,
  ],
  templateUrl: './dispensing.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './dispensing.scss',
})
export class DispensingComponent implements OnInit, OnDestroy, QueueClaimPage {
  private readonly svc = inject(PharmacyService);
  /** Review of #1729: another order's form lets the previous form's lot label go. */
  private readonly documentContext = inject(DocumentContextService);
  /** The order whose documents this page last asked for: a close and reopen of it is no change. */
  private documentSubjectId: string | null = null;
  /** QA D2675: the hand-over reads how the fill is settled before it leaves the counter. */
  private readonly money = inject(PharmacyMoneyService);
  private readonly roleContext = inject(RoleContextService);
  private readonly capabilities = inject(ActingCapabilitiesService);
  /**
   * QA D2120: dispensing, claiming, handing over, cancelling and routing are clinical acts
   * (DispenseController and StockOutRoutingController gate them with ClinicalActor.dispensesWithOwnRole
   * on PHARMACIST, PHARMACY_VERIFIER). R1754-03: an administrator, hospital or platform, reads
   * this page and never acts on it, so the action controls are hidden from anyone without one of those roles.
   */
  get canAct(): boolean {
    return this.capabilities.canWrite('dispensingWrite') && !this.readsOnly();
  }
  /**
   * R116-RT1-L2: the page says « consultation seule » to a role that never dispenses. The role alone decides:
   * the hospital's answer arrives later, and a pharmacist must not read it in the meantime.
   */
  readsOnly(): boolean {
    return !this.roleContext.hasAnyActiveRole(['ROLE_PHARMACIST', 'ROLE_PHARMACY_VERIFIER']);
  }
  /**
   * R116-RT1-M1: the pharmacist reads the chart's own safety header, blood group included. Any other role that
   * dispenses is refused that read and gets the dispense form's strip.
   */
  readsChart(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_PHARMACIST']);
  }
  /** QA D966: opens a fetched PDF for printing. */
  private readonly printService = inject(PrintLabelService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly offlineQueue = inject(OfflineDispenseQueueService);
  private readonly claimCoordinator = inject(QueueClaimCoordinatorService);
  private readonly translate = inject(TranslateService);
  private readonly locale = inject(LOCALE_ID);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  // Work queue
  workQueue = signal<WorkQueuePrescription[]>([]);
  queueLoading = signal(false);
  /**
   * QA r117: the last read of the queue failed. The screen said « Aucune ordonnance en attente de
   * dispensation » while the server was not answering and orders were waiting; a failed read now
   * has its own state with a retry, and the empty state is only what a successful read of zero
   * rows shows.
   */
  readonly queueLoadFailed = signal(false);
  /** QA r117: the witnesses could not be read; said as such, never as « nobody can witness ». */
  readonly witnessLoadFailed = signal(false);
  readonly witnessLoading = signal(false);
  /** The pharmacies are being read: « Réessayer » on a queue that never had them says so. */
  readonly pharmaciesLoading = signal(false);
  /** A read of the queue has succeeded: the rows on screen (or their absence) are the server's answer. */
  readonly queueLoaded = signal(false);
  /** The filter, page and term the rows on screen answer; a failed read of another view drops them. */
  private queueRowsView = '';
  queuePage = 0;
  queueTotalPages = 0;
  /**
   * QA D2319: the queue's search box (patient name, record number or medication). The server narrows the
   * hospital's whole queue, so a prescription on a later page is found.
   */
  queueSearch = '';
  /** The term the rows on screen answer; the empty-state wording depends on it. */
  readonly queueSearchApplied = signal('');
  private queueSearchDelay: ReturnType<typeof setTimeout> | undefined;

  // Roadmap row 4 / T-68 — offline-queue UI state. `pendingQueued` mirrors
  // OfflineDispenseQueueService.pending$ so the offline banner re-renders
  // automatically as the user (or the online-event auto-replay) drains it.
  // `syncing` flips while a replay is in flight to suppress double-clicks
  // on the manual "Sync now" button.
  pendingQueued = signal(0);
  syncing = signal(false);
  private pendingSubscription: Subscription | null = null;
  private onlineHandler: (() => void) | null = null;

  // Pharmacies
  pharmacies = signal<PharmacyResponse[]>([]);
  /** True once the pharmacy list answered, so an empty list shows a hint, not a blank select (D59). */
  pharmaciesLoaded = signal(false);
  selectedPharmacyId = '';

  // Inventory items for stock lot selection
  inventoryItems = signal<InventoryItemResponse[]>([]);

  // Tier 2 item 34 — the real stock lots the picker binds to.
  stockLots = signal<StockLotResponse[]>([]);
  readonly selectedLotId = signal('');

  /** QA r99: the witness who confirmed themselves for this fill (from the confirmation), or null. */
  private readonly confirmedWitness = signal<{ witnessedBy: string; expiresAt: string } | null>(
    null,
  );

  changeWitness(id: string | undefined): void {
    this.form.witnessedBy = id;
    this.confirmedWitness.set(null);
  }

  confirmWitness(value: { witnessedBy: string; expiresAt: string } | null): void {
    if (!value || value.witnessedBy === this.form.witnessedBy) this.confirmedWitness.set(value);
  }

  /** QA r99: the witness now selected is the one who confirmed; any other choice is unconfirmed. */
  dispWitnessConfirmed(): boolean {
    const named = this.form.witnessedBy;
    const confirmation = this.confirmedWitness();
    return (
      !!named &&
      confirmation?.witnessedBy === named &&
      serverDateOrInstant(confirmation.expiresAt).getTime() > Date.now()
    );
  }
  /** QA D654: colleagues who may witness a controlled substance leaving or coming back. */
  witnessCandidates = signal<StockWitnessCandidate[]>([]);
  /** QA D654: the controlled fill whose cancel waits for its witness. */
  /** QA D654 / D1069: the fill whose cancel panel is open (reason always, witness for a controlled one). */
  readonly cancelWitnessFor = signal<string | null>(null);
  readonly cancelNeedsWitness = signal(false);
  cancelWitnessId: string | undefined = undefined;
  /**
   * A cancelled fill goes to quarantine, never back on sale. For an inpatient order's fill, a
   * pharmacist may sign that the dose never left the establishment (the server checks both).
   */
  readonly cancelClosedCircuitOffered = signal(false);
  cancelClosedCircuit = false;
  /** QA D1069: why the fill is cancelled; it voids the payment and returns the stock. */
  dispenseCancelReason = '';

  // Dispensing form
  showForm = signal(false);
  saving = signal(false);
  selectedPrescription: WorkQueuePrescription | null = null;
  form: DispenseRequest = this.emptyForm();
  /**
   * QA D1102 class: the serious interaction alerts the server refused the
   * last fill with. While set, the form shows them and asks for the
   * pharmacist's override reason; the screen had no such field, so the fill
   * could never go through.
   */
  readonly cdsAlerts = signal<string[]>([]);

  // Recent dispenses
  recentDispenses = signal<DispenseResponse[]>([]);
  dispensesLoading = signal(false);
  /** QA r117: the last read of the recent dispenses failed; said as such, never as « none yet ». */
  readonly dispensesLoadFailed = signal(false);
  private dispensesRequest = 0;
  /** The pharmacy the dispenses on screen belong to. */
  private dispensesPharmacyId = '';

  // G15 — ready for collection. The server says whether "Mark ready" is on
  // (GET /pharmacy/dispense/settings); off until it has answered, so a
  // pharmacist never sees a button the server would refuse with a 404.
  readonly readyForCollectionEnabled = signal(false);
  readonly readyCancelReasons = READY_CANCEL_REASONS;
  /** The prepared row being handed over or whose preparation is being cancelled. */
  readonly readyAction = signal<{ kind: 'handOver' | 'cancel'; rx: WorkQueuePrescription } | null>(
    null,
  );
  readyActionSaving = signal(false);
  handOverScan = '';
  /** QA D2675: the fill's charge, what is paid or claimed, and what is still due. */
  readonly handOverPayment = signal<DispensePaymentStatus | null>(null);
  readonly handOverPaymentFailed = signal(false);
  /**
   * Policy rule 6: what an unpaid fill leaves on, chosen in the hand-over dialog and in the one-step
   * form: a deferral somebody else approved, or a logged urgency override. Never the pharmacist's
   * own « à facturer ».
   */
  private readonly handOverDeferral = viewChild<BillingDeferralChoiceComponent>('handOverDeferral');
  private readonly oneStepDeferral = viewChild<BillingDeferralChoiceComponent>('oneStepDeferral');
  /** QA D3403 (r70): no silent default; the reason and the stock's state are both said. */
  cancelReason: ReadyCancelReason | null = null;
  cancelCondition: ReturnedStockCondition | null = null;
  readonly returnedStockConditions = CANCEL_STOCK_CONDITIONS;
  /** Review of #1285: the witness of a controlled fill set aside or lost (never the actor). */
  cancelReadyWitness: string | undefined = undefined;

  // G13 — work-queue claim ("being prepared by"). Advisory: it coordinates
  // pharmacists and never blocks a dispense. Off until the server says so.
  readonly queueClaimEnabled = signal(false);
  readonly claimFilters = QUEUE_CLAIM_FILTERS;
  readonly claimFilter = signal<QueueClaimFilter>(readStoredClaimFilter());
  /**
   * The pending take-over confirm: from a row's Take over button, from
   * Dispense on a row a colleague holds, or from Route on such a row.
   */
  readonly claimAction = signal<{
    rx: WorkQueuePrescription;
    purpose: 'takeOver' | 'dispense' | 'route';
  } | null>(null);
  readonly claimSaving = signal(false);
  /** The row whose Dispense claim request is in flight; a second click on it is ignored. */
  readonly claimPendingRowId = signal<string | null>(null);
  /**
   * Review of #1750 (F2): the claim request that owns {@link claimPendingRowId}. Each answer releases
   * the pending flag only if it is still its own; a pharmacy change lets it go.
   */
  private claimPendingToken: object | null = null;
  /**
   * Review of #1750 (F3): bumped by every selection in the queue and every pharmacy change. A row
   * looked up after a refused claim decides nothing once the pharmacist has chosen again.
   */
  private selectionSeq = 0;
  /**
   * Review of #1750 (M1): a claim a stale answer created for the row a newer request is claiming
   * again. The server holds one claim per prescription and holder, so the newer request's renewed
   * answer finds it: the newer selection inherits it instead of the stale answer releasing it.
   */
  /**
   * Follow-up to #1750 (S1750-3; review of #1754): the inherited claims, by the claim request that
   * inherited each one (its token → the row). Requests still on their way may each hold one (A, B,
   * A, B again: the second A and the second B), so each is kept apart and settled by its own
   * request's answer, current or stale, success or error: the current one keeps it for its form; a
   * stale one passes it on, or releases it when nobody holds the row any more.
   */
  private readonly inheritedClaims = new Map<object, string>();
  /**
   * S1750-12: the rows claimed with the Claim or Take over button. That claim is the pharmacist's own
   * choice, so a late dispense answer never releases it; it ends with Release or on its own.
   * Each row holds when the choice was confirmed ({@link choiceSeq}), or Infinity while its request is
   * on its way: a dispense request sent after the confirmation that finds no claim to renew proves the
   * chosen one lapsed; one sent before proves nothing (review of #1757).
   */
  private readonly claimsKeptByChoice = new Map<string, number>();
  private choiceSeq = 0;
  /**
   * Review of #1757: rows whose dispense-made claim was left to a Claim request still on its way. If
   * that request fails, the claim goes back to the row's form or request, or is released.
   */
  private readonly claimsLeftToChoice = new Set<string>();
  /**
   * Follow-up to #1750 (S1750-5): the selection generation of the claim request that owns
   * {@link claimPendingRowId}. A click on that row is a double click only while that request is
   * still the current choice; after another row was chosen meanwhile, it is a new choice.
   */
  private claimPendingSeq = -1;
  /** The row whose claim the dispense form made (renewed:false); released when the form is left. */
  /** QA D512: the pharmacist attests the prescription was verified. */
  readonly verifyAttested = signal(false);
  readonly formClaimedRowId = signal<string | null>(null);
  /** No background reload while the pharmacist is in a form or a dialog. */
  readonly pollPaused = computed(
    () => this.showForm() || this.claimAction() !== null || this.readyAction() !== null,
  );
  private pollHandle: ReturnType<typeof setInterval> | null = null;
  /** The work-queue request in flight; a newer one cancels it, so the latest answer wins. */
  private queueRequest: Subscription | null = null;
  private visibilityHandler: (() => void) | null = null;

  ngOnInit(): void {
    this.claimCoordinator.pageOpened(this);
    this.identitySubscription =
      this.auth.identityEnded$?.subscribe(() => this.onIdentityEnded()) ?? null;
    this.loadPharmacies();
    this.loadWitnessCandidates();
    this.loadDispenseSettings();
    this.startQueuePolling();

    // Roadmap row 4 / T-68 — wire up the offline queue. Subscribe to the
    // pending count so the banner reacts in real time, and trigger a replay
    // sweep whenever the browser regains connectivity. Both teardowns happen
    // in ngOnDestroy below.
    this.pendingSubscription = this.offlineQueue.pending$.subscribe((n) =>
      this.pendingQueued.set(n),
    );
    if (typeof window !== 'undefined') {
      this.onlineHandler = () => {
        // Best-effort — failures are surfaced in the per-item attempt
        // counter. A toast on success keeps the pharmacist informed.
        void this.replayQueue();
      };
      window.addEventListener('online', this.onlineHandler);
    }
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.claimCoordinator.pageLeft(this);
    this.identitySubscription?.unsubscribe();
    this.pendingSubscription?.unsubscribe();
    if (typeof window !== 'undefined' && this.onlineHandler) {
      window.removeEventListener('online', this.onlineHandler);
    }
    this.stopQueuePolling();
    this.queueRequest?.unsubscribe();
    // Best effort: a claim the form made is let go when the page is left.
    this.releaseFormClaim(false);
  }

  /**
   * G13 AC-17: the queue refreshes every minute while the tab is visible,
   * and at once when it becomes visible again, so a colleague's claim shows
   * up without a click. Never while a form or a dialog is open.
   */
  private startQueuePolling(): void {
    if (typeof document === 'undefined') return;
    this.pollHandle = setInterval(() => this.pollQueue(), QUEUE_POLL_MS);
    this.visibilityHandler = () => this.pollQueue();
    document.addEventListener('visibilitychange', this.visibilityHandler);
  }

  private stopQueuePolling(): void {
    if (this.pollHandle !== null) {
      clearInterval(this.pollHandle);
      this.pollHandle = null;
    }
    if (typeof document !== 'undefined' && this.visibilityHandler) {
      document.removeEventListener('visibilitychange', this.visibilityHandler);
      this.visibilityHandler = null;
    }
  }

  /** One background refresh, if the tab is visible and nothing is open. */
  pollQueue(): void {
    if (!this.queueClaimEnabled() || this.pollPaused() || !this.selectedPharmacyId) return;
    if (typeof document !== 'undefined' && document.visibilityState !== 'visible') return;
    // The poll is also the dispenser's retry: actions return once the capabilities load.
    this.capabilities.refresh();
    this.loadWorkQueue(true);
  }

  /**
   * Drains the offline dispense queue against the live backend. Idempotent
   * on the wire — every queued request carries an idempotency_key the
   * backend (V94) deduplicates on, so a retry that races a successful
   * original POST is a no-op rather than a double dispense.
   */
  async replayQueue(): Promise<void> {
    if (!this.canAct) return;
    if (this.syncing()) return;
    this.syncing.set(true);
    try {
      const result = await this.offlineQueue.replayAll((req) =>
        firstValueFrom(this.svc.createDispense(req)).then((res) => res.data),
      );
      if (result.succeeded > 0) {
        // Two whole sentences rather than a concatenated tail: the
        // "still queued" clause does not sit in the same place in every
        // language.
        this.toast.success(
          result.failed > 0
            ? this.translate.instant(
                pluralKey('PHARMACY.OFFLINE_SYNCED_WITH_PENDING', result.succeeded),
                { count: result.succeeded, failed: result.failed },
              )
            : this.translate.instant(pluralKey('PHARMACY.OFFLINE_SYNCED', result.succeeded), {
                count: result.succeeded,
              }),
        );
        // Refresh the on-screen queue so the just-synced rows appear.
        this.loadRecentDispenses();
        this.loadWorkQueue();
      } else if (result.failed > 0) {
        this.toast.error(
          this.translate.instant(pluralKey('PHARMACY.OFFLINE_SYNC_FAILED', result.failed), {
            count: result.failed,
          }),
        );
      }
    } finally {
      this.syncing.set(false);
    }
  }

  private loadDispenseSettings(): void {
    this.svc.getDispenseSettings().subscribe({
      next: (res) => {
        this.readyForCollectionEnabled.set(!!res?.data?.readyForCollectionEnabled);
        const claimsOn = !!res?.data?.queueClaimEnabled;
        const wasOn = this.queueClaimEnabled();
        this.queueClaimEnabled.set(claimsOn);
        // The first load went out before the server answered; with claims on
        // and a remembered filter, list what the filter says.
        if (claimsOn && !wasOn && this.claimFilter() !== 'ALL' && this.selectedPharmacyId) {
          this.loadWorkQueue();
        }
      },
      error: () => {
        this.readyForCollectionEnabled.set(false);
        this.queueClaimEnabled.set(false);
      },
    });
  }

  private loadPharmacies(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    this.pharmaciesLoading.set(true);
    // QA D1347: every pharmacy (all pages), not the first 100.
    allRows((page, size) => this.svc.listStores(page, size)).subscribe({
      next: (list) => {
        this.pharmaciesLoading.set(false);
        this.pharmacies.set(list);
        this.pharmaciesLoaded.set(true);
        // The pharmacies answered: with none there is no queue to read, and nothing failed.
        if (list.length === 0) this.queueLoadFailed.set(false);
        if (list.length > 0) {
          this.selectedPharmacyId = list[0].id;
          this.loadWorkQueue();
          this.loadRecentDispenses();
          this.loadInventory();
          this.loadStockLots();
        }
      },
      error: () => {
        this.pharmaciesLoading.set(false);
        // QA r117: with no pharmacy the queue was never read; that is a failure, not an empty queue.
        this.queueLoadFailed.set(true);
        this.toast.error(this.translate.instant('PHARMACY.PHARMACIES_LOAD_FAILED'));
      },
    });
  }

  loadWitnessCandidates(): void {
    this.witnessLoading.set(true);
    this.svc.listWitnessCandidates().subscribe({
      next: (res) => {
        this.witnessCandidates.set(res?.data ?? []);
        this.witnessLoadFailed.set(false);
        this.witnessLoading.set(false);
      },
      error: () => {
        this.witnessCandidates.set([]);
        this.witnessLoadFailed.set(true);
        this.witnessLoading.set(false);
      },
    });
  }

  /** QA r117: « Réessayer » on a failed queue: the pharmacies first when they never loaded. */
  retryWorkQueue(): void {
    if (this.selectedPharmacyId) this.loadWorkQueue();
    else this.loadPharmacies();
  }

  /** QA r117: « Réessayer » on a failed read of the recent dispenses. */
  retryRecentDispenses(): void {
    this.loadRecentDispenses();
  }

  /**
   * @param quiet a background refresh (G13 polling): no loading bar, no
   *              error toast; the rows already on screen stay until it lands
   */
  loadWorkQueue(quiet = false, onLoaded?: () => void, onFailed?: () => void): void {
    if (!quiet) this.queueLoading.set(true);
    const filter = this.currentQueueFilter();
    const pageNumber = this.queuePage;
    const search = this.queueSearch.trim();
    const view = `${filter}|${pageNumber}|${search}`;
    // The poll, the visibility refresh, the post-claim reload, the settings
    // reload, the filter change and the search box all land here: only the latest request's
    // answer may be applied, never an older one that happens to arrive last.
    this.queueRequest?.unsubscribe();
    this.queueRequest = (
      search
        ? this.svc.getDispenseWorkQueue(pageNumber, 20, filter, undefined, search)
        : this.svc.getDispenseWorkQueue(pageNumber, 20, filter)
    ).subscribe({
      next: (res) => {
        this.queueLoading.set(false);
        // Belt and braces: an answer for a filter, page or term no longer shown is dropped.
        if (
          filter !== this.currentQueueFilter() ||
          pageNumber !== this.queuePage ||
          search !== this.queueSearch.trim()
        ) {
          return;
        }
        const page = res?.data;
        this.workQueue.set(page?.content ?? []);
        this.queueTotalPages = page?.totalPages ?? 0;
        this.queueSearchApplied.set(search);
        this.queueRowsView = view;
        this.queueLoaded.set(true);
        this.queueLoadFailed.set(false);
        onLoaded?.();
      },
      error: () => {
        this.queueLoading.set(false);
        // QA r117: the rows of the same view stay, marked as possibly out of date; the rows of
        // another filter, page or term would answer a question nobody asked, so they go and the
        // failure is all the list shows. Never the empty state: nothing was read.
        if (view !== this.queueRowsView) {
          this.workQueue.set([]);
          this.queueLoaded.set(false);
        }
        this.queueLoadFailed.set(true);
        if (!quiet) this.toast.error(this.translate.instant('PHARMACY.WORK_QUEUE_LOAD_FAILED'));
        onFailed?.();
      },
    });
  }

  /** QA D2319: a typed term searches from the first page, once the typing pauses. */
  onQueueSearchInput(): void {
    clearTimeout(this.queueSearchDelay);
    this.queueSearchDelay = setTimeout(() => this.runQueueSearch(), QUEUE_SEARCH_DELAY_MS);
  }

  /** Enter in the box, or the pause after typing: the queue is read again for the term, from page 1. */
  runQueueSearch(): void {
    clearTimeout(this.queueSearchDelay);
    this.queuePage = 0;
    this.loadWorkQueue();
  }

  clearQueueSearch(): void {
    if (!this.queueSearch) return;
    this.queueSearch = '';
    this.runQueueSearch();
  }

  /** The filter the queue is listed by: the chosen one when claims are on, else ALL. */
  private currentQueueFilter(): QueueClaimFilter {
    return this.queueClaimEnabled() ? this.claimFilter() : 'ALL';
  }

  // ── G13: work-queue claim ──

  /** All / Mine / Unclaimed; remembered for this viewer. */
  setClaimFilter(filter: QueueClaimFilter): void {
    if (filter === this.claimFilter()) return;
    this.claimFilter.set(filter);
    storeClaimFilter(filter);
    this.queuePage = 0;
    this.loadWorkQueue();
  }

  /** A colleague's active claim on the row, or null (none, or it is the caller's). */
  colleagueClaim(rx: WorkQueuePrescription): WorkQueueClaim | null {
    return rx.claim && !rx.claim.mine ? rx.claim : null;
  }

  /** The claim the confirm names: the freshest copy of the row, else the one clicked. */
  claimShownFor(rx: WorkQueuePrescription): WorkQueueClaim | null {
    const fresh = this.workQueue().find((row) => row.id === rx.id);
    return (fresh ?? rx).claim ?? null;
  }

  /** "Claim": say this pharmacist is preparing the row. */
  claimRow(rx: WorkQueuePrescription): void {
    if (!this.canAct) return;
    this.claimsKeptByChoice.set(rx.id, Infinity);
    this.svc
      .claimQueueRow(rx.id)
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: () => {
          this.keepClaimByChoice(rx.id);
          this.toast.success(this.translate.instant('PHARMACY.QUEUE_CLAIM.CLAIMED'));
          this.loadWorkQueue(true);
        },
        error: (err) => {
          this.claimsKeptByChoice.delete(rx.id);
          if (this.claimsLeftToChoice.delete(rx.id)) this.passOnOrReleaseStaleClaim(rx.id);
          this.claimRefused(err);
        },
      });
  }

  /** The claim on this row is now the pharmacist's own choice: closing the form no longer releases it. */
  private keepClaimByChoice(rowId: string): void {
    this.claimsKeptByChoice.set(rowId, ++this.choiceSeq);
    this.claimsLeftToChoice.delete(rowId);
    if (this.formClaimedRowId() === rowId) this.formClaimedRowId.set(null);
  }

  /** Whether a claim a dispense request made on this row is left to the pharmacist's own choice. */
  private leftToChoice(rowId: string): boolean {
    const confirmedAt = this.claimsKeptByChoice.get(rowId);
    if (confirmedAt === Infinity) this.claimsLeftToChoice.add(rowId);
    return confirmedAt !== undefined;
  }

  /**
   * Review of #1757: the server created a claim for a request sent at `sentAt` ({@link choiceSeq}): a
   * choice confirmed before that had lapsed. One made since, or still on its way, stands.
   */
  private forgetLapsedChoice(rowId: string, sentAt: number): void {
    if ((this.claimsKeptByChoice.get(rowId) ?? Infinity) <= sentAt) {
      this.claimsKeptByChoice.delete(rowId);
    }
  }

  /** "Release": let go of one's own claim. */
  releaseRow(rx: WorkQueuePrescription): void {
    if (!this.canAct) return;
    this.svc.releaseQueueRow(rx.id).subscribe({
      next: () => {
        this.claimsKeptByChoice.delete(rx.id);
        this.claimsLeftToChoice.delete(rx.id);
        if (this.formClaimedRowId() === rx.id) this.formClaimedRowId.set(null);
        this.toast.success(this.translate.instant('PHARMACY.QUEUE_CLAIM.RELEASED'));
        this.loadWorkQueue(true);
      },
      error: (err) => this.claimRefused(err),
    });
  }

  /** "Take over" on a colleague's row: ask first, naming the holder. */
  requestTakeOver(rx: WorkQueuePrescription): void {
    if (!this.canAct) return;
    // Review of #1750 (M2): a dialog opened over the queue is a new choice: a dispense claim still on
    // its way opens no form under it.
    this.selectionSeq++;
    this.claimAction.set({ rx, purpose: 'takeOver' });
  }

  cancelClaimAction(): void {
    this.claimAction.set(null);
  }

  /** The confirm said Take over: take the claim, then do what was asked. */
  confirmTakeOver(): void {
    if (!this.canAct) return;
    const action = this.claimAction();
    if (!action) return;
    this.claimSaving.set(true);
    const pharmacy = this.selectedPharmacyId;
    // Review of #1747: the take-over answers the confirm it was asked from. Dismissed meanwhile,
    // another pharmacy chosen or the page left, it opens nothing; a claim it made for a form that
    // will not open is let go.
    const stillAsked = () =>
      !this.destroyed && pharmacy === this.selectedPharmacyId && this.claimAction() === action;
    const sentAt = this.choiceSeq;
    this.svc
      .takeOverQueueRow(action.rx.id)
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: (res) => {
          this.claimSaving.set(false);
          if (!res?.data?.renewed) this.forgetLapsedChoice(action.rx.id, sentAt);
          if (!stillAsked()) {
            // Follow-up to #1750 (S1750-4): the claim the take-over made may now protect a form of
            // the same row reopened meanwhile (or a claim on its way for it): it is passed on, and
            // released only when nobody holds the row.
            if (action.purpose === 'dispense' && !res?.data?.renewed) {
              this.passOnOrReleaseStaleClaim(action.rx.id);
            }
            this.loadWorkQueue(true);
            return;
          }
          this.claimAction.set(null);
          if (action.purpose === 'dispense') {
            this.openFormFor(action.rx, !res?.data?.renewed);
          } else if (action.purpose === 'route') {
            this.router.navigate(['/pharmacy/stock-routing', action.rx.id]);
          } else {
            this.keepClaimByChoice(action.rx.id);
            this.toast.success(this.translate.instant('PHARMACY.QUEUE_CLAIM.TAKEN_OVER'));
            this.loadWorkQueue(true);
          }
        },
        error: (err) => {
          this.claimSaving.set(false);
          if (!stillAsked()) return;
          this.claimAction.set(null);
          this.claimRefused(err);
        },
      });
  }

  /** A claim call was refused: say why and show the queue as it now is. */
  private claimRefused(err: { status?: number; error?: { message?: string } }): void {
    this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.QUEUE_CLAIM.FAILED'));
    this.loadWorkQueue(true);
  }

  /** Lets go of the claim the form made, if any (not after a dispense: the server ended it). */
  private releaseFormClaim(reload: boolean): void {
    const rowId = this.formClaimedRowId();
    if (!rowId) return;
    this.formClaimedRowId.set(null);
    this.releaseClaimOf(rowId, reload);
  }

  private releaseClaimOf(rowId: string, reload: boolean): void {
    this.svc.releaseQueueRow(rowId).subscribe({
      next: () => {
        if (reload) this.loadWorkQueue(true);
      },
      // Best effort: an unreleased claim lapses on its own.
      error: () => undefined,
    });
  }

  private loadRecentDispenses(afterLoad?: () => void): void {
    if (!this.selectedPharmacyId) return;
    // Only the latest read's answer is applied: an older one landing late neither clears a newer
    // failure nor marks newer rows as out of date.
    const request = ++this.dispensesRequest;
    this.dispensesLoading.set(true);
    const pharmacyId = this.selectedPharmacyId;
    this.svc.listDispensesByPharmacy(pharmacyId, 0, 10).subscribe({
      next: (res) => {
        if (request !== this.dispensesRequest) {
          // The caller's follow-up (where the focus goes) is still owed; the rows are the newer read's.
          afterLoad?.();
          return;
        }
        // G15: a prepared fill has no dispensedAt yet; it sorts by when it
        // was prepared (coalesce(dispensedAt, createdAt)), newest first.
        this.recentDispenses.set(
          [...(res?.data?.content ?? [])].sort(
            (a, b) => eventTime(b.dispensedAt, b.createdAt) - eventTime(a.dispensedAt, a.createdAt),
          ),
        );
        this.dispensesLoading.set(false);
        this.dispensesPharmacyId = pharmacyId;
        this.dispensesLoadFailed.set(false);
        afterLoad?.();
      },
      error: () => {
        if (request !== this.dispensesRequest) return;
        this.dispensesLoading.set(false);
        // QA r117: the same pharmacy's rows stay, marked as possibly out of date; another
        // pharmacy's rows go. A failed read never says « Aucune dispensation enregistrée ».
        if (pharmacyId !== this.dispensesPharmacyId) this.recentDispenses.set([]);
        this.dispensesLoadFailed.set(true);
        this.toast.error(this.translate.instant('PHARMACY.RECENT_DISPENSES_LOAD_FAILED'));
      },
    });
  }

  private loadInventory(): void {
    if (!this.selectedPharmacyId) return;
    // QA D1347: every inventory item of the pharmacy (all pages), not the first 200.
    allRows((page, size) =>
      this.svc
        .listInventoryByPharmacy(this.selectedPharmacyId, page, size)
        .pipe(map((r) => r?.data)),
    ).subscribe({
      next: (items) => {
        this.inventoryItems.set(items);
      },
    });
  }

  /**
   * Tier 2 item 34 — real stock lots for the lot picker.
   *
   * The picker previously listed INVENTORY ITEMS and put their ids into
   * `form.stockLotId`, so the backend looked each one up in the stock-lot
   * table and returned 404. Choosing a lot could therefore never succeed,
   * which is why the expiry and drug-match holes V138 closes went unnoticed
   * for so long: in practice every dispense went through with no lot at all,
   * and so with no stock decrement either.
   *
   * QA D241: only the lots of the prescribed drug. The picker used to list
   * every lot of the pharmacy (morphine included) for any prescription.
   */
  private loadStockLots(): void {
    const rxId = this.selectedPrescription?.id;
    this.stockLots.set([]);
    if (!this.selectedPharmacyId || !rxId) {
      return;
    }
    this.svc.listDispensableLots(rxId, this.selectedPharmacyId).subscribe({
      next: (res) => {
        // A late answer for a prescription that is no longer open is dropped.
        if (this.selectedPrescription?.id !== rxId) return;
        this.stockLots.set(res?.data ?? []);
        this.preselectFefoLot();
      },
      error: () => this.stockLots.set([]),
    });
  }

  /**
   * Lots with stock left, shortest-dated first (FEFO), expired ones dropped.
   *
   * Filtering client-side is a convenience, not the control: the server
   * refuses an expired lot regardless of what this list shows.
   */
  readonly dispensableLots = computed(() =>
    this.stockLots()
      .filter((lot) => lot.remainingQuantity > 0 && !this.isExpired(lot))
      .filter((lot) => lotFitsOrderUnit(lot))
      .sort((a, b) => a.expiryDate.localeCompare(b.expiryDate)),
  );

  /**
   * QA D3940: the lots of the prescribed product (or an equivalent). Only
   * these are preselected, split across (FEFO) or offered first: a 250 mg lot
   * was preselected for a 500 mg order.
   */
  readonly prescribedLots = computed(() =>
    this.dispensableLots().filter((lot) => lot.productMatch !== 'SUBSTITUTE'),
  );

  /** QA D3940: lots of a substitute (same active ingredient and strength, another form). */
  readonly substituteLots = computed(() =>
    this.dispensableLots().filter((lot) => lot.productMatch === 'SUBSTITUTE'),
  );

  /** QA D3940: the chosen lot is a substitute: it leaves only as a recorded substitution. */
  readonly lotIsSubstitute = computed(() => this.selectedLot()?.productMatch === 'SUBSTITUTE');

  /** QA D3940: the substitution box was ticked by choosing a substitute lot (and is unticked with it). */
  private substitutionFromLot = false;

  /** QA D1163: the unit the open order was written in ("flacon", "comprimé"). */
  readonly orderUnit = signal<string | null>(null);

  /** QA D1163: lots of the drug counted in another unit than the order, kept off the list. */
  readonly otherFormLots = computed(
    () =>
      this.stockLots().filter(
        (lot) => lot.remainingQuantity > 0 && !lotFitsOrderUnit(lot) && !lot.packStanding,
      ).length,
  );

  /**
   * R116-P5-03: the first lot still counted in packs of the order's unit; its pack size is set in the form.
   * One the pharmacist can act on comes before a controlled one, which only the prescriber can resolve.
   */
  readonly packLot = computed(() => {
    const inPacks = this.stockLots().filter(
      (lot) =>
        lot.remainingQuantity > 0 &&
        !this.isExpired(lot) &&
        !lotFitsOrderUnit(lot) &&
        !!lot.packStanding,
    );
    return inPacks.find((lot) => lot.packStanding === 'SIZE_NEEDED') ?? inPacks[0];
  });

  /**
   * R116-P5-03: the units that leave the chosen lot for an order written in packs (« 3 plaquettes » is
   * 30 tablets), as the server will count them; null for any other order.
   */
  unitsLeaving(): number | null {
    const lot = this.selectedLot();
    const quantity = Number(this.form.quantityDispensed) || 0;
    const perPack = lot?.unitsPerOrderedPack;
    if (perPack) return exactDecimal(quantity * perPack);
    // R117-D-11: an order in mL of stock counted in bottles that state their volume leaves in whole
    // bottles (150 mL from bottles of 100 mL is 2), as the server will count them.
    const perContainer = Number(lot?.orderMeasurePerContainer) || 0;
    // Review of #1798: counted as the server's decimals count it (2.1 from 0.3 is 7, not 8).
    return perContainer > 0 ? wholeContainers(quantity, perContainer) : null;
  }

  /**
   * R117-D-12: the box is ticked on a lot of the very product prescribed. A substitution names another
   * product (the server refuses this one): the hint says to choose the lot of the product given instead.
   */
  substitutionNamesNoProduct(): boolean {
    const lot = this.selectedLot();
    return !!this.form.substitution && !!lot && lot.productMatch === 'PRESCRIBED';
  }

  /**
   * QA r117: the hint told the pharmacist to choose the lot of the product given in place, on a
   * list that held only the prescribed product. Whether the list offers a lot of another product.
   */
  substitutionChoiceOffered(): boolean {
    return this.dispensableLots().some((lot) => lot.productMatch !== 'PRESCRIBED');
  }

  /** R116-P5-03: who may set a pack size (InventoryController#setPackSize); a verifier dispenses and may not. */
  canSetPackSize(): boolean {
    return (
      this.capabilities.canWrite('stockWrite') &&
      this.roleContext.hasAnyActiveRoleExactly([
        'ROLE_PHARMACIST',
        'ROLE_STORE_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
      ])
    );
  }

  /** R116-P5-03: the stock is counted in units now: the lots, and the price of one unit, are read again. */
  onPackSizeSet(): void {
    this.loadInventory();
    this.loadStockLots();
  }

  /**
   * QA D964 / D1029: first expired, first out. The shortest-dated usable lot,
   * whatever the quantity (a larger fill is split: {@link fefoSplit});
   * pre-selected when the lots arrive, unless the pharmacist already chose.
   */
  fefoLot(): StockLotResponse | undefined {
    return fefoFirstLot(this.prescribedLots());
  }

  /**
   * QA D1029: the fill split across lots in expiry order, when the chosen lot
   * is the shortest-dated one and holds less than the quantity: the first lot
   * is emptied and the rest comes from the next. Empty when one lot covers it
   * (or the lots together cannot, which the server refuses as before). A
   * method, not a computed: it reads the quantity typed in the form.
   */
  fefoSplit(): FefoPart<StockLotResponse>[] {
    const chosen = this.selectedLot();
    const qty = Number(this.form.quantityDispensed) || 0;
    if (!chosen || chosen.id !== this.fefoLot()?.id || qty <= chosen.remainingQuantity) return [];
    // R116-P5-03: whole packs of the order do not empty a lot counted in units, so its next lot would need a
    // reason: such a fill is given lot by lot.
    if (chosen.unitsPerOrderedPack || chosen.orderMeasurePerContainer) return [];
    // An order with no stated quantity (or 0) counts one complete fill as the whole
    // order (the server's rule), so a first part would close it and refuse
    // the rest: such a fill is not split (the shortest lot, or a reason).
    if (!((this.selectedPrescription?.quantity ?? 0) > 0)) return [];
    const parts = fefoAllocation(this.prescribedLots(), qty);
    return parts.length > 1 ? parts : [];
  }

  private preselectFefoLot(): void {
    const lot = this.fefoLot();
    if (lot && !this.form.stockLotId) {
      this.form.stockLotId = lot.id;
      this.onLotChange();
    }
  }

  /**
   * QA D964 / D1029: a shorter-dated lot of the same item that still holds
   * stock (the server's FefoLotPolicy rule). While it exists, taking the
   * chosen lot needs a reason, whether or not the earlier lot could cover the
   * whole fill.
   */
  earlierLot(): StockLotResponse | undefined {
    return earlierLotWithStock(this.dispensableLots(), this.selectedLot());
  }

  /** QA D964: a FEFO skip with no reason keeps Dispense and Ready disabled. */
  fefoReasonMissing(): boolean {
    return !!this.earlierLot() && !this.form.fefoOverrideReason?.trim();
  }

  isExpired(lot: StockLotResponse): boolean {
    if (!lot?.expiryDate) return false;
    // QA D710: date-only comparison, and a lot is expired ON its expiry date,
    // the same rule as the server's receipt, pick, check and expiry report.
    return lot.expiryDate <= localIsoDate(new Date());
  }

  /** The lot currently chosen in the form, if any. */
  readonly selectedLot = computed(() =>
    this.stockLots().find((lot) => lot.id === this.selectedLotId()),
  );

  /**
   * Review of #1239 (QA D2675): what a one-step fill costs at the pharmacy's list price (the price
   * of the chosen lot's item, else of the order's medication); 0 when it is not priced. Nothing can
   * be paid on a fill that does not exist yet, so a priced one leaves « à facturer », with a reason.
   */
  oneStepCharge(): number {
    const lot = this.selectedLot();
    const item = lot
      ? this.inventoryItems().find((i) => i.id === lot.inventoryItemId)
      : this.inventoryItems().find(
          (i) =>
            !!this.form.medicationCatalogItemId &&
            i.medicationCatalogItemId === this.form.medicationCatalogItemId,
        );
    const price = Number(item?.unitPrice ?? 0);
    const quantity = this.unitsLeaving() ?? Number(this.form.quantityDispensed ?? 0);
    return price > 0 && quantity > 0 ? wholeFrancs(price, quantity) : 0;
  }

  /** The server refused a one-step fill as unpaid (a price it knows and this page does not). */
  readonly deferReasonAsked = signal(false);

  /**
   * Review of #1380 (F3): the medication of this one-step fill has no selling price at this pharmacy
   * and is not documented as free. It leaves only on a logged urgency override or an open stay.
   */
  oneStepUnpriced(): boolean {
    if (!this.form.pharmacyId) return false;
    const lot = this.selectedLot();
    if (!lot && !this.form.medicationCatalogItemId) return false;
    const item = lot
      ? this.inventoryItems().find((i) => i.id === lot.inventoryItemId)
      : this.inventoryItems().find(
          (i) => i.medicationCatalogItemId === this.form.medicationCatalogItemId,
        );
    // An item this page has not loaded is not judged here: the server's refusal says so (unpricedAsked).
    if (!item) return this.unpricedAsked();
    return !(Number(item.unitPrice ?? 0) > 0) && !item.freeOfChargeReason;
  }

  /** Review of #1380 (F3): the server refused the fill as unpriced (an item this page has not loaded). */
  readonly unpricedAsked = signal(false);

  /** The deferral choice is shown: the fill has a price here, or none, or the server refused it as unpaid. */
  oneStepNeedsDeferral(): boolean {
    return this.oneStepCharge() > 0 || this.deferReasonAsked() || this.oneStepUnpriced();
  }

  /** QA D654: the chosen lot is of a controlled substance, so the fill is witnessed. */
  readonly lotIsControlled = computed(() => {
    const lot = this.selectedLot();
    return (
      !!lot && this.inventoryItems().some((i) => i.id === lot.inventoryItemId && !!i.controlled)
    );
  });

  /** QA D654: a fill of a controlled substance from a lot, whose cancel is witnessed. */
  isControlledFill(d: DispenseResponse): boolean {
    return (
      !!d.stockLotId &&
      this.inventoryItems().some(
        (i) => !!i.controlled && i.medicationCatalogItemId === d.medicationCatalogItemId,
      )
    );
  }

  onLotChange(): void {
    const lotId = this.form.stockLotId ?? '';
    // Review of #1729: the label is the lot's document. Another lot cancels the previous lot's
    // label still on its way and clears its blocked-PDF offer, so lot A's barcode is never
    // printed for lot B.
    if (this.selectedLotId() !== lotId) this.documentContext.subjectChanged();
    this.selectedLotId.set(lotId);
    // A new lot invalidates a scan taken against the previous one.
    this.form.productScanValue = '';
    // QA D3940: a substitute lot is a substitution, with its reason; leaving it for the prescribed
    // product unticks what choosing it ticked.
    if (this.lotIsSubstitute()) {
      this.form.substitution = true;
      this.substitutionFromLot = true;
    } else if (this.substitutionFromLot) {
      this.form.substitution = false;
      this.substitutionFromLot = false;
    }
  }

  /** Open the printable label so the pharmacist has something to scan. */
  printLotLabel(): void {
    const lotId = this.form.stockLotId;
    if (!lotId) return;
    // QA D966: fetched with the session (the interceptors add /api and the
    // token), then opened for printing; a refusal is said, not a blank tab.
    this.printService
      .printPdf(this.svc.getStockLotLabel(lotId), printFileName('etiquette-lot', lotId))
      .subscribe({
        error: (err: unknown) =>
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY.PRINT_LABEL_FAILED'),
          ),
      });
  }

  onPharmacyChange(): void {
    // Review of #1729: another pharmacy is another subject. Its lot labels, still on their way or
    // blocked and offered, are let go before the form closes.
    this.documentContext.subjectChanged();
    // Review of #1750 (F2, F3): a claim or a lookup still on its way belongs to the previous
    // pharmacy: its pending flag is let go, and its answer decides nothing here.
    this.selectionSeq++;
    this.claimPendingToken = null;
    this.claimPendingRowId.set(null);
    for (const rowId of new Set(this.inheritedClaims.values())) {
      if (!this.leftToChoice(rowId)) this.releaseClaimOf(rowId, false);
    }
    this.inheritedClaims.clear();
    // Reset pagination and close any in-progress form — context is tied to pharmacy.
    this.queuePage = 0;
    this.closeForm();
    this.loadWorkQueue();
    this.loadRecentDispenses();
    this.loadInventory();
    this.loadStockLots();
  }

  /**
   * P-05: deep-link to stock-routing with the prescription ID pre-filled. This
   * removes the need for users to copy/paste a raw UUID into the routing form
   * when they discover an out-of-stock condition while dispensing.
   */
  routeFromQueue(rx: WorkQueuePrescription): void {
    if (!this.canAct) return;
    if (!rx?.id) return;
    // Review of #1750 (M2): a new choice (see requestTakeOver).
    this.selectionSeq++;
    // G13: routing a row a colleague is preparing takes it over; ask first.
    if (this.queueClaimEnabled() && this.colleagueClaim(rx)) {
      this.claimAction.set({ rx, purpose: 'route' });
      return;
    }
    this.router.navigate(['/pharmacy/stock-routing', rx.id]);
  }

  /**
   * G13 AC-17: Dispense claims the row first, then opens the form. A row a
   * colleague holds asks for a take-over (Take over / Cancel); a row that is
   * no longer claimable says why and stays closed; any other failure opens
   * the form anyway, since the claim is advisory.
   */
  selectPrescription(rx: WorkQueuePrescription): void {
    if (!this.canAct) return;
    // Review of #1750 (F3, F6): every new choice bumps the selection generation; a second click on
    // the row already open or already being claimed is not a new choice and keeps that claim.
    if (!this.queueClaimEnabled()) {
      this.selectionSeq++;
      this.openForm(rx);
      return;
    }
    // The row whose form is already open: nothing to do, and the claim the
    // form made stays the form's (a re-claim would come back renewed).
    if (this.showForm() && this.selectedPrescription?.id === rx.id) return;
    if (this.colleagueClaim(rx)) {
      this.selectionSeq++;
      this.claimAction.set({ rx, purpose: 'dispense' });
      return;
    }
    // A double click must not send a second claim: its renewed:true answer
    // would make the form forget the claim it made.
    // Follow-up to #1750 (S1750-5): only while that request is still the current choice; after a
    // colleague's row was chosen (its confirmation dismissed), choosing this row again is a new choice.
    if (this.claimPendingRowId() === rx.id && this.claimPendingSeq === this.selectionSeq) return;
    const seq = ++this.selectionSeq;
    this.claimPendingRowId.set(rx.id);
    this.claimPendingSeq = seq;
    const token = {};
    this.claimPendingToken = token;
    const pharmacy = this.selectedPharmacyId;
    // Review of #1747: the claim's answer opens the form only while this row is still the one the
    // pharmacist last chose, at the same pharmacy, on a page not left. A claim made for a row left
    // behind is let go; a refusal for it says nothing over the row now chosen.
    const stillChosen = () =>
      !this.destroyed &&
      pharmacy === this.selectedPharmacyId &&
      this.claimPendingToken === token &&
      seq === this.selectionSeq;
    // Review of #1750 (F2): every answer, stale or not, releases the pending flag it owns, so the
    // row can be chosen again.
    const releasePending = () => {
      if (this.claimPendingToken !== token) return;
      this.claimPendingToken = null;
      this.claimPendingRowId.set(null);
    };
    const sentAt = this.choiceSeq;
    this.svc
      .claimQueueRow(rx.id)
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: (res) => {
          const chosen = stillChosen();
          if (!res?.data?.renewed) this.forgetLapsedChoice(rx.id, sentAt);
          releasePending();
          const inherited = this.takeInheritance(token, rx.id, chosen);
          if (!chosen) {
            // Follow-up to #1750 (S1750-3): a claim this request made, or inherited from an earlier
            // one, is passed on to the row's current form or request, or released.
            if (!res?.data?.renewed || inherited) this.passOnOrReleaseStaleClaim(rx.id);
            return;
          }
          this.openFormFor(rx, !res?.data?.renewed || inherited);
        },
        error: (err) => {
          const chosen = stillChosen();
          releasePending();
          const inherited = this.takeInheritance(token, rx.id, chosen);
          if (!chosen) {
            if (inherited) this.passOnOrReleaseStaleClaim(rx.id);
            return;
          }
          this.dispenseClaimFailed(rx, err, inherited);
        },
      });
  }

  /**
   * Review of #1750 (M1): a claim created by an answer no longer chosen. The server holds one claim
   * per prescription and holder, so when the pharmacist has since chosen the same row again it is
   * that selection's claim: the open form of that row takes it, or the request still claiming it
   * inherits it. Only a claim nobody holds any more is released.
   */
  private passOnOrReleaseStaleClaim(rowId: string): void {
    // Review of #1754: after the page was left, no form or request here holds anything any more (a
    // form left open keeps showForm() true, and its destroy has already let go of what it owned): the
    // claim is released at once, unless the page opened since works on that row (S1750-12).
    const taken = this.destroyed
      ? this.leftToChoice(rowId) || this.claimCoordinator.offer(rowId)
      : this.acceptQueueClaim(rowId);
    if (!taken) this.releaseClaimOf(rowId, false);
  }

  /** Whether the row's claim is kept by choice, or is now held by its open form or its request on its way. */
  acceptQueueClaim(rowId: string): boolean {
    if (this.leftToChoice(rowId)) return true;
    if (this.showForm() && this.selectedPrescription?.id === rowId) {
      if (this.formClaimedRowId() !== rowId) this.formClaimedRowId.set(rowId);
      return true;
    }
    if (this.claimPendingRowId() === rowId && this.claimPendingToken) {
      this.inheritedClaims.set(this.claimPendingToken, rowId);
      return true;
    }
    return false;
  }

  /**
   * Follow-up to #1750 (S1750-3): whether the claim request `token` (for `rowId`) inherited a claim;
   * the inheritance is its to settle, so it is taken off the page's record here.
   *
   * S1750-13: the request of the current choice also takes what an earlier request for the same row
   * inherited and has not settled (A, B, A, B, A: the third A answering before the second), so its form
   * owns the claim and closing it releases it.
   */
  private takeInheritance(token: object, rowId: string, chosen: boolean): boolean {
    let inherited = false;
    for (const [holder, row] of [...this.inheritedClaims]) {
      if (row !== rowId || (holder !== token && !chosen)) continue;
      this.inheritedClaims.delete(holder);
      inherited = true;
    }
    return inherited;
  }

  /**
   * Opens the form on {@code rx}. Only now, with the new form actually
   * opening, is the previous form's own claim let go: a cancelled take-over
   * confirm or a refused claim leaves the open form and its claim alone.
   *
   * @param claimedByForm the claim call created the claim (renewed:false); the form still does not own
   *     it when the pharmacist also claimed the row by choice
   */
  private openFormFor(rx: WorkQueuePrescription, claimedByForm: boolean): void {
    const previous = this.formClaimedRowId();
    if (previous && previous !== rx.id) this.releaseClaimOf(previous, false);
    // A renewed answer for the row the form already claimed: still the form's claim.
    const owned = claimedByForm && !this.leftToChoice(rx.id);
    this.formClaimedRowId.set(owned || previous === rx.id ? rx.id : null);
    if (this.showForm() && this.selectedPrescription?.id === rx.id) return;
    this.openForm(rx);
  }

  /**
   * A 409 body carries the server's sentence, not its key, so the reloaded
   * row decides: a colleague's claim on it means "take over?", anything else
   * (gone from the queue, prepared meanwhile) means the form stays closed.
   *
   * @param inherited an earlier request's claim on this row was this request's to settle: the form
   *     opened anyway keeps it until it closes (S1750-11); when no form opens, it is let go
   */
  private dispenseClaimFailed(
    rx: WorkQueuePrescription,
    err: { status?: number; error?: { message?: string } },
    inherited: boolean,
  ): void {
    if (err?.status !== 409) {
      this.toast.error(this.translate.instant('PHARMACY.QUEUE_CLAIM.FAILED'));
      this.openFormFor(rx, inherited);
      return;
    }
    if (inherited) this.passOnOrReleaseStaleClaim(rx.id);
    const refused = () =>
      this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.QUEUE_CLAIM.FAILED'));
    // The visible list refreshes with its own filter; the decision does not
    // read it, because MINE / UNCLAIMED omit exactly the row a colleague has
    // just claimed.
    this.loadWorkQueue(true);
    const seq = this.selectionSeq;
    this.findQueueRowState(rx.id, 0, (fresh) => {
      // Review of #1747: the pharmacist opened something else while the row was looked up.
      // Review of #1750 (F3): or chose another row (a colleague's, whose take-over confirmation is
      // open), or changed pharmacy: the lookup decides nothing then.
      if (
        this.destroyed ||
        seq !== this.selectionSeq ||
        this.showForm() ||
        this.readyAction() ||
        this.claimPendingRowId() ||
        this.claimAction()
      )
        return;
      if (fresh && this.colleagueClaim(fresh) && !fresh.readyForCollection) {
        this.claimAction.set({ rx: fresh, purpose: 'dispense' });
      } else {
        refused();
      }
    });
  }

  /**
   * The row's current state, whatever filter is shown: walks the unfiltered
   * queue (ALL) page by page until it finds the row, runs out of pages or
   * reaches {@link QUEUE_LOOKUP_MAX_PAGES}. Null when not found (gone from
   * the queue) or on a failure.
   */
  private findQueueRowState(
    rowId: string,
    pageNumber: number,
    done: (row: WorkQueuePrescription | null) => void,
  ): void {
    this.svc.getDispenseWorkQueue(pageNumber, QUEUE_LOOKUP_PAGE_SIZE, 'ALL').subscribe({
      next: (res) => {
        const page = res?.data;
        const hit = page?.content?.find((row) => row.id === rowId);
        if (hit) {
          done(hit);
          return;
        }
        const next = pageNumber + 1;
        if (next < (page?.totalPages ?? 0) && next < QUEUE_LOOKUP_MAX_PAGES) {
          this.findQueueRowState(rowId, next, done);
        } else {
          done(null);
        }
      },
      error: () => done(null),
    });
  }

  /** QA D3942: the product a prepared fill holds (the fill's name), else the order's. */
  preparedProduct(rx: WorkQueuePrescription): string {
    return rx.readyForCollection?.medicationName || rx.medicationName || '';
  }

  /** QA D3942: the prepared fill is a recorded substitution for the order's product. */
  isSubstitutedReady(rx: WorkQueuePrescription): boolean {
    return !!rx.readyForCollection?.substitution;
  }

  /**
   * QA D3942: the queue says what was prepared when it is not named as the order is (a
   * substitution, or the catalogue product the order's free text was filled with).
   */
  preparedAsOther(rx: WorkQueuePrescription): boolean {
    const ready = rx.readyForCollection;
    if (!ready) return false;
    return (
      !!ready.substitution ||
      (!!ready.medicationName && !!rx.medicationName && ready.medicationName !== rx.medicationName)
    );
  }

  /** QA D1001: what is still owed on the order; the prescribed amount only when the server sent none. */
  remainingQuantity(rx: WorkQueuePrescription): number {
    return rx.remainingQuantity ?? rx.quantity ?? 0;
  }

  /** QA D1001: true when part of the order was already dispensed, so the queue shows both figures. */
  isPartlyDispensed(rx: WorkQueuePrescription): boolean {
    return (
      rx.remainingQuantity != null && rx.quantity != null && rx.remainingQuantity < rx.quantity
    );
  }

  /**
   * QA D1124 / D1089: why "Dispenser" (or, with `ready`, "Prêt") refuses,
   * shown next to the button; null when the fill may be sent. The buttons
   * are never silently disabled.
   */
  dispenseBlockReason(ready: boolean): string | null {
    const controlled = this.lotIsControlled();
    const named = !!this.form.witnessedBy;
    const unconfirmed = controlled && !this.dispWitnessConfirmed();
    // QA D1256 class (round 27): every gap on the first press (quantity, unit,
    // attestation, a split fill), not one per press.
    return joinReasons([
      // QA R110-04: "1e" reads as no quantity; the field says it is not a number (the shared check, which the
      // guard adds), and only that: never also "greater than zero".
      !(Number(this.form.quantityDispensed) > 0) &&
        !unreadableNumberIn(this.host.nativeElement, 'qtyDispensed') &&
        this.translate.instant('SUBMIT_GUARD.QUANTITY'),
      !this.form.unit?.trim() && this.translate.instant('SUBMIT_GUARD.UNIT'),
      !this.verifyAttested() && this.translate.instant('SUBMIT_GUARD.ATTESTATION'),
      // QA r99: a controlled fill waits for its witness, named and then confirmed.
      controlled && !named && this.translate.instant('SUBMIT_GUARD.WITNESS'),
      unconfirmed && named && this.translate.instant('SUBMIT_GUARD.WITNESS_CONFIRM'),
      ready && this.fefoSplit().length > 1 && this.translate.instant('SUBMIT_GUARD.READY_SPLIT'),
      // QA D3940: a substitution says why, and a substitute lot is one.
      (this.form.substitution || this.lotIsSubstitute()) &&
        !this.form.substitutionReason?.trim() &&
        this.translate.instant('SUBMIT_GUARD.SUBSTITUTION_REASON'),
    ]);
  }

  readonly review = signal<{ alerts: string[]; prescriberReason?: string } | null>(null);
  readonly reviewFailed = signal(false);

  private openForm(rx: WorkQueuePrescription): void {
    // Review of #1729: the form of another order (another patient's) on the same page: the lot
    // label asked from the previous form, still on its way, is cancelled.
    if (this.documentSubjectId !== rx.id) this.documentContext.subjectChanged();
    this.documentSubjectId = rx.id;
    this.selectedPrescription = rx;
    this.review.set(null);
    this.reviewFailed.set(false);
    const current = () => this.selectedPrescription === rx && this.form === openedForm;
    this.form = this.emptyForm();
    const openedForm = this.form;
    this.svc.reviewForDispense(rx.id).subscribe({
      next: (response) => {
        if (current()) this.review.set(response.data ?? null);
      },
      error: () => {
        if (current()) this.reviewFailed.set(true);
      },
    });
    this.form.prescriptionId = rx.id;
    this.form.patientId = rx.patient?.id ?? '';
    this.form.pharmacyId = this.selectedPharmacyId;
    this.form.medicationName = rx.medicationName ?? '';
    // QA D1141: the unit the order was written in (fills were saved without one).
    this.form.unit = rx.quantityUnit ?? '';
    this.orderUnit.set(rx.quantityUnit ?? null);
    // QA D432 then D1001: the fill starts at what is still owed on the order
    // (the server's ceiling), not at 0 and not at the full prescribed amount,
    // which a partly filled order refuses ("il reste au plus 10").
    const owed = this.remainingQuantity(rx);
    this.form.quantityRequested = owed;
    this.form.quantityDispensed = owed;
    this.form.dispensedBy = this.auth.currentProfile()?.id ?? '';
    this.verifyAttested.set(false);
    this.confirmedWitness.set(null);
    this.cdsAlerts.set([]);
    this.deferReasonAsked.set(false);
    this.unpricedAsked.set(false);
    this.allergyHold.set(null);
    this.showForm.set(true);
    this.loadStockLots();
  }

  /**
   * QA D512: the pharmacist's own verification of the prescription, sent as
   * `verifiedBy` (the server checks it is the session user). Without it the
   * server refuses the fill.
   */
  private attestedForm(): DispenseRequest {
    const body: DispenseRequest = { ...this.form };
    delete body.verifiedBy;
    if (!this.lotIsControlled()) {
      delete body.witnessedBy;
    }
    if (this.verifyAttested()) {
      body.verifiedBy = this.form.dispensedBy;
    }
    // QA D1102 class: the interaction override travels once the server asked for it.
    if (this.cdsAlerts().length > 0) {
      body.cdsOverrideReason = this.form.cdsOverrideReason?.trim();
    } else {
      delete body.cdsOverrideReason;
    }
    // QA D964: the reason travels only when a shorter-dated lot was skipped.
    if (this.earlierLot()) {
      body.fefoOverrideReason = this.form.fefoOverrideReason?.trim();
    } else {
      delete body.fefoOverrideReason;
    }
    // Policy rule 6: what an unpaid fill leaves on is added by the caller, once it is chosen.
    delete body.billingDeferralId;
    delete body.billingUrgencyReason;
    return body;
  }

  /**
   * Policy rule 6 (QA D2675): what a priced one-step fill leaves on. An empty object when nothing is
   * asked (no price here, or an inpatient item); null when the choice is not complete, which the
   * choice itself marks and says.
   */
  private oneStepDeferralChoice(): BillingDeferralChoice | null {
    if (!this.oneStepNeedsDeferral()) return {};
    const choice = this.oneStepDeferral();
    return choice ? choice.choice() : {};
  }

  /** The server refused the fill as unpaid: the deferral choice is shown for the next try. */
  private noteDeferReasonAsked(err: unknown): void {
    const fields = (err as { error?: { fieldErrors?: Record<string, unknown> } } | null)?.error
      ?.fieldErrors;
    if (fields && ('billingDeferralId' in fields || 'billingUrgencyReason' in fields)) {
      this.deferReasonAsked.set(true);
    }
    // Review of #1380 (F3): the pharmacy refused the fill as unpriced; it may leave on an urgency reason.
    if (fields && 'pharmacyId' in fields && this.oneStepCharge() === 0) {
      this.unpricedAsked.set(true);
    }
  }

  /** QA D654: refuses a controlled fill with no witness before the server does. */
  private missingWitness(): boolean {
    // QA D1089 class (round 19): the FEFO reason is asked for where it is
    // typed; a dead "Délivrer" button used to hide the message.
    if (this.fefoReasonMissing()) {
      refuseFields(
        this.host.nativeElement,
        ['fefoReason'],
        ['fefoReason'],
        this.translate.instant('PHARMACY.FEFO_REASON_REQUIRED'),
      );
      return true;
    }
    if (this.lotIsControlled() && !this.form.witnessedBy) {
      refuseFields(
        this.host.nativeElement,
        ['dispWitness'],
        ['dispWitness'],
        this.translate.instant('PHARMACY.WITNESS_REQUIRED'),
      );
      this.toast.error(this.translate.instant('PHARMACY.WITNESS_REQUIRED'));
      return true;
    }
    // QA r99: named is not confirmed; the server refuses it, so the form says so first.
    if (this.lotIsControlled() && !this.dispWitnessConfirmed()) {
      const message = this.translate.instant('SUBMIT_GUARD.WITNESS_CONFIRM');
      refuseFields(this.host.nativeElement, ['dispWitnessSecret'], ['dispWitnessSecret'], message);
      this.toast.error(message);
      return true;
    }
    return false;
  }

  /** Set when the page is left: an answer that arrives later applies to nothing on screen. */
  private destroyed = false;

  /**
   * Review of #1750 (F5): bumped when the session's identity ends (sign-out, or a support session
   * started or stopped). An answer asked for under the previous identity applies to nothing, and
   * says nothing: its message would name the previous identity's patient to the next one.
   */
  private identityGen = 0;
  private identitySubscription: Subscription | null = null;

  /**
   * Review of #1750 (F5): a request whose answer can name a patient ends when the identity does:
   * its callbacks never run under the next identity. The busy flags it held are let go by
   * {@link onIdentityEnded}.
   */
  private untilIdentityEnds<T>(): MonoTypeOperatorFunction<T> {
    return takeUntil(this.auth.identityEnded$ ?? NEVER);
  }

  /** The identity ended: answers still on their way are dropped (above); what they held is let go. */
  private onIdentityEnded(): void {
    this.identityGen++;
    this.selectionSeq++;
    this.claimPendingToken = null;
    this.claimPendingRowId.set(null);
    // Nothing is released under the next identity: those claims lapse on their own.
    this.inheritedClaims.clear();
    this.claimsKeptByChoice.clear();
    this.claimsLeftToChoice.clear();
    this.saving.set(false);
    this.readyActionSaving.set(false);
    this.handOverClaimOwner = null;
    this.handOverClaimSaving.set(false);
    // A take-over still on its way is dropped (untilIdentityEnds): its button is freed.
    this.claimSaving.set(false);
  }

  /**
   * Review of #1747 (the class of a late answer landing on the order now open): an answer belongs
   * to the order or prepared fill it was asked for. Captured when the request is sent, it says
   * whether that same dispense form or hand-over/cancel dialog (dispense) is still the one on
   * screen, at the same pharmacy, on a page not left. When it is not, the answer frees its button,
   * refreshes the lists and is said in a message naming the order ({@link orderLabel}), never applied
   * to the order now open.
   */
  private answerStillOnScreen(target: () => unknown): () => boolean {
    const pharmacy = this.selectedPharmacyId;
    const identity = this.identityGen;
    const id = target();
    return () =>
      !this.destroyed &&
      identity === this.identityGen &&
      pharmacy === this.selectedPharmacyId &&
      !!id &&
      target() === id;
  }

  /**
   * The dispense form being filled, or null when none is open. Opening a form for any order builds
   * a new one ({@link openForm}), so a fill answered after another order's form was opened no longer
   * finds its own. Review of #1750: a closed form (closed by hand, or by opening a hand-over or
   * cancel dialog) is not on screen either, though its object stays until the next one is built.
   */
  private readonly openFormOrder = (): DispenseRequest | null =>
    this.showForm() ? this.form : null;

  /**
   * Review of #1750: how a late answer names its order: the medication and the patient, as the
   * queue row and the dialog header on this page show them (else the patient's record number), so
   * two orders of the same medication are never mistaken for each other. Shown only to the
   * pharmacist, who sees that name on the page; never logged.
   */
  private orderLabel(
    medication: string | null | undefined,
    rx: WorkQueuePrescription | null | undefined,
  ): string {
    const who = personName(rx?.patient ?? null) || rx?.patient?.mrn?.trim() || '';
    // Follow-up to #1750 (S1750-6): two orders of the same patient and medication (another strength,
    // a renewal) are told apart by the dose and the date the order was written, as the queue shows
    // them (the order carries no number of its own, and a slice of its id is no reference).
    const dose = rx?.dosage?.trim();
    const written = rx?.createdAt
      ? this.translate.instant('PHARMACY.ORDER_WRITTEN', {
          date: displayDate(rx.createdAt, this.locale, 'dateTime'),
        })
      : '';
    const what = [medication?.trim(), dose].filter((part) => !!part).join(' ');
    return [what, who, written].filter((part) => !!part).join(', ');
  }

  /** The order of the prepared fill whose dialog is open, to name it in a late answer. */
  private readyOrderLabel(): string {
    const rx = this.readyAction()?.rx;
    return rx ? this.orderLabel(this.preparedProduct(rx), rx) : '';
  }

  /** The prepared fill whose hand-over or cancel dialog is open, or null. */
  private readonly openReadyDispense = (): string | null =>
    this.readyAction()?.rx.readyForCollection?.dispenseId ?? null;

  /**
   * Review of #1750: which dialog an answer was asked from: this opening of it. Each opening sets a
   * new readyAction object (openHandOver, openCancelReady) and nothing replaces it while the dialog
   * stays open, so a hand-over's answer never applies to the cancel dialog of the same fill, nor an
   * answer of a closed and reopened dialog to its new opening. Closing sets it to null.
   */
  private readonly openReadyDialog = (): object | null => this.readyAction();

  /**
   * A recorded or refused fill is never silent, whatever is on screen now: the pharmacist may be
   * holding the medicine. The message names the order ({@link orderLabel}).
   */
  private sayForOrder(order: string, message: string, ok: boolean): void {
    const text = this.translate.instant('PHARMACY.ANSWER_FOR_ORDER', { order, message });
    if (ok) this.toast.success(text);
    else this.toast.error(text);
  }

  /** An answer for an order no longer on screen: its lists are refreshed, nothing else changes. */
  private refreshAfterLateAnswer(): void {
    this.loadWorkQueue();
    this.loadRecentDispenses();
  }

  /** A refusal for an order no longer on screen, named; an allergy hold is said, not shown over the open order. */
  private sayRefusalForOrder(order: string, err: unknown, fallbackKey: string): void {
    if (allergyHoldRefusal(err)) {
      this.toast.error(this.translate.instant('PHARMACY.HOLD_FOR_ORDER', { order }));
      return;
    }
    this.sayForOrder(order, refusalReason(err) ?? this.translate.instant(fallbackKey), false);
  }

  submitDispense(): void {
    if (!this.canAct) return;
    if (this.missingWitness()) return;
    const deferral = this.oneStepDeferralChoice();
    if (deferral === null) return;
    const split = this.fefoSplit();
    if (split.length > 1) {
      this.submitSplitDispense(split, deferral);
      return;
    }
    this.saving.set(true);
    const onScreen = this.answerStillOnScreen(this.openFormOrder);
    const order = this.orderLabel(this.form.medicationName, this.selectedPrescription);
    this.svc
      .createDispense({ ...this.attestedForm(), ...deferral })
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: () => {
          this.saving.set(false);
          if (!onScreen()) {
            this.sayForOrder(order, this.translate.instant('PHARMACY.DISPENSE_SUCCESS'), true);
            this.refreshAfterLateAnswer();
            return;
          }
          this.toast.success(this.translate.instant('PHARMACY.DISPENSE_SUCCESS'));
          this.formClaimedRowId.set(null);
          this.showForm.set(false);
          this.selectedPrescription = null;
          this.loadWorkQueue();
          this.loadRecentDispenses();
        },
        error: (err) => {
          this.saving.set(false);
          if (!onScreen()) {
            this.sayRefusalForOrder(order, err, 'PHARMACY.DISPENSE_FAILED');
            this.refreshAfterLateAnswer();
            return;
          }
          if (this.showAllergyHold(err)) {
            return;
          }
          this.noteCdsAlerts(err);
          this.noteDeferReasonAsked(err);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY.DISPENSE_FAILED'),
          );
        },
      });
  }

  /**
   * QA D1555 / Policy 4: the patient's current allergies stop the drug (an allergy recorded after the
   * order was signed included). The server held the action for an authorized prescriber's review: its
   * card and who was notified. The pharmacist's own reason never releases it.
   */
  readonly allergyHold = signal<AllergyHold | null>(null);

  /** QA D1555 / Policy 4: shows the hold when `err` is the allergy hold; true when it did. */
  private showAllergyHold(err: unknown): boolean {
    const hold = allergyHoldRefusal(err);
    if (!hold) return false;
    this.allergyHold.set(hold);
    return true;
  }

  /** QA D1102 class: the alerts a refused fill came back with, kept for the override field. */
  private noteCdsAlerts(err: unknown): void {
    const cards = (err as { error?: { cdsAdvisories?: { summary?: string }[] } } | null)?.error
      ?.cdsAdvisories;
    if (Array.isArray(cards) && cards.length > 0) {
      this.cdsAlerts.set(cards.map((c) => c.summary ?? '').filter((s) => s.length > 0));
    }
  }

  /** The override reason is asked for and still empty: said before the server says it. */
  cdsOverrideMissing(): boolean {
    return this.cdsAlerts().length > 0 && !this.form.cdsOverrideReason?.trim();
  }

  /**
   * QA D1029: one fill per lot, in expiry order, so the shorter-dated lot is
   * emptied first. Sequential: the second fill is sent only once the first
   * is recorded (the order is then partly filled, and the next fill is FEFO
   * because the earlier lot is empty). If a later part fails, the parts
   * already recorded stand and the order shows what is still owed.
   */
  private async submitSplitDispense(
    parts: FefoPart<StockLotResponse>[],
    deferral: BillingDeferralChoice,
  ): Promise<void> {
    this.saving.set(true);
    const onScreen = this.answerStillOnScreen(this.openFormOrder);
    const order = this.orderLabel(this.form.medicationName, this.selectedPrescription);
    // Policy rule 6: the parts of one fill are one hand-over; each names the same deferral.
    const base: DispenseRequest = { ...this.attestedForm(), ...deferral };
    // Review of #1750 (F5): the parts belong to the identity that sent the first; once it ends, no
    // further part is sent and nothing is said (the busy flag is let go by onIdentityEnded). The run
    // listens for the end itself, for as long as it runs: the page may be left (and its own
    // listener closed) while a part is on its way, and the sign-out come after.
    const identity = this.identityGen;
    let runIdentityEnded = false;
    const runIdentity = this.auth.identityEnded$?.subscribe(() => (runIdentityEnded = true));
    const identityEnded = () => runIdentityEnded || identity !== this.identityGen;
    try {
      let recorded = 0;
      try {
        for (const [index, part] of parts.entries()) {
          if (identityEnded()) return;
          const body: DispenseRequest = {
            ...base,
            stockLotId: part.lot.id,
            quantityRequested: part.quantity,
            quantityDispensed: part.quantity,
          };
          delete body.fefoOverrideReason;
          // The product scan names one pack's lot: it is checked on the first part only.
          if (index > 0) delete body.productScanValue;
          await firstValueFrom(this.svc.createDispense(body).pipe(this.untilIdentityEnds()));
          recorded++;
        }
        if (identityEnded()) return;
        const done = this.translate.instant('PHARMACY.DISPENSE_SPLIT_SUCCESS', {
          count: parts.length,
        });
        if (onScreen()) this.toast.success(done);
        else this.sayForOrder(order, done, true);
      } catch (err) {
        if (identityEnded()) return;
        if (!onScreen()) {
          this.saving.set(false);
          this.sayRefusalForOrder(order, err, 'PHARMACY.DISPENSE_FAILED');
          this.refreshAfterLateAnswer();
          return;
        }
        // QA D1555 / Policy 4: held before any part was recorded: show the hold.
        if (recorded === 0 && this.showAllergyHold(err)) {
          this.saving.set(false);
          return;
        }
        const e = err as { error?: { message?: string } };
        this.toast.error(e?.error?.message ?? this.translate.instant('PHARMACY.DISPENSE_FAILED'));
        if (recorded === 0) {
          this.saving.set(false);
          return;
        }
      }
      if (!onScreen()) {
        this.saving.set(false);
        this.refreshAfterLateAnswer();
        return;
      }
      this.formClaimedRowId.set(null);
      this.saving.set(false);
      this.showForm.set(false);
      this.selectedPrescription = null;
      this.loadWorkQueue();
      this.loadRecentDispenses();
    } finally {
      runIdentity?.unsubscribe();
    }
  }

  /**
   * G15 AC-1: prepare the fill and text the patient that it is ready. Same
   * form as a dispense; the wristband is checked at hand-over, not here.
   */
  submitReady(): void {
    if (!this.canAct) return;
    if (this.missingWitness()) return;
    this.saving.set(true);
    // A prepared fill is paid (or leaves on a deferral) at hand-over, never here.
    const ready: DispenseRequest = { ...this.attestedForm(), patientScanValue: '' };
    const onScreen = this.answerStillOnScreen(this.openFormOrder);
    const order = this.orderLabel(this.form.medicationName, this.selectedPrescription);
    this.svc
      .markReady(ready)
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: () => {
          this.saving.set(false);
          if (!onScreen()) {
            this.sayForOrder(order, this.translate.instant('PHARMACY.READY_SUCCESS'), true);
            this.refreshAfterLateAnswer();
            return;
          }
          this.toast.success(this.translate.instant('PHARMACY.READY_SUCCESS'));
          this.formClaimedRowId.set(null);
          this.showForm.set(false);
          this.selectedPrescription = null;
          this.loadWorkQueue();
          this.loadRecentDispenses();
        },
        error: (err) => {
          this.saving.set(false);
          if (!onScreen()) {
            this.sayRefusalForOrder(order, err, 'PHARMACY.READY_FAILED');
            this.refreshAfterLateAnswer();
            return;
          }
          if (this.showAllergyHold(err)) {
            return;
          }
          this.noteCdsAlerts(err);
          this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.READY_FAILED'));
        },
      });
  }

  /** QA R97-15: the claim for the insurer's share was created from this dialog. */
  readonly handOverClaimCreated = signal(false);
  readonly handOverClaimSaving = signal(false);
  /** Review of #1750 (F4): the insurer-claim request that owns {@link handOverClaimSaving}. */
  private handOverClaimOwner: object | null = null;

  /**
   * QA R97-15: the message asked for a « demande de prise en charge » no button created. The claim is
   * a draft for the insurer's share (the server takes the amount from the plan's rules); it is sent
   * from the claims page.
   */
  createHandOverClaim(): void {
    const pay = this.handOverPayment();
    if (!this.canAct || !pay?.patientId || !pay.hospitalId || this.handOverClaimSaving()) return;
    // Review of #1747: the claim is built only from the payment status of the hand-over on screen.
    if (!pay.dispenseId || pay.dispenseId !== this.openReadyDispense()) return;
    const onScreen = this.answerStillOnScreen(this.openReadyDialog);
    const order = this.readyOrderLabel();
    const owner = {};
    this.handOverClaimOwner = owner;
    this.handOverClaimSaving.set(true);
    // Only the request that owns the busy flag clears it: an earlier hand-over's claim answering late
    // never re-enables the button of the claim now on its way.
    const releaseSaving = () => {
      if (this.handOverClaimOwner !== owner) return;
      this.handOverClaimOwner = null;
      this.handOverClaimSaving.set(false);
    };
    this.svc
      .createClaim({
        dispenseId: pay.dispenseId,
        patientId: pay.patientId,
        hospitalId: pay.hospitalId,
      })
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: () => {
          releaseSaving();
          if (!onScreen()) {
            this.sayForOrder(order, this.translate.instant('R97.HANDOVER.CLAIM_CREATED'), true);
            return;
          }
          this.handOverClaimCreated.set(true);
          this.toast.success(this.translate.instant('R97.HANDOVER.CLAIM_CREATED'));
        },
        error: (err) => {
          releaseSaving();
          const message = refusalReason(err) ?? this.translate.instant('R97.HANDOVER.CLAIM_FAILED');
          if (!onScreen()) {
            this.sayForOrder(order, message, false);
            return;
          }
          this.toast.error(message);
        },
      });
  }

  openHandOver(rx: WorkQueuePrescription): void {
    if (!this.canAct) return;
    // Review of #1750 (M2): a new choice (see requestTakeOver).
    this.selectionSeq++;
    this.closeForm();
    this.handOverScan = '';
    this.handOverDeferralAsked.set(false);
    this.handOverClaimCreated.set(false);
    this.handOverClaimOwner = null;
    this.handOverClaimSaving.set(false);
    this.handOverPayment.set(null);
    this.handOverPaymentFailed.set(false);
    this.readyAction.set({ kind: 'handOver', rx });
    const dispenseId = rx.readyForCollection?.dispenseId;
    if (dispenseId) {
      // Review of #1747: the payment status belongs to this hand-over; one answering after another
      // hand-over was opened never shows, nor feeds that one's insurer claim.
      const onScreen = this.answerStillOnScreen(this.openReadyDialog);
      this.money
        .dispensePaymentStatus(dispenseId)
        .pipe(this.untilIdentityEnds())
        .subscribe({
          next: (res) => {
            if (!onScreen()) return;
            const pay = res?.data ?? null;
            this.handOverPayment.set(
              pay && pay.dispenseId && pay.dispenseId !== dispenseId ? null : pay,
            );
          },
          error: () => {
            if (onScreen()) this.handOverPaymentFailed.set(true);
          },
        });
    }
  }

  /**
   * QA D2675, policy rule 6: an unpaid fill leaves on the account of an open stay, on a deferral
   * somebody else approved, or on a logged urgency override; the choice is shown then.
   */
  handOverNeedsDeferral(): boolean {
    const status = this.handOverPayment()?.status;
    // Review of #1380 (F3): an unpriced fill leaves only on an urgency override or an open stay.
    return status === 'UNPAID' || status === 'NOT_PRICED' || this.handOverDeferralAsked();
  }

  /** The server refused the hand-over as unpaid although the payment status was not (or could not be) read. */
  readonly handOverDeferralAsked = signal(false);

  openCancelReady(rx: WorkQueuePrescription): void {
    if (!this.canAct) return;
    // Review of #1750 (M2): a new choice (see requestTakeOver).
    this.selectionSeq++;
    this.closeForm();
    this.cancelReason = null;
    this.cancelCondition = null;
    this.cancelReadyWitness = undefined;
    this.readyAction.set({ kind: 'cancel', rx });
  }

  closeReadyAction(): void {
    this.readyAction.set(null);
  }

  /** G15 AC-4: the patient is at the counter; the optional scan is checked server-side. */
  confirmHandOver(): void {
    if (!this.canAct) return;
    const dispenseId = this.readyAction()?.rx.readyForCollection?.dispenseId;
    if (!dispenseId) return;
    const scan = this.handOverScan.trim();
    // Policy rule 6: null when the choice is not complete (the choice marks and says what is missing).
    let deferral: BillingDeferralChoice | null = {};
    if (this.handOverNeedsDeferral()) {
      const chooser = this.handOverDeferral();
      deferral = chooser ? chooser.choice() : {};
    }
    if (deferral === null) return;
    const body: { patientScanValue?: string } & BillingDeferralChoice = { ...deferral };
    if (scan) body.patientScanValue = scan;
    this.readyActionSaving.set(true);
    const onScreen = this.answerStillOnScreen(this.openReadyDialog);
    const order = this.readyOrderLabel();
    this.svc
      .handOver(dispenseId, body)
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: () => {
          if (onScreen()) {
            this.afterReadyAction('PHARMACY.HAND_OVER_SUCCESS');
            return;
          }
          this.readyActionSaving.set(false);
          this.sayForOrder(order, this.translate.instant('PHARMACY.HAND_OVER_SUCCESS'), true);
          this.refreshAfterLateAnswer();
        },
        error: (err) => {
          if (!onScreen()) {
            this.readyActionSaving.set(false);
            this.sayRefusalForOrder(order, err, 'PHARMACY.HAND_OVER_FAILED');
            this.refreshAfterLateAnswer();
            return;
          }
          // QA D1555 / Policy 4: an allergy recorded since the fill was prepared holds the hand-over.
          if (this.showAllergyHold(err)) {
            this.readyActionSaving.set(false);
            return;
          }
          const fields = (err as { error?: { fieldErrors?: Record<string, unknown> } } | null)
            ?.error?.fieldErrors;
          if (fields && ('billingDeferralId' in fields || 'billingUrgencyReason' in fields)) {
            this.handOverDeferralAsked.set(true);
          }
          this.readyActionFailed(err, 'PHARMACY.HAND_OVER_FAILED');
        },
      });
  }

  /** Review of #1285: a controlled fill that does not go back on sale is witnessed. */
  cancelReadyNeedsWitness(): boolean {
    const ready = this.readyAction()?.rx.readyForCollection;
    return !!ready?.controlled && !!this.cancelCondition && this.cancelCondition !== 'INTACT';
  }

  /** G15 AC-7: the stock goes back and the patient is told it is no longer ready. */
  confirmCancelReady(): void {
    if (!this.canAct) return;
    const dispenseId = this.readyAction()?.rx.readyForCollection?.dispenseId;
    if (!dispenseId) return;
    const ids = ['cancelReadyReason', 'cancelReadyCondition', 'cancelReadyWitness'];
    const missing = [
      ...(this.cancelReason ? [] : ['cancelReadyReason']),
      ...(this.cancelCondition ? [] : ['cancelReadyCondition']),
    ];
    if (missing.length > 0 || !this.cancelReason || !this.cancelCondition) {
      const message = this.translate.instant('PHARMACY.CANCEL_READY_CHOOSE');
      refuseFields(this.host.nativeElement, missing, ids, message);
      this.toast.error(message);
      return;
    }
    // Review of #1285: « stock manquant ou endommagé » is never an intact bag back on sale.
    if (this.cancelReason === 'STOCK_UNAVAILABLE' && this.cancelCondition === 'INTACT') {
      const message = this.translate.instant('PHARMACY.CANCEL_READY_NOT_INTACT');
      refuseFields(this.host.nativeElement, ['cancelReadyCondition'], ids, message);
      this.toast.error(message);
      return;
    }
    if (this.cancelReadyNeedsWitness() && !this.cancelReadyWitness) {
      const message = this.translate.instant('PHARMACY.WITNESS_REQUIRED');
      refuseFields(this.host.nativeElement, ['cancelReadyWitness'], ids, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], ids, '');
    this.readyActionSaving.set(true);
    const witness = this.cancelReadyNeedsWitness() ? this.cancelReadyWitness : undefined;
    const onScreen = this.answerStillOnScreen(this.openReadyDialog);
    const order = this.readyOrderLabel();
    this.svc
      .cancelReady(dispenseId, this.cancelReason, this.cancelCondition, witness)
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: () => {
          if (onScreen()) {
            this.afterReadyAction('PHARMACY.CANCEL_READY_SUCCESS');
            return;
          }
          this.readyActionSaving.set(false);
          this.sayForOrder(order, this.translate.instant('PHARMACY.CANCEL_READY_SUCCESS'), true);
          this.refreshAfterLateAnswer();
        },
        error: (err) => {
          if (onScreen()) {
            this.readyActionFailed(err, 'PHARMACY.CANCEL_READY_FAILED');
            return;
          }
          this.readyActionSaving.set(false);
          this.sayRefusalForOrder(order, err, 'PHARMACY.CANCEL_READY_FAILED');
          this.refreshAfterLateAnswer();
        },
      });
  }

  private afterReadyAction(successKey: string): void {
    this.readyActionSaving.set(false);
    this.readyAction.set(null);
    this.toast.success(this.translate.instant(successKey));
    this.loadWorkQueue();
    this.loadRecentDispenses();
  }

  private readyActionFailed(err: { error?: { message?: string } }, fallbackKey: string): void {
    this.readyActionSaving.set(false);
    this.toast.error(refusalReason(err) ?? this.translate.instant(fallbackKey));
  }

  /** Whole days a prepared fill has waited, for the queue's cue. */
  daysWaiting(rx: WorkQueuePrescription): number {
    const readyAt = rx.readyForCollection?.readyAt;
    if (!readyAt) return 0;
    return Math.max(0, Math.floor((Date.now() - eventTime(readyAt, null)) / DAY_MS));
  }

  /** Interpolation for an attention label: only READY_UNCOLLECTED has one. */
  attentionParams(rx: WorkQueuePrescription): Record<string, number> {
    return rx.attentionReason === 'READY_UNCOLLECTED' ? { days: this.daysWaiting(rx) } : {};
  }

  /**
   * QA D1069: every cancel opens the panel that asks why (the server refuses a
   * cancel without a reason; it voids the payment and returns the stock).
   * QA D654: a controlled fill also asks for the witness.
   */
  cancelDispense(id: string): void {
    if (!this.canAct) return;
    const fill = this.recentDispenses().find((d) => d.id === id);
    this.cancelWitnessId = undefined;
    this.dispenseCancelReason = '';
    this.cancelNeedsWitness.set(!!fill && this.isControlledFill(fill));
    this.cancelClosedCircuit = false;
    this.cancelClosedCircuitOffered.set(
      !!fill?.closedCircuitEligible &&
        !this.isControlledFill(fill) &&
        this.auth.hasAnyRole(['ROLE_PHARMACIST']),
    );
    this.cancelWitnessFor.set(id);
  }

  /** QA D654 / D1069: the cancel, once the reason (and for a controlled fill, the witness) is given. */
  confirmWitnessedCancel(): void {
    if (!this.canAct) return;
    const id = this.cancelWitnessFor();
    if (!id) return;
    const reason = this.dispenseCancelReason.trim();
    const missing = [
      !reason ? 'dispenseCancelReason' : null,
      this.cancelNeedsWitness() && !this.cancelWitnessId ? 'cancelWitness' : null,
    ].filter((f): f is string => f !== null);
    if (missing.length > 0) {
      // QA D1256 class (round 27): each blank field under its own message, and
      // both in the toast; it named only the first.
      const keys: Record<string, string> = {
        dispenseCancelReason: 'PHARMACY.CANCEL_REASON_REQUIRED',
        cancelWitness: 'PHARMACY.WITNESS_REQUIRED',
      };
      for (const id of Object.keys(keys)) {
        refuseFields(
          this.host.nativeElement,
          missing.filter((f) => f === id),
          [id],
          this.translate.instant(keys[id]),
        );
      }
      focusFirstInvalid(this.host.nativeElement, missing);
      this.toast.error(joinReasons(missing.map((f) => this.translate.instant(keys[f]))) ?? '');
      return;
    }
    this.sendCancel(id, reason, this.cancelNeedsWitness() ? this.cancelWitnessId : undefined);
  }

  private sendCancel(id: string, reason: string, witnessedBy?: string): void {
    const closedCircuit = this.cancelClosedCircuitOffered() && this.cancelClosedCircuit;
    this.svc
      .cancelDispense(id, reason, witnessedBy, closedCircuit)
      .pipe(this.untilIdentityEnds())
      .subscribe({
        next: () => {
          this.cancelWitnessFor.set(null);
          this.toast.success(this.translate.instant('PHARMACY.DISPENSE_CANCELLED'));
          // QA D1336 (round 29): the history reloads and the cancelled row's
          // button is gone; focus went to a look-alike button in the queue
          // (another patient's "Prendre en charge — Paracétamol"), where Enter
          // would claim it. The keyboard stays in this section: its heading.
          this.loadRecentDispenses(() =>
            focusWhenRendered(this.host.nativeElement, '#recent-dispenses-title'),
          );
          this.loadWorkQueue();
        },
        error: (err) =>
          this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.CANCEL_FAILED')),
      });
  }

  closeForm(): void {
    this.showForm.set(false);
    this.selectedPrescription = null;
    // G13: left without dispensing; the claim the form made is let go.
    this.releaseFormClaim(true);
  }

  prevPage(): void {
    if (this.queuePage > 0) {
      this.queuePage--;
      this.loadWorkQueue();
    }
  }

  nextPage(): void {
    if (this.queuePage < this.queueTotalPages - 1) {
      this.queuePage++;
      this.loadWorkQueue();
    }
  }

  getStatusClass(status: string): string {
    switch (status) {
      case 'COMPLETED':
        return 'badge-success';
      case 'PARTIAL':
        return 'badge-warning';
      case 'CANCELLED':
        return 'badge-danger';
      default:
        return 'badge-info';
    }
  }

  /**
   * Why this row is not a plain fill, or null for one that is.
   *
   * <p>`needsAttention` had been on the model since the backend added it and
   * no template read it, so every one of these cues — a back order, a
   * partner's refusal, an order sitting with a partner — reached the
   * pharmacist as an ordinary row. Never the raw reason: it is an enum
   * name, not a sentence.
   */
  attentionKey(rx: WorkQueuePrescription): string | null {
    if (!rx.needsAttention && !rx.attentionReason) return null;
    const match = QUEUE_ATTENTION_REASONS.find((r) => r.reason === rx.attentionReason);
    return match ? match.labelKey : UNRECOGNISED_ATTENTION.labelKey;
  }

  /**
   * Whether the row needs its own "the prescriber has answered" line.
   *
   * <p>False when the attention reason is ALREADY the clarification: with
   * nothing of higher precedence to report the backend derives both from the
   * same timestamp, and the row would say it twice. The line earns its place
   * exactly when a status or a back order has taken the single reason — which
   * is the case the cue exists for.
   */
  showsAnswerCue(rx: WorkQueuePrescription): boolean {
    return (
      !!rx.clarificationResolvedAt && this.attentionKey(rx) !== CLARIFICATION_RESOLVED_LABEL_KEY
    );
  }

  /**
   * The refill decision drives whether medication should be handed over at all,
   * so DENIED and PAUSED are styled as stop signals rather than neutral chips.
   */
  refillBadgeClass(status: RefillDecisionStatus): string {
    switch (status) {
      case 'APPROVED':
        return 'badge badge-success';
      case 'DENIED':
        return 'badge badge-danger';
      case 'PAUSED':
        return 'badge badge-warning';
      default:
        return 'badge badge-info';
    }
  }

  private emptyForm(): DispenseRequest {
    this.selectedLotId.set('');
    return {
      prescriptionId: '',
      patientId: '',
      pharmacyId: '',
      dispensedBy: '',
      medicationName: '',
      quantityRequested: 0,
      quantityDispensed: 0,
      patientScanValue: '',
      productScanValue: '',
    };
  }
}
