import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed, fakeAsync, flushMicrotasks, tick } from '@angular/core/testing';
import { TranslateLoader, TranslateService, provideTranslateService } from '@ngx-translate/core';

import {
  BootFirstTranslateLoader,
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
  function setUp(onSignInPage: boolean): void {
    TestBed.configureTestingModule({
      providers: [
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

  const guard = () =>
    TestBed.runInInjectionContext(() => fullTranslationsGuard({} as never, {} as never));

  afterEach(() => backend.verify());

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

  it('a failed whole file lets the route open and is tried again at the next one', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });

    let passed = false;
    void (guard() as Promise<boolean>).then((value) => (passed = value));
    backend.expectOne(WHOLE).error(new ProgressEvent('error'));
    flushMicrotasks();
    expect(passed).toBeTrue();
    expect(loader.complete).toBeFalse();

    void guard();
    backend.expectOne(WHOLE).flush({ NAV: { HOME: 'Accueil' } });
    flushMicrotasks();
    expect(loader.complete).toBeTrue();
    expect(translate.instant('NAV.HOME')).toBe('Accueil');
  }));

  it('a whole file that never arrives does not hold a route for ever', fakeAsync(() => {
    setUp(true);
    translate.use('fr');
    backend.expectOne(BOOT).flush({ LOGIN: { TITLE: 'Connexion' } });
    let passed = false;
    void (guard() as Promise<boolean>).then((value) => (passed = value));
    const pending = backend.expectOne(WHOLE);
    tick(TRANSLATIONS_WAIT_MS + 1);
    expect(passed).toBeTrue();
    expect(pending.cancelled).toBeTrue();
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
