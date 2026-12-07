import { Injectable, inject, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { backgroundRequestOptions } from '../services/ws-transport';

/**
 * QA D6007 (r94): the register of unresolved urgent alerts admits every doctor's role at the
 * controller, but its service keeps, among the doctors, the médecin-chef of the acting hospital
 * only. That person is named by the hospital's escalation ladder, not by a role, so the portal
 * cannot tell from the token: it asks the server (GET /urgent-alerts/incidents/access) before the
 * menu offers the entry to a doctor. A hospital administrator always reads it and is never asked.
 */
@Injectable({ providedIn: 'root' })
export class UrgentRegisterAccessService {
  private readonly http = inject(HttpClient);

  /** The register opens for the caller at the acting hospital. False until the server says so. */
  readonly canRead = signal(false);
  /** The hospital the last answer is for; undefined: never asked, or the last read failed. */
  private askedFor: string | null | undefined = undefined;

  /** Asks once per acting hospital; a changed hospital asks again. */
  load(hospitalId: string | null): void {
    if (hospitalId === this.askedFor) return;
    this.askedFor = hospitalId;
    this.canRead.set(false);
    this.http
      .get<{ canRead?: boolean }>('/urgent-alerts/incidents/access', backgroundRequestOptions())
      .subscribe({
        next: (res) => {
          if (this.askedFor === hospitalId) this.canRead.set(res?.canRead === true);
        },
        // A failed read hides the entry and is not kept: the next scope change asks again.
        error: () => {
          if (this.askedFor === hospitalId) this.askedFor = undefined;
        },
      });
  }
}
