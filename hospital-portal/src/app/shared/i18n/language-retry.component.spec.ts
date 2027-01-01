import { Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NavigationEnd, NavigationStart, Router, type Event as RouterEvent } from '@angular/router';
import { TranslateLoader, TranslateService, provideTranslateService } from '@ngx-translate/core';
import { Subject, throwError } from 'rxjs';

import en from '../../../assets/i18n/en.json';
import es from '../../../assets/i18n/es.json';
import fr from '../../../assets/i18n/fr.json';
import { resetStoredLangForTests } from './app-locale';
import { BootFirstTranslateLoader } from './boot-first-translate-loader';
import { LanguageRetryComponent, RETRY_LABELS } from './language-retry.component';

@Component({
  standalone: true,
  imports: [LanguageRetryComponent],
  template: `<main id="page"><button type="button">page</button></main>
    <app-language-retry />`,
})
class HostComponent {}

describe('LanguageRetryComponent (whole language file not downloaded)', () => {
  let fixture: ComponentFixture<HostComponent>;
  let refusedUrl: ReturnType<typeof signal<string | null>>;
  let whenComplete: jasmine.Spy;
  let navigateByUrl: jasmine.Spy;
  let routerEvents: Subject<RouterEvent>;

  const screen = () =>
    (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
      '[data-testid="language-retry"]',
    );
  const button = () =>
    (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      '[data-testid="language-retry-button"]',
    )!;
  const page = () => (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>('#page')!;

  beforeEach(() => {
    refusedUrl = signal<string | null>(null);
    whenComplete = jasmine.createSpy('whenComplete');
    navigateByUrl = jasmine.createSpy('navigateByUrl').and.resolveTo(true);
    routerEvents = new Subject<RouterEvent>();
    TestBed.configureTestingModule({
      imports: [HostComponent],
      providers: [
        provideTranslateService({ fallbackLang: 'fr' }),
        { provide: BootFirstTranslateLoader, useValue: { refusedUrl, whenComplete } },
        { provide: Router, useValue: { navigateByUrl, events: routerEvents } },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    // Only what the boot file holds for this screen: it must be worded from it alone.
    translate.setTranslation('fr', { LOADING_SHELL: fr.LOADING_SHELL });
    translate.use('fr');
    fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
  });

  it('shows nothing and leaves the page alone while no route was refused', () => {
    expect(screen()).toBeNull();
    expect(page().hasAttribute('inert')).toBeFalse();
  });

  it('covers the page with a worded retry screen, focused, the page behind inert', async () => {
    refusedUrl.set('/dashboard');
    fixture.detectChanges();
    await fixture.whenStable();

    expect(screen()!.getAttribute('role')).toBe('alert');
    expect(screen()!.querySelector('h1')!.textContent!.trim()).toBe(
      fr.LOADING_SHELL.LANGUAGE_FAILED_TITLE,
    );
    expect(screen()!.textContent).toContain(fr.LOADING_SHELL.LANGUAGE_FAILED_MESSAGE);
    expect(button().textContent!.trim()).toBe(fr.LOADING_SHELL.LANGUAGE_RETRY);
    expect(screen()!.textContent).not.toMatch(/[A-Z_]+\.[A-Z_]+/);
    expect(page().hasAttribute('inert')).toBeTrue();
    expect(document.activeElement).toBe(button());
  });

  it('a retry that works opens the refused page and uncovers it', async () => {
    refusedUrl.set('/dashboard?tab=2');
    fixture.detectChanges();
    whenComplete.and.resolveTo(true);

    button().click();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(navigateByUrl).toHaveBeenCalledOnceWith('/dashboard?tab=2');
    expect(screen()).toBeNull();
    expect(page().hasAttribute('inert')).toBeFalse();
  });

  it('a retry that fails keeps the screen and opens nothing; a second click while busy is ignored', async () => {
    refusedUrl.set('/dashboard');
    fixture.detectChanges();
    let answer!: (complete: boolean) => void;
    whenComplete.and.returnValue(new Promise<boolean>((resolve) => (answer = resolve)));

    button().click();
    button().click();
    fixture.detectChanges();
    expect(whenComplete).toHaveBeenCalledTimes(1);
    expect(button().getAttribute('aria-disabled')).toBe('true');
    expect(button().textContent!.trim()).toBe(fr.LOADING_SHELL.LANGUAGE_RETRYING);

    answer(false);
    await fixture.whenStable();
    fixture.detectChanges();
    expect(navigateByUrl).not.toHaveBeenCalled();
    expect(screen()).not.toBeNull();
    expect(button().getAttribute('aria-disabled')).toBe('false');
    expect(page().hasAttribute('inert')).toBeTrue();
  });
  it('a page opened after the refusal (Back to /login) is not covered by it', () => {
    refusedUrl.set('/dashboard');
    fixture.detectChanges();
    expect(screen()).not.toBeNull();

    // A navigation that starts is not enough: it may be refused too.
    routerEvents.next(new NavigationStart(2, '/login'));
    expect(refusedUrl()).toBe('/dashboard');
    routerEvents.next(new NavigationEnd(2, '/login', '/login'));
    fixture.detectChanges();
    expect(refusedUrl()).toBeNull();
    expect(screen()).toBeNull();
    expect(page().hasAttribute('inert')).toBeFalse();
  });
});

describe('LanguageRetryComponent: worded without any language file', () => {
  const FILES = { fr, en, es } as const;

  it('holds the same words as each language file', () => {
    for (const lang of ['fr', 'en', 'es'] as const) {
      for (const [key, label] of Object.entries(RETRY_LABELS[lang])) {
        const name = key.split('.')[1] as keyof typeof fr.LOADING_SHELL;
        expect(label).withContext(`${lang} ${key}`).toBe(FILES[lang].LOADING_SHELL[name]);
      }
    }
  });

  afterEach(() => {
    localStorage.removeItem('lang');
    resetStoredLangForTests();
  });

  for (const [lang, expected] of [
    ['fr', 'fr'],
    ['en', 'en'],
    ['es', 'es'],
    // Not a portal language: the portal's default.
    ['de', 'fr'],
  ] as const) {
    it(`both ${lang} files failed: the screen reads in ${expected}, no raw key`, async () => {
      TestBed.configureTestingModule({
        imports: [HostComponent],
        providers: [
          provideTranslateService({ fallbackLang: 'fr' }),
          // No file arrives: a loader that errors, so use() really fails.
          {
            provide: TranslateLoader,
            useValue: { getTranslation: () => throwError(() => new Error('offline')) },
          },
          {
            provide: BootFirstTranslateLoader,
            useValue: {
              refusedUrl: signal<string | null>('/dashboard'),
              whenComplete: () => Promise.resolve(false),
            },
          },
          {
            provide: Router,
            useValue: { navigateByUrl: () => Promise.resolve(true), events: new Subject() },
          },
        ],
      });
      localStorage.setItem('lang', lang);
      resetStoredLangForTests();
      // No translation at all: the boot file and the whole file both failed.
      TestBed.inject(TranslateService)
        .use(lang)
        .subscribe({ error: () => undefined });
      expect(TestBed.inject(TranslateService).getCurrentLang()).toBeNull();
      const fixture = TestBed.createComponent(HostComponent);
      fixture.detectChanges();
      await fixture.whenStable();
      const section = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
        '[data-testid="language-retry"]',
      )!;
      const words = FILES[expected].LOADING_SHELL;
      expect(section.querySelector('h1')!.textContent!.trim()).toBe(words.LANGUAGE_FAILED_TITLE);
      expect(section.textContent).toContain(words.LANGUAGE_FAILED_MESSAGE);
      expect(section.querySelector('button')!.textContent!.trim()).toBe(words.LANGUAGE_RETRY);
      expect(section.textContent).not.toMatch(/[A-Z_]+\.[A-Z_]+/);
      expect(section.getAttribute('lang')).toBe(expected);
    });
  }
});
