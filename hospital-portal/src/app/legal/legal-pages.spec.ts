import { Component, ChangeDetectionStrategy, Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';

import { routes } from '../app.routes';
import { PrivacyPolicyComponent } from '../privacy-policy/privacy-policy';
import { CguComponent } from './cgu';
import { initialLegalLang } from './legal-lang';
import { LegalLinksComponent } from './legal-links';
import { MentionsLegalesComponent } from './mentions-legales';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA D6400 / D6401 / D6402 (r94): the public legal pages of e-Keneya — privacy
 * policy, mentions légales, CGU — French first, marked provisional, reachable
 * without signing in, and linked from the public pages.
 */
describe('public legal pages (QA D6400, D6401, D6402)', () => {
  describe('language', () => {
    it('follows the language chosen in the portal before the browser language (QA D5008)', () => {
      expect(initialLegalLang('en', 'fr-FR')).toBe('en');
      expect(initialLegalLang('fr', 'en-US')).toBe('fr');
      expect(initialLegalLang('es', 'fr-FR')).toBe('en');
    });

    it('without a portal choice, opens in French unless the browser is English', () => {
      expect(initialLegalLang(null, 'fr-BF')).toBe('fr');
      expect(initialLegalLang(null, '')).toBe('fr');
      expect(initialLegalLang(null, 'mos')).toBe('fr');
      expect(initialLegalLang(null, 'en-GB')).toBe('en');
    });
  });

  describe('routes', () => {
    for (const [path, component] of [
      ['privacy-policy', PrivacyPolicyComponent],
      ['mentions-legales', MentionsLegalesComponent],
      ['cgu', CguComponent],
    ] as [string, Type<unknown>][]) {
      it(`/${path} is a public page beside the shell (no guard)`, async () => {
        const route = routes.find((r) => r.path === path);
        expect(route).withContext(path).toBeDefined();
        expect(route!.canActivate).toBeUndefined();
        expect(route!.children).toBeUndefined();
        expect(await route!.loadComponent!()).toBe(component);
      });
    }
  });

  async function render(component: Type<unknown>) {
    await TestBed.configureTestingModule({
      imports: [component],
      providers: [provideRouter([])],
    }).compileComponents();
    const fixture = TestBed.createComponent(component);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    const choose = (label: string) => {
      const button = Array.from(el.querySelectorAll<HTMLButtonElement>('.lang-toggle button')).find(
        (b) => b.textContent?.trim() === label,
      )!;
      button.click();
      fixture.detectChanges();
      return el.textContent!.replace(/\s+/g, ' ');
    };
    return { el, fr: choose('Français'), en: choose('English'), choose };
  }

  for (const [name, component, titleFr, titleEn] of [
    ['privacy policy', PrivacyPolicyComponent, 'Politique de confidentialité', 'Privacy policy'],
    ['mentions légales', MentionsLegalesComponent, 'Mentions légales', 'Legal notice'],
    ['CGU', CguComponent, "Conditions générales d'utilisation", 'Terms of use'],
  ] as [string, Type<unknown>, string, string][]) {
    it(`${name}: one title per language, e-Keneya, provisional with the date, a way back to sign-in`, async () => {
      const { el, fr, en, choose } = await render(component);
      expect(fr).toContain(titleFr);
      expect(fr).toContain('e-Keneya');
      expect(fr).toContain('Version provisoire — en attente de relecture juridique');
      expect(fr).toContain('8 décembre 2026');
      expect(en).toContain(titleEn);
      expect(en).toContain('Provisional version — pending legal review');
      expect(en).toContain('8 December 2026');
      for (const text of [fr, en]) {
        expect(text).not.toMatch(/medi-?hub/i);
        expect(text).not.toContain('Bitnest Technologies');
      }
      choose('Français');
      expect(el.querySelectorAll('h1').length).toBe(1);
      expect(el.querySelectorAll('main').length).toBe(1);
      expect(el.querySelector('.legal-page')?.getAttribute('lang')).toBe('fr');
      expect(el.querySelector('[data-testid="legal-back"]')?.getAttribute('href')).toBe('/login');
      const links = Array.from(el.querySelectorAll('.legal-footer a')).map((a) =>
        a.getAttribute('href'),
      );
      expect(links).toEqual(['/privacy-policy', '/mentions-legales', '/cgu']);
      const pressed = el.querySelector('.lang-toggle button[aria-pressed="true"]');
      expect(pressed?.textContent?.trim()).toBe('Français');
    });
  }

  it('privacy policy: the minors rule is 13 / 15 / 18, in French and in English (QA D6401)', async () => {
    const { fr, en } = await render(PrivacyPolicyComponent);
    expect(fr).toContain('Moins de 13 ans');
    expect(fr).toContain('13 et 14 ans');
    expect(fr).toContain('15 à 17 ans');
    expect(fr).toContain('18 ans');
    expect(fr).toContain('jamais montrées aux mandataires');
    expect(fr).not.toContain('17 ans et plus');
    expect(en).toContain('Under 13');
    expect(en).toContain('Aged 15 to 17');
    expect(en).toContain('At 18');
    expect(en).not.toMatch(/aged 17 and over/i);
  });

  it('privacy policy: names the controller / processor split, the law and the authority (QA D6400)', async () => {
    const { fr, en } = await render(PrivacyPolicyComponent);
    expect(fr).toContain('responsable du traitement');
    expect(fr).toContain('sous-traitant');
    expect(fr).toContain('loi n° 037-2026/ALP');
    expect(fr).toContain('ARCOD');
    expect(en).toContain('controller');
    expect(en).toContain('processor');
  });
});

@Component({
  imports: [LegalLinksComponent],
  template: '<app-legal-links />',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
class LinksHost {}

describe('LegalLinksComponent (QA D6402)', () => {
  it('links the three legal pages, in the portal language, inside a named navigation', async () => {
    await TestBed.configureTestingModule({
      imports: [LinksHost, TranslateTestingModule.forRoot()],
      providers: [provideRouter([])],
    }).compileComponents();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      LEGAL: {
        NAV_LABEL: 'Informations légales',
        PRIVACY: 'Politique de confidentialité',
        NOTICE: 'Mentions légales',
        TERMS: "Conditions générales d'utilisation",
      },
    });
    translate.use('fr');
    const fixture = TestBed.createComponent(LinksHost);
    fixture.detectChanges();
    const nav: HTMLElement = fixture.nativeElement.querySelector('nav');
    expect(nav.getAttribute('aria-label')).toBe('Informations légales');
    const links = Array.from(nav.querySelectorAll('a')).map((a) => [
      a.getAttribute('href'),
      a.textContent?.trim(),
    ]);
    expect(links).toEqual([
      ['/privacy-policy', 'Politique de confidentialité'],
      ['/mentions-legales', 'Mentions légales'],
      ['/cgu', "Conditions générales d'utilisation"],
    ]);
  });
});
