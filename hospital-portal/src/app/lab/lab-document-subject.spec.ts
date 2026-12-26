import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import { AuthService } from '../auth/auth.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { sessionDocumentInterceptor } from '../interceptors/session-document.interceptor';
import { HospitalResponse, HospitalService } from '../services/hospital.service';
import { LabOrderResponse, LabService, LabSpecimen } from '../services/lab.service';
import { PatientService } from '../services/patient.service';
import { ProfileService } from '../services/profile.service';
import { BlockedPdfOfferComponent } from '../shared/blocked-pdf/blocked-pdf-offer.component';
import { BlockedPdfService } from '../shared/blocked-pdf/blocked-pdf.service';
import { roleContextStub } from '../testing/role-context.stub';
import { LabComponent } from './lab';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Review of #1729 (High): the lab's specimen dialog switches order on the same
 * page, with no navigation. Patient A's specimen label (blocked, or still on
 * its way) was then opened or offered over patient B's specimens. Real
 * PrintLabelService, BlockedPdfService, DocumentContextService, offer and
 * interceptor; the label is read over the real HttpClient. Fictional data.
 */
describe('Lab: a specimen label belongs to the order it was printed from (review of #1729)', () => {
  let backend: HttpTestingController;

  const order = (id: string, patientId: string): LabOrderResponse =>
    ({
      id,
      labOrderCode: id,
      patientId,
      patientFullName: `Patient ${patientId}`,
      hospitalId: 'hospital-1',
      labTestName: 'CBC',
      labTestCode: 'CBC',
      orderDatetime: '2026-12-01T08:00:00',
      status: 'COLLECTED',
    }) as LabOrderResponse;
  const ORDER_A = order('order-a', 'patient-a');
  const ORDER_B = order('order-b', 'patient-b');
  const SPECIMEN_A = { id: 'specimen-a1', labOrderId: 'order-a' } as LabSpecimen;
  const LABEL_A = '/lab-specimens/specimen-a1/label.pdf';
  // A second tube of the same order (gpt-6.2-astra review of #1729).
  const SPECIMEN_A2 = {
    id: 'b2c3d4e5-0000-4000-8000-000000000002',
    labOrderId: 'order-a',
  } as LabSpecimen;
  const LABEL_A2 = '/lab-specimens/b2c3d4e5-0000-4000-8000-000000000002/label.pdf';

  const offer = (root: HTMLElement): HTMLElement | null =>
    root.querySelector('[data-testid="blocked-pdf-offer"]');

  beforeEach(async () => {
    const lab = jasmine.createSpyObj<LabService>('LabService', [
      'listOrders',
      'listTestDefinitions',
      'listPerformingLabs',
      'listSpecimens',
      'getOrder',
      'listOrderResults',
    ]);
    lab.listOrders.and.returnValue(of([ORDER_A, ORDER_B]));
    lab.listTestDefinitions.and.returnValue(of([]));
    lab.listPerformingLabs.and.returnValue(of([]));
    lab.listSpecimens.and.callFake((orderId: string) =>
      of(orderId === 'order-a' ? [SPECIMEN_A] : []),
    );
    lab.getOrder.and.callFake((id: string) => of(id === 'order-a' ? ORDER_A : ORDER_B));
    lab.listOrderResults.and.returnValue(of([]));
    const hospitals = jasmine.createSpyObj<HospitalService>('HospitalService', [
      'list',
      'getMyHospitalAsResponse',
    ]);
    hospitals.list.and.returnValue(of([]));
    hospitals.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'hospital-1', name: 'Hôpital fictif' } as unknown as HospitalResponse),
    );
    const patients = jasmine.createSpyObj<PatientService>('PatientService', ['list', 'getById']);
    patients.list.and.returnValue(of([]));
    const profile = jasmine.createSpyObj<ProfileService>('ProfileService', ['getAssignments']);
    profile.getAssignments.and.returnValue(of([]));
    const auth = jasmine.createSpyObj<AuthService>('AuthService', ['hasAnyRole', 'getUserProfile']);
    auth.hasAnyRole.and.callFake((roles: string[]) => roles.includes('ROLE_LAB_SCIENTIST'));
    auth.getUserProfile.and.returnValue({
      staffId: 'staff-1',
    } as unknown as ReturnType<AuthService['getUserProfile']>);

    await TestBed.configureTestingModule({
      imports: [LabComponent, BlockedPdfOfferComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withInterceptors([sessionDocumentInterceptor])),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: LabService, useValue: lab },
        { provide: HospitalService, useValue: hospitals },
        { provide: PatientService, useValue: patients },
        { provide: ProfileService, useValue: profile },
        { provide: AuthService, useValue: auth },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warning']),
        },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'hospital-1',
            roles: ['ROLE_LAB_SCIENTIST'],
          }),
        },
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
      ],
    }).compileComponents();
    backend = TestBed.inject(HttpTestingController);
    // The browser blocks the late tab (Safari does).
    spyOn(window, 'open').and.returnValue(null);
  });

  afterEach(() => {
    backend.match(() => true);
  });

  function render() {
    const page = TestBed.createComponent(LabComponent);
    const root = TestBed.createComponent(BlockedPdfOfferComponent);
    page.detectChanges();
    root.detectChanges();
    return { lab: page.componentInstance, page, root };
  }

  it("order A's label offer goes when the specimens of order B open", () => {
    const { lab, root } = render();
    lab.openSpecimens(ORDER_A);
    lab.printSpecimenLabel(SPECIMEN_A);
    backend.expectOne(LABEL_A).flush(new Blob(['%PDF-1.4']));
    root.detectChanges();
    expect(offer(root.nativeElement)).not.toBeNull();

    lab.openSpecimens(ORDER_B);
    root.detectChanges();

    expect(offer(root.nativeElement)).toBeNull();
  });

  it('a label of order A still on its way when order B opens is dropped: request cancelled, no tab, no offer', () => {
    const { lab, root } = render();
    lab.openSpecimens(ORDER_A);
    lab.printSpecimenLabel(SPECIMEN_A);
    const late = backend.expectOne(LABEL_A);

    lab.openSpecimens(ORDER_B);
    root.detectChanges();

    expect(late.cancelled).toBeTrue();
    expect(window.open).not.toHaveBeenCalled();
    expect(offer(root.nativeElement)).toBeNull();
    // The print button is free again for order B's specimens.
    expect(lab.printingSpecimenId()).toBeNull();
  });

  it('closing and reopening the same order keeps its own label: no change of subject', () => {
    const { lab, root } = render();
    lab.openSpecimens(ORDER_A);
    lab.printSpecimenLabel(SPECIMEN_A);
    backend.expectOne(LABEL_A).flush(new Blob(['%PDF-1.4']));
    root.detectChanges();

    lab.closeSpecimens();
    lab.openSpecimens(ORDER_A);
    root.detectChanges();

    expect(offer(root.nativeElement)).not.toBeNull();
  });

  describe('two specimens of one order (review of #1729): the offer is the tube asked for', () => {
    const download = (root: HTMLElement) =>
      root.querySelector<HTMLButtonElement>('[data-testid="blocked-pdf-download"]');

    it("asking for specimen B's label lets A's offer go while B loads; A is never saved as B", () => {
      const saved: string[] = [];
      spyOn(HTMLAnchorElement.prototype, 'click').and.callFake(function (this: HTMLAnchorElement) {
        saved.push(this.download);
      });
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', { BLOCKED_PDF: { DOCUMENT: 'Document : {{ name }}' } });
      translate.use('fr');
      const name = (root: HTMLElement) =>
        root.querySelector('[data-testid="blocked-pdf-name"]')?.textContent ?? '';
      const { lab, root } = render();
      lab.openSpecimens(ORDER_A);
      lab.printSpecimenLabel(SPECIMEN_A);
      backend.expectOne(LABEL_A).flush(new Blob(['%PDF-1.4 A']));
      root.detectChanges();
      expect(name(root.nativeElement)).toContain('etiquette-prelevement-specimen-a1.pdf');

      // Specimen B of the same order: same patient, same order, another tube.
      lab.printSpecimenLabel(SPECIMEN_A2);
      const pendingB = backend.expectOne(LABEL_A2);
      root.detectChanges();

      // While B loads there is nothing to save: no « Télécharger le PDF » for A's label.
      expect(offer(root.nativeElement)).toBeNull();
      expect(download(root.nativeElement)).toBeNull();
      expect(saved).toEqual([]);

      pendingB.flush(new Blob(['%PDF-1.4 B']));
      root.detectChanges();
      // The offer that comes back names B, and saves B.
      expect(name(root.nativeElement)).toContain(
        'etiquette-prelevement-b2c3d4e5-0000-4000-8000-000000000002.pdf',
      );
      download(root.nativeElement)!.click();
      expect(saved).toEqual(['etiquette-prelevement-b2c3d4e5-0000-4000-8000-000000000002.pdf']);
      expect(TestBed.inject(BlockedPdfService).blocked()).toBeNull();
    });
  });
});
