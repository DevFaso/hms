import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { reasonFieldRefusal } from '../../shared/reason-dialog/reason-refusal';
import { RoleContextService } from '../../core/role-context.service';
import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnDestroy,
  OnInit,
  ViewChild,
  computed,
  inject,
  signal,
} from '@angular/core';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Subject, Subscription, takeUntil } from 'rxjs';

import {
  FiveRightsCheck,
  MarVerificationRequest,
  MedicationAdministrationRequest,
  MarVerificationResponse,
  NurseMedicationTask,
  NurseTaskService,
} from '../../services/nurse-task.service';
import { ToastService } from '../../core/toast.service';
import { CdsCardListComponent } from '../../shared/cds-card/cds-card.component';
import { CdsCard } from '../../shared/cds-card/cds-card.model';
import { MedicationRoutePipe } from '../../shared/pipes/medication-route.pipe';
import { isServerTimeToday } from '../../shared/date-utils';
import {
  StrengthConflictAckComponent,
  StrengthConflictAnswer,
  strengthChangedRefusal,
  strengthConflictFields,
  strengthConflictGap,
  strengthConflictHeld,
  strengthConflictRefusal,
} from '../strength-conflict-ack/strength-conflict-ack.component';
import {
  ControlledDoseWaste,
  WitnessPickerComponent,
  wasteBlocksDose,
  wasteExceedsDrawn,
  wasteFields,
} from '../witness-picker/witness-picker.component';

import { RevealOnShowDirective } from '../../shared/a11y/reveal-on-show.directive';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { ReasonDialogComponent } from '../../shared/reason-dialog/reason-dialog.component';
import { MarDoseHistoryComponent } from '../mar-dose-history/mar-dose-history.component';
import { EARLY_DOSE_FIELD, earlyDoseDialogKeys, earlyDoseRefusal } from '../early-dose';
import { GIVEN_BEFORE_HOLD_REASON_FIELD, givenBeforeHoldRefusal } from '../given-before-hold';
import {
  AllergyHold,
  allergyHoldRefusal,
} from '../../shared/allergy-acknowledgement/allergy-acknowledgement';
import { AllergyHoldDialogComponent } from '../../shared/allergy-acknowledgement/allergy-hold-dialog.component';
import { AllergyReviewStateComponent } from '../../shared/allergy-acknowledgement/allergy-review-state.component';
import type { AllergyReviewState } from '../../shared/allergy-acknowledgement/allergy-acknowledgement';
import { toServerDateTime } from '../../shared/date-utils';
import { joinReasons } from '../../shared/required-fields';
import { DateTimeFieldComponent } from '../../shared/forms/date-time-field.component';
import { textMatches } from '../../shared/person-search';

type LoadState = 'loading' | 'ready' | 'empty' | 'error';
type ScanField = 'patient' | 'medication';

interface BarcodeDetectorLike {
  detect(source: ImageBitmapSource): Promise<{ rawValue: string }[]>;
}

interface BarcodeDetectorCtor {
  new (init?: { formats?: string[] }): BarcodeDetectorLike;
  getSupportedFormats?(): Promise<string[]>;
}

const FIVE_RIGHTS_ORDER: readonly FiveRightsCheck[] = ['PATIENT', 'DRUG', 'DOSE', 'ROUTE', 'TIME'];

const FIVE_RIGHTS_LABEL_KEYS: Record<FiveRightsCheck, string> = {
  PATIENT: 'EMAR.RIGHT.PATIENT',
  DRUG: 'EMAR.RIGHT.DRUG',
  DOSE: 'EMAR.RIGHT.DOSE',
  ROUTE: 'EMAR.RIGHT.ROUTE',
  TIME: 'EMAR.RIGHT.TIME',
};

/**
 * Inpatient eMAR five-rights barcode-scan loop (P1 #8).
 *
 * <p>Loads pending MAR tasks for the signed-in nurse, walks each one through
 * the bedside scan workflow (patient wristband → medication label → dose /
 * route confirm), then submits the verify call. The server is the source of
 * truth for whether the five rights pass; this component only mirrors the
 * outcomes for display. If any right fails the nurse must record an override
 * reason before recording GIVEN.
 */
@Component({
  selector: 'app-emar',
  standalone: true,
  imports: [
    DateTimeFieldComponent,
    DateTimePipe,
    SubmitGuardDirective,
    RevealOnShowDirective,
    CommonModule,
    FormsModule,
    TranslatePipe,
    ServerTimePipe,
    CdsCardListComponent,
    MedicationRoutePipe,
    WitnessPickerComponent,
    StrengthConflictAckComponent,
    ReasonDialogComponent,
    MarDoseHistoryComponent,
    AllergyHoldDialogComponent,
    AllergyReviewStateComponent,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './emar.component.html',
  styleUrl: './emar.component.scss',
})
export class EmarComponent implements OnInit, OnDestroy {
  private readonly roleContext = inject(RoleContextService);
  protected canDocumentCare(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_DOCTOR']);
  }

  protected readonly state = signal<LoadState>('loading');
  protected readonly tasks = signal<NurseMedicationTask[]>([]);
  protected readonly taskSearch = signal('');
  protected readonly visibleTasks = computed(() => {
    const term = this.taskSearch().trim();
    return this.tasks().filter(
      (task) => !term || [task.patientName, task.medication].some((v) => textMatches(v, term)),
    );
  });
  protected readonly pendingPharmacyCount = computed(
    () =>
      this.tasks().filter((task) => task.requiresPharmacistVerification && !task.pharmacistVerified)
        .length,
  );
  protected readonly patientCount = computed(
    () => new Set(this.tasks().map((task) => task.patientId)).size,
  );
  protected readonly activeTask = signal<NurseMedicationTask | null>(null);
  protected readonly selectedTaskHidden = computed(() => {
    const selected = this.activeTask();
    return !!selected && !this.visibleTasks().some((task) => task.id === selected.id);
  });

  protected readonly patientScan = signal('');
  protected readonly medicationScan = signal('');
  protected readonly doseScan = signal('');
  protected readonly routeScan = signal('');
  protected readonly overrideReason = signal('');
  /** QA D922: the second clinician who witnesses a controlled dose. */
  protected readonly witnessUserId = signal<string | null>(null);
  /** QA R97-28: the witness picked has confirmed themselves, and the confirmation still stands. */
  protected readonly witnessConfirmed = signal(false);
  /** QA R97-28: the quantity drawn and the quantity discarded for a controlled dose. */
  protected readonly doseWaste = signal<ControlledDoseWaste | null>(null);

  /** QA D1392: why the open panel closed: its order was withdrawn meanwhile. Stays until the next choice. */
  protected readonly orderGoneNotice = signal<string | null>(null);
  protected readonly verification = signal<MarVerificationResponse | null>(null);
  protected readonly verifyInFlight = signal(false);
  protected readonly administerInFlight = signal(false);
  protected readonly scannerActive = signal<ScanField | null>(null);
  protected readonly scannerError = signal<string | null>(null);

  protected readonly fiveRights = FIVE_RIGHTS_ORDER;
  protected readonly fiveRightsLabel = (k: FiveRightsCheck) =>
    this.translate.instant(FIVE_RIGHTS_LABEL_KEYS[k]);

  protected readonly canVerify = computed(() => {
    const t = this.activeTask();
    return (
      !!t &&
      this.patientScan().trim().length > 0 &&
      this.medicationScan().trim().length > 0 &&
      this.doseScan().trim().length > 0 &&
      this.routeScan().trim().length > 0
    );
  });

  /**
   * QA D799: the cross-reactivity advisory the prescriber saw, before the
   * dose is given. The bedside verify's answer is the fresher one (the
   * allergy list may have changed since the queue loaded); until then the
   * row's. QA D1563: a stop (a documented allergy) is acknowledged with a reason when Give is refused.
   */
  protected readonly allergyAdvisories = computed<CdsCard[]>(() => {
    const fromVerify = this.verification()?.cdsAdvisories;
    if (fromVerify) return fromVerify;
    return this.activeTask()?.cdsAdvisories ?? [];
  });

  /**
   * QA D1584: the allergy stop's review state, from the same answer as the cards above (the bedside
   * verify's when it ran, else the row's): the plan a CONTINUE gives the dose under, or the STOP.
   */
  protected readonly allergyReview = computed<AllergyReviewState | null>(() => {
    const verification = this.verification();
    if (verification?.cdsAdvisories) return verification.allergyReview ?? null;
    return this.activeTask()?.allergyReview ?? null;
  });

  protected readonly needsOverride = computed(() => {
    const v = this.verification();
    return !!v && !v.allPassed;
  });

  /**
   * Pharmacist verification outstanding (Tier 2 item 33). Distinct from a
   * failed five-rights check: the five rights are about this dose at this
   * bedside and a nurse may override them with a recorded reason, whereas
   * this one says nobody with a pharmacy qualification has looked at the
   * prescription yet. **There is no override for it here.** The server
   * refuses GIVEN regardless, so offering an override box would only
   * manufacture a reason for a refusal that is going to happen anyway.
   */
  protected readonly blockedPendingPharmacist = computed(() => {
    const t = this.activeTask();
    return !!t && !!t.requiresPharmacistVerification && !t.pharmacistVerified;
  });

  /** QA D922: a controlled drug is given only with a witness. */
  protected readonly needsWitness = computed(() => !!this.activeTask()?.controlledSubstance);

  /** What the nurse typed under the strength warning of the open dose. */
  protected readonly strengthAnswer = signal<StrengthConflictAnswer | null>(null);
  /**
   * The order's name and its catalogue item state two strengths: what the list said of the dose, or
   * what the bedside check has answered since (the order may have been corrected, or changed).
   */
  protected readonly strengthConflict = computed(() => {
    const task = this.activeTask();
    if (!task) return null;
    const refused = this.strengthRefusal();
    // The dose could not be read again after a refusal: what the screen knows of its strengths is
    // older than the order. No pair is shown until the bedside check is made again.
    if (this.strengthCheckAgain()) return null;
    // An answer the nurse has begun is to the pair she was shown: the block stays, with that pair,
    // whatever is read since. The server says if the order no longer states it.
    const held = strengthConflictHeld(this.strengthAnswer());
    if (held) {
      return {
        strengthConflict: true,
        controlledSubstance: !!task.controlledSubstance,
        ...held,
        refused,
      };
    }
    // The bedside check's answer when a check was made, a conflict or none: it is the later reading.
    // After a refusal the list was read again, and that is the later one.
    const source = this.strengthReadAgain() ? task : (this.verification() ?? task);
    if (!source.strengthConflict && !refused) return null;
    return {
      strengthConflict: true,
      controlledSubstance: !!task.controlledSubstance,
      strengthInName: source.strengthConflict ? (source.strengthInName ?? null) : null,
      strengthOfCatalogItem: source.strengthConflict
        ? (source.strengthOfCatalogItem ?? null)
        : null,
      strengthInNameToken: source.strengthConflict ? (source.strengthInNameToken ?? null) : null,
      strengthOfCatalogItemToken: source.strengthConflict
        ? (source.strengthOfCatalogItemToken ?? null)
        : null,
      refused,
    };
  });
  /** The open dose was read again from the list after a refusal: later than its bedside check. */
  private readonly strengthReadAgain = signal(false);
  /**
   * The open dose could not be read again after a refusal for its strengths (the read failed, or
   * the dose is no longer in the list): the nurse is asked to make the bedside check again.
   */
  protected readonly strengthCheckAgain = signal(false);
  /**
   * The server refused the open dose because its order changed since the screen read it (another
   * pair of strengths, or none any more): its own words. Nothing was recorded.
   */
  protected readonly strengthChanged = signal<string | null>(null);
  /** The server refused the open dose for a conflict the screen had not shown: its own words. */
  protected readonly strengthRefusal = signal<string | null>(null);
  /** Why the strength conflict holds a GIVEN dose, as a SUBMIT_GUARD key; null when it does not. */
  protected readonly strengthGap = computed(() =>
    strengthConflictGap(this.strengthConflict(), this.strengthAnswer()),
  );

  protected readonly canAdminister = computed(() => {
    if (!this.canDocumentCare()) return false;
    if (this.blockedPendingPharmacist()) return false;
    if (this.needsWitness() && (!this.witnessUserId() || !this.witnessConfirmed())) return false;
    // A quantity field that is not a number is never sent as "nothing stated".
    if (this.needsWitness() && wasteBlocksDose(this.doseWaste())) return false;
    if (this.strengthGap()) return false;
    const v = this.verification();
    if (!v) return false;
    if (v.allPassed) return true;
    return this.overrideReason().trim().length > 0;
  });

  /**
   * QA D1124: why "Record given" refuses, shown next to it; null when the
   * dose may be recorded. The button is never silently disabled.
   */
  protected administerBlockReason(): string | null {
    if (this.blockedPendingPharmacist()) {
      return this.translate.instant('EMAR.PHARMACIST_BLOCKED_TITLE');
    }
    const v = this.verification();
    // QA D1256 class (round 27): the witness and the five-rights check (or its
    // override reason) are said together, not one per press.
    const strength = this.strengthGap();
    return joinReasons([
      !!strength && this.translate.instant('SUBMIT_GUARD.' + strength),
      this.needsWitness() &&
        !this.witnessUserId() &&
        this.translate.instant('SUBMIT_GUARD.WITNESS'),
      this.needsWitness() &&
        !!this.witnessUserId() &&
        !this.witnessConfirmed() &&
        this.translate.instant('SUBMIT_GUARD.WITNESS_CONFIRM'),
      this.needsWitness() &&
        !!this.doseWaste()?.invalid &&
        this.translate.instant('SUBMIT_GUARD.WITNESS_QUANTITY'),
      this.needsWitness() &&
        wasteExceedsDrawn(this.doseWaste()) &&
        this.translate.instant('SUBMIT_GUARD.WITNESS_EXCEEDS'),
      !v && this.translate.instant('SUBMIT_GUARD.VERIFY_FIRST'),
      !!v &&
        !v.allPassed &&
        this.overrideReason().trim().length === 0 &&
        this.translate.instant('SUBMIT_GUARD.OVERRIDE_REASON'),
    ]);
  }

  @ViewChild('scannerVideo') protected scannerVideo?: ElementRef<HTMLVideoElement>;

  private readonly nurseTaskService = inject(NurseTaskService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly destroyed$ = new Subject<void>();
  private loadSub?: Subscription;
  private scanLoop?: ReturnType<typeof setTimeout>;
  private mediaStream?: MediaStream;

  ngOnInit(): void {
    this.loadTasks();
  }

  ngOnDestroy(): void {
    this.stopScanner();
    this.loadSub?.unsubscribe();
    this.destroyed$.next();
    this.destroyed$.complete();
  }

  /** QA D949: an overdue dose from another day shows its date, not the time alone. */
  protected isDueToday(dueTime: string | null | undefined): boolean {
    return isServerTimeToday(dueTime);
  }

  /**
   * QA D3941: the supply chip is information, never a filter; it is marked when
   * the ward may not have the medicine (nothing or only part supplied, out of
   * stock, a pharmacy question pending, or sent outside and not confirmed
   * supplied), so the nurse can ask before the round.
   */
  protected supplyNeedsAttention(task: NurseMedicationTask): boolean {
    return (
      task.supplyStatus === 'NOT_SUPPLIED' ||
      task.supplyStatus === 'PARTIALLY_SUPPLIED' ||
      task.supplyStatus === 'OUT_OF_STOCK' ||
      task.supplyStatus === 'PHARMACY_QUERY' ||
      task.supplyStatus === 'EXTERNAL_PENDING'
    );
  }

  protected loadTasks(): void {
    this.state.set('loading');
    this.loadSub?.unsubscribe();
    this.loadSub = this.nurseTaskService
      .getMedicationMAR({ status: 'PENDING' })
      .pipe(takeUntil(this.destroyed$))
      .subscribe({
        next: (tasks) => {
          this.tasks.set(tasks);
          this.state.set(tasks.length === 0 ? 'empty' : 'ready');
        },
        error: () => this.state.set('error'),
      });
  }

  private clearDoseRefusals(): void {
    this.earlyDose.set(null);
    this.earlyDoseError.set(null);
    this.givenBeforeHold.set(null);
    this.givenBeforeAt.set('');
    this.givenBeforeError.set(null);
    this.allergyHold.set(null);
  }

  protected selectTask(task: NurseMedicationTask): void {
    this.orderGoneNotice.set(null);
    this.clearDoseRefusals();
    this.activeTask.set(task);
    this.patientScan.set('');
    this.medicationScan.set('');
    // QA D1025: the nurse confirms the dose and the route she is about to
    // give; a prefilled prescribed value made "Bonne dose" and "Bonne voie"
    // pass without anyone checking. The prescription is shown beside them.
    this.doseScan.set('');
    this.routeScan.set('');
    this.overrideReason.set('');
    this.holdRefuseReason.set('');
    this.witnessUserId.set(null);
    this.witnessConfirmed.set(false);
    this.doseWaste.set(null);
    this.strengthAnswer.set(null);
    this.strengthRefusal.set(null);
    this.strengthChanged.set(null);
    this.strengthReadAgain.set(false);
    this.strengthCheckAgain.set(false);
    this.verification.set(null);
    this.scannerError.set(null);
    this.stopScanner();
  }

  /**
   * QA D1283 (round 27): where focus goes when this task's panel leaves (a
   * dose recorded closes it and reloads the queue): the task in the queue,
   * else the queue's first task (shared/a11y/focus-rescue.ts reads it).
   */
  protected focusReturnFor(task: NurseMedicationTask): string {
    return `[data-testid="emar-task-${task.id}"] || [data-testid="emar-queue"] button`;
  }

  protected closeTask(): void {
    this.activeTask.set(null);
    this.clearDoseRefusals();
    this.verification.set(null);
    this.stopScanner();
  }

  protected onScanInput(field: ScanField, value: string): void {
    if (field === 'patient') {
      if (this.patientScan() === value) return;
      this.patientScan.set(value);
    } else {
      if (this.medicationScan() === value) return;
      this.medicationScan.set(value);
    }
    this.invalidateVerification();
  }

  protected onDoseInput(value: string): void {
    if (this.doseScan() === value) return;
    this.doseScan.set(value);
    this.invalidateVerification();
  }

  protected onRouteInput(value: string): void {
    if (this.routeScan() === value) return;
    this.routeScan.set(value);
    this.invalidateVerification();
  }

  protected onOverrideInput(value: string): void {
    this.overrideReason.set(value);
  }

  /**
   * Drop the previous verification result whenever any input the server
   * matched against changes. Without this guard a nurse could verify, edit
   * the dose to something the prescription doesn't allow, then proceed to
   * GIVEN using the now-stale all-pass outcome.
   */
  private invalidateVerification(): void {
    if (this.verification() !== null) {
      this.verification.set(null);
    }
    if (this.overrideReason() !== '') {
      this.overrideReason.set('');
    }
  }

  protected verify(): void {
    if (!this.canDocumentCare()) return;
    const task = this.activeTask();
    if (!task || !this.canVerify()) return;
    // Capture the task id at call time. If the nurse switches to a different
    // task while this request is in-flight, a late response must not paint
    // the previous patient's outcomes onto the now-active row — that would
    // be a clinical safety hazard.
    const taskIdAtCall = task.id;
    const request: MarVerificationRequest = {
      patientScanValue: this.patientScan().trim(),
      medicationScanValue: this.medicationScan().trim(),
      doseScanValue: this.doseScan().trim(),
      routeScanValue: this.routeScan().trim(),
    };
    this.verifyInFlight.set(true);
    this.nurseTaskService
      .verifyMedication(taskIdAtCall, request)
      .pipe(takeUntil(this.destroyed$))
      .subscribe({
        next: (resp) => {
          if (this.activeTask()?.id !== taskIdAtCall) return;
          this.strengthReadAgain.set(false);
          this.strengthCheckAgain.set(false);
          this.verification.set(resp);
          this.verifyInFlight.set(false);
          if (resp.allPassed) {
            this.toast.success(this.translate.instant('EMAR.TOAST.ALL_RIGHTS_VERIFIED'));
            // QA D799: five rights passed is not "nothing to read" — the
            // cross-reactivity advisory is repeated next to the green toast.
            const advisory = resp.cdsAdvisories?.[0];
            if (advisory) this.toast.info(advisory.summary);
          } else {
            this.toast.error(
              this.translate.instant('EMAR.TOAST.RIGHTS_FAILED', {
                checks: resp.failedChecks.map((c) => this.fiveRightsLabel(c)).join(', '),
              }),
            );
          }
        },
        error: (err: HttpErrorResponse) => {
          if (this.activeTask()?.id !== taskIdAtCall) return;
          this.verifyInFlight.set(false);
          if (this.closeOnOrderChange(err)) return;
          this.toast.error(
            this.serverReason(err) ?? this.translate.instant('EMAR.TOAST.VERIFY_FAILED'),
          );
        },
      });
  }

  /** QA D1159: why the dose is held or refused; required for those two outcomes. */
  protected readonly holdRefuseReason = signal('');

  protected holdRefuseReasonMissing(): boolean {
    return this.holdRefuseReason().trim() === '';
  }

  protected administer(status: 'GIVEN' | 'HELD' | 'REFUSED'): void {
    const task = this.activeTask();
    if (!task) return;
    if (status === 'GIVEN' && !this.canAdminister()) return;
    // QA D1159: never a HELD/REFUSED record without its reason (the buttons' guard says so first).
    const holdReason = this.holdRefuseReason().trim();
    if (status !== 'GIVEN' && !holdReason) return;

    const payload: MedicationAdministrationRequest = { status };
    if (this.needsOverride() && status === 'GIVEN') {
      payload.overrideReason = this.overrideReason().trim();
    }
    if (status !== 'GIVEN') payload.note = holdReason;
    if (status === 'GIVEN') {
      Object.assign(
        payload,
        strengthConflictFields(this.strengthConflict(), this.strengthAnswer()),
      );
    }
    const witness = this.witnessUserId();
    if (status === 'GIVEN' && this.needsWitness() && witness) {
      payload.witnessUserId = witness;
      Object.assign(payload, wasteFields(this.doseWaste()));
    }
    this.sendAdministration(task.id, payload);
  }

  /**
   * QA D1210 (round 23): the dose the server refused as too soon after the
   * last one, with the server's reason (last dose, earliest next time). The
   * nurse may give it early with a reason, or go back.
   */
  protected readonly earlyDose = signal<{
    taskId: string;
    payload: MedicationAdministrationRequest;
    why: string;
  } | null>(null);

  /** QA D1265: an unreadable frequency's refusal has its own title and question. */
  protected readonly earlyDoseKeys = computed(() =>
    earlyDoseDialogKeys(this.activeTask()?.frequencyUnread),
  );

  /** The order is held for review: the refusal, and the dose to chart if it was given before the hold. */
  protected readonly givenBeforeHold = signal<{
    taskId: string;
    payload: MedicationAdministrationRequest;
    why: string;
  } | null>(null);
  protected readonly givenBeforeAt = signal('');
  /** Review of #1417 (r82 F2): the server refused the typed reason itself; shown in the dialog, which stays open. */
  protected readonly earlyDoseError = signal<string | null>(null);
  protected readonly givenBeforeError = signal<string | null>(null);

  protected confirmGivenBeforeHold(reason: string): void {
    const prior = this.givenBeforeHold();
    if (!prior || this.administerInFlight()) return;
    // No time is the server's to refuse, on its field, and the dialog says so.
    this.sendAdministration(prior.taskId, {
      ...prior.payload,
      givenBeforeHoldAt: this.givenBeforeAt() ? toServerDateTime(this.givenBeforeAt()) : undefined,
      givenBeforeHoldReason: reason,
    });
  }

  /**
   * QA D1563 / Policy 4: the patient's current allergies stop this drug (an allergy recorded after the
   * order was signed included). The server held the dose for an authorized prescriber's review: its
   * card and who was notified. The nurse's own reason never releases it; the dose can be held.
   */
  protected readonly allergyHold = signal<AllergyHold | null>(null);

  /** QA D1210: the same dose again, with the nurse's reason for giving it early. */
  protected confirmEarlyDose(reason: string): void {
    const early = this.earlyDose();
    if (!early || this.administerInFlight()) return;
    this.sendAdministration(early.taskId, { ...early.payload, earlyDoseReason: reason });
  }

  /** True when the server refused the reason a dialog sent: its dialog keeps open and shows why. */
  private keepReasonDialogOn(err: unknown, payload: MedicationAdministrationRequest): boolean {
    const early = payload.earlyDoseReason ? reasonFieldRefusal(err, EARLY_DOSE_FIELD) : null;
    if (early && this.earlyDose()) {
      this.earlyDoseError.set(early);
      return true;
    }
    const given = payload.givenBeforeHoldReason
      ? reasonFieldRefusal(err, GIVEN_BEFORE_HOLD_REASON_FIELD)
      : null;
    if (given && this.givenBeforeHold()) {
      this.givenBeforeError.set(given);
      return true;
    }
    return false;
  }

  private sendAdministration(taskId: string, payload: MedicationAdministrationRequest): void {
    if (!this.canDocumentCare()) return;
    const status = payload.status;
    this.administerInFlight.set(true);
    this.nurseTaskService
      .administerMedication(taskId, payload)
      .pipe(takeUntil(this.destroyed$))
      .subscribe({
        next: (recorded) => {
          this.administerInFlight.set(false);
          this.toast.success(
            this.translate.instant('EMAR.TOAST.RECORDED', {
              status: this.translate.instant(`EMAR.ADMIN_STATUS.${status}`),
            }),
          );
          // CR-03: the documented exposure counts this dose: a warning, the dose stands.
          for (const card of recorded?.cdsAdvisories ?? []) {
            if (card.indicator === 'warning') this.toast.warning(card.summary);
          }
          if (this.activeTask()?.id === taskId) this.closeTask();
          this.loadTasks();
        },
        error: (err: HttpErrorResponse) => {
          this.administerInFlight.set(false);
          if (this.activeTask()?.id !== taskId) {
            this.toast.error(
              this.serverReason(err) ?? this.translate.instant('EMAR.TOAST.ADMINISTER_FAILED'),
            );
            return;
          }
          // QA D1563 / Policy 4: held for the prescriber's review: show the card and who was notified.
          const allergy = allergyHoldRefusal(err);
          if (allergy) {
            this.allergyHold.set(allergy);
            return;
          }
          this.allergyHold.set(null);
          // Review of #1417 (r82 F2): a reason refused as too short keeps its dialog open, with the typed reason,
          // and the server's message under it.
          if (this.keepReasonDialogOn(err, payload)) return;
          const held = givenBeforeHoldRefusal(err);
          if (held) {
            this.givenBeforeError.set(null);
            this.givenBeforeHold.set({ taskId, payload, why: held });
            return;
          }
          this.givenBeforeHold.set(null);
          // QA D1210: too soon after the last dose. Say why and ask for the
          // reason to give it early, instead of a dead-end toast.
          const tooSoon = earlyDoseRefusal(err);
          if (tooSoon && !payload.earlyDoseReason) {
            this.earlyDoseError.set(null);
            this.earlyDose.set({ taskId, payload, why: tooSoon });
            return;
          }
          this.earlyDose.set(null);
          if (this.closeOnOrderChange(err)) return;
          // The order's strengths conflict and the screen did not ask (or asked less): the two fields
          // are shown at once, with the server's words.
          // Only for the dose that was sent: another dose opened since keeps what was typed under it.
          const stillOpen = this.activeTask()?.id === taskId;
          const strength = strengthConflictRefusal(err);
          if (strength && stillOpen) {
            this.strengthRefusal.set(strength);
            // The dose is read again: the block then shows both strengths, and says which pair it is.
            this.readOpenDoseAgain(taskId);
          }
          // The order changed since the screen read it: the answer was to a pair it no longer
          // states. Nothing of it is kept; the screen says so and reads the dose again.
          const changed = strengthChangedRefusal(err);
          if (changed && stillOpen) {
            this.strengthAnswer.set(null);
            this.strengthRefusal.set(null);
            this.strengthChanged.set(changed);
            this.readOpenDoseAgain(taskId);
          }
          // QA D233: a five-rights refusal carries its reason; show it.
          this.toast.error(
            this.serverReason(err) ?? this.translate.instant('EMAR.TOAST.ADMINISTER_FAILED'),
          );
        },
      });
  }

  /**
   * The open dose as the list says it now, without closing it or touching what was scanned or
   * typed: after a refusal for its strengths, which the order or its item may have changed. When
   * it cannot be read (the read fails, or the dose has left the list), the bedside check made
   * before is older than the order: it is dropped with its pair, and the nurse is asked to make it
   * again; its answer is then the later reading.
   */
  private readOpenDoseAgain(taskId: string): void {
    this.nurseTaskService
      .getMedicationMAR({ status: 'PENDING' })
      .pipe(takeUntil(this.destroyed$))
      .subscribe({
        next: (rows) => {
          // Only the open dose is read from it: the list on the screen is read by its own loader.
          const fresh = rows.find((row) => row.id === taskId);
          if (this.activeTask()?.id !== taskId) return;
          if (!fresh) {
            this.askBedsideCheckAgain();
            return;
          }
          this.activeTask.set(fresh);
          this.strengthCheckAgain.set(false);
          this.strengthReadAgain.set(true);
        },
        error: () => {
          if (this.activeTask()?.id === taskId) this.askBedsideCheckAgain();
        },
      });
  }

  /** The stale bedside check and what was typed under its pair are dropped; the screen asks for a new check. */
  private askBedsideCheckAgain(): void {
    this.verification.set(null);
    this.strengthAnswer.set(null);
    this.strengthReadAgain.set(false);
    this.strengthCheckAgain.set(true);
  }

  /**
   * QA D1392: a 409 says the order changed under this panel (the prescriber
   * withdrew it): no dose was recorded and no retry can help. The panel closes,
   * says why where it stood, and the queue is read again without that order.
   */
  private closeOnOrderChange(err: HttpErrorResponse): boolean {
    if (err.status !== 409) return false;
    this.closeTask();
    this.orderGoneNotice.set(
      this.serverReason(err) ?? this.translate.instant('EMAR.ORDER_NO_LONGER_ACTIVE'),
    );
    this.loadTasks();
    return true;
  }

  /** The server's own refusal message (a 4xx body), when it sent one. */
  private serverReason(err: HttpErrorResponse | null | undefined): string | null {
    if (!err || err.status < 400 || err.status >= 500) return null;
    const message = (err.error as { message?: unknown } | null)?.message;
    return typeof message === 'string' && message.trim() ? message.trim() : null;
  }

  /* ── Camera scanner (BarcodeDetector) ────────────────────────────────── */

  protected async startScanner(field: ScanField): Promise<void> {
    // Tear down any prior session first; otherwise tapping Scan for the
    // other field while the camera is already running would acquire a second
    // MediaStream and leak a still-running video track until ngOnDestroy.
    this.stopScanner();
    this.scannerError.set(null);
    const Detector = (globalThis as unknown as { BarcodeDetector?: BarcodeDetectorCtor })
      .BarcodeDetector;
    if (!Detector) {
      this.scannerError.set(this.translate.instant('EMAR.SCANNER_UNSUPPORTED'));
      return;
    }
    try {
      this.mediaStream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: 'environment' },
      });
      this.scannerActive.set(field);
      // Defer until template renders the video element.
      setTimeout(() => this.runDetectLoop(new Detector({ formats: ['qr_code', 'code_128'] })), 0);
    } catch {
      this.scannerError.set(this.translate.instant('EMAR.SCANNER_PERMISSION_DENIED'));
      this.stopScanner();
    }
  }

  protected stopScanner(): void {
    if (this.scanLoop != null) {
      clearTimeout(this.scanLoop);
      this.scanLoop = undefined;
    }
    if (this.mediaStream) {
      this.mediaStream.getTracks().forEach((t) => t.stop());
      this.mediaStream = undefined;
    }
    this.scannerActive.set(null);
  }

  private runDetectLoop(detector: BarcodeDetectorLike): void {
    const video = this.scannerVideo?.nativeElement;
    if (!video || !this.mediaStream) return;
    video.srcObject = this.mediaStream;
    video.play().catch(() => undefined);

    const tick = async () => {
      const field = this.scannerActive();
      if (!field || !video || !this.mediaStream) return;
      try {
        const codes = await detector.detect(video);
        if (codes.length > 0) {
          const value = codes[0].rawValue;
          this.onScanInput(field, value);
          this.toast.success(
            this.translate.instant('EMAR.TOAST.SCANNED', {
              field: this.translate.instant(
                field === 'patient' ? 'EMAR.SCAN_FIELD.PATIENT' : 'EMAR.SCAN_FIELD.MEDICATION',
              ),
              value: value.slice(0, 24),
            }),
          );
          this.stopScanner();
          return;
        }
      } catch {
        // ignore frame-level decode failures
      }
      this.scanLoop = setTimeout(tick, 250);
    };
    void tick();
  }
}
