import { displayDate } from '../../shared/pipes/date-time.pipe';
import { serverInstant } from '../../shared/date-utils';
import { hospitalNow } from '../../shared/hospital-clock';
import { allRows } from '../../shared/all-pages';
import {
  ChangeDetectionStrategy,
  Component,
  effect,
  inject,
  signal,
  input,
  computed,
  untracked,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Router } from '@angular/router';
import { InBasketService, InBasketItem, InBasketSummary } from '../../services/in-basket.service';
import { ToastService } from '../../core/toast.service';
import { UrgentAlertsService } from '../../services/urgent-alerts.service';
import { RoleContextService } from '../../core/role-context.service';
import { RovingFocusDirective } from '../../shared/a11y/roving-focus.directive';
import { currentLocale } from '../../shared/i18n/app-locale';
import { actionRoles } from '../../core/action-permissions';
import { AllergyReviewDialogComponent } from '../../shared/allergy-acknowledgement/allergy-review-dialog.component';
import { refusalReason } from '../../shared/refusal-reason';
import { ImagingPreAuthEntryComponent } from '../../billing/line-pre-authorisation/imaging-pre-auth-entry.component';
import { PluralPipe } from '../../shared/i18n/plural';

/** Policy 4: the notice of an allergy conflict awaiting the prescriber's review (its reference is the order). */
export const ALLERGY_REVIEW_REFERENCE = 'PRESCRIPTION_ALLERGY_REVIEW';

/**
 * Provisional platform rule: a closed visit's note still waiting for its author's signature (its reference is
 * the note). The item opens the visit, where the author signs; signing removes it.
 */
export const NOTE_TO_SIGN_REFERENCE = 'ENCOUNTER_NOTE_SIGNATURE';
/** QA r129 A-01: a closed visit's prescription nobody signed (UnsignedPrescriptionFollowUp). */
export const PRESCRIPTION_TO_SIGN_REFERENCE = 'PRESCRIPTION_SIGNATURE';

/**
 * Insurer claims PR 1 (QA D3984): billing's follow-up of an urgent study done without its pre-authorisation number
 * (ImagingPreAuthorisationFollowUp.REFERENCE_TYPE; its reference is the imaging order). Answered in place.
 */
export const IMAGING_PREAUTH_REFERENCE = 'IMAGING_PREAUTH';

/**
 * QA D4953 (r82): a physician's task to authorise a nurse's or a midwife's imaging request
 * (ImagingAuthorisationRequestFollowUp.REFERENCE_TYPE; its reference is the imaging order). It opens the request.
 */
export const IMAGING_AWAITING_PHYSICIAN_REFERENCE = 'IMAGING_AWAITING_PHYSICIAN';

/** QA R117-D-03: a critical imaging finding; its reference is the report, where it is acknowledged. */
export const IMAGING_CRITICAL_REFERENCE = 'IMAGING_CRITICAL_RESULT';
/** QA R117-D-14: a signed report with no critical finding, told to the clinician who ordered the study. */
export const IMAGING_SIGNED_REFERENCE = 'IMAGING_REPORT_SIGNED';

/** QA R117-I-08: a nursing handover waiting for the nurse it was given to. */
export const NURSE_HANDOFF_REFERENCE = 'NURSE_HANDOFF';

/** QA D4953 / D4167: the blood bank's tasks (requests, bags to recover, releases), opened on the blood bank. */
const BLOOD_BANK_REFERENCE_PREFIXES = ['TRANSFUSION_', 'BLOOD_UNIT_'];

/** QA D4100 (r81): the filter of the urgent items, beside the type filters. */
export const CRITICAL_FILTER = 'CRITICAL';

@Component({
  selector: 'app-in-basket-panel',
  standalone: true,
  imports: [
    PluralPipe,
    CommonModule,
    TranslatePipe,
    RovingFocusDirective,
    AllergyReviewDialogComponent,
    ImagingPreAuthEntryComponent,
  ],
  templateUrl: './in-basket-panel.html',
  styleUrl: './in-basket-panel.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class InBasketPanelComponent {
  private readonly inBasketService = inject(InBasketService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly roleContext = inject(RoleContextService);
  private readonly router = inject(Router);
  private readonly urgentAlerts = inject(UrgentAlertsService);

  /** Only the latest load may write: a response issued under the previous scope is dropped. */
  private loadRequest = 0;

  /* ── state ── */
  readonly showTitle = input(true);
  items = signal<InBasketItem[]>([]);
  summary = signal<InBasketSummary>({
    totalUnread: 0,
    resultUnread: 0,
    orderUnread: 0,
    messageUnread: 0,
    taskUnread: 0,
  });
  loading = signal(false);
  loadError = signal(false);
  summaryError = signal(false);
  lastUpdated = signal<string | null>(null);
  activeFilter = signal<string | null>(null);

  /* ── derived ── */
  filteredItems = computed(() => {
    const filter = this.activeFilter();
    const all = this.items();
    if (!filter) return all;
    // QA D4100: « Critique » is a priority, across every type; the other tabs are types.
    if (filter === CRITICAL_FILTER) return all.filter((i) => i.priority === 'CRITICAL');
    return all.filter((i) => i.itemType === filter);
  });

  /** QA D4100 (r81): the urgent items nobody has acknowledged yet, whatever their type. */
  criticalOpen = computed(
    () =>
      this.items().filter((i) => i.priority === 'CRITICAL' && i.status !== 'ACKNOWLEDGED').length,
  );

  badgeCount = computed(() => this.summary().totalUnread);

  /**
   * Policy 4 (pending clinical approval): the order whose allergy conflict is reviewed from its notice.
   * Offered to the roles POST /allergy-review admits; the server decides who may review.
   */
  readonly allergyReviewFor = signal<string | null>(null);
  private readonly canReviewAllergy = computed(() =>
    this.roleContext.hasAnyActiveRole(actionRoles('prescriptionAllergyReview')),
  );

  isAllergyReview(item: InBasketItem): boolean {
    return (
      item.referenceType === ALLERGY_REVIEW_REFERENCE &&
      !!item.referenceId &&
      this.canReviewAllergy()
    );
  }

  /** The roles that record a pre-authorisation number (RoleValidator#canRecordPreAuthorisation). */
  private readonly canRecordPreAuth = computed(() =>
    this.roleContext.hasAnyActiveRole([
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_ACCOUNTANT',
      'ROLE_BILLING_SPECIALIST',
      'ROLE_CLAIMS_REVIEWER',
      'ROLE_RECEPTIONIST',
    ]),
  );

  isImagingPreAuth(item: InBasketItem): boolean {
    return (
      item.referenceType === IMAGING_PREAUTH_REFERENCE &&
      !!item.referenceId &&
      this.canRecordPreAuth()
    );
  }

  /** The server closed the follow-up task with the number: the list is read again. */
  onPreAuthRecorded(): void {
    this.loadData();
  }

  /**
   * QA D4308: a platform item (addressed to the platform administrators) opens
   * the page where it is handled. Null for an item that has no such page.
   */
  platformLink(item: InBasketItem): string[] | null {
    if (item.referenceType === 'PROVIDER_VERIFICATION' && item.referenceId) {
      return ['/super-admin/providers', item.referenceId];
    }
    return item.referenceType === 'INTEGRATION_FAILING' ? ['/super-admin/integrations'] : null;
  }

  openPlatformItem(item: InBasketItem): void {
    const link = this.platformLink(item);
    if (link) this.router.navigate(link);
  }

  /**
   * QA D4953 (r82): the page where a clinical task is done — the imaging request to authorise, or the blood bank.
   * Null for an item handled in place or that has no page.
   */
  workLink(
    item: InBasketItem,
  ): { path: string[]; query?: Record<string, string>; labelKey: string } | null {
    if (item.referenceType === IMAGING_AWAITING_PHYSICIAN_REFERENCE && item.referenceId) {
      return {
        path: ['/imaging'],
        query: { order: item.referenceId },
        labelKey: 'inBasket.openImagingRequest',
      };
    }
    if (
      (item.referenceType === IMAGING_CRITICAL_REFERENCE ||
        item.referenceType === IMAGING_SIGNED_REFERENCE) &&
      item.referenceId
    ) {
      return {
        path: ['/imaging'],
        query: { report: item.referenceId },
        labelKey: 'inBasket.openImagingReport',
      };
    }
    const type = item.referenceType ?? '';
    if (type === NURSE_HANDOFF_REFERENCE) {
      // The nurse station's own roles (app.routes.ts): a doctor reads the notice without the link.
      return this.roleContext.hasAnyActiveRoleExactly(['ROLE_NURSE', 'ROLE_MIDWIFE'])
        ? { path: ['/nurse-station'], labelKey: 'inBasket.openNurseStation' }
        : null;
    }
    if (type === 'NEWBORN_REGISTRATION') {
      // The births whose babies reception registers: the desk's own tab.
      return this.roleContext.hasAnyActiveRoleExactly(['ROLE_RECEPTIONIST', 'ROLE_HOSPITAL_ADMIN'])
        ? {
            path: ['/reception'],
            query: { tab: 'newborns' },
            labelKey: 'inBasket.openNewbornRegistration',
          }
        : null;
    }
    if (type === 'BLOOD_STOCK_ALERT') {
      return {
        path: ['/transfusions'],
        query: { tab: 'units' },
        labelKey: 'inBasket.openBloodBank',
      };
    }
    if (BLOOD_BANK_REFERENCE_PREFIXES.some((prefix) => type.startsWith(prefix))) {
      return { path: ['/transfusions'], labelKey: 'inBasket.openBloodBank' };
    }
    return null;
  }

  openWork(item: InBasketItem): void {
    const link = this.workLink(item);
    if (link) this.router.navigate(link.path, link.query ? { queryParams: link.query } : undefined);
  }

  /**
   * QA D4086: a chat message filed in the inbox (one item per conversation). It opens that
   * conversation; reading it there removes the item.
   */
  isChatConversation(item: InBasketItem): boolean {
    return item.referenceType === 'CHAT_CONVERSATION' && !!item.referenceId;
  }

  openChat(item: InBasketItem): void {
    this.router.navigate(['/chat'], { queryParams: { with: item.referenceId } });
  }

  isNoteToSign(item: InBasketItem): boolean {
    return item.referenceType === NOTE_TO_SIGN_REFERENCE && !!item.encounterId;
  }

  openVisit(item: InBasketItem): void {
    this.router.navigate(['/encounters', item.encounterId]);
  }

  isPrescriptionToSign(item: InBasketItem): boolean {
    return item.referenceType === PRESCRIPTION_TO_SIGN_REFERENCE && !!item.patientId;
  }

  /** The patient's orders, where the prescriber signs or cancels the one left unsigned. */
  openPrescriptions(item: InBasketItem): void {
    this.router.navigate(['/prescriptions'], { queryParams: { patientId: item.patientId } });
  }

  onAllergyReviewed(): void {
    this.allergyReviewFor.set(null);
    this.toast.success(this.translate.instant('ALLERGY_REVIEW.RECORDED'));
    this.loadData();
  }

  constructor() {
    // The load follows the hospital scope, not the mount: the endpoints are
    // hospital-scoped, and on /in-basket nothing rebuilds the panel when the
    // picker moves, so a load-once panel kept the old hospital's items and
    // unread badge beside a lab category showing the new one. The effect
    // covers the first render too. The previous hospital's rows are dropped
    // BEFORE the new read is issued, never shown under the new scope.
    effect(() => {
      this.roleContext.effectiveHospitalIdForRequest();
      untracked(() => {
        this.lastUpdated.set(null);
        this.items.set([]);
        this.summary.set({
          totalUnread: 0,
          resultUnread: 0,
          orderUnread: 0,
          messageUnread: 0,
          taskUnread: 0,
        });
        this.loadData();
      });
    });
  }

  /* ── public API ── */

  setFilter(type: string | null): void {
    this.activeFilter.set(type);
  }

  markRead(item: InBasketItem): void {
    if (item.status !== 'UNREAD') return;
    this.inBasketService.markAsRead(item.id).subscribe({
      next: (updated) => {
        this.patchItem(updated);
        this.loadSummary();
      },
      // A refused write says why (QA D1111); the fallback is the translated text, never English.
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('inBasket.error.markRead')),
    });
  }

  acknowledgeItem(item: InBasketItem): void {
    if (item.status === 'ACKNOWLEDGED') return;
    this.inBasketService.acknowledge(item.id).subscribe({
      next: (updated) => {
        this.patchItem(updated);
        this.loadSummary();
        // QA D4101: the dashboards' count and the patients' marks follow the acknowledgement.
        this.urgentAlerts.refreshMine();
        this.urgentAlerts.refreshMarks();
        this.toast.success(this.translate.instant('inBasket.acknowledged'));
      },
      // K4: the server says why an acknowledgement is refused (a critical result needs its
      // read-back; an urgent clinical item needs a clinician), so the reason is shown.
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('inBasket.error.acknowledge'),
        ),
    });
  }

  refresh(): void {
    this.loadData();
  }

  /* ── helpers ── */

  priorityClass(priority: string): string {
    switch (priority) {
      case 'CRITICAL':
        return 'priority-critical';
      case 'URGENT':
        return 'priority-urgent';
      default:
        return 'priority-normal';
    }
  }

  typeIcon(type: string): string {
    const icons: Record<string, string> = {
      RESULT: 'science',
      ORDER: 'prescriptions',
      MESSAGE: 'mail',
      TASK: 'task_alt',
    };
    return icons[type] ?? 'inbox';
  }

  formatDate(iso: string | null): string {
    if (!iso) return '';
    // QA D662 (D647): the server sends a zone-less UTC wall time; read raw,
    // the browser took it for local time and showed the UTC clock.
    // r100 (R100-1): `serverInstant` marks it an instant, so it reads in the hospital's zone.
    return displayDate(serverInstant(iso), currentLocale());
  }

  trackById(_index: number, item: InBasketItem): string {
    return item.id;
  }

  private loadData(): void {
    const request = ++this.loadRequest;
    this.loading.set(true);
    this.loadError.set(false);
    // QA D1347: every in-basket item (all pages), not the server's first 20.
    allRows((page, size) =>
      this.inBasketService.getItems(undefined, undefined, undefined, page, size),
    ).subscribe({
      next: (items) => {
        if (request !== this.loadRequest) return;
        this.items.set(items);
        this.lastUpdated.set(hospitalNow().toISOString());
        this.loading.set(false);
      },
      error: () => {
        if (request === this.loadRequest) {
          this.loading.set(false);
          this.loadError.set(true);
        }
      },
    });
    this.loadSummary();
  }

  private loadSummary(): void {
    const request = this.loadRequest;
    this.summaryError.set(false);
    this.inBasketService.getSummary().subscribe({
      next: (s) => {
        if (request === this.loadRequest) this.summary.set(s);
      },
      error: () => {
        if (request === this.loadRequest) this.summaryError.set(true);
      },
    });
  }

  private patchItem(updated: InBasketItem): void {
    this.items.update((list) => list.map((i) => (i.id === updated.id ? updated : i)));
  }
}
