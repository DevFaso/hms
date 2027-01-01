import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router, RouterOutlet, provideRouter } from '@angular/router';

import { AuthService } from '../../auth/auth.service';
import { RoleContextService } from '../../core/role-context.service';
import { sessionDocumentInterceptor } from '../../interceptors/session-document.interceptor';
import { ImpersonationService } from '../../services/impersonation.service';
import { PrintLabelService, printFileName } from '../../services/print-label.service';
import { BlockedPdfOfferComponent } from './blocked-pdf-offer.component';
import { BlockedPdfService } from './blocked-pdf.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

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
      imports: [TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withInterceptors([sessionDocumentInterceptor])),
        provideHttpClientTesting(),
        provideRouter([
          { path: 'login', component: SignInPageStub },
          { path: 'patients/:id', component: SignInPageStub },
        ]),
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
    print.printPdf(print.getWristbandPdf('p-1'), printFileName('bracelet', 'p-1')).subscribe();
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
    print.printPdf(print.getWristbandPdf('p-1'), printFileName('bracelet', 'p-1')).subscribe();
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
    print.printPdf(print.getWristbandPdf('p-old'), printFileName('bracelet', 'p-old')).subscribe();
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
    print.printPdf(print.getWristbandPdf('p-new'), printFileName('bracelet', 'p-new')).subscribe();
    backend.expectOne('/patients/p-new/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(window.open).toHaveBeenCalledTimes(1);
    expect(offer(fixture.nativeElement)).not.toBeNull();
  });
  it("a support session ends: the target's PDF offer and the PDF still on its way are gone (review of #1729)", () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    const impersonation = TestBed.inject(ImpersonationService);
    // A PDF still on its way, then one opened as the target, blocked and offered. (Asked for in
    // that order: asking for a document lets the previous offer go, review of #1729.)
    print
      .printPdf(print.getWristbandPdf('p-pending'), printFileName('bracelet', 'p-pending'))
      .subscribe();
    const pending = backend.expectOne('/patients/p-pending/wristband.pdf');
    print
      .printPdf(print.getWristbandPdf('p-target'), printFileName('bracelet', 'p-target'))
      .subscribe();
    backend.expectOne('/patients/p-target/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    // The support session ends (expiry or 401): the super-admin's own profile returns, no sign-out.
    // Review of #1742: a forced stop ends a support session that is on screen; one is.
    impersonation.active.set({ impersonating: true, targetUsername: 'target' });
    impersonation.forceStop();
    fixture.detectChanges();

    expect(pending.cancelled).toBeTrue();
    expect(window.open).toHaveBeenCalledTimes(1);
    expect(offer(fixture.nativeElement)).toBeNull();
    // The restored session re-reads its scope; nothing else to answer here.
    backend.match(() => true);
  });

  it("a support session starts: the super-admin's PDF offer is gone before the target's profile shows (review of #1729)", () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    const impersonation = TestBed.inject(ImpersonationService);
    print.printPdf(print.getWristbandPdf('p-own'), printFileName('bracelet', 'p-own')).subscribe();
    backend.expectOne('/patients/p-own/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    impersonation
      .start({ targetUserId: 'target-1', reason: 'support ticket' } as Parameters<
        ImpersonationService['start']
      >[0])
      .subscribe();
    backend.expectOne('/super-admin/impersonation/start').flush({
      accessToken: 'h.e30.s',
      impersonatorUserId: 'super-1',
      impersonatorUsername: 'super.admin',
      targetUserId: 'target-1',
      targetUsername: 'target.user',
      expiresAt: new Date(Date.now() + 300_000).toISOString(),
    });
    fixture.detectChanges();

    expect(offer(fixture.nativeElement)).toBeNull();
    impersonation.forceStop();
    backend.match(() => true);
  });
  it("patient A's wristband is never offered on patient B's chart (review of #1729)", async () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    await router.navigateByUrl('/patients/a');
    print.printPdf(print.getWristbandPdf('a'), printFileName('bracelet', 'a')).subscribe();
    backend.expectOne('/patients/a/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    // A tab of the same chart keeps it: the same patient is on screen.
    await router.navigateByUrl('/patients/a?tab=labs');
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    // Review of #1743: another patient's chart lets A's offer go by itself; nothing is asked for in
    // between, so no new request clears it first.
    await router.navigateByUrl('/patients/b');
    fixture.detectChanges();

    expect(offer(fixture.nativeElement)).toBeNull();
    expect(window.open).toHaveBeenCalledTimes(1);
  });

  it("a wristband of patient A still on its way never arrives on patient B's chart (review of #1743)", async () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    await router.navigateByUrl('/patients/a');
    print.printPdf(print.getWristbandPdf('a'), printFileName('bracelet', 'a')).subscribe();
    const pending = backend.expectOne('/patients/a/wristband.pdf');

    await router.navigateByUrl('/patients/b');
    fixture.detectChanges();

    expect(pending.cancelled).toBeTrue();
    expect(offer(fixture.nativeElement)).toBeNull();
    expect(window.open).not.toHaveBeenCalled();
  });

  it('review of #1743: a button still naming A saves nothing once B replaced it unseen', () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    const saved: string[] = [];
    spyOn(HTMLAnchorElement.prototype, 'click').and.callFake(function (this: HTMLAnchorElement) {
      saved.push(this.download);
    });
    print.printPdf(print.getWristbandPdf('a'), printFileName('bracelet', 'a')).subscribe();
    backend.expectOne('/patients/a/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    const button = fixture.nativeElement.querySelector(
      '[data-testid="blocked-pdf-download"]',
    ) as HTMLButtonElement;

    // B replaces A in the service before the view is drawn again.
    print.printPdf(print.getWristbandPdf('b'), printFileName('bracelet', 'b')).subscribe();
    backend.expectOne('/patients/b/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    button.click();

    expect(saved).toEqual([]);
    // B's offer stays for its own button.
    expect(TestBed.inject(BlockedPdfService).blocked()?.filename).toBe('bracelet-b.pdf');
  });

  it('a change of acting hospital lets the offer go (review of #1729)', () => {
    const fixture = TestBed.createComponent(RootHost);
    const print = TestBed.inject(PrintLabelService);
    const roles = TestBed.inject(RoleContextService);
    roles.activeHospitalId = 'hospital-1';
    fixture.detectChanges();
    print.printPdf(print.getWristbandPdf('a'), printFileName('bracelet', 'a')).subscribe();
    backend.expectOne('/patients/a/wristband.pdf').flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    roles.activeHospitalId = 'hospital-2';
    TestBed.flushEffects();
    fixture.detectChanges();

    expect(offer(fixture.nativeElement)).toBeNull();
  });
});
