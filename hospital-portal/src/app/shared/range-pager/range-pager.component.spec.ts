import { registerLocaleData } from '@angular/common';
import fr from '@angular/common/locales/fr';
import es from '@angular/common/locales/es';
import { LOCALE_ID } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';

import { RangePagerComponent } from './range-pager.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('RangePagerComponent (QA D1379 / D1380 / D1390)', () => {
  let fixture: ComponentFixture<RangePagerComponent>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [RangePagerComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      COMMON: {
        SHOWING_RANGE: 'Showing {{from}}–{{to}} of {{total}}',
        PREVIOUS: 'Previous',
        NEXT: 'Next',
      },
    });
    translate.use('en');
    fixture = TestBed.createComponent(RangePagerComponent);
  });

  function render(
    page: number,
    size: number,
    total: number,
    shown: number | null = null,
  ): HTMLElement {
    fixture.componentRef.setInput('page', page);
    fixture.componentRef.setInput('size', size);
    fixture.componentRef.setInput('total', total);
    fixture.componentRef.setInput('shown', shown);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('says which rows of the server total are on screen', () => {
    const el = render(1, 20, 667);
    expect(el.textContent).toContain('Showing 21–40 of 667');
  });

  it('counts a short last page from the rows it holds', () => {
    const el = render(33, 20, 667, 7);
    expect(el.textContent).toContain('Showing 661–667 of 667');
    expect(
      (el.querySelector('[data-testid="range-pager-next"]') as HTMLButtonElement).disabled,
    ).toBeTrue();
  });

  it('emits the next and previous page, never past either end', () => {
    const pages: number[] = [];
    fixture.componentInstance.pageChange.subscribe((p) => pages.push(p));
    const el = render(0, 10, 25);
    (el.querySelector('[data-testid="range-pager-prev"]') as HTMLButtonElement).click();
    (el.querySelector('[data-testid="range-pager-next"]') as HTMLButtonElement).click();
    expect(pages).toEqual([1]);
  });

  it('shows the count without buttons when everything fits, and nothing when there is nothing', () => {
    let el = render(0, 10, 4);
    expect(el.textContent).toContain('Showing 1–4 of 4');
    expect(el.querySelector('[data-testid="range-pager-next"]')).toBeNull();
    el = render(0, 10, 0);
    expect(el.querySelector('[data-testid="range-pager"]')).toBeNull();
  });
});

for (const [locale, data, expected] of [
  ['fr-FR', fr, '10 001 / 10 020 / 12 345'],
  ['en-US', null, '10,001 / 10,020 / 12,345'],
  ['es-ES', es, '10.001 / 10.020 / 12.345'],
] as const) {
  describe(`RangePager localized counts (${locale}, X-FORMATS)`, () => {
    it('groups all three displayed counts while emitting numeric page indices', async () => {
      if (data) registerLocaleData(data);
      await TestBed.configureTestingModule({
        imports: [RangePagerComponent, TranslateTestingModule.forRoot()],
        providers: [{ provide: LOCALE_ID, useValue: locale }],
      }).compileComponents();
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('test', {
        COMMON: { SHOWING_RANGE: '{{from}} / {{to}} / {{total}}' },
      });
      translate.use('test');
      const fixture = TestBed.createComponent(RangePagerComponent);
      fixture.componentRef.setInput('page', 500);
      fixture.componentRef.setInput('size', 20);
      fixture.componentRef.setInput('total', 12345);
      fixture.detectChanges();
      const el: HTMLElement = fixture.nativeElement;
      const text = el
        .querySelector('.range-pager__info')!
        .textContent!.trim()
        .replace(/[\u00a0\u202f]/g, ' ');
      expect(text).toBe(expected);
      const pages: number[] = [];
      fixture.componentInstance.pageChange.subscribe((page) => pages.push(page));
      (el.querySelector('[data-testid="range-pager-next"]') as HTMLButtonElement).click();
      expect(pages).toEqual([501]);
    });
  });
}
