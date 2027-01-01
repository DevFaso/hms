import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';

import { LinkOpenedElsewhereHintComponent } from './link-opened-elsewhere-hint.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('LinkOpenedElsewhereHintComponent — an account link that arrived incomplete', () => {
  function create(offerNewLink: boolean) {
    TestBed.configureTestingModule({
      imports: [LinkOpenedElsewhereHintComponent, TranslateTestingModule.forRoot()],
      providers: [provideRouter([])],
    });
    const fixture = TestBed.createComponent(LinkOpenedElsewhereHintComponent);
    fixture.componentRef.setInput('offerNewLink', offerNewLink);
    fixture.detectChanges();
    return fixture;
  }

  it('says how to open the link, without an action unless asked', () => {
    const el = create(false).nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="link-hint"]')?.textContent).toContain(
      'ACCOUNT_LINK.OPENED_ELSEWHERE_HINT',
    );
    expect(el.querySelector('[data-testid="link-hint-new-link"]')).toBeNull();
  });

  it('offers a new link through the forgot-password dialog of the sign-in page', () => {
    const fixture = create(true);
    const navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);
    const button = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      '[data-testid="link-hint-new-link"]',
    )!;
    expect(button.textContent).toContain('ACCOUNT_LINK.REQUEST_NEW_LINK');

    button.click();

    expect(navigate).toHaveBeenCalledOnceWith(['/login'], { queryParams: { forgot: 'password' } });
  });
});
