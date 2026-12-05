import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { FiscalNoticeComponent } from './fiscal-notice.component';

describe('FiscalNoticeComponent (scorecard M6)', () => {
  let fixture: ComponentFixture<FiscalNoticeComponent>;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [FiscalNoticeComponent, TranslateModule.forRoot()],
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

  it('RSI and CME print none', () => {
    expect(noticeFor('RSI')).toBeNull();
    expect(noticeFor('CME')).toBeNull();
  });
});
