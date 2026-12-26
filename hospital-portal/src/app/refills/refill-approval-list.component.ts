import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { PharmacyEyebrowComponent } from '../shared/pharmacy-eyebrow/pharmacy-eyebrow.component';
import { allRows } from '../shared/all-pages';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnInit,
  inject,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Observable } from 'rxjs';

import {
  RefillApprovalService,
  RefillRequest,
  RefillStatus,
} from '../services/refill-approval.service';
import { ToastService } from '../core/toast.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { refuseFields } from '../shared/forms/invalid-fields';
import { refusalReason, refusedFieldReasons } from '../shared/refusal-reason';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { RuleStatusComponent } from '../shared/rule-status/rule-status.component';
import { CdsCardListComponent } from '../shared/cds-card/cds-card.component';
import { CdsCard } from '../shared/cds-card/cds-card.model';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { CountUnitPipe } from '../shared/pipes/count-unit.pipe';
import { MedicationRoutePipe } from '../shared/pipes/medication-route.pipe';
import { PluralPipe } from '../shared/i18n/plural';
import { RevealOnShowDirective } from '../shared/a11y/reveal-on-show.directive';
import { TreatmentDurationPipe } from '../shared/treatment-duration';

const STATUS_FILTERS: { value: RefillStatus | 'ALL'; labelKey: string }[] = [
  { value: 'REQUESTED', labelKey: 'REFILLS.STATUS_REQUESTED' },
  { value: 'PAUSED', labelKey: 'REFILLS.STATUS_PAUSED' },
  { value: 'APPROVED', labelKey: 'REFILLS.STATUS_APPROVED' },
  { value: 'DENIED', labelKey: 'REFILLS.STATUS_DENIED' },
  { value: 'ALL', labelKey: 'REFILLS.STATUS_ALL' },
];

/** Statuses the prescriber can still act on — drives which cards show the action row. */
const OPEN_STATUSES: RefillStatus[] = ['REQUESTED', 'PAUSED'];

/** The id of a card's notes box (refused blank on a refusal or a hold). */
function notesFieldId(refillId: string): string {
  return `refill-notes-${refillId}`;
}

/** The id of the box where a critical finding's approval is justified. */
function checksReasonFieldId(refillId: string): string {
  return `refill-checks-reason-${refillId}`;
}

/** The prefix of the token the server puts on each finding of a refused approval. */
const CHECKS_TOKEN_PREFIX = 'renewal:';
/** The server's minimum for a clinical override reason: ten characters that are not spaces. */
const CHECKS_REASON_MIN = 10;

/**
 * QA R117 RT-K: what the server found when « Approuver » was pressed (the checks a prescription runs:
 * interactions, duplicates, dose, the allergies recorded since).
 */
interface RenewalChecks {
  /** The findings, as the server worded them. */
  cards: CdsCard[];
  /** What the server said about them. */
  message: string | null;
  /**
   * The token to send back to approve on these findings; null when nothing sent back can approve
   * (an allergy conflict to review on the order first, a dose above an absolute maximum).
   */
  token: string | null;
  /**
   * The approval is justified in writing: a critical finding, or one the signature of a prescription
   * holds whatever its colour (a reason at the signature, a dose under review). The server asks the same.
   */
  needsReason: boolean;
}

@Component({
  selector: 'app-refill-approval-list',
  standalone: true,
  imports: [
    DateTimePipe,
    PharmacyEyebrowComponent,
    RuleStatusComponent,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    RouterLink,
    TranslateModule,
    CdsCardListComponent,
    PatientSafetyHeaderComponent,
    CountUnitPipe,
    MedicationRoutePipe,
    PluralPipe,
    TreatmentDurationPipe,
    RevealOnShowDirective,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './refill-approval-list.component.html',
  styleUrls: ['./refill-approval-list.component.scss'],
})
export class RefillApprovalListComponent implements OnInit {
  protected readonly statusFilters = STATUS_FILTERS;
  protected readonly activeFilter = signal<RefillStatus | 'ALL'>('REQUESTED');
  protected readonly refills = signal<RefillRequest[]>([]);
  protected readonly loading = signal(false);
  protected readonly loadError = signal(false);
  protected readonly busyId = signal<string | null>(null);
  protected decisionNotes: Record<string, string> = {};
  /** QA R117 RT-K: the findings shown for a request whose approval the server answered with them. */
  protected readonly checks = signal<Record<string, RenewalChecks>>({});
  protected checksReasons: Record<string, string> = {};

  private readonly service = inject(RefillApprovalService);
  private readonly confirm = inject(ConfirmService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  ngOnInit(): void {
    this.loadRefills();
  }

  protected setFilter(value: RefillStatus | 'ALL'): void {
    this.activeFilter.set(value);
    this.loadRefills();
  }

  private loadRefills(): void {
    this.loading.set(true);
    this.loadError.set(false);
    const status = this.activeFilter();
    const apiStatus: RefillStatus | undefined = status === 'ALL' ? undefined : status;
    // QA D1347: every refill request (all pages), not the 50 newest.
    allRows((page, size) => this.service.list(apiStatus, page, size)).subscribe({
      next: (list) => {
        this.refills.set(list);
        this.loading.set(false);
      },
      error: () => {
        this.loading.set(false);
        this.loadError.set(true);
      },
    });
  }

  /**
   * QA R117 RT-K: the first press asks the server, which runs the prescribing checks on the order. With
   * nothing found it approves at once. Otherwise it answers with the findings: they are shown on the
   * card, and the second press (« Confirmer l'approbation ») sends their token back, with the written
   * reason a critical finding needs. Findings that changed in between are shown again.
   */
  protected approve(refill: RefillRequest): void {
    const providerNotes = this.notesFor(refill);
    const shown = this.checks()[refill.id];
    const checksReason = (this.checksReasons[refill.id] ?? '').trim();
    if (
      shown?.token &&
      shown.needsReason &&
      checksReason.replace(/\s/g, '').length < CHECKS_REASON_MIN
    ) {
      const message = this.translate.instant('REFILLS.CHECKS_REASON_REQUIRED');
      const id = checksReasonFieldId(refill.id);
      refuseFields(this.host.nativeElement, [id], [id], message);
      this.toast.error(message);
      return;
    }
    this.dispatch(
      refill,
      () =>
        this.service.approve(refill.id, {
          ...(providerNotes ? { providerNotes } : {}),
          ...(shown?.token ? { checksToken: shown.token } : {}),
          ...(shown?.token && shown.needsReason ? { checksReason } : {}),
        }),
      'REFILLS.TOAST_APPROVED',
      'REFILLS.TOAST_APPROVE_FAILED',
    );
  }

  /** The findings the server answered this approval with, or null when the refusal carries none. */
  private checksFrom(err: unknown): RenewalChecks | null {
    const body = (err as { error?: unknown } | null)?.error as
      { cdsAdvisories?: unknown; field?: unknown } | null | undefined;
    const cards = Array.isArray(body?.cdsAdvisories) ? (body.cdsAdvisories as CdsCard[]) : [];
    if (cards.length === 0) return null;
    const token =
      cards.map((c) => c.exceptionKey).find((k) => !!k && k.startsWith(CHECKS_TOKEN_PREFIX)) ??
      null;
    return {
      cards,
      message: refusalReason(err),
      token,
      needsReason:
        !!token &&
        cards.some(
          (c) =>
            c.indicator === 'critical' || c.reasonAtSignature === true || c.reviewRequired === true,
        ),
    };
  }

  /** Closes the findings of a request without approving it. */
  protected dismissChecks(refill: RefillRequest): void {
    this.checks.update((all) => {
      const rest = { ...all };
      delete rest[refill.id];
      return rest;
    });
    delete this.checksReasons[refill.id];
  }

  protected checksReasonFieldId(id: string): string {
    return checksReasonFieldId(id);
  }

  /** Whether the original order states a dose, a route or a frequency at all. */
  protected hasPosology(refill: RefillRequest): boolean {
    const order = refill.order;
    return !!(order?.dosage || order?.frequency || order?.route);
  }

  /** The dose as written; its unit follows only a dose written as a bare number (« 2 » + « cp »). */
  protected doseOf(refill: RefillRequest): string {
    const dose = (refill.order?.dosage ?? '').trim();
    const unit = (refill.order?.doseUnit ?? '').trim();
    return unit && /^[\d.,/\s]+$/.test(dose) ? `${dose} ${unit}` : dose;
  }

  protected async reject(refill: RefillRequest): Promise<void> {
    const providerNotes = this.notesFor(refill);
    if (!providerNotes) {
      this.refuseNotes(refill, 'REFILLS.NOTES_REQUIRED_REJECT');
      return;
    }
    // QA CX-010: the note says why, it does not ask whether.
    const confirmed = await this.confirm.ask({
      titleKey: 'REFILLS.REJECT_CONFIRM',
      confirmKey: 'REFILLS.ACTION_REJECT',
    });
    if (!confirmed) return;
    this.dispatch(
      refill,
      () => this.service.reject(refill.id, { providerNotes }),
      'REFILLS.TOAST_DENIED',
      'REFILLS.TOAST_DENY_FAILED',
    );
  }

  protected pause(refill: RefillRequest): void {
    const providerNotes = this.notesFor(refill);
    if (!providerNotes) {
      this.refuseNotes(refill, 'REFILLS.NOTES_REQUIRED_PAUSE');
      return;
    }
    this.dispatch(
      refill,
      () => this.service.pause(refill.id, { providerNotes }),
      'REFILLS.TOAST_PAUSED',
      'REFILLS.TOAST_PAUSE_FAILED',
    );
  }

  /**
   * QA D1305 (D1306 class): a refusal or a hold without notes marks the
   * card's notes box itself (aria-invalid, the reason under it, focus), not
   * only a toast.
   */
  private refuseNotes(refill: RefillRequest, key: string): void {
    const message = this.translate.instant(key);
    const id = notesFieldId(refill.id);
    refuseFields(this.host.nativeElement, [id], [id], message);
    this.toast.error(message);
  }

  protected notesFieldId(id: string): string {
    return notesFieldId(id);
  }

  /** True while the request is still open to a decision. */
  protected isOpen(status: RefillStatus): boolean {
    return OPEN_STATUSES.includes(status);
  }

  // ── Policy rule 1 (QA D2308): the pharmacy reviews, flags, refuses and releases; it never approves ──

  /** Forwards the request to its prescriber with the pharmacist's flags. Decides nothing. */
  protected forward(refill: RefillRequest): void {
    const note = this.notesFor(refill);
    if (!note) {
      this.refuseNotes(refill, 'REFILLS.PHARMACIST_NOTE_REQUIRED_FORWARD');
      return;
    }
    this.dispatch(
      refill,
      () => this.service.pharmacistReview(refill.id, note),
      'REFILLS.TOAST_FORWARDED',
      'REFILLS.TOAST_FORWARD_FAILED',
    );
  }

  /** The pharmacist refuses to dispense, with the reason; the patient and the prescriber are told. */
  protected async pharmacistRefuse(refill: RefillRequest): Promise<void> {
    const note = this.notesFor(refill);
    if (!note) {
      this.refuseNotes(refill, 'REFILLS.PHARMACIST_NOTE_REQUIRED_REFUSE');
      return;
    }
    const confirmed = await this.confirm.ask({
      titleKey: 'REFILLS.PHARMACIST_REFUSE_CONFIRM',
      confirmKey: 'REFILLS.ACTION_PHARMACIST_REFUSE',
    });
    if (!confirmed) return;
    this.dispatch(
      refill,
      () => this.service.pharmacistRefuse(refill.id, note),
      'REFILLS.TOAST_PHARMACIST_REFUSED',
      'REFILLS.TOAST_DENY_FAILED',
    );
  }

  /** A refill the prescriber already wrote: ordinary dispensing, released to the work queue. */
  protected release(refill: RefillRequest): void {
    this.dispatch(
      refill,
      () => this.service.releaseAsPrescribed(refill.id),
      'REFILLS.TOAST_RELEASED',
      'REFILLS.TOAST_RELEASE_FAILED',
    );
  }

  /** Pausing an already-paused request is a no-op the backend rejects, so hide the button. */
  protected canPause(status: RefillStatus): boolean {
    return status === 'REQUESTED';
  }

  private notesFor(refill: RefillRequest): string {
    return (this.decisionNotes[refill.id] ?? '').trim();
  }

  /**
   * Takes a factory rather than an observable so the in-flight guard runs
   * before the service is touched at all — passing the observable in would
   * mean the call had already been built by the time we decided to skip it.
   */
  private dispatch(
    refill: RefillRequest,
    call: () => Observable<RefillRequest>,
    successKey: string,
    errorKey: string,
  ): void {
    if (this.busyId()) return;
    this.busyId.set(refill.id);
    call().subscribe({
      next: () => {
        this.busyId.set(null);
        this.dismissChecks(refill);
        this.toast.success(this.translate.instant(successKey));
        this.loadRefills();
      },
      error: (err: unknown) => {
        this.busyId.set(null);
        // QA R117 RT-K: an approval answered with findings shows them on the card; a reason the
        // server finds too short is marked on its box.
        const found = this.checksFrom(err);
        if (found) {
          this.checks.update((all) => ({ ...all, [refill.id]: found }));
          const reasonId = checksReasonFieldId(refill.id);
          const short = refusedFieldReasons(err, { checksReason: reasonId });
          if (short.length > 0) {
            // The box is rendered with the findings: marked once the card has redrawn.
            setTimeout(() =>
              refuseFields(this.host.nativeElement, [reasonId], [reasonId], short[0][1]),
            );
          }
        }
        // QA D1315 (round 29): a deny or a hold the server refuses for its
        // notes (`fieldErrors.providerNotes`) marks the card's notes box with
        // the server's reason; any refusal shows the server's reason, never
        // only the generic failure (D1111 class).
        const id = notesFieldId(refill.id);
        const refused = refusedFieldReasons(err, { providerNotes: id, pharmacistNote: id });
        if (refused.length > 0) {
          refuseFields(this.host.nativeElement, [id], [id], refused[0][1]);
        }
        this.toast.error(refusalReason(err) ?? this.translate.instant(errorKey));
      },
    });
  }

  protected statusBadgeClass(status: RefillStatus): string {
    switch (status) {
      case 'APPROVED':
        return 'badge badge--ok';
      case 'DENIED':
        return 'badge badge--danger';
      case 'CANCELLED':
        return 'badge badge--muted';
      case 'DISPENSED':
      case 'PAUSED':
        return 'badge badge--info';
      default:
        return 'badge badge--warning';
    }
  }
}
