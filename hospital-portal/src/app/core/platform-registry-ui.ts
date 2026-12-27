import { InjectionToken, inject } from '@angular/core';
import { CanActivateFn, Router, UrlTree } from '@angular/router';

/**
 * Owner decision 2026-12-26: the platform services register and the integration catalogue are
 * hidden for now. Nothing connects through a registered service yet (no connector reads its
 * address, key, status or hospital link), so a register that changes nothing is not offered:
 * no sidebar entry, no page (its addresses land on the dashboard), no register counts on the
 * Control Tower and no « Integrations » card on the hospital administrator's dashboard.
 *
 * <p>This is the one switch: set it to `true` to bring all of it back once real integrations
 * are connected. The server, its endpoints and the stored rows are untouched, and Integration
 * Health (which reads the adapters, not the register) is not concerned.
 */
export const PLATFORM_REGISTRY_UI_AVAILABLE = false;

/** {@link PLATFORM_REGISTRY_UI_AVAILABLE} as the app reads it (a spec provides its own value). */
export const PLATFORM_REGISTRY_UI = new InjectionToken<boolean>('PLATFORM_REGISTRY_UI', {
  providedIn: 'root',
  factory: () => PLATFORM_REGISTRY_UI_AVAILABLE,
});

/**
 * First guard of every address of the platform page: while the register is hidden the address
 * lands on the dashboard (which sends a super-admin on to the Control Tower), like any retired
 * page, and the page's code is never loaded.
 */
export const platformRegistryUiGuard: CanActivateFn = (): boolean | UrlTree =>
  inject(PLATFORM_REGISTRY_UI) ? true : inject(Router).parseUrl('/dashboard');
