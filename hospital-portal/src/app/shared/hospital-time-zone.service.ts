import { Injectable, inject } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { catchError, distinctUntilChanged, map, of, startWith, switchMap } from 'rxjs';
import { RoleContextService } from '../core/role-context.service';
import { HospitalService } from '../services/hospital.service';

import { DEFAULT_HOSPITAL_TIME_ZONE } from './hospital-clock';

export { DEFAULT_HOSPITAL_TIME_ZONE } from './hospital-clock';

/** A bad or absent setting must not prevent a dashboard from rendering. */
export function usableHospitalTimeZone(value: string | null | undefined): string {
  if (value) {
    try {
      new Intl.DateTimeFormat('en', { timeZone: value });
      return value;
    } catch {
      // A historical or invalid setting falls back to the platform default.
    }
  }
  return DEFAULT_HOSPITAL_TIME_ZONE;
}

@Injectable({ providedIn: 'root' })
export class HospitalTimeZoneService {
  private readonly context = inject(RoleContextService);
  private readonly hospitals = inject(HospitalService);

  /** Tracks the selected hospital; global view and failed lookups use the default. */
  readonly timeZone = toSignal(
    toObservable(this.context.effectiveHospitalIdForRequest).pipe(
      distinctUntilChanged(),
      switchMap((id) =>
        id
          ? this.hospitals.getById(id).pipe(
              map((hospital) => usableHospitalTimeZone(hospital.effectiveTimeZone)),
              catchError(() => of(DEFAULT_HOSPITAL_TIME_ZONE)),
              startWith(DEFAULT_HOSPITAL_TIME_ZONE),
            )
          : of(DEFAULT_HOSPITAL_TIME_ZONE),
      ),
    ),
    { initialValue: DEFAULT_HOSPITAL_TIME_ZONE },
  );
}
