import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  PatientPortalService,
  AccessLogEntry,
  DisclosureAccounting,
  RecordSharingOptOut,
} from '../../services/patient-portal.service';
import { ToastService } from '../../core/toast.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { InlineSubFormDirective } from '../../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../../shared/a11y/inline-discard-ask.component';
import { focusWhenRendered } from '../../shared/a11y/focus-when-rendered';
import { refusalReason } from '../../shared/refusal-reason';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { PortalRights, minorNoticeKey } from '../minor-rights';

/**
 * "Who accessed my record" (E9 #66, decision D7).
 *
 * <p>The consent-grant form that used to live here is gone: a patient's record
 * follows them on the treatment relationship, so there is nothing to grant.
 * What a patient controls is the opt-out (V157): close the door to other
 * hospitals, keep their own hospital's access, and see every access and
 * disclosure below, emergency ones first.
 */
/** QA D3451 (r77): the parts of a record a family-access grant opens, as ProxyReadAudit names them. */
const FAMILY_SECTION_KEYS: Readonly<Record<string, string>> = {
  APPOINTMENTS: 'R70_PRIVACY.FAMILY_SECTION_APPOINTMENTS',
  MEDICATIONS: 'R70_PRIVACY.FAMILY_SECTION_MEDICATIONS',
  LAB_RESULTS: 'R70_PRIVACY.FAMILY_SECTION_LAB_RESULTS',
  BILLING: 'R70_PRIVACY.FAMILY_SECTION_BILLING',
  RECORDS: 'R70_PRIVACY.FAMILY_SECTION_RECORDS',
};

/** QA D6405 (r94): the access a family-access read was made under, by its state today. */
const FAMILY_GRANT_KEYS: Readonly<Record<string, string>> = {
  ACTIVE: 'R70_PRIVACY.FAMILY_GRANT_ACTIVE',
  REVOKED: 'R70_PRIVACY.FAMILY_GRANT_REVOKED',
  EXPIRED: 'R70_PRIVACY.FAMILY_GRANT_EXPIRED',
};

@Component({
  selector: 'app-my-sharing',
  standalone: true,
  imports: [
    DateTimePipe,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
    ServerTimePipe,
    CommonModule,
    EnumLabelPipe,
    FormsModule,
    TranslateModule,
  ],
  templateUrl: './my-sharing.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: ['./my-sharing.component.scss', '../patient-portal-pages.scss'],
})
export class MySharingComponent implements OnInit {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly portal = inject(PatientPortalService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);

  /* ── Opt-out ── */
  optOut = signal<RecordSharingOptOut | null>(null);
  optOutLoading = signal(true);
  /** Load failure is shown as such, never as "sharing is on". */
  optOutFailed = signal(false);
  /** QA D1212: the server's reason the opt-out state could not be read, when it gave one. */
  optOutFailureReason = signal<string | null>(null);
  optOutSaving = signal(false);
  showOptOutForm = signal(false);
  optOutReason = '';
  private patientId = '';
  /** QA D4269: what the account may do alone, by the patient's age; null until known (the server decides). */
  readonly rights = signal<PortalRights | null>(null);
  readonly canCloseSharing = computed(() => this.rights()?.closeSharing !== false);
  readonly canReopenSharing = computed(() => this.rights()?.reopenSharing !== false);
  readonly minorNotice = computed(() => minorNoticeKey(this.rights(), 'sharing'));

  /* ── Access log ── */
  loadingLog = signal(true);
  /**
   * Distinguished from "no rows" on purpose: an empty access log reads as
   * "nobody has looked at your records", which is not a safe thing to tell
   * a patient when what actually happened is that the request failed.
   */
  logFailed = signal(false);
  /** QA D1212: the server's reason the access log could not be read, when it gave one. */
  logFailureReason = signal<string | null>(null);
  accessLog = signal<AccessLogEntry[]>([]);
  /**
   * Per-category counts across the whole history, not just the loaded page.
   * Leads the page so the two rows that matter are visible without scrolling
   * through months of routine chart opens.
   */
  disclosureSummary = signal<DisclosureAccounting | null>(null);

  ngOnInit(): void {
    this.loadAccessLog();
    this.portal.getMyProfile().subscribe({
      next: (profile) => {
        this.patientId = profile.id ?? '';
        this.rights.set(profile.portalRights ?? null);
        this.loadOptOut();
      },
      error: (err: unknown) => {
        this.optOutFailureReason.set(refusalReason(err));
        this.optOutFailed.set(true);
        this.optOutLoading.set(false);
      },
    });
  }

  optedOut(): boolean {
    return this.optOut()?.inForce === true;
  }

  loadAccessLog(): void {
    this.loadingLog.set(true);
    this.logFailed.set(false);
    this.portal.getMyDisclosures().subscribe({
      next: (accounting) => {
        this.disclosureSummary.set(accounting);
        this.accessLog.set(accounting.entries);
        this.loadingLog.set(false);
      },
      error: (err: unknown) => {
        this.logFailureReason.set(refusalReason(err));
        this.logFailed.set(true);
        this.loadingLog.set(false);
      },
    });
  }

  /** Retry after a failed load. */
  retryAccessLog(): void {
    this.loadAccessLog();
  }

  /**
   * i18n key for a category, e.g. EMERGENCY_ACCESS -> the "someone opened
   * your chart in an emergency" wording. Unknown or absent categories fall
   * back to a neutral label rather than rendering the raw enum name.
   */
  categoryLabelKey(entry: AccessLogEntry): string {
    return entry.category
      ? `PORTAL.SHARING.CATEGORY.${entry.category}`
      : 'PORTAL.SHARING.CATEGORY.UNKNOWN';
  }

  /**
   * QA D3451 (r70): the label of a released result's category (« VIH »), from the same keys the
   * clinician's screens use. Never the result's value: the server sends none.
   */
  resultCategoryLabelKey(entry: AccessLogEntry): string | null {
    return entry.resultCategory ? `SENSITIVITY_TAG.CATEGORY_${entry.resultCategory}` : null;
  }

  /**
   * QA D3451 (r77): the part of the record a relative opened through family access, in words. An unknown
   * part is not shown rather than shown as a code.
   */
  familySectionLabelKey(entry: AccessLogEntry): string | null {
    return (entry.accessedSection && FAMILY_SECTION_KEYS[entry.accessedSection]) || null;
  }

  /**
   * QA D6405 (r94): the sentence naming the access a relative read under (given on, still open, withdrawn or
   * ended on), or null when the server did not describe one.
   */
  familyGrantKey(entry: AccessLogEntry): string | null {
    return (
      (entry.grantStatus && entry.grantGivenAt && FAMILY_GRANT_KEYS[entry.grantStatus]) || null
    );
  }

  /** Emergency overrides across the whole history, or 0 if unknown. */
  emergencyCount(): number {
    return this.disclosureSummary()?.countsByCategory?.EMERGENCY_ACCESS ?? 0;
  }

  /** Times the record went outside the treating team, across the whole history. */
  externalCount(): number {
    return this.disclosureSummary()?.externalDisclosures ?? 0;
  }

  openOptOutForm(): void {
    if (!this.canCloseSharing()) return;
    this.optOutReason = '';
    this.showOptOutForm.set(true);
  }

  cancelOptOut(): void {
    this.showOptOutForm.set(false);
    this.focusAfter('[data-testid="opt-out-enable"]');
  }

  /**
   * QA D1198 (round 22): the control that replaces the one just used takes
   * the keyboard — the opt-out and opt-in buttons swap places, and the
   * keyboard fell to the page body.
   */
  private focusAfter(selector: string): void {
    focusWhenRendered(this.host.nativeElement, selector);
  }

  confirmOptOut(): void {
    if (!this.patientId || this.optOutSaving()) return;
    this.optOutSaving.set(true);
    this.portal.optOutOfSharing(this.patientId, this.optOutReason.trim() || null).subscribe({
      next: (state) => {
        this.optOut.set(state);
        this.showOptOutForm.set(false);
        this.optOutSaving.set(false);
        this.focusAfter('[data-testid="opt-out-revoke"]');
        this.toast.success(this.translate.instant('PORTAL.SHARING.OPT_OUT.SAVED_ON'));
      },
      error: (err: unknown) => {
        this.optOutSaving.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PORTAL.SHARING.OPT_OUT.FAILED'),
        );
      },
    });
  }

  async revokeOptOut(): Promise<void> {
    if (!this.patientId || this.optOutSaving() || !this.canReopenSharing()) return;
    // QA CX-010: one click opened the record to other hospitals again.
    const confirmed = await this.confirm.ask({
      titleKey: 'PORTAL.SHARING.OPT_OUT.REVOKE_CONFIRM',
      confirmKey: 'COMMON.CONFIRM',
    });
    if (!confirmed) return;
    this.optOutSaving.set(true);
    this.portal.revokeOptOut(this.patientId).subscribe({
      next: (state) => {
        this.optOut.set(state);
        this.optOutSaving.set(false);
        this.focusAfter('[data-testid="opt-out-enable"]');
        this.toast.success(this.translate.instant('PORTAL.SHARING.OPT_OUT.SAVED_OFF'));
      },
      error: (err: unknown) => {
        this.optOutSaving.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PORTAL.SHARING.OPT_OUT.FAILED'),
        );
      },
    });
  }

  private loadOptOut(): void {
    if (!this.patientId) {
      this.optOutFailed.set(true);
      this.optOutLoading.set(false);
      return;
    }
    this.optOutLoading.set(true);
    this.optOutFailed.set(false);
    this.portal.getMyOptOut(this.patientId).subscribe({
      next: (state) => {
        this.optOut.set(state);
        this.optOutLoading.set(false);
      },
      error: (err: unknown) => {
        this.optOutFailureReason.set(refusalReason(err));
        this.optOutFailed.set(true);
        this.optOutLoading.set(false);
      },
    });
  }
}
