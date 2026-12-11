import { Injectable, computed, effect, inject, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  ActivatedRouteSnapshot,
  CanActivateFn,
  NavigationEnd,
  NavigationStart,
  Router,
} from '@angular/router';
import { filter } from 'rxjs';
import { Location } from '@angular/common';

import { RoleContextService } from './role-context.service';

/** Route `data` key: `{ requiresHospitalScope: true }` marks a page whose data belongs to one facility. */
export const REQUIRES_HOSPITAL_SCOPE = 'requiresHospitalScope';
export const SUPPORTS_GLOBAL_HOSPITAL_VIEW = 'supportsGlobalHospitalView';
export const GLOBAL_HOSPITAL_HISTORY_STATE = 'hmsGlobalHospitalView';

/** Apply an explicit super-admin scope before a page starts loading its data. */
export const hospitalScopeFromUrlGuard: CanActivateFn = (route) => {
  const roleContext = inject(RoleContextService);
  const hospitalId = route.queryParamMap.get('hospitalId');
  if (roleContext.isSuperAdmin() && isHospitalIdShape(hospitalId)) {
    roleContext.scopeToHospital(hospitalId);
  }
  return true;
};

/** True when the activated route, or any route above it, carries the flag. */
export function routeRequiresHospitalScope(root: ActivatedRouteSnapshot): boolean {
  for (let node: ActivatedRouteSnapshot | null = root; node; node = node.firstChild) {
    if (node.data[REQUIRES_HOSPITAL_SCOPE] === true) {
      return true;
    }
  }
  return false;
}

/**
 * The shell-level hospital scope gate (Standing platform debt, from the #566
 * self-review). A route flagged `requiresHospitalScope` renders only once a
 * hospital is pinned: staff always are, by their assignment; a super-admin in
 * global view sees the scope chip and the hint in place of the page. A gated
 * page therefore never fires a one-facility request into global view, and the
 * `X-Hospital-Id` the interceptor sends is the scope the page believes it has.
 *
 * On every navigation the gate re-reads the flag from the deepest activated
 * route and honours a `?hospitalId=` in the URL (shared links); without one
 * the current pick is kept, so a super-admin moving between gated pages picks
 * once. `outletKey` advances only when the effective hospital changes while
 * a gated route is active, and the shell keys the router outlet on it, so a
 * scope change rebuilds the page instead of trusting every page to reload
 * itself. Navigation alone never changes the key: a key that also flipped
 * between gated and ungated routes rebuilt the outlet on every such
 * navigation (NG0956 in dev mode, and a second ngOnInit for the page).
 */
@Injectable({ providedIn: 'root' })
export class HospitalScopeGateService {
  private readonly router = inject(Router);
  private readonly location = inject(Location);
  private readonly roleContext = inject(RoleContextService);

  private readonly _required = signal(false);
  private readonly _allowsGlobal = signal(false);
  readonly allowsGlobal = this._allowsGlobal.asReadonly();

  /** The current route is one facility's page. */
  readonly required = this._required.asReadonly();

  /** A gated route with no hospital in scope: the shell shows the chip and hint instead of the outlet. */
  readonly blocked = computed(
    () =>
      this._required() &&
      !this.roleContext.hasHospitalScope() &&
      !(this._allowsGlobal() && this.roleContext.isSuperAdmin() && this.roleContext.globalView()),
  );

  /** Facility-only APIs stay gated; global super-admins get a useful network directory instead. */
  readonly showNetworkDirectory = computed(
    () => this.blocked() && this.roleContext.isSuperAdmin() && this.roleContext.globalView(),
  );
  readonly routePath = signal('');
  readonly moduleTitleKey = signal<string | null>(null);

  /** The chip belongs above a gated page only for the one account that can switch: a super-admin. */
  readonly showChip = computed(() => this._required() && this.roleContext.isSuperAdmin());

  private readonly _scopeEpoch = signal(0);
  private restoreGlobalView = false;
  private lastEffectiveHospitalId: string | null | undefined;

  /** Identity of the outlet: advances on a scope change while a gated route is active, never on navigation. */
  readonly outletKey = computed(() => `scope-${this._scopeEpoch()}`);

  constructor() {
    effect(() => {
      const id = this.roleContext.effectiveHospitalIdForRequest();
      const previous = this.lastEffectiveHospitalId;
      this.lastEffectiveHospitalId = id;
      if (previous !== undefined && previous !== id && untracked(this._required)) {
        this._scopeEpoch.update((n) => n + 1);
      }
    });
    this.router.events
      .pipe(
        filter((e): e is NavigationStart => e instanceof NavigationStart),
        takeUntilDestroyed(),
      )
      .subscribe((e) => {
        this.restoreGlobalView =
          e.navigationTrigger === 'popstate' &&
          e.restoredState?.[GLOBAL_HOSPITAL_HISTORY_STATE] === true;
      });
    this.router.events
      .pipe(
        filter((e): e is NavigationEnd => e instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe(() => this.onNavigated());
  }

  private onNavigated(): void {
    this.routePath.set(this.router.url.split(/[?#]/)[0]);
    const root = this.router.routerState.snapshot.root;
    const required = routeRequiresHospitalScope(root);
    let allowsGlobal = false;
    let titleKey: string | null = null;
    for (let node: ActivatedRouteSnapshot | null = root; node; node = node.firstChild) {
      if (node.data[SUPPORTS_GLOBAL_HOSPITAL_VIEW] === true) allowsGlobal = true;
      if (typeof node.data['hospitalNetworkTitleKey'] === 'string') {
        titleKey = node.data['hospitalNetworkTitleKey'];
      }
    }
    this.moduleTitleKey.set(titleKey);
    this._allowsGlobal.set(allowsGlobal);
    const fromUrl = root.queryParamMap.get('hospitalId');
    if (fromUrl && !this.urlHospitalAccepted(fromUrl)) {
      // QA D2121: the URL must never name a hospital the page is not showing.
      // A hospital-scoped account is pinned by its assignment, so a link (or a
      // hand-edited URL) naming another hospital is dropped rather than left
      // to contradict the view and the X-Hospital-Id the interceptor sends.
      this._required.set(required);
      void this.router.navigate([], {
        queryParams: { hospitalId: null },
        queryParamsHandling: 'merge',
        replaceUrl: true,
      });
      return;
    }
    if (this.roleContext.isSuperAdmin() && fromUrl) {
      // A shared link carries the same scope on both gated and global-view pages.
      this.roleContext.scopeToHospital(fromUrl);
    }
    if (required && this.roleContext.isSuperAdmin()) {
      if (!fromUrl && this.restoreGlobalView) {
        this.roleContext.enableGlobalView();
      }
      // Preserve Angular's navigationId and any caller-owned state. Entries
      // without this explicit marker may have inherited a session hospital.
      this.location.replaceState(this.location.path(true), '', {
        ...(this.location.getState() as Record<string, unknown>),
        [GLOBAL_HOSPITAL_HISTORY_STATE]: this.roleContext.globalView(),
      });
    }
    this._required.set(required);
  }

  /**
   * Whether `?hospitalId=` may stay in the URL. A super-admin may open any
   * hospital, so a well-formed id becomes the scope (the server still refuses
   * an unknown one) and a malformed one is dropped. Any other signed-in account keeps
   * the param only when it names the hospital it is already working in.
   * Before sign-in nothing is decided here.
   */
  private urlHospitalAccepted(hospitalId: string): boolean {
    if (this.roleContext.activeRoles.length === 0) {
      return true;
    }
    if (this.roleContext.isSuperAdmin()) {
      return isHospitalIdShape(hospitalId);
    }
    return hospitalId === this.roleContext.effectiveHospitalIdForRequest();
  }
}

const HOSPITAL_ID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** A hospital id from a URL is a UUID; anything else is never sent as X-Hospital-Id. */
export function isHospitalIdShape(value: string | null | undefined): value is string {
  return !!value && HOSPITAL_ID_PATTERN.test(value);
}
