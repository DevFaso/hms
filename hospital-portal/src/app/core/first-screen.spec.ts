import { DOCUMENT } from '@angular/common';
import { TestBed } from '@angular/core/testing';
import {
  NavigationCancel,
  NavigationCancellationCode,
  NavigationEnd,
  NavigationStart,
  Router,
  type Event as RouterEvent,
} from '@angular/router';
import { Subject } from 'rxjs';

import { withFullTranslations } from '../app.config';
import { routes } from '../app.routes';
import {
  BootFirstTranslateLoader,
  fullTranslationsGuard,
} from '../shared/i18n/boot-first-translate-loader';
import { FIRST_SCREEN_EVENT, announceFirstScreen } from './first-screen';

describe('first screen (go-live O2, QA D4062)', () => {
  let events: Subject<RouterEvent>;
  let loadRest: jasmine.Spy;
  let announced: number;
  const count = () => announced++;

  beforeEach(() => {
    events = new Subject<RouterEvent>();
    loadRest = jasmine.createSpy('loadRest').and.resolveTo();
    announced = 0;
    TestBed.configureTestingModule({
      providers: [
        { provide: Router, useValue: { events } },
        { provide: BootFirstTranslateLoader, useValue: { loadRest } },
      ],
    });
    TestBed.inject(DOCUMENT).addEventListener(FIRST_SCREEN_EVENT, count);
    TestBed.runInInjectionContext(() => announceFirstScreen());
  });

  afterEach(() => TestBed.inject(DOCUMENT).removeEventListener(FIRST_SCREEN_EVENT, count));

  it('waits for the navigation that shows a screen, then announces it once', () => {
    events.next(new NavigationStart(1, '/'));
    events.next(new NavigationCancel(1, '/', '', NavigationCancellationCode.Redirect));
    events.next(
      new NavigationCancel(2, '/', '', NavigationCancellationCode.SupersededByNewNavigation),
    );
    expect(announced).toBe(0);
    expect(loadRest).not.toHaveBeenCalled();

    events.next(new NavigationEnd(3, '/login', '/login'));
    events.next(new NavigationEnd(4, '/dashboard', '/dashboard'));
    expect(announced).toBe(1);
    expect(loadRest).toHaveBeenCalledTimes(1);
  });

  it('a navigation refused by a guard also ends the wait', () => {
    events.next(new NavigationCancel(1, '/x', '', NavigationCancellationCode.GuardRejected));
    expect(announced).toBe(1);
    expect(loadRest).toHaveBeenCalledTimes(1);
  });
});

describe('withFullTranslations (go-live O2, QA D4062)', () => {
  const guarded = withFullTranslations(routes);

  it('leaves the sign-in page and the redirects alone', () => {
    const signIn = guarded.find((route) => route.path === 'login')!;
    expect(signIn.canActivate).not.toContain(fullTranslationsGuard);
    for (const route of guarded.filter((r) => r.redirectTo !== undefined))
      expect(route.canActivate).toBeUndefined();
  });

  it('holds every other top-level route first, and keeps its own guards', () => {
    const others = guarded.filter((r) => r.path !== 'login' && r.redirectTo === undefined);
    expect(others.length).toBeGreaterThan(5);
    for (const route of others) {
      expect(route.canActivate?.[0]).withContext(String(route.path)).toBe(fullTranslationsGuard);
      const original = routes.find((r) => r === route || r.loadComponent === route.loadComponent)!;
      expect(route.canActivate?.slice(1)).toEqual(original.canActivate ?? []);
    }
  });
});
