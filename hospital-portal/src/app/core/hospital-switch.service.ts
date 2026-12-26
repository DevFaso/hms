import { Injectable, inject } from '@angular/core';
import { Router } from '@angular/router';

import { AuthService } from '../auth/auth.service';
import { RoleContextService } from './role-context.service';

/** Loads a page of the portal afresh. An object so a spec can stand in for it. */
export const HOSPITAL_SWITCH_PAGE = {
  open: (url: string): void => globalThis.location.assign(url),
};

/**
 * QA r118 (Y-1): somebody who holds one role at several hospitals moves from
 * one to another.
 *
 * The choice is among the hospitals the session lists
 * (`RoleContextService.hospitalChoices`), and the server checks the
 * `X-Hospital-Id` of every request against the live assignments whatever the
 * portal sends. Moving to another hospital loads the portal afresh at the
 * landing page: every page, list, permission set, time zone and live channel
 * the shell had read belonged to the hospital being left, and none of them may
 * stay on screen under the new one. The tab remembers the choice
 * (sessionStorage), so the session that comes back is at the chosen hospital.
 *
 * The first choice after signing in is made before any page is built (the
 * shell shows the choice in its place), so the address asked for is kept; a
 * later move goes to the landing page, since the page on screen (a visit, a
 * patient) belongs to the hospital being left.
 */
@Injectable({ providedIn: 'root' })
export class HospitalSwitchService {
  private readonly roleContext = inject(RoleContextService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /**
   * @returns whether `hospitalId` was one the session may choose
   */
  switchTo(hospitalId: string): boolean {
    if (!this.roleContext.hospitalChoices().some((hospital) => hospital.id === hospitalId)) {
      return false;
    }
    const firstChoice = this.roleContext.hospitalChoicePending();
    if (this.roleContext.chooseHospital(hospitalId)) {
      HOSPITAL_SWITCH_PAGE.open(firstChoice ? this.router.url : this.auth.resolveLandingPath());
    }
    return true;
  }
}
