import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component, type EnvironmentProviders, type Provider } from '@angular/core';
import { TestBed, fakeAsync, flushMicrotasks, tick } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { TranslateLoader, TranslateService, provideTranslateService } from '@ngx-translate/core';

import {
  BootFirstTranslateLoader,
  WHOLE_FILE_ATTEMPTS,
  WHOLE_FILE_RETRY_MS,
  fullTranslationsGuard,
  openedOnSignInPage,
} from './boot-first-translate-loader';
import { TRANSLATIONS_WAIT_MS } from './translations-ready';

const BOOT = './assets/i18n/boot/fr.json';
const WHOLE = './assets/i18n/fr.json';

describe('BootFirstTranslateLoader (go-live O2, QA D4062)', () => {
  let loader: BootFirstTranslateLoader;
  let translate: TranslateService;
  let backend: HttpTestingController;

  /** The loader decides at construction; the test page is not the sign-in page. */
  function setUp(onSignInPage: boolean, extra: (Provider | EnvironmentProviders)[] = []): void {
    TestBed.configureTestingModule({
      providers: [
        ...extra,
        provideHttpClient(),
        provideHttpClientTesting(),
        provideTranslateService({ fallbackLang: 'fr' }),
        { provide: TranslateLoader, useExisting: BootFirstTranslateLoader },
      ],
    });
    loader = TestBed.inject(BootFirstTranslateLoader);
    (loader as unknown as { bootPhase: boolean }).bootPhase = onSignInPage;
    backend = TestBed.inject(HttpTestingController);
    translate = TestBed.inject(TranslateService);
  }

  const guard = (url = '/dashboard') =>
    TestBed.runInInjectionContext(() => fullTranslationsGuard({} as never, { url } as never));

  // Specs run in random order and the sign-in-address spec never calls setUp(): start every spec
  // without the previous one's backend so verify() only runs where one was created.
  beforeEach(() => {
    backend = undefined as unknown as HttpTestingController;
  });

  afterEach(() => backend?.verify());

  it('knows the sign-in page by its address', () => {
    for (const path of ['/', '/login', '/login/']) expect(openedOnSignInPage(path)).toBeTrue();
    for (const path of ['/dashboard', '/login/x', '/logins', '/mfa-challenge', ''])
      expect(openedOnSignInPage(path)).toBeFalse();
  });

  it('opened elsewhere: reads the whole file at once and holds no route', () => {
    setUp(false);
    translate.use('fr');
    backend.expectOne(WHOLE).flush({ LOGIN: { TITLE: 'Connexion' }, NAV: { HOME: 'Accueil' } });
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
    expect(loader.complete).toBeTrue();
    expect(guard()).toBeTrue();
  });

  it('on the sign-in page: starts from the boot file, then merges the whole file', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });
    backend.expectNone(WHOLE);
    expect(translate.instant('LOGIN.TITLE')).toBe('Connexion');
    expect(loader.complete).toBeFalse();

    let done = false;
    void loader.loadRest().then(() => (done = true));
    // Asked twice (first screen, then a route): one download.
    void loader.loadRest();
    backend.expectOne(WHOLE).flush({ LOGIN: { TITLE: 'Connexion' }, NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(done).toBeTrue();
    expect(loader.complete).toBeTrue();
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
    expect(translate.instant('LOGIN.TITLE')).toBe('Connexion');
  }));

  it('re-renders what is on screen when the whole file is merged', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });
    let changed = 0;
    translate.onTranslationChange.subscribe(() => changed++);
    void loader.loadRest();
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(changed).toBe(1);
  }));

  it('holds every other route until the whole file is merged', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });

    let passed: boolean | undefined;
    void (guard() as Promise<boolean>).then((value) => (passed = value));
    flushMicrotasks();
    expect(passed).toBeUndefined();
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(passed).toBeTrue();
    expect(guard()).toBeTrue();
  }));

  it('a missing boot file falls back to the whole file', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush('', { status: 404, statusText: 'Not Found' });
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
    // Nothing is partial: the first route that asks ends the boot phase without a download.
    let passed = false;
    void (guard() as Promise<boolean>).then((value) => (passed = value));
    flushMicrotasks();
    expect(passed).toBeTrue();
    expect(loader.complete).toBeTrue();
  }));

  /** One refused download of the whole file, then the pause before the next attempt. */
  function failWhole(attempt: number): void {
    backend.expectOne(WHOLE).error(new ProgressEvent('error'));
    if (attempt < WHOLE_FILE_ATTEMPTS) tick(WHOLE_FILE_RETRY_MS * 2 ** (attempt - 1));
    else flushMicrotasks();
  }

  it('a whole file that fails once is asked for again and the route opens', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });

    let passed: boolean | undefined;
    void (guard() as Promise<boolean>).then((value) => (passed = value));
    failWhole(1);
    expect(passed).toBeUndefined();
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(passed).toBeTrue();
    expect(loader.refusedUrl()).toBeNull();
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
  }));

  it('a whole file that keeps failing refuses the route: no page on the boot strings alone', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });

    let passed: boolean | undefined;
    void (guard('/dashboard') as Promise<boolean>).then((value) => (passed = value));
    for (let attempt = 1; attempt <= WHOLE_FILE_ATTEMPTS; attempt++) {
      expect(passed).withContext(`before attempt ${attempt}`).toBeUndefined();
      failWhole(attempt);
    }
    expect(passed).toBeFalse();
    expect(loader.complete).toBeFalse();
    expect(loader.refusedUrl()).toBe('/dashboard');
    // The shell's strings are still missing: opening the route would have shown this key.
    expect(translate.instant('NAV.HOME')).toBe('NAV.HOME');

    // The next attempt (the retry screen, or another navigation) downloads it and opens the route.
    let second: boolean | undefined;
    void (guard('/dashboard') as Promise<boolean>).then((value) => (second = value));
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(second).toBeTrue();
    expect(loader.complete).toBeTrue();
    expect(loader.refusedUrl()).toBeNull();
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
  }));

  it('a whole file that never arrives refuses the route after the wait', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });
    let passed: boolean | undefined;
    void (guard('/patients') as Promise<boolean>).then((value) => (passed = value));
    const pending = backend.expectOne(WHOLE);
    tick(TRANSLATIONS_WAIT_MS - 1);
    expect(passed).toBeUndefined();
    tick(2);
    expect(passed).toBeFalse();
    expect(pending.cancelled).toBeTrue();
    expect(loader.refusedUrl()).toBe('/patients');
  }));

  it('a route asked for while the boot file is on its way waits for it, then for the whole file', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    const boot = backend.expectOne(BOOT);
    let passed: boolean | undefined;
    void (guard() as Promise<boolean>).then((value) => (passed = value));
    flushMicrotasks();
    expect(passed).toBeUndefined();
    boot.flush({ LOGIN: { TITLE: 'Connexion' } });
    flushMicrotasks();
    expect(passed).toBeUndefined();
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(passed).toBeTrue();
  }));

  it('neither file: the route is refused too, and a later attempt opens it', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush('', { status: 404, statusText: 'Not Found' });
    backend.expectOne(WHOLE).error(new ProgressEvent('error'));

    let passed: boolean | undefined;
    void (guard() as Promise<boolean>).then((value) => (passed = value));
    for (let attempt = 1; attempt <= WHOLE_FILE_ATTEMPTS; attempt++) failWhole(attempt);
    expect(passed).toBeFalse();

    let second: boolean | undefined;
    void (guard() as Promise<boolean>).then((value) => (second = value));
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(second).toBeTrue();
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
  }));

  it('a language whose download failed is selected once its file lands', fakeAsync(() => {
    setUp(false);
    translate.use('fr').subscribe({ error: () => undefined });
    backend.expectOne(WHOLE).error(new ProgressEvent('error'));
    expect(translate.getCurrentLang()).toBeNull();

    void loader.loadRest();
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(translate.getCurrentLang()).toBe('fr');
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
  }));

  it('boot file failed and the whole file never answers: the route is refused after the wait, not held for ever', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).error(new ProgressEvent('error'));
    const pending = backend.expectOne(WHOLE);

    let passed: boolean | undefined;
    void (guard('/dashboard') as Promise<boolean>).then((value) => (passed = value));
    tick(TRANSLATIONS_WAIT_MS - 1);
    expect(passed).toBeUndefined();
    tick(2);
    expect(passed).toBeFalse();
    expect(pending.cancelled).toBeTrue();
    expect(loader.refusedUrl()).toBe('/dashboard');
    expect(loader.complete).toBeFalse();

    // The retry screen's button: the file is asked for again and the route opens.
    let second: boolean | undefined;
    void (guard('/dashboard') as Promise<boolean>).then((value) => (second = value));
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(second).toBeTrue();
    expect(loader.refusedUrl()).toBeNull();
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
  }));

  it('opened elsewhere: a whole file that never answers is given up after the wait too', fakeAsync(() => {
    setUp(false);
    // The fallback language is asked for as soon as the service exists.
    const pending = backend.expectOne(WHOLE);
    tick(TRANSLATIONS_WAIT_MS - 1);
    expect(pending.cancelled).toBeFalse();
    tick(2);
    expect(pending.cancelled).toBeTrue();
  }));

  // #1668 follow-up: opened anywhere but the sign-in page, the whole file is the only file.
  // It used to count as complete whatever happened to it.
  it('opened elsewhere: a whole file that fails is not complete, and the route is refused', fakeAsync(() => {
    setUp(false);
    translate.use('fr');
    backend.expectOne(WHOLE).error(new ProgressEvent('error'));
    expect(loader.complete).toBeFalse();

    let passed: boolean | undefined;
    void (guard('/dashboard') as Promise<boolean>).then((value) => (passed = value));
    for (let attempt = 1; attempt <= WHOLE_FILE_ATTEMPTS; attempt++) failWhole(attempt);
    expect(passed).toBeFalse();
    expect(loader.refusedUrl()).toBe('/dashboard');

    // The retry screen's button: the file arrives and the route opens.
    let second: boolean | undefined;
    void (guard('/dashboard') as Promise<boolean>).then((value) => (second = value));
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(second).toBeTrue();
    expect(loader.complete).toBeTrue();
    expect(loader.refusedUrl()).toBeNull();
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
  }));

  it('opened elsewhere: a whole file that times out is not complete', fakeAsync(() => {
    setUp(false);
    translate.use('fr');
    backend.expectOne(WHOLE);
    tick(TRANSLATIONS_WAIT_MS + 1);
    expect(loader.complete).toBeFalse();
    let passed: boolean | undefined;
    void (guard('/patients') as Promise<boolean>).then((value) => (passed = value));
    // The route has not waited for this file: it is asked for again before the route is refused.
    for (let attempt = 1; attempt <= WHOLE_FILE_ATTEMPTS; attempt++) failWhole(attempt);
    expect(passed).toBeFalse();
    expect(loader.refusedUrl()).toBe('/patients');
  }));

  it('opened elsewhere: a route asked for while the whole file is on its way waits for it', fakeAsync(() => {
    setUp(false);
    translate.use('fr');
    const pending = backend.expectOne(WHOLE);
    expect(loader.complete).toBeFalse();
    let passed: boolean | undefined;
    void (guard() as Promise<boolean>).then((value) => (passed = value));
    flushMicrotasks();
    expect(passed).toBeUndefined();
    pending.flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(passed).toBeTrue();
    expect(loader.complete).toBeTrue();
  }));

  @Component({ standalone: true, template: '' })
  class BlankPage {}

  it('a refusal that lands after the reader went back to /login does not cover it', fakeAsync(() => {
    setUp(true, [
      provideRouter([
        { path: 'login', component: BlankPage },
        { path: 'dashboard', component: BlankPage, canActivate: [fullTranslationsGuard] },
      ]),
    ]);
    const router = TestBed.inject(Router);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });

    let dashboard: boolean | undefined;
    void router.navigateByUrl('/dashboard').then((value) => (dashboard = value));
    flushMicrotasks();
    // While the whole file is awaited, the reader opens the sign-in page.
    let login: boolean | undefined;
    void router.navigateByUrl('/login').then((value) => (login = value));
    flushMicrotasks();
    expect(login).toBeTrue();
    expect(router.url).toBe('/login');

    for (let attempt = 1; attempt <= WHOLE_FILE_ATTEMPTS; attempt++) failWhole(attempt);
    expect(dashboard).toBeFalse();
    expect(loader.refusedUrl()).withContext('no retry screen over /login').toBeNull();
    expect(router.url).toBe('/login');
  }));

  it('a refusal of the navigation still under way is published', fakeAsync(() => {
    setUp(true, [
      provideRouter([
        { path: 'login', component: BlankPage },
        { path: 'dashboard', component: BlankPage, canActivate: [fullTranslationsGuard] },
      ]),
    ]);
    const router = TestBed.inject(Router);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });

    let dashboard: boolean | undefined;
    void router.navigateByUrl('/dashboard').then((value) => (dashboard = value));
    flushMicrotasks();
    for (let attempt = 1; attempt <= WHOLE_FILE_ATTEMPTS; attempt++) failWhole(attempt);
    expect(dashboard).toBeFalse();
    expect(loader.refusedUrl()).toBe('/dashboard');
  }));

  it('after the rest was asked for, another language is read whole', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });
    void loader.loadRest();
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();

    translate.use('en');
    backend.expectOne('./assets/i18n/en.json').flush({ NAV: { HOME: 'Home' } });
    expect(translate.instant('NAV.HOME')).toBe('Home');
    expect(loader.complete).toBeTrue();
  }));

  it('a boot file that lands after the rest was asked for is completed too', fakeAsync(() => {
    setUp(true);
    // The fallback language (French) is asked for as soon as the service exists.
    const french = backend.expectOne(BOOT);
    translate.use('en');
    const english = backend.expectOne('./assets/i18n/boot/en.json');
    french.flush({ LOGIN: { TITLE: 'Connexion' } });

    let done = false;
    void loader.loadRest().then(() => (done = true));
    english.flush({ LOGIN: { TITLE: 'Sign in' } });
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    backend.expectOne('./assets/i18n/en.json').flush({ NAV: { HOME: 'Home' } });
    flushMicrotasks();
    expect(done).toBeTrue();
    expect(loader.complete).toBeTrue();
    expect(translate.instant('NAV.HOME')).toBe('Home');
  }));
});
