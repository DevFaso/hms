import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { FiscalNoticeComponent } from './fiscal-notice.component';
import fr from '../../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('FiscalNoticeComponent (scorecard M6)', () => {
  let fixture: ComponentFixture<FiscalNoticeComponent>;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [FiscalNoticeComponent, TranslateTestingModule.forRoot()],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      FISCAL_NOTICE: { NOT_CERTIFIED: 'not certified', MANAGEMENT_DOCUMENT: 'management document' },
    });
    translate.use('en');
    fixture = TestBed.createComponent(FiscalNoticeComponent);
  });

  function noticeFor(value: string | null | undefined): string | null {
    fixture.componentRef.setInput('attachment', value);
    fixture.detectChanges();
    return (
      fixture.nativeElement.querySelector('[data-testid="fiscal-notice"]')?.textContent?.trim() ??
      null
    );
  }

  it('DGE and DME print the full notice', () => {
    expect(noticeFor('DGE')).toBe('not certified');
    expect(noticeFor('DME')).toBe('not certified');
  });

  it('an unknown or missing attachment prints the soft notice, never nothing', () => {
    expect(noticeFor('UNKNOWN')).toBe('management document');
    expect(noticeFor(null)).toBe('management document');
    expect(noticeFor(undefined)).toBe('management document');
  });

  it('explains the missing tax attachment on the French screen', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    expect(noticeFor('UNKNOWN')).toContain('rattachement fiscal non renseigné');
    expect(noticeFor('UNKNOWN')).toContain('vérifiez');
  });

  it('RSI and CME print none', () => {
    expect(noticeFor('RSI')).toBeNull();
    expect(noticeFor('CME')).toBeNull();
  });
});
