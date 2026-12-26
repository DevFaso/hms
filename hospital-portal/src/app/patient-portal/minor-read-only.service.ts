import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { PatientPortalService } from '../services/patient-portal.service';
import { PortalRights, isPortalReadOnly, readOnlyBannerKey } from './minor-rights';

/** The rights read for one signed-in account: never applied to anyone else. */
interface OwnedRights {
  accountId: string | null;
  rights: PortalRights | null;
}

/**
 * QA D6403 / D6502: whether the signed-in patient's own account is read-only (13-14, or under 13), read once per
 * account from `portalRights` on GET /me/patient/profile. The read-only banner and the write buttons of the portal
 * read it; the server refuses the same writes (MinorPortalWriteInterceptor), so this only spares the patient a
 * form that cannot be sent.
 *
 * Asked only while the active role is PATIENT: the messages page is shared with staff, who are never read-only here.
 *
 * Review of #1533: the service lives as long as the tab, and signing out does not reload it. The rights are kept
 * with the account they were read for and apply only while that account is the one signed in, and they are dropped
 * when the session ends, so the next person at a shared computer never inherits a teen's read-only state, nor a
 * teen an adult's.
 */
@Injectable({ providedIn: 'root' })
export class MinorReadOnlyService {
  private readonly portal = inject(PatientPortalService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);

  private readonly owned = signal<OwnedRights | null>(null);
  private loadedFor: string | null | undefined = undefined;

  /** The rights of the account signed in now, as the patient; null for anyone else. */
  private readonly rights = computed(() => {
    const owned = this.owned();
    if (!owned || this.roleContext.activeRole !== 'ROLE_PATIENT') {
      return null;
    }
    return owned.accountId === this.accountId() ? owned.rights : null;
  });

  /** True when this account may not make a write on the portal alone. */
  readonly readOnly = computed(() => isPortalReadOnly(this.rights()));
  /** The banner every portal page shows, or null. */
  readonly bannerKey = computed(() => readOnlyBannerKey(this.rights()));

  constructor() {
    const subscription = this.auth.identityEnded$?.subscribe(() => this.reset());
    inject(DestroyRef).onDestroy(() => subscription?.unsubscribe());
  }

  /** Loads the rights once for the signed-in patient account; does nothing for staff. */
  ensureLoaded(): void {
    if (this.roleContext.activeRole !== 'ROLE_PATIENT') {
      return;
    }
    const accountId = this.accountId();
    if (this.loadedFor === accountId) {
      return;
    }
    this.loadedFor = accountId;
    this.owned.set(null);
    this.portal.getMyProfile().subscribe({
      next: (profile) => {
        // An answer that arrives after a sign-out or another sign-in belongs to nobody now.
        if (this.loadedFor === accountId && this.accountId() === accountId) {
          this.owned.set({ accountId, rights: profile?.portalRights ?? null });
        }
      },
      error: () => {
        // Unknown rights are not read-only: the server still refuses what the age does not allow.
        if (this.loadedFor === accountId) {
          this.loadedFor = undefined;
        }
      },
    });
  }

  private reset(): void {
    this.loadedFor = undefined;
    this.owned.set(null);
  }

  private accountId(): string | null {
    return this.auth.currentProfile?.()?.id ?? null;
  }
}
