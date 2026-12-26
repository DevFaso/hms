import { TestBed } from '@angular/core/testing';
import { Route, Router, UrlTree, provideRouter } from '@angular/router';

import { routes } from '../app.routes';
import {
  FEATURE_FLAGS_UI,
  FEATURE_FLAGS_UI_AVAILABLE,
  featureFlagsUiGuard,
} from './feature-flags-ui';

/** Every route of the table, with its full path. */
function flatten(table: Route[], prefix = ''): { path: string; route: Route }[] {
  return table.flatMap((route) => {
    const path = [prefix, route.path ?? ''].filter(Boolean).join('/');
    return [{ path, route }, ...flatten(route.children ?? [], path)];
  });
}

/**
 * Owner decision 2026-12-26: the feature flags gate no module yet, so the page is hidden. Class
 * guard: whatever address reaches the page (today's two, or one added later) is closed by the
 * same switch, first, before any other guard and before the page's code is loaded.
 */
describe('Feature flags are hidden for now (core/feature-flags-ui.ts)', () => {
  function run(available?: boolean): boolean | UrlTree {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        ...(available === undefined ? [] : [{ provide: FEATURE_FLAGS_UI, useValue: available }]),
      ],
    });
    return TestBed.runInInjectionContext(() => featureFlagsUiGuard({} as never, {} as never)) as
      boolean | UrlTree;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('the switch is off', () => {
    expect(FEATURE_FLAGS_UI_AVAILABLE).toBeFalse();
  });

  it('a hidden address lands on the dashboard', () => {
    const result = run();
    expect(result).toEqual(jasmine.any(UrlTree));
    expect(TestBed.inject(Router).serializeUrl(result as UrlTree)).toBe('/dashboard');
  });

  it('the address opens again when the switch is on', () => {
    expect(run(true)).toBeTrue();
  });

  it('every route that loads the feature-flags page is closed by the switch first', () => {
    const pages = flatten(routes).filter(
      ({ path, route }) =>
        path.includes('feature-flags') ||
        (route.loadComponent?.toString() ?? '').includes('feature-flags'),
    );
    expect(pages.map((p) => p.path).sort()).toEqual(['feature-flags', 'super-admin/feature-flags']);
    for (const { path, route } of pages) {
      expect(route.canActivate?.[0])
        .withContext(`/${path} must start with featureFlagsUiGuard`)
        .toBe(featureFlagsUiGuard);
    }
  });
});
