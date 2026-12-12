import { computed, inject, Injectable, signal } from '@angular/core';
import { takeUntilDestroyed, toObservable, toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router } from '@angular/router';
import {
  catchError,
  distinctUntilChanged,
  filter,
  fromEvent,
  map,
  of,
  startWith,
  switchMap,
} from 'rxjs';
import { ActingCapabilities, HospitalService } from '../services/hospital.service';
import { DEFAULT_HOSPITAL_TIME_ZONE, displayTimeZone } from '../shared/hospital-clock';
import { usableHospitalTimeZone } from '../shared/hospital-time-zone.service';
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

  /** Bumped by {@link refresh} to request the same scope again after a failed load. */
  private readonly retries = signal(0);
  /** True while the last request for the current scope failed (no answer: writes stay denied). */
  private lastLoadFailed = false;

  readonly capabilities = toSignal(
    toObservable(computed(() => ({ scope: this.requestScope(), retry: this.retries() }))).pipe(
      distinctUntilChanged(
        (a, b) =>
          a.retry === b.retry &&
          a.scope.hospitalId === b.scope.hospitalId &&
          a.scope.resolved === b.scope.resolved &&
          a.scope.role === b.scope.role &&
          a.scope.roles === b.scope.roles,
      ),
      switchMap(({ scope }) => {
        this.lastLoadFailed = false;
        // r96 (PR1/T3): the platform view, and a hospital not answered yet, show the platform zone.
        displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE);
        return scope.hospitalId && scope.resolved
          ? this.hospitals.getMyHospital().pipe(
              map((hospital) => {
                if (hospital.id !== scope.hospitalId) return null;
                // The same answer carries the hospital's zone: every displayed time follows it.
                displayTimeZone.set(usableHospitalTimeZone(hospital.timeZone));
                return hospital.capabilities
                  ? { scope, capabilities: hospital.capabilities }
                  : null;
              }),
              catchError(() => {
                this.lastLoadFailed = true;
                return of(null);
              }),
              startWith(null),
            )
          : of(null);
      }),
    ),
    { initialValue: null },
  );

  constructor() {
    // Every page gated on these flags recovers without its own retry: moving to another page or
    // the browser coming back online asks again after a failed load.
    inject(Router, { optional: true })
      ?.events?.pipe(
        filter((event) => event instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe(() => this.refresh());
    if (typeof globalThis.addEventListener === 'function') {
      fromEvent(globalThis, 'online')
        .pipe(takeUntilDestroyed())
        .subscribe(() => this.refresh());
    }
  }

  /**
   * Ask the server again when the last answer for the current scope never came (offline, server
   * error). A page calls it from its refresh/retry actions and when it opens, so a clinician gets
   * the actions back once connectivity recovers. Writes stay denied until a successful answer;
   * a loaded or pending answer is left alone.
   */
  refresh(): void {
    if (this.lastLoadFailed) this.retries.update((n) => n + 1);
  }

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
