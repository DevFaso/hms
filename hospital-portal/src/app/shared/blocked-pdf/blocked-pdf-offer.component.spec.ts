import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router, RouterOutlet, provideRouter } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';

import { AuthService } from '../../auth/auth.service';
import { sessionDocumentInterceptor } from '../../interceptors/session-document.interceptor';
import { PrintLabelService, printFileName } from '../../services/print-label.service';
import { BlockedPdfOfferComponent } from './blocked-pdf-offer.component';

@Component({ standalone: true, template: '<h1 data-testid="sign-in">Connexion</h1>' })
class SignInPageStub {}

/** The application root's layout: the routed page, and the offer outside the outlet. */
@Component({
  standalone: true,
  imports: [RouterOutlet, BlockedPdfOfferComponent],
  template: '<router-outlet /><app-blocked-pdf-offer />',
})
class RootHost {}

/**
 * Review of #1729 (F1): the offer to save a PDF whose tab the browser blocked
 * lives at the application root, outside the router outlet. A sign-out must
 * leave nothing of it on the sign-in page, and a PDF still on its way must
 * reach nobody. Real AuthService, BlockedPdfService, PrintLabelService and
 * interceptor; only the browser (window.open) and the server are stand-ins.
 */
describe('Blocked PDF offer across a sign-out (review of #1729)', () => {
  let backend: HttpTestingController;
  let auth: AuthService;
  let router: Router;

  const offer = (root: HTMLElement): HTMLElement | null =>
    root.querySelector('[data-testid="blocked-pdf-offer"]');

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [TranslateModule.forRoot()],
      providers: [
        provideHttpClient(withInterceptors([sessionDocumentInterceptor])),
        provideHttpClientTesting(),
        provideRouter([{ path: 'login', component: SignInPageStub }]),
      ],
    });
    backend = TestBed.inject(HttpTestingController);
    auth = TestBed.inject(AuthService);
    router = TestBed.inject(Router);
    auth.setToken('header.payload.signature');
    // The browser blocks the late tab (Safari does).
    spyOn(window, 'open').and.returnValue(null);
  });

  afterEach(() => {
    // The sign-out's fire-and-forget revocation.
    backend.match((req) => req.url.endsWith('/api/auth/logout'));
    backend.verify();
  });

  it('an offer is waiting, the user signs out: the sign-in page offers nothing', async () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    print
      .getWristbandPdf('p-1')
      .subscribe((blob) => print.openForPrint(blob, printFileName('bracelet', 'p-1')));
    backend.expectOne('/patients/p-1/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    auth.logout();
    await router.navigateByUrl('/login');
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="sign-in"]')).not.toBeNull();
    expect(offer(fixture.nativeElement)).toBeNull();
  });

  it('a PDF still on its way at sign-out is cancelled: no tab, no offer on the sign-in page', async () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    print
      .getWristbandPdf('p-1')
      .subscribe((blob) => print.openForPrint(blob, printFileName('bracelet', 'p-1')));
    const pending = backend.expectOne('/patients/p-1/wristband.pdf');

    auth.logout();
    await router.navigateByUrl('/login');
    fixture.detectChanges();

    expect(pending.cancelled).toBeTrue();
    expect(window.open).not.toHaveBeenCalled();
    expect(offer(fixture.nativeElement)).toBeNull();
  });

  it('a PDF asked for in one session never reaches the next one: sign out before it arrives, sign in again', async () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    print
      .getWristbandPdf('p-old')
      .subscribe((blob) => print.openForPrint(blob, printFileName('bracelet', 'p-old')));
    const old = backend.expectOne('/patients/p-old/wristband.pdf');

    auth.logout();
    await router.navigateByUrl('/login');
    // The next person signs in at the same browser.
    auth.setToken('next.header.payload');
    auth.setUserProfile({ id: 'staff-2', username: 'next.user' } as Parameters<
      AuthService['setUserProfile']
    >[0]);
    fixture.detectChanges();

    // The old response can no longer arrive: the request was cancelled at the sign-out.
    expect(old.cancelled).toBeTrue();
    expect(window.open).not.toHaveBeenCalled();
    expect(offer(fixture.nativeElement)).toBeNull();

    // Positive control: the new session's own PDF is offered as before.
    print
      .getWristbandPdf('p-new')
      .subscribe((blob) => print.openForPrint(blob, printFileName('bracelet', 'p-new')));
    backend.expectOne('/patients/p-new/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(window.open).toHaveBeenCalledTimes(1);
    expect(offer(fixture.nativeElement)).not.toBeNull();
  });
});
