import { Location } from '@angular/common';
import { Component, ChangeDetectionStrategy } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router, Routes } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { TranslateService } from '@ngx-translate/core';

import { routes } from '../app.routes';
import { AuthGuard } from '../auth/auth.guard';
import { AuthService } from '../auth/auth.service';
import { Error404Component } from './error-404';
import { PublicNotFoundComponent } from './public-not-found';
import { unknownAddressGuard } from './unknown-address.guard';
import { TranslateTestingModule } from '../testing/translate-testing.module';

@Component({ template: 'home', changeDetection: ChangeDetectionStrategy.OnPush })
class HomeStub {}

/**
 * QA D2802 / G1 (r65): an unknown address opens a "page not found" page, in
 * the reader's language, instead of landing silently on the dashboard.
 */
describe('Error404Component (QA D2802)', () => {
  it('says the page was not found, in French, with one title and a way back', async () => {
    await TestBed.configureTestingModule({
      imports: [Error404Component, TranslateTestingModule.forRoot()],
      providers: [provideRouter([])],
    }).compileComponents();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      ERROR_404: {
        TITLE: 'Page introuvable',
        BODY: "Cette page n'existe pas ou a été déplacée.",
        BACK: 'Retour au tableau de bord',
      },
    });
    translate.use('fr');
    const fixture = TestBed.createComponent(Error404Component);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;

    const titles = el.querySelectorAll('h1');
    expect(titles.length).toBe(1);
    expect(titles[0].textContent?.trim()).toBe('Page introuvable');
    expect(el.textContent).toContain("Cette page n'existe pas");
    const back = el.querySelector<HTMLAnchorElement>('a.btn-primary')!;
    expect(back.getAttribute('href')).toBe('/dashboard');
    expect(back.textContent).toContain('Retour au tableau de bord');
    // No English, and the icons are not read aloud.
    expect(el.textContent).not.toContain('Not Found');
    for (const icon of Array.from(el.querySelectorAll('.material-symbols-outlined'))) {
      expect(icon.getAttribute('aria-hidden')).toBe('true');
    }
  });

  it('the catch-all route of the application is guarded by the unknown-address guard, and 404 is a page of the shell', async () => {
    const last = routes[routes.length - 1];
    expect(last.path).toBe('**');
    expect(last.redirectTo).toBeUndefined();
    expect(last.canActivate).toEqual([unknownAddressGuard]);
    expect(await last.loadComponent!()).toBe(PublicNotFoundComponent);
    const shell = routes.find((r) => r.children?.some((c) => c.path === 'error/404'));
    expect(shell).withContext('error/404 is a page inside the shell').toBeDefined();
  });

  /** The application's own catch-all, over stub pages (no shell), signed in or out. */
  async function openUnknownAddress(signedIn: boolean): Promise<{ path: string; text: string }> {
    const catchAll = routes[routes.length - 1];
    const stubRoutes: Routes = [
      { path: 'dashboard', component: HomeStub },
      { path: 'login', component: HomeStub },
      { path: 'error/404', component: Error404Component },
      {
        path: catchAll.path,
        canActivate: catchAll.canActivate,
        component: PublicNotFoundComponent,
      },
    ];
    await TestBed.configureTestingModule({
      imports: [TranslateTestingModule.forRoot()],
      providers: [
        provideRouter(stubRoutes),
        {
          provide: AuthService,
          useValue: { isAuthenticated: () => signedIn, getToken: () => null },
        },
      ],
    }).compileComponents();
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/this-route-does-not-exist');
    return {
      path: TestBed.inject(Location).path(),
      text: (harness.routeNativeElement?.textContent ?? '').trim(),
    };
  }

  it('signed in, an unknown address ends on the not-found page of the shell', async () => {
    expect((await openUnknownAddress(true)).path).toBe('/error/404');
  });

  it('signed out, an unknown address shows the public not-found page where it was typed (QA D6402), never /login in silence', async () => {
    const opened = await openUnknownAddress(false);
    expect(opened.path).toBe('/this-route-does-not-exist');
    expect(opened.text).toContain('ERROR_404.TITLE');
    expect(opened.text).toContain('ERROR_404.SIGN_IN');
  });

  it('signed out, a protected address that exists still goes to /login with its return address', async () => {
    const catchAll = routes[routes.length - 1];
    await TestBed.configureTestingModule({
      imports: [TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([
          { path: 'login', component: HomeStub },
          {
            path: '',
            canActivate: [AuthGuard],
            component: HomeStub,
            children: [{ path: 'patients', component: HomeStub }],
          },
          {
            path: catchAll.path,
            canActivate: catchAll.canActivate,
            component: PublicNotFoundComponent,
          },
        ]),
        { provide: AuthService, useValue: { isAuthenticated: () => false, getToken: () => null } },
      ],
    }).compileComponents();
    await TestBed.inject(Router).navigateByUrl('/patients');
    expect(TestBed.inject(Location).path()).toBe('/login?returnUrl=%2Fpatients');
  });
});
