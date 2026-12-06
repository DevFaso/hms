import { Injectable, computed, inject, signal } from '@angular/core';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { PatientPortalService } from '../services/patient-portal.service';
import { PortalRights, isPortalReadOnly, readOnlyBannerKey } from './minor-rights';

/**
 * QA D6403 / D6502: whether the signed-in patient's own account is read-only (13-14, or under 13), read once per
 * account from `portalRights` on GET /me/patient/profile. The read-only banner and the write buttons of the portal
 * read it; the server refuses the same writes (MinorPortalWriteInterceptor), so this only spares the patient a
 * form that cannot be sent.
 *
 * Asked only while the active role is PATIENT: the messages page is shared with staff, who are never read-only here.
 */
@Injectable({ providedIn: 'root' })
export class MinorReadOnlyService {
  private readonly portal = inject(PatientPortalService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);

  private readonly rights = signal<PortalRights | null>(null);
  private loadedFor: string | null = null;

  /** True when this account may not make a write on the portal alone. */
  readonly readOnly = computed(() => isPortalReadOnly(this.rights()));
  /** The banner every portal page shows, or null. */
  readonly bannerKey = computed(() => readOnlyBannerKey(this.rights()));

  /** Loads the rights once for the signed-in patient account; does nothing for staff. */
  ensureLoaded(): void {
    if (this.roleContext.activeRole !== 'ROLE_PATIENT') {
      return;
    }
    const accountId = this.auth.currentProfile?.()?.id ?? 'current';
    if (this.loadedFor === accountId) {
      return;
    }
    this.loadedFor = accountId;
    this.rights.set(null);
    this.portal.getMyProfile().subscribe({
      next: (profile) => this.rights.set(profile?.portalRights ?? null),
      error: () => {
        // Unknown rights are not read-only: the server still refuses what the age does not allow.
        this.loadedFor = null;
      },
    });
  }
}
