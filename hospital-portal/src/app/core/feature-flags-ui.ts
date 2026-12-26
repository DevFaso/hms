import { InjectionToken, inject } from '@angular/core';
import { CanActivateFn, Router, UrlTree } from '@angular/router';

/**
 * Owner decision 2026-12-26: the feature flags are hidden for now. The three platform flags
 * (ff.platform.billing / ehr / inventory) gate no module yet, so a switch that changes nothing
 * is not offered: no sidebar entry, no page (its addresses land on the dashboard), and no
 * « kill a feature » emergency control, which writes those same flags.
 *
 * <p>This is the one switch: set it to `true` to bring all of it back. The server, its
 * endpoints and the stored flags are untouched.
 */
export const FEATURE_FLAGS_UI_AVAILABLE = false;

/** {@link FEATURE_FLAGS_UI_AVAILABLE} as the app reads it (a spec provides its own value). */
export const FEATURE_FLAGS_UI = new InjectionToken<boolean>('FEATURE_FLAGS_UI', {
  providedIn: 'root',
  factory: () => FEATURE_FLAGS_UI_AVAILABLE,
});

/**
 * First guard of every feature-flags address: while the feature is hidden the address lands on
 * the dashboard (which sends a super-admin on to the Control Tower), like any retired page,
 * and the page's code is never loaded.
 */
export const featureFlagsUiGuard: CanActivateFn = (): boolean | UrlTree =>
  inject(FEATURE_FLAGS_UI) ? true : inject(Router).parseUrl('/dashboard');
