import { TestBed } from '@angular/core/testing';
import { Route, Router, UrlTree, provideRouter } from '@angular/router';

import { routes } from '../app.routes';
import {
  PLATFORM_REGISTRY_UI,
  PLATFORM_REGISTRY_UI_AVAILABLE,
  platformRegistryUiGuard,
} from './platform-registry-ui';

/** Every route of the table, with its full path. */
function flatten(table: Route[], prefix = ''): { path: string; route: Route }[] {
  return table.flatMap((route) => {
    const path = [prefix, route.path ?? ''].filter(Boolean).join('/');
    return [{ path, route }, ...flatten(route.children ?? [], path)];
  });
}

/**
 * Owner decision 2026-12-26: nothing connects through the platform services register yet, so
 * the page is hidden. Class guard: whatever address reaches the page (today's two, or one added
 * later) is closed by the same switch, first, before any other guard and before the page's code
 * is loaded.
 */
describe('The platform services register is hidden for now (core/platform-registry-ui.ts)', () => {
  function run(available?: boolean): boolean | UrlTree {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        ...(available === undefined
          ? []
          : [{ provide: PLATFORM_REGISTRY_UI, useValue: available }]),
      ],
    });
    return TestBed.runInInjectionContext(() =>
      platformRegistryUiGuard({} as never, {} as never),
    ) as boolean | UrlTree;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('the switch is off', () => {
    expect(PLATFORM_REGISTRY_UI_AVAILABLE).toBeFalse();
  });

  it('a hidden address lands on the dashboard', () => {
    const result = run();
    expect(result).toEqual(jasmine.any(UrlTree));
    expect(TestBed.inject(Router).serializeUrl(result as UrlTree)).toBe('/dashboard');
  });

  it('the address opens again when the switch is on', () => {
    expect(run(true)).toBeTrue();
  });

  it('every route that loads the platform page is closed by the switch first', () => {
    // Its two addresses, and any address added later that loads the same page.
    const pages = flatten(routes).filter(
      ({ path, route }) =>
        /(^|\/)platform$/.test(path) ||
        /platform\/platform/.test(route.loadComponent?.toString() ?? ''),
    );
    expect(pages.map((p) => p.path).sort()).toEqual(['platform', 'super-admin/platform']);
    for (const { path, route } of pages) {
      expect(route.canActivate?.[0])
        .withContext(`/${path} must start with platformRegistryUiGuard`)
        .toBe(platformRegistryUiGuard);
    }
  });
});
