import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { ApiTimeoutBannerComponent } from './api-timeout-banner.component';
import { ApiTimeoutService } from '../core/api-timeout.service';
import { ConnectivityService } from '../core/connectivity.service';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('D3602 shared API timeout notice', () => {
  let fixture: ComponentFixture<ApiTimeoutBannerComponent>;
  let notice: ApiTimeoutService;
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [ApiTimeoutBannerComponent, TranslateTestingModule.forRoot()],
    });
    notice = TestBed.inject(ApiTimeoutService);
    fixture = TestBed.createComponent(ApiTimeoutBannerComponent);
  });
  for (const [why, arrange] of [
    ['vital signs wait on this device', () => notice.reloadLoses.set(true)],
    [
      'the server cannot be reached',
      () => TestBed.inject(ConnectivityService).state.set('unreachable'),
    ],
  ] as const) {
    it(`never proposes a reload while ${why}: it would lose the page (QA OFF-02)`, () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', fr);
      translate.use('fr');
      arrange();
      notice.noteTimeout('POST');
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      expect(el.querySelector('[data-testid="api-timeout-retry"]')).toBeNull();
      expect(el.textContent).toContain(fr.API_TIMEOUT.WRITE_UNKNOWN);
      expect(el.textContent).toContain(fr.API_TIMEOUT.NO_RELOAD);
      expect(el.textContent).not.toContain(fr.API_TIMEOUT.KEEP_INPUT);
      // It can still be closed.
      (el.querySelector('button:last-child') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(el.querySelector('[role="alert"]')).toBeNull();
      TestBed.inject(ConnectivityService).state.set('online');
    });
  }
  for (const [lang, translations] of Object.entries({ en, fr, es })) {
    it(`never claims a read may have saved data in ${lang}`, () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(lang, translations);
      translate.use(lang).subscribe();
      notice.noteTimeout('GET');
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('[data-testid="api-timeout-write"]')).toBeNull();
      expect(fixture.nativeElement.textContent).not.toContain(
        translations.API_TIMEOUT.WRITE_UNKNOWN,
      );
    });
    it(`shows a translated timeout and deliberate reload in ${lang}`, () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(lang, translations);
      translate.use(lang);
      notice.noteTimeout('POST');
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const banner = el.querySelector('[role="alert"]')!;
      expect(banner.textContent).toContain(translations.API_TIMEOUT.TITLE);
      expect(banner.textContent).toContain(translations.API_TIMEOUT.WRITE_UNKNOWN);
      expect(banner.textContent).toContain(translations.API_TIMEOUT.KEEP_INPUT);
      const reload = spyOn(fixture.componentInstance, 'reload');
      (el.querySelector('[data-testid="api-timeout-retry"]') as HTMLButtonElement).click();
      expect(reload).toHaveBeenCalledTimes(1);
      expect(el.textContent).not.toContain('API_TIMEOUT.');
      (el.querySelector('button:last-child') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(el.querySelector('[role="alert"]')).toBeNull();
    });
  }
});
