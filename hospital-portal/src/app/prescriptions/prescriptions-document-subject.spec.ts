import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router, RouterOutlet, provideRouter } from '@angular/router';
import { Observable, of } from 'rxjs';

import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { sessionDocumentInterceptor } from '../interceptors/session-document.interceptor';
import { PatientService } from '../services/patient.service';
import {
  CommunityPharmacyService,
  PrescriptionResponse,
  PrescriptionService,
} from '../services/prescription.service';
import { StaffService } from '../services/staff.service';
import { BlockedPdfOfferComponent } from '../shared/blocked-pdf/blocked-pdf-offer.component';
import { PrescriptionsComponent } from './prescriptions';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/** The application root's layout: the routed page, and the offer outside the outlet. */
@Component({
  standalone: true,
  imports: [RouterOutlet, BlockedPdfOfferComponent],
  template: '<router-outlet /><app-blocked-pdf-offer />',
})
class RootHost {}

/**
 * Review of #1729 (High): /prescriptions?patientId=A to ?patientId=B is a
 * query-only navigation: the path does not change, and patient A's ordonnance
 * (blocked, or still on its way) was offered on patient B's orders. Real
 * router, ActivatedRoute, DocumentContextService, BlockedPdfService,
 * PrintLabelService, offer and interceptor; the ordonnance is read over the
 * real HttpClient. Fictional patients and ids.
 */
describe('Prescriptions: an ordonnance belongs to the patient it was asked for (review of #1729)', () => {
  let backend: HttpTestingController;
  let router: Router;

  const offer = (root: HTMLElement): HTMLElement | null =>
    root.querySelector('[data-testid="blocked-pdf-offer"]');
  const ORDONNANCE_A = '/prescriptions/rx-patient-a/ordonnance';

  beforeEach(async () => {
    const prescriptions = jasmine.createSpyObj<PrescriptionService>('PrescriptionService', [
      'list',
      'page',
      'getOrdonnancePdf',
    ]);
    prescriptions.list.and.returnValue(of([]));
    // A search for patient A's name finds only patient A's order (fictional data): the list
    // becomes patient A's (D1573). The hospital's list itself is empty.
    prescriptions.page.and.callFake((filters, page, size) => {
      const content = filters.search?.trim()
        ? [
            {
              id: 'rx-patient-a',
              patientId: 'patient-a',
              patientFullName: 'Patient Fictif A',
              status: 'SIGNED',
            } as PrescriptionResponse,
          ]
        : [];
      return of({
        content,
        totalElements: content.length,
        totalPages: content.length ? 1 : 0,
        number: page,
        size,
        last: true,
      });
    });
    // The PDF itself goes over the wire, through the interceptor.
    prescriptions.getOrdonnancePdf.and.callFake((id: string): Observable<Blob> =>
      TestBed.inject(HttpClient).get(`/prescriptions/${id}/ordonnance`, {
        responseType: 'blob',
      }),
    );
    const staff = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staff.list.and.returnValue(of([]));
    const patients = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patients.list.and.returnValue(of([]));
    const pharmacies = jasmine.createSpyObj<CommunityPharmacyService>('CommunityPharmacyService', [
      'list',
    ]);
    pharmacies.list.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [RootHost, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withInterceptors([sessionDocumentInterceptor])),
        provideHttpClientTesting(),
        provideRouter([{ path: 'prescriptions', component: PrescriptionsComponent }]),
        { provide: PrescriptionService, useValue: prescriptions },
        { provide: StaffService, useValue: staff },
        { provide: PatientService, useValue: patients },
        { provide: CommunityPharmacyService, useValue: pharmacies },
        {
          provide: HospitalScopeUrlService,
          useValue: jasmine.createSpyObj('HospitalScopeUrlService', ['applyUrlScopeSync']),
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warning']),
        },
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: signal(false),
            globalView: signal(false),
            activeHospitalId: 'hospital-1',
            effectiveHospitalIdForRequest: signal('hospital-1'),
            hasAnyActiveRole: (roles: string[]) => roles.includes('ROLE_DOCTOR'),
            activeRoles: ['ROLE_DOCTOR'],
            activeRole: 'ROLE_DOCTOR',
          },
        },
      ],
    }).compileComponents();
    backend = TestBed.inject(HttpTestingController);
    router = TestBed.inject(Router);
    // The browser blocks the late tab (Safari does).
    spyOn(window, 'open').and.returnValue(null);
  });

  afterEach(() => {
    // The page's other reads (prescribers, pharmacies…) are not under test.
    backend.match(() => true);
  });

  const printA = (page: PrescriptionsComponent) =>
    page.printOrdonnance({ id: 'rx-patient-a' } as PrescriptionResponse);

  it('?patientId=A to ?patientId=B lets the offer go and cancels the ordonnance still on its way; ?tab= keeps it', async () => {
    const fixture = TestBed.createComponent(RootHost);
    await router.navigateByUrl('/prescriptions?patientId=patient-a');
    fixture.detectChanges();
    const page = fixture.debugElement.query(
      (el) => el.componentInstance instanceof PrescriptionsComponent,
    ).componentInstance as PrescriptionsComponent;

    printA(page);
    backend.expectOne(ORDONNANCE_A).flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    // Another view of the same patient (a tab, a filter) keeps it.
    await router.navigateByUrl('/prescriptions?patientId=patient-a&tab=signed');
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    // A second ordonnance of A is on its way when the URL moves to patient B.
    printA(page);
    const pending = backend.expectOne(ORDONNANCE_A);
    await router.navigateByUrl('/prescriptions?patientId=patient-b');
    fixture.detectChanges();

    expect(pending.cancelled).toBeTrue();
    expect(offer(fixture.nativeElement)).toBeNull();
    expect(window.open).toHaveBeenCalledTimes(1);
  });

  it('leaving the patient for the hospital list (no patientId) lets the offer go too', async () => {
    const fixture = TestBed.createComponent(RootHost);
    await router.navigateByUrl('/prescriptions?patientId=patient-a');
    fixture.detectChanges();
    const page = fixture.debugElement.query(
      (el) => el.componentInstance instanceof PrescriptionsComponent,
    ).componentInstance as PrescriptionsComponent;
    printA(page);
    backend.expectOne(ORDONNANCE_A).flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();

    await router.navigateByUrl('/prescriptions');
    fixture.detectChanges();

    expect(offer(fixture.nativeElement)).toBeNull();
  });

  it("a search that named patient A, cleared back to the hospital's list without navigating, lets A's offer go", async () => {
    const fixture = TestBed.createComponent(RootHost);
    await router.navigateByUrl('/prescriptions');
    fixture.detectChanges();
    const page = fixture.debugElement.query(
      (el) => el.componentInstance instanceof PrescriptionsComponent,
    ).componentInstance as PrescriptionsComponent;
    const delay = PrescriptionsComponent.SEARCH_DELAY_MS;
    const settle = () => new Promise((resolve) => setTimeout(resolve, delay + 20));

    // The search names patient A: the list is patient A's (no URL change).
    page.searchTerm = 'Patient Fictif A';
    page.onSearchInput();
    await settle();
    printA(page);
    backend.expectOne(ORDONNANCE_A).flush(new Blob(['%PDF-1.4']));
    fixture.detectChanges();
    expect(offer(fixture.nativeElement)).not.toBeNull();
    const url = router.url;

    // The search is cleared: the hospital's list of every patient, still no navigation.
    page.searchTerm = '';
    page.onSearchInput();
    await settle();
    fixture.detectChanges();

    expect(router.url).toBe(url);
    expect(offer(fixture.nativeElement)).toBeNull();
  });

  it("an ordonnance of patient A still on its way when the search goes back to the hospital's list is dropped", async () => {
    const fixture = TestBed.createComponent(RootHost);
    await router.navigateByUrl('/prescriptions');
    fixture.detectChanges();
    const page = fixture.debugElement.query(
      (el) => el.componentInstance instanceof PrescriptionsComponent,
    ).componentInstance as PrescriptionsComponent;
    const delay = PrescriptionsComponent.SEARCH_DELAY_MS;
    const settle = () => new Promise((resolve) => setTimeout(resolve, delay + 20));
    page.searchTerm = 'Patient Fictif A';
    page.onSearchInput();
    await settle();
    printA(page);
    const pending = backend.expectOne(ORDONNANCE_A);

    page.searchTerm = '';
    page.onSearchInput();
    await settle();
    fixture.detectChanges();

    expect(pending.cancelled).toBeTrue();
    expect(window.open).not.toHaveBeenCalled();
    expect(offer(fixture.nativeElement)).toBeNull();
  });
});
