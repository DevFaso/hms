import { computed, inject, Injectable } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { catchError, distinctUntilChanged, map, of, startWith, switchMap } from 'rxjs';
import { ActingCapabilities, HospitalService } from '../services/hospital.service';
import { RoleContextService } from './role-context.service';

/** Write groups are server decisions for the current hospital, not inferred role lists. */
@Injectable({ providedIn: 'root' })
export class ActingCapabilitiesService {
  private readonly context = inject(RoleContextService);
  private readonly hospitals = inject(HospitalService);
  private readonly requestScope = computed(() => ({
    hospitalId: this.context.effectiveHospitalIdForRequest(),
    resolved: this.context.sessionResolved(),
    // A role switch can change the server answer without changing the hospital.
    role: this.context.activeRole,
    roles: this.context.activeRoles.join('|'),
  }));

  readonly capabilities = toSignal(
    toObservable(this.requestScope).pipe(
      distinctUntilChanged(
        (a, b) =>
          a.hospitalId === b.hospitalId &&
          a.resolved === b.resolved &&
          a.role === b.role &&
          a.roles === b.roles,
      ),
      switchMap((scope) =>
        scope.hospitalId && scope.resolved
          ? this.hospitals.getMyHospital().pipe(
              map((hospital) =>
                hospital.id === scope.hospitalId && hospital.capabilities
                  ? { scope, capabilities: hospital.capabilities }
                  : null,
              ),
              catchError(() => of(null)),
              startWith(null),
            )
          : of(null),
      ),
    ),
    { initialValue: null },
  );

  canWrite(group: keyof ActingCapabilities): boolean {
    const current = this.requestScope();
    const result = this.capabilities();
    return (
      !!result &&
      current.resolved &&
      current.hospitalId === result.scope.hospitalId &&
      current.role === result.scope.role &&
      current.roles === result.scope.roles &&
      result.capabilities[group] === true
    );
  }
}
