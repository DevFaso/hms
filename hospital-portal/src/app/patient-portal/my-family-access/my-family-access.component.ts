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
import { RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  PatientPortalService,
  ProxyResponse,
  ProxyGrantRequest,
} from '../../services/patient-portal.service';
import { ToastService } from '../../core/toast.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { toServerDateTime } from '../../shared/date-utils';
import { ConfirmDialogComponent } from '../../shared/confirm-dialog/confirm-dialog.component';
import { refusalReason } from '../../shared/refusal-reason';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { blankFields, refuseFields } from '../../shared/forms/invalid-fields';
import { PortalRights, minorNoticeKey } from '../minor-rights';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { LocalDayService } from '../../shared/local-day.service';
/** QA D1281: the grant form's required fields, in reading order. */
const GRANT_USERNAME_ID = 'family-proxy-username';
const GRANT_RELATIONSHIP_ID = 'family-relationship';
const GRANT_FIELDS = [GRANT_USERNAME_ID, GRANT_RELATIONSHIP_ID];
/** QA D1464: the grant's optional end date. */
const EXPIRES_FIELD = 'proxy-expires';
/** Policy 2026-11-20: the explicit grant scope that opens tuberculosis (restricted) records. */
const TUBERCULOSIS_SCOPE = 'VIEW_TUBERCULOSIS';
/** QA D6503: the relationships staff verify at the desk. */
const GUARDIAN_RELATIONSHIPS: ReadonlySet<string> = new Set(['PARENT', 'LEGAL_GUARDIAN']);

@Component({
  selector: 'app-my-family-access',
  standalone: true,
  imports: [
    DateFieldDirective,
    ConfirmDialogComponent,
    SubmitGuardDirective,
    ServerTimePipe,
    CommonModule,
    DateTimePipe,
    FormsModule,
    RouterLink,
    EnumLabelPipe,
    TranslateModule,
  ],
  templateUrl: './my-family-access.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: ['./my-family-access.component.scss', '../patient-portal-pages.scss'],
})
export class MyFamilyAccessComponent implements OnInit {
  private readonly portalService = inject(PatientPortalService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  proxies = signal<ProxyResponse[]>([]);
  proxyAccess = signal<ProxyResponse[]>([]);
  /** QA D6405: the accesses that were withdrawn or ended, so a read in the access history has its basis. */
  endedProxies = signal<ProxyResponse[]>([]);
  loading = signal(true);
  loadingReceived = signal(false);
  granting = signal(false);
  showGrantForm = signal(false);
  activeTab = signal<'granted' | 'received'>('granted');

  form: ProxyGrantRequest = {
    proxyUsername: '',
    relationship: '',
    permissions: 'ALL',
  };
  /**
   * Policy 2026-11-20 (provisional): tuberculosis records are restricted. They
   * reach this person only when the patient ticks this; no other scope opens them.
   */
  readonly shareTuberculosis = signal(false);

  /** A grant's scopes without the tuberculosis one, which is labelled on its own. */
  baseScopes(permissions: string | null | undefined): string {
    return (permissions ?? '')
      .split(',')
      .map((scope) => scope.trim())
      .filter((scope) => scope && scope !== TUBERCULOSIS_SCOPE)
      .join(',');
  }

  sharesTuberculosis(permissions: string | null | undefined): boolean {
    return (permissions ?? '').split(',').some((scope) => scope.trim() === TUBERCULOSIS_SCOPE);
  }

  /**
   * Optional expiry, as the date input's yyyy-MM-dd. Kept separate from the
   * form because the backend wants a LocalDateTime; converted on submit to
   * end-of-day so "expires 2026-09-01" means the whole of that day, not
   * midnight the night before.
   */
  expiresOn = '';
  /** Earliest selectable expiry — a grant that expires in the past is a revoke. */
  private readonly clock = inject(LocalDayService);
  get minExpiry(): string {
    return this.clock.today();
  }

  /** QA D4269: what the account may do alone, by the patient's age; null until known (the server decides). */
  readonly rights = signal<PortalRights | null>(null);
  readonly canGrant = computed(() => this.rights()?.grantFamilyAccess !== false);
  readonly canRevoke = computed(() => this.rights()?.revokeFamilyAccess !== false);

  /**
   * QA D4269: « Retirer » on this row. A minor (15–17) withdraws an access alone except a verified parent's or
   * guardian's, which the server refuses; that row offers no button. While the rights are unknown the server decides.
   */
  canRevokeRow(proxy: ProxyResponse): boolean {
    if (!this.canRevoke()) return false;
    // The server's own answer, when it sent one, decides.
    if (proxy.revocableByMe === false) return false;
    return !this.withdrawnAtDesk(proxy);
  }

  /**
   * QA D6404: a verified parent's or guardian's access on a minor's account is withdrawn at the desk; the row says
   * so instead of offering « Révoquer ».
   */
  withdrawnAtDesk(proxy: ProxyResponse): boolean {
    const band = this.rights()?.band;
    return proxy.verifiedParentOrGuardian === true && band !== undefined && band !== 'ADULT';
  }

  /**
   * QA D6503: the marker of a parent's or guardian's access, verified by staff or not; null for any other
   * relationship (a spouse or a caregiver is never « verified »).
   */
  verificationKey(proxy: ProxyResponse): string | null {
    if (proxy.verifiedParentOrGuardian) return 'PORTAL.FAMILY.MARK_VERIFIED_PARENT';
    return GUARDIAN_RELATIONSHIPS.has(proxy.relationship)
      ? 'PORTAL.FAMILY.MARK_NOT_VERIFIED'
      : null;
  }

  /** QA D6503: who gave the access: the desk, after an in-person check, or the patient on the portal (or a birth). */
  originKey(proxy: ProxyResponse): string {
    return proxy.grantedAtDesk ? 'PORTAL.FAMILY.ORIGIN_DESK' : 'PORTAL.FAMILY.ORIGIN_PORTAL';
  }

  /** QA D6405: an ended access is said withdrawn or ended, with its date. */
  endedKey(proxy: ProxyResponse): string {
    return proxy.status === 'REVOKED'
      ? 'PORTAL.FAMILY.ENDED_REVOKED'
      : 'PORTAL.FAMILY.ENDED_EXPIRED';
  }

  /** The server's end date (the 18th birthday for an access that lapsed at majority), else the recorded one. */
  endedOn(proxy: ProxyResponse): string | null {
    if (proxy.endedAt) return proxy.endedAt;
    return proxy.status === 'REVOKED' ? proxy.revokedAt : proxy.expiresAt;
  }
  readonly minorNotice = computed(() => minorNoticeKey(this.rights(), 'family'));

  ngOnInit(): void {
    this.loadProxies();
    this.loadEndedProxies();
    this.portalService.getMyProfile().subscribe({
      next: (profile) => {
        this.rights.set(profile.portalRights ?? null);
        if (!this.canGrant()) this.showGrantForm.set(false);
      },
      // Unknown rights hide nothing: the server refuses what the age does not allow, in its own words.
      error: () => void 0,
    });
  }

  loadEndedProxies(): void {
    this.portalService.getMyEndedProxies().subscribe({
      next: (list) => this.endedProxies.set(list),
      // A history that cannot be read hides nothing the patient must act on.
      error: () => void 0,
    });
  }

  loadProxies(): void {
    this.loading.set(true);
    this.portalService.getMyProxies().subscribe({
      next: (list) => {
        this.proxies.set(list);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('PORTAL.FAMILY.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  switchToReceived(): void {
    this.activeTab.set('received');
    if (!this.proxyAccess().length) {
      this.loadingReceived.set(true);
      this.portalService.getMyProxyAccess().subscribe({
        next: (list) => {
          this.proxyAccess.set(list);
          this.loadingReceived.set(false);
        },
        error: (err: unknown) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PORTAL.FAMILY.LOAD_ACCESS_FAILED'),
          );
          this.loadingReceived.set(false);
        },
      });
    }
  }

  grantAccess(): void {
    // QA D1281: only the blank fields are named and marked (the static
    // "username and relationship are required" showed with the username typed).
    const blank = blankFields(
      {
        [GRANT_USERNAME_ID]: this.form.proxyUsername,
        [GRANT_RELATIONSHIP_ID]: this.form.relationship,
      },
      GRANT_FIELDS,
    );
    if (blank.length > 0) {
      refuseFields(
        this.host.nativeElement,
        blank,
        GRANT_FIELDS,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      const labels = blank.map((id) =>
        this.translate.instant(
          id === GRANT_USERNAME_ID ? 'PORTAL.FAMILY.USERNAME' : 'PORTAL.FAMILY.RELATIONSHIP',
        ),
      );
      this.toast.error(
        this.translate.instant('COMMON.MISSING_REQUIRED_FIELDS', { fields: labels.join(', ') }),
      );
      return;
    }
    // QA D1464: `min` only limits the calendar; a typed past date reached the server,
    // which then answered "access granted" for a grant born expired.
    if (this.expiresOn && this.expiresOn < this.minExpiry) {
      const message = this.translate.instant('PORTAL.FAMILY.EXPIRY_IN_PAST');
      refuseFields(this.host.nativeElement, [EXPIRES_FIELD], [EXPIRES_FIELD], message);
      this.toast.error(message);
      return;
    }
    // #948 review: the end of the reader's day, on the server's UTC clock
    // that the expiry is checked against (and that the list reads back
    // through serverTime). Sent as the wall clock, the grant lasted hours too
    // long or too short and was listed under the next day east of UTC.
    this.form.expiresAt = this.expiresOn
      ? toServerDateTime(`${this.expiresOn}T23:59:59`)
      : undefined;
    this.granting.set(true);
    // Policy 2026-11-20: the tuberculosis scope is explicit, added only when ticked.
    const request: ProxyGrantRequest = this.shareTuberculosis()
      ? { ...this.form, permissions: `${this.form.permissions},${TUBERCULOSIS_SCOPE}` }
      : this.form;
    this.portalService.grantProxy(request).subscribe({
      next: (proxy) => {
        this.proxies.update((list) => [proxy, ...list]);
        this.showGrantForm.set(false);
        this.shareTuberculosis.set(false);
        this.form = { proxyUsername: '', relationship: '', permissions: 'ALL' };
        this.expiresOn = '';
        this.granting.set(false);
        this.toast.success(this.translate.instant('PORTAL.FAMILY.ACCESS_GRANTED'));
      },
      error: (err: unknown) => {
        this.granting.set(false);
        const message = this.grantFailureMessage(err);
        // The identifier cannot receive the access: said under the identifier.
        if ((err as { status?: number } | null)?.status === 404) {
          refuseFields(this.host.nativeElement, [GRANT_USERNAME_ID], GRANT_FIELDS, message);
        }
        this.toast.error(message);
      },
    });
  }

  /**
   * QA D893: a refused grant says what the patient can fix. The server's own
   * message (already in the reader's language: unknown username, yourself,
   * already granted) for a 4xx; an unknown username without one still names
   * the problem; anything else stays the generic failure.
   */
  private grantFailureMessage(err: unknown): string {
    const status = (err as { status?: number } | null)?.status ?? 0;
    const message = (err as { error?: { message?: unknown } } | null)?.error?.message;
    if (status >= 400 && status < 500 && typeof message === 'string' && message.trim()) {
      return message;
    }
    return this.translate.instant(
      status === 404 ? 'PORTAL.FAMILY.USER_NOT_FOUND' : 'PORTAL.FAMILY.GRANT_FAILED',
    );
  }

  /** QA D1197: the access being revoked, awaiting the confirmation. */
  revoking = signal<ProxyResponse | null>(null);
  revokeBusy = signal(false);

  askRevoke(proxy: ProxyResponse): void {
    this.revoking.set(proxy);
  }

  revokeAccess(proxyId: string): void {
    if (this.revokeBusy()) return;
    this.revokeBusy.set(true);
    this.portalService.revokeProxy(proxyId).subscribe({
      next: () => {
        this.revokeBusy.set(false);
        this.revoking.set(null);
        this.proxies.update((list) => list.filter((p) => p.id !== proxyId));
        this.loadEndedProxies();
        this.toast.success(this.translate.instant('PORTAL.FAMILY.ACCESS_REVOKED'));
      },
      error: (err: unknown) => {
        this.revokeBusy.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PORTAL.FAMILY.REVOKE_FAILED'),
        );
      },
    });
  }
}
