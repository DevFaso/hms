import { allRows } from '../shared/all-pages';
import {
  Component,
  DestroyRef,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { finalize } from 'rxjs';
import { LabOrderResponse, LabService } from '../services/lab.service';
import { shortOrderCode } from '../shared/lab/order-code';
import { ORDER_STATUSES_AWAITING_SPECIMEN } from '../shared/lab/awaiting-specimen';
import {
  BEFORE_ORDER_REASON_MAX,
  beforeOrderReasonGiven,
  collectedBeforeOrder,
} from '../shared/lab/before-order';
import { ActivatedRoute } from '@angular/router';
import {
  GROWTH_RESULTS,
  INTERPRETATIONS,
  MicroCultureResponse,
  MicroCultureStatus,
  MicroGrowthResult,
  MicroService,
  MicroSusceptibilityInterpretation,
  MicroSusceptibilityMethod,
  SUSCEPTIBILITY_METHODS,
} from '../services/micro.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { toServerDateTime } from '../shared/date-utils';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { InlineSubFormDirective } from '../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../shared/a11y/inline-discard-ask.component';
import { ConfirmDialogComponent } from '../shared/confirm-dialog/confirm-dialog.component';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refuseFields } from '../shared/forms/invalid-fields';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';

/**
 * QA D4176 (r81): the culture form listed every lab order in scope (a potassium, a blood count, orders
 * already completed), and the server then refused the ones that are not cultures. Only an open order
 * of a culture definition takes a new culture report.
 */
const CLOSED_TO_A_NEW_CULTURE = new Set(['COMPLETED', 'CANCELLED', 'ENTERED_IN_ERROR']);

export function takesNewCulture(order: LabOrderResponse): boolean {
  return (
    order.labTestCulture === true &&
    !CLOSED_TO_A_NEW_CULTURE.has(order.status) &&
    // R117-D-06: as « New result », an order still waiting for its specimen is not offered.
    (!!order.labTestPointOfCare || !ORDER_STATUSES_AWAITING_SPECIMEN.has(order.status))
  );
}

/**
 * Microbiology workbench (P3 #19) — the lab-facing resulting surface:
 * create a culture on a lab order, record isolates and susceptibility rows,
 * finalize. A FINAL report only changes with a correction reason and shows
 * as CORRECTED afterwards; the panel enforces nothing silently — backend
 * refusals surface verbatim.
 */
@Component({
  selector: 'app-microbiology',
  standalone: true,
  imports: [
    DateTimeFieldComponent,
    ConfirmDialogComponent,
    ModalDialogDirective,
    SubmitGuardDirective,
    ServerTimePipe,
    DateTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
  ],
  templateUrl: './microbiology.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './microbiology.scss',
})
export class MicrobiologyComponent implements OnInit {
  private readonly destroyRef = inject(DestroyRef);
  private readonly microService = inject(MicroService);
  private readonly labService = inject(LabService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly roleContext = inject(RoleContextService);
  // Optional: the specs that build the page without a router still render it.
  private readonly route = inject(ActivatedRoute, { optional: true });

  readonly growthResults = GROWTH_RESULTS;
  readonly methods = SUSCEPTIBILITY_METHODS;
  readonly interpretations = INTERPRETATIONS;

  readonly loading = signal(true);
  readonly error = signal('');
  readonly cultures = signal<MicroCultureResponse[]>([]);
  readonly statusFilter = signal<MicroCultureStatus | ''>('');
  readonly selected = signal<MicroCultureResponse | null>(null);
  readonly editing = signal(false);

  /** Correction reason for mutations on a FINAL/CORRECTED report. */
  readonly correctionReason = signal('');

  /* Create-culture modal */
  readonly showCreateModal = signal(false);
  readonly creating = signal(false);
  readonly orders = signal<LabOrderResponse[]>([]);
  readonly ordersLoading = signal(false);
  readonly formOrderId = signal('');
  readonly formSpecimenSource = signal('');
  readonly formCollectedAt = signal('');
  /** Asked only when the collection time typed precedes the order. */
  readonly formBeforeOrderReason = signal('');
  readonly reasonMax = BEFORE_ORDER_REASON_MAX;
  readonly formBeforeOrder = computed(() =>
    collectedBeforeOrder(
      this.formCollectedAt(),
      this.orders().find((o) => o.id === this.formOrderId())?.orderDatetime,
    ),
  );
  readonly beforeOrderReasonMissing = computed(
    () => this.formBeforeOrder() && !beforeOrderReasonGiven(this.formBeforeOrderReason()),
  );
  readonly formGramStain = signal('');
  readonly formNotes = signal('');

  /* Culture edit (detail panel) */
  readonly editGrowthResult = signal<MicroGrowthResult | ''>('');
  readonly editGramStain = signal('');
  readonly editNotes = signal('');
  readonly savingCulture = signal(false);
  /** QA CX-009: correcting to no growth takes the organisms off; that is asked first. */
  readonly confirmingNoGrowth = signal(false);

  /* Isolate modal */
  readonly showIsolateModal = signal(false);
  readonly savingIsolate = signal(false);
  readonly isoOrganism = signal('');
  readonly isoCode = signal('');
  readonly isoQuantity = signal('');
  readonly isoNotes = signal('');

  /* Susceptibility modal (per isolate) */
  readonly showSuscModal = signal(false);
  readonly savingSusc = signal(false);
  readonly suscIsolateId = signal('');
  readonly suscAntibiotic = signal('');
  readonly suscMethod = signal<MicroSusceptibilityMethod | ''>('');
  readonly suscMic = signal('');
  readonly suscInterpretation = signal<MicroSusceptibilityInterpretation | ''>('');
  readonly suscNotes = signal('');

  readonly finalizing = signal(false);

  readonly selectedLocked = computed(() => {
    const culture = this.selected();
    return culture !== null && culture.status !== 'PRELIMINARY';
  });

  /**
   * Mirrors MicroCultureController.ENTRY_ROLES exactly. QA D3902: the laboratory only; a doctor,
   * nurse or midwife reads the report and never writes into it.
   */
  canResult(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_LAB_SCIENTIST',
      'ROLE_LAB_TECHNICIAN',
      'ROLE_LAB_MANAGER',
      'ROLE_LAB_DIRECTOR',
      'ROLE_QUALITY_MANAGER',
    ]);
  }

  /**
   * QA D3902: whether the selected report's edit controls are shown. A preliminary report is
   * edited by whoever enters results; a final one is corrected only by those who may finalize
   * (MicroCultureServiceImpl.CORRECTION_ROLES), and never by a clinician.
   */
  canEditSelected(): boolean {
    return this.canResult() && (!this.selectedLocked() || this.canFinalize());
  }

  /** Mirrors MicroCultureController.FINALIZE_ROLES exactly. */
  canFinalize(): boolean {
    return this.roleContext.hasAnyActiveRole([
      'ROLE_LAB_SCIENTIST',
      'ROLE_LAB_MANAGER',
      'ROLE_LAB_DIRECTOR',
    ]);
  }

  ngOnInit(): void {
    this.load();
    this.openCultureFromLink();
  }

  /** QA D4145 (r81, r82): the lab order's « Voir le rapport de culture » opens that report here. */
  private openCultureFromLink(): void {
    const cultureId = this.route?.snapshot?.queryParamMap?.get('culture');
    if (!cultureId) return;
    this.microService
      .get(cultureId)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (culture) => {
          if (culture) this.select(culture);
        },
        error: () => this.toast.error(this.translate.instant('MICRO.LOAD_FAILED')),
      });
  }

  /** QA D4145: the organisms a culture grew, for the list and the lab order. */
  organisms(culture: MicroCultureResponse): string {
    return (culture.isolates ?? [])
      .map((isolate) => isolate.organismName)
      .filter((name) => !!name)
      .join(', ');
  }

  load(): void {
    this.loading.set(true);
    this.error.set('');
    const status = this.statusFilter();
    // QA D1347: every culture the filter matches (all pages), not the 100 newest.
    allRows((page, size) => this.microService.list({ status: status || undefined, page, size }))
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => this.loading.set(false)),
      )
      .subscribe({
        next: (cultures) => {
          this.cultures.set(cultures);
          this.loading.set(false);
          const current = this.selected();
          if (current) {
            this.selected.set(cultures.find((c) => c.id === current.id) ?? null);
          }
        },
        error: (err) => {
          this.error.set(err?.error?.message ?? this.translate.instant('MICRO.LOAD_FAILED'));
          this.loading.set(false);
        },
      });
  }

  setFilter(status: MicroCultureStatus | ''): void {
    this.statusFilter.set(status);
    this.load();
  }

  beginEdit(): void {
    if (this.canEditSelected()) this.editing.set(true);
  }

  select(culture: MicroCultureResponse): void {
    this.editing.set(false);
    this.selected.set(culture);
    this.correctionReason.set('');
    this.editGrowthResult.set(culture.growthResult ?? '');
    this.editGramStain.set(culture.gramStain ?? '');
    this.editNotes.set(culture.notes ?? '');
  }

  closeDetail(): void {
    this.editing.set(false);
    this.selected.set(null);
  }

  /** The selected report is locked and no correction reason is present yet. */
  private missingCorrectionReason(): boolean {
    if (this.selectedLocked() && !this.correctionReason().trim()) {
      // QA D1305 (D1306 class): the reason box itself is marked and focused,
      // not only a toast.
      const message = this.translate.instant('MICRO.CORRECTION_REASON_REQUIRED');
      refuseFields(this.host.nativeElement, ['correction-reason'], ['correction-reason'], message);
      this.toast.error(message);
      return true;
    }
    refuseFields(this.host.nativeElement, [], ['correction-reason'], '');
    return false;
  }

  private reasonOrUndefined(): string | undefined {
    const reason = this.correctionReason().trim();
    return reason ? reason : undefined;
  }

  private applyUpdated(updated: MicroCultureResponse): void {
    const before = this.selected();
    this.selected.set(updated);
    this.correctionReason.set('');
    // QA CX-009: adding an organism can change the outcome. A form still reading the
    // old one would offer to remove that organism on the next save. Only what the
    // server changed moves: what the lab has typed and not saved stays.
    if (before?.growthResult !== updated.growthResult) {
      this.editGrowthResult.set(updated.growthResult ?? '');
    }
    this.cultures.set(this.cultures().map((c) => (c.id === updated.id ? updated : c)));
  }

  /* ── Create culture ────────────────────────────────────────────────── */

  openCreateModal(): void {
    this.formOrderId.set('');
    this.formSpecimenSource.set('');
    this.formCollectedAt.set('');
    this.formBeforeOrderReason.set('');
    this.formGramStain.set('');
    this.formNotes.set('');
    this.showCreateModal.set(true);
    this.ordersLoading.set(true);
    // QA D1347: every order in scope, not the 100 newest.
    this.labService.listOrders().subscribe({
      next: (orders) => {
        this.orders.set(orders.filter(takesNewCulture));
        this.ordersLoading.set(false);
      },
      error: () => {
        this.orders.set([]);
        this.ordersLoading.set(false);
        this.toast.error(this.translate.instant('MICRO.ORDERS_LOAD_FAILED'));
      },
    });
  }

  closeCreateModal(): void {
    if (this.creating()) return;
    this.showCreateModal.set(false);
  }

  /** Why Create is refused: the reason itself when one is typed and too short, else the blank fields. */
  createRefusal(): boolean | string {
    if (this.beforeOrderReasonMissing() && this.formBeforeOrderReason().trim())
      return this.translate.instant('LAB.BEFORE_ORDER.REQUIRED');
    return !this.formOrderId() || this.beforeOrderReasonMissing();
  }

  submitCreate(): void {
    if (!this.formOrderId()) {
      // QA D1305 (D1306 class): the order select is marked, not only a toast.
      const message = this.translate.instant('MICRO.ORDER_REQUIRED');
      refuseFields(this.host.nativeElement, ['create-order'], ['create-order'], message);
      this.toast.error(message);
      return;
    }
    // The Create button's guard says it (createRefusal).
    if (this.creating() || this.beforeOrderReasonMissing()) return;
    const early = this.formBeforeOrder();
    this.creating.set(true);
    this.microService
      .create({
        labOrderId: this.formOrderId(),
        specimenSource: this.formSpecimenSource() || undefined,
        // QA D777/D784: the picker gives local wall time; the server keeps UTC.
        collectedAt: this.formCollectedAt() ? toServerDateTime(this.formCollectedAt()) : undefined,
        collectedBeforeOrderReason: early ? this.formBeforeOrderReason().trim() : undefined,
        gramStain: this.formGramStain() || undefined,
        notes: this.formNotes() || undefined,
      })
      .subscribe({
        next: (created) => {
          this.creating.set(false);
          this.showCreateModal.set(false);
          this.toast.success(this.translate.instant('MICRO.CULTURE_CREATED'));
          this.load();
          this.select(created);
        },
        error: (err) => {
          this.creating.set(false);
          this.toast.error(err?.error?.message ?? this.translate.instant('MICRO.SAVE_FAILED'));
        },
      });
  }

  /* ── Culture edit + finalize ───────────────────────────────────────── */

  saveCulture(): void {
    const culture = this.selected();
    if (!culture || this.savingCulture() || this.missingCorrectionReason()) return;
    if (
      this.selectedLocked() &&
      this.editGrowthResult() === 'NO_GROWTH' &&
      culture.isolates.length > 0
    ) {
      this.confirmingNoGrowth.set(true);
      return;
    }
    this.sendCulture(culture, false);
  }

  confirmNoGrowth(): void {
    const culture = this.selected();
    if (!culture || this.savingCulture()) return;
    this.sendCulture(culture, true);
  }

  private sendCulture(culture: MicroCultureResponse, removeIsolates: boolean): void {
    this.savingCulture.set(true);
    this.microService
      .update(culture.id, {
        growthResult: this.editGrowthResult() || undefined,
        gramStain: this.editGramStain() || undefined,
        notes: this.editNotes() || undefined,
        correctionReason: this.reasonOrUndefined(),
        ...(removeIsolates ? { removeIsolates: true } : {}),
      })
      .subscribe({
        next: (updated) => {
          this.savingCulture.set(false);
          this.confirmingNoGrowth.set(false);
          this.toast.success(this.translate.instant('MICRO.CULTURE_SAVED'));
          this.applyUpdated(updated);
        },
        error: (err) => {
          this.savingCulture.set(false);
          this.confirmingNoGrowth.set(false);
          this.toast.error(err?.error?.message ?? this.translate.instant('MICRO.SAVE_FAILED'));
        },
      });
  }

  /**
   * Why the selected report cannot be finalised yet, as a translation key, or null when it can. The
   * server's own rule (MicroCultureServiceImpl.finalizeCulture), read on the saved report: a growth
   * outcome is recorded, and a growth names at least one organism. Pending growth is not an outcome.
   */
  readonly finalizeBlockedKey = computed(() => {
    const culture = this.selected();
    if (!culture || culture.status !== 'PRELIMINARY') return null;
    if (!culture.growthResult) return 'MICRO.FINALIZE_NEEDS_OUTCOME';
    if (culture.growthResult === 'GROWTH' && (culture.isolates ?? []).length === 0) {
      return 'MICRO.FINALIZE_NEEDS_ORGANISM';
    }
    return null;
  });

  /** A report finalised before the rule held it back: final or corrected, and no outcome on it. */
  finalWithoutOutcome(culture: MicroCultureResponse): boolean {
    if (culture.status === 'PRELIMINARY') return false;
    return (
      !culture.growthResult ||
      (culture.growthResult === 'GROWTH' && (culture.isolates ?? []).length === 0)
    );
  }

  async finalize(): Promise<void> {
    const culture = this.selected();
    if (!culture || this.finalizing()) return;
    const blocked = this.finalizeBlockedKey();
    if (blocked) {
      // Said before the request, on the growth field: the server would refuse it for the same reason.
      const message = this.translate.instant(blocked);
      refuseFields(this.host.nativeElement, ['edit-growth'], ['edit-growth'], message);
      this.toast.error(message);
      return;
    }
    if (
      !(await this.confirm.ask({
        titleKey: 'MICRO.FINALIZE',
        messageKey: 'MICRO.CONFIRM_FINAL',
        params: {
          patient: culture.patientName || '—',
          specimen:
            [culture.specimenSource, culture.specimenAccessionNumber].filter(Boolean).join(' · ') ||
            '—',
        },
      }))
    )
      return;
    if (this.selected() !== culture || this.finalizing() || this.finalizeBlockedKey()) return;
    this.finalizing.set(true);
    this.microService.finalize(culture.id).subscribe({
      next: (updated) => {
        this.finalizing.set(false);
        this.toast.success(this.translate.instant('MICRO.FINALIZED'));
        this.applyUpdated(updated);
      },
      error: (err) => {
        this.finalizing.set(false);
        this.toast.error(err?.error?.message ?? this.translate.instant('MICRO.SAVE_FAILED'));
      },
    });
  }

  /* ── Isolates ──────────────────────────────────────────────────────── */

  openIsolateModal(): void {
    if (this.missingCorrectionReason()) return;
    this.isoOrganism.set('');
    this.isoCode.set('');
    this.isoQuantity.set('');
    this.isoNotes.set('');
    this.showIsolateModal.set(true);
  }

  closeIsolateModal(): void {
    if (this.savingIsolate()) return;
    this.showIsolateModal.set(false);
  }

  submitIsolate(): void {
    const culture = this.selected();
    if (!culture) return;
    if (!this.isoOrganism().trim()) {
      // QA D1305 (D1306 class): the organism box is marked, not only a toast.
      const message = this.translate.instant('MICRO.ORGANISM_REQUIRED');
      refuseFields(this.host.nativeElement, ['iso-organism'], ['iso-organism'], message);
      this.toast.error(message);
      return;
    }
    if (this.savingIsolate()) return;
    this.savingIsolate.set(true);
    this.microService
      .addIsolate(culture.id, {
        organismName: this.isoOrganism().trim(),
        organismCode: this.isoCode() || undefined,
        growthQuantity: this.isoQuantity() || undefined,
        notes: this.isoNotes() || undefined,
        correctionReason: this.reasonOrUndefined(),
      })
      .subscribe({
        next: (updated) => {
          this.savingIsolate.set(false);
          this.showIsolateModal.set(false);
          this.toast.success(this.translate.instant('MICRO.ISOLATE_ADDED'));
          this.applyUpdated(updated);
        },
        error: (err) => {
          this.savingIsolate.set(false);
          this.toast.error(err?.error?.message ?? this.translate.instant('MICRO.SAVE_FAILED'));
        },
      });
  }

  async deleteIsolate(isolateId: string): Promise<void> {
    const culture = this.selected();
    if (!culture || this.missingCorrectionReason()) return;
    // QA CX-010: the correction reason says why, it does not ask whether.
    const confirmed = await this.confirm.ask({
      titleKey: 'MICRO.ISOLATE_REMOVE_CONFIRM',
      confirmKey: 'COMMON.REMOVE',
    });
    if (!confirmed) return;
    this.microService.deleteIsolate(culture.id, isolateId, this.reasonOrUndefined()).subscribe({
      next: (updated) => {
        this.toast.success(this.translate.instant('MICRO.ISOLATE_REMOVED'));
        this.applyUpdated(updated);
      },
      error: (err) => {
        this.toast.error(err?.error?.message ?? this.translate.instant('MICRO.SAVE_FAILED'));
      },
    });
  }

  /* ── Susceptibilities ──────────────────────────────────────────────── */

  openSuscModal(isolateId: string): void {
    if (this.missingCorrectionReason()) return;
    this.suscIsolateId.set(isolateId);
    this.suscAntibiotic.set('');
    this.suscMethod.set('');
    this.suscMic.set('');
    this.suscInterpretation.set('');
    this.suscNotes.set('');
    this.showSuscModal.set(true);
  }

  closeSuscModal(): void {
    if (this.savingSusc()) return;
    this.showSuscModal.set(false);
  }

  submitSusc(): void {
    const culture = this.selected();
    if (!culture) return;
    // QA D1256 class (round 27): the submit guard names the antibiotic and the
    // interpretation together and marks each; this used to refuse one per press.
    const interpretation = this.suscInterpretation();
    if (!this.suscAntibiotic().trim() || !interpretation) return;
    if (this.savingSusc()) return;
    this.savingSusc.set(true);
    this.microService
      .addSusceptibility(culture.id, this.suscIsolateId(), {
        antibioticName: this.suscAntibiotic().trim(),
        method: this.suscMethod() || undefined,
        micValue: this.suscMic() || undefined,
        interpretation,
        notes: this.suscNotes() || undefined,
        correctionReason: this.reasonOrUndefined(),
      })
      .subscribe({
        next: (updated) => {
          this.savingSusc.set(false);
          this.showSuscModal.set(false);
          this.toast.success(this.translate.instant('MICRO.SUSCEPTIBILITY_ADDED'));
          this.applyUpdated(updated);
        },
        error: (err) => {
          this.savingSusc.set(false);
          this.toast.error(err?.error?.message ?? this.translate.instant('MICRO.SAVE_FAILED'));
        },
      });
  }

  async deleteSusceptibility(isolateId: string, susceptibilityId: string): Promise<void> {
    const culture = this.selected();
    if (!culture || this.missingCorrectionReason()) return;
    // QA CX-010: the correction reason says why, it does not ask whether.
    const confirmed = await this.confirm.ask({
      titleKey: 'MICRO.SUSCEPTIBILITY_REMOVE_CONFIRM',
      confirmKey: 'COMMON.REMOVE',
    });
    if (!confirmed) return;
    this.microService
      .deleteSusceptibility(culture.id, isolateId, susceptibilityId, this.reasonOrUndefined())
      .subscribe({
        next: (updated) => {
          this.toast.success(this.translate.instant('MICRO.SUSCEPTIBILITY_REMOVED'));
          this.applyUpdated(updated);
        },
        error: (err) => {
          this.toast.error(err?.error?.message ?? this.translate.instant('MICRO.SAVE_FAILED'));
        },
      });
  }

  /* ── Labels ────────────────────────────────────────────────────────── */

  statusLabel(status: MicroCultureStatus): string {
    return this.translate.instant(`MICRO.STATUS_${status}`);
  }

  growthLabel(growth: MicroGrowthResult | null): string {
    return this.translate.instant(growth ? `MICRO.GROWTH_${growth}` : 'MICRO.GROWTH_PENDING');
  }

  methodLabel(method: MicroSusceptibilityMethod | null): string {
    return method ? this.translate.instant(`MICRO.METHOD_${method}`) : '—';
  }

  interpLabel(interpretation: MicroSusceptibilityInterpretation): string {
    return this.translate.instant(`MICRO.INTERP_${interpretation}`);
  }

  orderLabel(order: LabOrderResponse): string {
    const patient = order.patientFullName || '—';
    const test = order.labTestName || order.labTestCode || '—';
    return `${patient} — ${test}`;
  }

  /** QA D4176: the order's own number, which tells two orders of one patient for the same test apart. */
  readonly shortOrderCode = shortOrderCode;
}
