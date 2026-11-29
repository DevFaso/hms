import { Injectable, computed, inject, signal } from '@angular/core';
import { RoleContextService } from '../../core/role-context.service';
import { HospitalService } from '../../services/hospital.service';

/**
 * QA r82 D5152 (the class « cards that do not name their hospital »): a super-admin in global view
 * reads catalogue and stock rows of every hospital. The rows carry the owning hospital's id; this
 * resolves it to a name, read once per session from the hospitals the super-admin may see.
 * Outside global view (one hospital in scope) nothing is read and nothing is named: every row is
 * that hospital's.
 */
@Injectable({ providedIn: 'root' })
export class GlobalViewHospitalNamesService {
  private readonly roleContext = inject(RoleContextService);
  private readonly hospitals = inject(HospitalService);

  private readonly names = signal<ReadonlyMap<string, string>>(new Map());
  private requested = false;

  /** Whether rows from several hospitals are shown together, so each must name its own. */
  readonly active = computed(
    () =>
      this.roleContext.hasAnyActiveRoleExactly(['ROLE_SUPER_ADMIN']) &&
      !this.roleContext.hasHospitalScope(),
  );

  /** The hospital's name in global view; '' outside it. An unknown id reads as its fallback. */
  nameOf(hospitalId: string | null | undefined, fallback = ''): string {
    if (!this.active() || !hospitalId) return '';
    this.ensureLoaded();
    return this.names().get(hospitalId) ?? fallback;
  }

  private ensureLoaded(): void {
    if (this.requested) return;
    this.requested = true;
    this.hospitals.list().subscribe({
      next: (list) => this.names.set(new Map((list ?? []).map((h) => [h.id, h.name]))),
      // Retried on the next read: a failed read never names a hospital wrongly.
      error: () => (this.requested = false),
    });
  }
}
