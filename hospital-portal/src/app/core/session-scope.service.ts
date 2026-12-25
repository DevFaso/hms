import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, of, takeUntil } from 'rxjs';

import { AuthService, LoginUserProfile, SessionBootstrapResponse } from '../auth/auth.service';
import { expandRoleEquivalents } from './role-equivalence';
import { RoleContextService } from './role-context.service';
import { SessionEndService } from './session-end.service';

/** Login-response fields the session bootstrap does not carry, kept on the stored profile. */
export interface ProfileExtras {
  forcePasswordChange?: boolean;
  forceUsernameChange?: boolean;
  phoneNumber?: string;
  licenseNumber?: string;
}

/**
 * E9 #55b — the portal's hospital scope comes from the session, never the token.
 *
 * The JWT carries `permittedHospitalIds` / `primaryHospitalId` as they were at
 * login and is never refreshed, while the server (E9 #55, PR #597) resolves
 * both from the live assignment table on every request. The portal used to
 * decode the stale claims on every bootstrap and, for non-admin roles, collapse
 * the list to ONE hospital — so the picker showed a set the server no longer
 * honoured. This is the single hydration path: `GET /auth/session/bootstrap`
 * on app start, login, MFA completion, the OIDC redirect and impersonation
 * start/stop. The stored profile is the last live answer and the only
 * fallback when the server cannot be asked.
 */
@Injectable({ providedIn: 'root' })
export class SessionScopeService {
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly sessionEnd = inject(SessionEndService);

  constructor() {
    // QA r118 (Y-1): the chosen hospital is one person's. A sign-out, or a support session
    // starting or stopping, puts somebody else on screen: their scope starts with no choice.
    this.sessionEnd.identityEnded$.subscribe(() => this.roleContext.forgetChosenHospital());
  }

  /**
   * Ask the server and apply what it says. When it cannot be asked the stored
   * profile stands in and the stream emits null, so callers can fall back to a
   * DB-fresh body they already hold (the login response) without touching the
   * token.
   */
  hydrate(extras: ProfileExtras = {}): Observable<SessionBootstrapResponse | null> {
    return this.auth.sessionBootstrap().pipe(
      // The session that asked is the one the answer is for: after a sign-out, or once another
      // identity is on screen (a support session started or stopped), a late answer applies nothing.
      takeUntil(this.sessionEnd.identityEnded$),
      map((bootstrap) => {
        this.applyBootstrap(bootstrap, extras);
        return bootstrap;
      }),
      catchError(() => {
        this.applyStoredProfile();
        // The server could not say: no provider confinement is assumed (the
        // server still refuses a provider user the topic, so nothing opens
        // for one), and never the previous user's flag.
        this.roleContext.setProviderUser(false);
        this.roleContext.markSessionResolved();
        return of(null);
      }),
    );
  }

  /**
   * Apply the authoritative identity and hospital scope. Internal sessions
   * retain their selected token roles; SSO retains live assignment roles.
   * The permitted hospitals are never collapsed by role.
   */
  applyBootstrap(bootstrap: SessionBootstrapResponse, extras: ProfileExtras = {}): void {
    // Internal login narrows the token to the role selected by the user. The
    // bootstrap lists account assignments, not permission to change that choice.
    // SSO keeps its existing live-assignment hydration contract.
    const tokenRoles = this.auth.getRoles();
    // QA D3300 (r70): the role picker offers what the account holds PLUS the
    // doctor equivalence (RoleExpansion.selectableAtLogin): a surgeon or a
    // physician may sign in as « Médecin ». The bootstrap lists the account's
    // own assignments, so ROLE_DOCTOR was "not held" and the session was ended
    // with no word. The held roles are widened the same way the picker is.
    const heldRoles = expandRoleEquivalents(bootstrap.roles ?? []);
    if (
      bootstrap.authSource === 'internal' &&
      tokenRoles.some((role) => !heldRoles.includes(role))
    ) {
      // A selected role was revoked. End this session rather than promoting
      // another assignment or leaving JWT-based guard fallbacks authorized.
      this.auth.logout();
      this.roleContext.setRoles([]);
      this.applyScope([], null);
      return;
    }
    const roles =
      bootstrap.authSource === 'internal' && tokenRoles.length
        ? tokenRoles
        : bootstrap.roles?.length
          ? bootstrap.roles
          : tokenRoles;
    this.roleContext.setRoles(roles);
    this.roleContext.setProviderUser(bootstrap.providerUser === true);
    this.roleContext.markSessionResolved();
    const permitted = (bootstrap.permittedHospitalIds ?? []).filter((id) => !!id);
    // QA r118 (Y-1): the hospitals to choose among are the session's own, never more.
    const workHospitals = (bootstrap.workHospitals ?? []).filter((h) => permitted.includes(h.id));
    this.roleContext.setWorkHospitals(workHospitals);
    this.applyScope(permitted, bootstrap.primaryHospitalId ?? null);
    this.roleContext.markSuperAdminGlobalDefaults();

    const previous = this.auth.getUserProfile();
    const profile: LoginUserProfile = {
      id: bootstrap.userId,
      username: bootstrap.username,
      email: bootstrap.email ?? '',
      firstName: bootstrap.firstName,
      lastName: bootstrap.lastName,
      phoneNumber: extras.phoneNumber ?? previous?.phoneNumber,
      profileImageUrl: bootstrap.profileImageUrl,
      roles,
      profileType: bootstrap.staffId ? 'STAFF' : bootstrap.patientId ? 'PATIENT' : undefined,
      licenseNumber: extras.licenseNumber ?? previous?.licenseNumber,
      staffId: bootstrap.staffId,
      staffRecords: bootstrap.staffRecords ?? undefined,
      roleName: bootstrap.staffRoleCode,
      active: true,
      forcePasswordChange: extras.forcePasswordChange ?? previous?.forcePasswordChange,
      forceUsernameChange: extras.forceUsernameChange ?? previous?.forceUsernameChange,
      primaryHospitalId: bootstrap.primaryHospitalId,
      primaryHospitalName: bootstrap.primaryHospitalName,
      hospitalIds: permitted,
      workHospitals,
    };
    this.auth.setUserProfile(profile);
  }

  /**
   * The stored profile is the last thing the server said; apply it when the
   * server cannot be asked (offline bootstrap, a failed request). Roles still
   * come from the token here — the route guards need them synchronously and
   * the item is about the hospital scope, which never comes from the token.
   */
  applyStoredProfile(): void {
    const roles = this.auth.getRoles();
    if (roles.length > 0) {
      this.roleContext.setRoles(roles);
    }
    const profile = this.auth.getUserProfile();
    const permitted = (profile?.hospitalIds ?? []).filter((id) => !!id);
    this.roleContext.setWorkHospitals(
      (profile?.workHospitals ?? []).filter((h) => permitted.includes(h.id)),
    );
    // Review of #1837: a stand-in, not an answer. The profile may be claims only (an SSO
    // reload: no hospital list at all) or simply older than the choice.
    this.applyScope(permitted, profile?.primaryHospitalId ?? null, 'provisional');
    this.roleContext.markSuperAdminGlobalDefaults();
  }

  /**
   * The server refused `hospitalId` as no longer permitted: drop it from the
   * active selection, the permitted set and the stored profile, so neither the
   * next request nor a stored-profile fallback sends it again. The next
   * bootstrap then states the real scope.
   */
  forgetHospital(hospitalId: string | null): void {
    if (!hospitalId) {
      return;
    }
    this.roleContext.setPermittedHospitalIds(
      this.roleContext.permittedHospitalIds.filter((id) => id !== hospitalId),
    );
    if (this.roleContext.activeHospitalId === hospitalId) {
      this.roleContext.activeHospitalId = null;
    }
    if (this.roleContext.chosenHospitalId === hospitalId) {
      this.roleContext.forgetChosenHospital();
    }
    this.roleContext.setWorkHospitals(
      this.roleContext.workHospitals.filter((h) => h.id !== hospitalId),
    );
    if (this.roleContext.selectedHospitalId() === hospitalId) {
      this.roleContext.enableGlobalView();
    }
    const profile = this.auth.getUserProfile();
    if (profile) {
      this.auth.setUserProfile({
        ...profile,
        hospitalIds: (profile.hospitalIds ?? []).filter((id) => id !== hospitalId),
        primaryHospitalId:
          profile.primaryHospitalId === hospitalId ? undefined : profile.primaryHospitalId,
      });
    }
  }

  /**
   * The permitted set and the active hospital, in this order of preference:
   * the hospital the person chose in this tab, while the session still lists
   * it (QA r118, Y-1: a reload or a re-hydration never moves somebody back to
   * their first hospital); the only permitted hospital; the primary when it is
   * permitted (or nothing is listed); the current active hospital when still
   * permitted; the first permitted; none.
   *
   * `answer` says who is speaking (review of #1837). `authoritative`: the
   * server just stated the scope (the session bootstrap, a sign-in or MFA
   * response) or the session is being emptied on purpose; only then is a
   * choice the list does not carry forgotten. `provisional`: a stand-in until
   * the server answers (the stored profile, or an SSO reload's claims-only
   * profile, which carries no hospital list). A stand-in never forgets the
   * choice: an SSO user who switched hospital was sent back to the picker on
   * every reload. While the stand-in lists nothing the choice stays the
   * acting hospital (the server refuses it if it is no longer assigned, and
   * the refusal forgets it); when it lists hospitals and not this one, the
   * choice is kept but not acted at until the server has spoken.
   */
  applyScope(
    permitted: string[],
    primary: string | null,
    answer: 'authoritative' | 'provisional' = 'authoritative',
  ): void {
    this.roleContext.setPermittedHospitalIds(permitted);
    const current = this.roleContext.activeHospitalId;
    const chosen = this.roleContext.chosenHospitalId;
    const listed = !!chosen && permitted.includes(chosen);
    if (chosen && !listed && answer === 'authoritative') {
      // Not this session's any more (a role ended, another person in the tab).
      this.roleContext.forgetChosenHospital();
    }
    const scopeUnknown = answer === 'provisional' && permitted.length === 0;
    let active: string | null;
    if (chosen && (listed || scopeUnknown)) {
      active = chosen;
    } else if (permitted.length === 1) {
      active = permitted[0];
    } else if (primary && (permitted.length === 0 || permitted.includes(primary))) {
      active = primary;
    } else if (current && permitted.includes(current)) {
      active = current;
    } else {
      active = permitted[0] ?? null;
    }
    this.roleContext.activeHospitalId = active;
  }
}
