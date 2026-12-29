import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { HttpErrorResponse, provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { By } from '@angular/platform-browser';
import { of, Subject, throwError } from 'rxjs';

import { ImagingComponent } from './imaging';
import { ImagingImagesComponent } from './imaging-images/imaging-images.component';
import {
  ImagingService,
  ImagingOrderResponse,
  ImagingReportResponse,
} from '../services/imaging.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { PatientResponse, PatientService } from '../services/patient.service';
import { EncounterResponse, EncounterService } from '../services/encounter.service';
import { convertToParamMap } from '@angular/router';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { AuthService } from '../auth/auth.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { invalidDateInputs } from '../shared/forms/date-submit-guard';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function mockOrder(overrides: Partial<ImagingOrderResponse> = {}): ImagingOrderResponse {
  return {
    id: 'o1',
    patientId: 'p1',
    patientDisplayName: 'John Doe',
    hospitalId: 'h1',
    modality: 'XRAY',
    studyType: 'Chest X-Ray',
    priority: 'ROUTINE',
    status: 'ORDERED',
    ...overrides,
  } as ImagingOrderResponse;
}

function mockReport(overrides: Partial<ImagingReportResponse> = {}): ImagingReportResponse {
  return {
    id: 'r1',
    imagingOrderId: 'o1',
    modality: 'XRAY',
    reportStatus: 'FINAL',
    ...overrides,
  } as ImagingReportResponse;
}

describe('ImagingComponent', () => {
  let component: ImagingComponent;
  let imagingSpy: jasmine.SpyObj<ImagingService>;
  let hospitalSpy: jasmine.SpyObj<HospitalService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let authSpy: jasmine.SpyObj<AuthService>;

  beforeEach(async () => {
    imagingSpy = jasmine.createSpyObj('ImagingService', [
      'getAllOrders',
      'createOrder',
      'checkDuplicates',
      'updateOrder',
      'updateOrderStatus',
      'getReportsForOrder',
      'getReportsByHospital',
      'getLatestReportByOrder',
      'acknowledgeCriticalReport',
      'updateReportStatus',
      'createReport',
      'updateReport',
      'signReport',
    ]);
    // QA D1921 (r53): a new order asks for its duplicates first; none here.
    imagingSpy.checkDuplicates.and.returnValue(of([]));
    imagingSpy.getAllOrders.and.returnValue(
      of([
        mockOrder(),
        mockOrder({ id: 'o2', status: 'COMPLETED' }),
        mockOrder({ id: 'o3', status: 'CANCELLED' }),
      ]),
    );
    hospitalSpy = jasmine.createSpyObj('HospitalService', ['list', 'getMyHospitalAsResponse']);
    hospitalSpy.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'City Hospital' } as HospitalResponse),
    );
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error', 'info']);
    authSpy = jasmine.createSpyObj('AuthService', ['getHospitalId', 'getUserProfile']);
    authSpy.getHospitalId.and.returnValue('h1');
    authSpy.getUserProfile.and.returnValue({ staffId: 'st1' } as never);
    const patientSpy = jasmine.createSpyObj('PatientService', ['list', 'getById']);
    patientSpy.list.and.returnValue(of([]));
    patientSpy.getById.and.returnValue(of({ id: 'p1' } as PatientResponse));
    const roleCtx = {
      isSuperAdmin: () => false,
      activeHospitalId: 'h1',
      hasAnyActiveRole: () => true,
    } as unknown as RoleContextService;

    await TestBed.configureTestingModule({
      imports: [ImagingComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: ImagingService, useValue: imagingSpy },
        { provide: HospitalService, useValue: hospitalSpy },
        { provide: PatientService, useValue: patientSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: AuthService, useValue: authSpy },
        { provide: RoleContextService, useValue: roleCtx },
      ],
    }).compileComponents();

    component = TestBed.createComponent(ImagingComponent).componentInstance;
  });

  describe('review of #1822: reads of another view, and the Results view', () => {
    const refused = () => throwError(() => ({ status: 504 }));
    function render() {
      const fixture = TestBed.createComponent(ImagingComponent);
      const c = fixture.componentInstance;
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
      return { fixture, c, shown };
    }

    it('orders: a failed read for another hospital drops the rows of the combined view', () => {
      const { fixture, c, shown } = render();
      // A super-admin on « Tous les hôpitaux » picks one hospital, and its read fails.
      (c as unknown as { canPickHospital: boolean }).canPickHospital = true;
      c.load();
      expect(c.orders().length).toBe(3);
      (imagingSpy as unknown as { getOrdersByHospital: jasmine.Spy }).getOrdersByHospital = jasmine
        .createSpy('getOrdersByHospital')
        .and.returnValue(refused());
      c.setHospitalFilter('h2');
      fixture.detectChanges();

      expect(c.orders()).toEqual([]);
      expect(c.filtered()).toEqual([]);
      expect(shown('imaging-orders-load-failed')!.textContent).toContain('COMMON.LIST_LOAD_FAILED');
      expect(shown('imaging-orders-empty')).toBeNull();
    });

    it('orders: an older answer landing late changes nothing', () => {
      const { c } = render();
      const older = new Subject<never>();
      const newer = new Subject<never>();
      imagingSpy.getAllOrders.and.returnValues(older, newer);
      c.load();
      c.load();
      newer.error({ status: 504 });
      older.next([] as never);
      expect(c.loadFailed()).toBeTrue();
      expect(c.orders().length).toBe(3);
    });

    it('results: a failed read is not « no report »; « Réessayer » reads again', () => {
      const { fixture, c, shown } = render();
      imagingSpy.getReportsByHospital.and.returnValue(refused());
      c.setView('results');
      fixture.detectChanges();
      expect(c.reportsLoadFailed()).toBeTrue();
      expect(shown('imaging-reports-load-failed')!.textContent).toContain(
        'COMMON.LIST_LOAD_FAILED',
      );
      expect(shown('imaging-reports-empty')).toBeNull();

      imagingSpy.getReportsByHospital.and.returnValue(of([]));
      shown('imaging-reports-load-failed')!.querySelector('button')!.click();
      fixture.detectChanges();
      expect(shown('imaging-reports-load-failed')).toBeNull();
      expect(shown('imaging-reports-empty')).not.toBeNull();
    });

    it('results: a failed read of another status drops the reports; the same status keeps them, marked', () => {
      const { fixture, c, shown } = render();
      imagingSpy.getReportsByHospital.and.returnValue(of([mockReport()]));
      c.setView('results');
      expect(c.reports().length).toBe(1);

      imagingSpy.getReportsByHospital.and.returnValue(refused());
      c.loadReports();
      fixture.detectChanges();
      expect(c.reports().length).toBe(1);
      expect(shown('imaging-reports-load-failed')!.textContent).toContain('COMMON.LIST_STALE');

      c.setReportStatusFilter(c.reportStatusFilter() === 'DRAFT' ? 'FINAL' : 'DRAFT');
      fixture.detectChanges();
      expect(c.reports()).toEqual([]);
      expect(shown('imaging-reports-load-failed')!.textContent).toContain(
        'COMMON.LIST_LOAD_FAILED',
      );
      expect(shown('imaging-reports-empty')).toBeNull();
    });

    it('results: a hospital changed from the Orders view drops the answer of a reports read still on its way', () => {
      const { c } = render();
      (c as unknown as { canPickHospital: boolean }).canPickHospital = true;
      (imagingSpy as unknown as { getOrdersByHospital: jasmine.Spy }).getOrdersByHospital = jasmine
        .createSpy('getOrdersByHospital')
        .and.returnValue(of([]));
      const late = new Subject<never>();
      imagingSpy.getReportsByHospital.and.returnValue(late);
      c.hospitalFilter.set('h1');
      c.setView('results');
      expect(c.reportsLoading()).toBeTrue();

      c.setView('orders');
      c.setHospitalFilter('h2');
      late.next([mockReport()] as never);
      expect(c.reports()).toEqual([]);
      expect(c.reportsLoading()).toBeFalse();
    });

    it('results: « À signer » that could not be read drops the reports of the status before', () => {
      const { fixture, c, shown } = render();
      const http = TestBed.inject(HttpTestingController);
      imagingSpy.getReportsByHospital.and.returnValue(of([mockReport()]));
      c.setView('results');
      http.match(() => true).forEach((r) => !r.cancelled && r.flush([]));
      expect(c.reports().length).toBe(1);

      c.showToSign();
      http
        .expectOne('/imaging/results/to-sign')
        .flush('down', { status: 504, statusText: 'Gateway Timeout' });
      fixture.detectChanges();
      expect(c.reports()).toEqual([]);
      expect(c.reportsLoadFailed()).toBeTrue();
      expect(shown('imaging-reports-load-failed')).not.toBeNull();
      expect(shown('imaging-reports-empty')).toBeNull();
    });
  });

  it('QA r117: orders that could not be read are not « no order »; a failed refresh keeps the rows', () => {
    const fixture = TestBed.createComponent(ImagingComponent);
    const c = fixture.componentInstance;
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(c.orders().length).toBe(3);

    imagingSpy.getAllOrders.and.returnValue(throwError(() => ({ status: 504 })));
    c.load();
    fixture.detectChanges();
    expect(c.orders().length).toBe(3);
    expect(shown('imaging-orders-load-failed')!.textContent).toContain('COMMON.LIST_STALE');

    // With nothing read at all, the failure is the whole list: never the empty state.
    c.orders.set([]);
    c.filtered.set([]);
    fixture.detectChanges();
    expect(shown('imaging-orders-load-failed')!.textContent).toContain('COMMON.LIST_LOAD_FAILED');
    expect(shown('imaging-orders-empty')).toBeNull();

    imagingSpy.getAllOrders.and.returnValue(of([]));
    shown('imaging-orders-load-failed')!.querySelector('button')!.click();
    fixture.detectChanges();
    expect(shown('imaging-orders-load-failed')).toBeNull();
    expect(shown('imaging-orders-empty')).not.toBeNull();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  describe('QA r97 R97-05: /imaging?new=1&patientId=…&encounterId=…', () => {
    const openFrom = (query: Record<string, string>) => {
      (component as unknown as { route: unknown }).route = {
        snapshot: { queryParamMap: convertToParamMap(query) },
      };
      component.ngOnInit();
    };
    const visits = [
      { id: 'enc-latest', status: 'IN_PROGRESS', encounterDate: '2026-12-12T10:00:00' },
      { id: 'enc-asked', status: 'TRIAGE', encounterDate: '2026-12-12T08:00:00' },
    ] as EncounterResponse[];

    it('opens the order form on that patient and that visit', () => {
      spyOn(EncounterService.prototype, 'list').and.returnValue(of(visits));
      openFrom({ new: '1', patientId: 'p1', encounterId: 'enc-asked', hospitalId: 'h1' });
      expect(component.showModal()).toBeTrue();
      expect(component.form.patientId).toBe('p1');
      expect(component.form.encounterId).toBe('enc-asked');
    });

    it('keeps the latest open visit when the one asked for is not open', () => {
      spyOn(EncounterService.prototype, 'list').and.returnValue(of(visits));
      openFrom({ new: '1', patientId: 'p1', encounterId: 'enc-closed', hospitalId: 'h1' });
      expect(component.form.encounterId).toBe('enc-latest');
    });

    it('opens nothing without ?new=1', () => {
      openFrom({ patientId: 'p1', encounterId: 'enc-asked' });
      expect(component.showModal()).toBeFalse();
    });
  });

  it('loads orders and locks the hospital for non-super-admins on init', () => {
    component.ngOnInit();
    expect(imagingSpy.getAllOrders).toHaveBeenCalled();
    expect(component.orders().length).toBe(3);
    expect(component.loading()).toBeFalse();
    expect(hospitalSpy.getMyHospitalAsResponse).toHaveBeenCalled();
    expect(hospitalSpy.list).not.toHaveBeenCalled();
    expect(component.hospitalLocked).toBeTrue();
    expect(component.lockedHospitalName).toBe('City Hospital');
    expect(component.form.hospitalId).toBe('h1');
  });

  it('tab filters split orders by status group', () => {
    component.ngOnInit();
    component.setTab('ordered');
    expect(component.filtered().map((o) => o.id)).toEqual(['o1']);
    component.setTab('completed');
    expect(component.filtered().map((o) => o.id)).toEqual(['o2']);
    component.setTab('cancelled');
    expect(component.filtered().map((o) => o.id)).toEqual(['o3']);
    component.setTab('all');
    expect(component.filtered().length).toBe(3);
  });

  it('search filter matches patient, study, and modality', () => {
    component.ngOnInit();
    component.searchTerm = 'chest';
    component.applyFilter();
    expect(component.filtered().length).toBe(3);
    component.searchTerm = 'nothing-matches';
    component.applyFilter();
    expect(component.filtered().length).toBe(0);
  });

  it('exposes active/completed order counts', () => {
    component.ngOnInit();
    expect(component.activeOrderCount()).toBe(1);
    expect(component.completedOrderCount()).toBe(1);
  });

  it('viewDetail loads reports for the order', () => {
    imagingSpy.getReportsForOrder.and.returnValue(of([mockReport()]));
    const order = mockOrder();
    component.viewDetail(order);
    expect(component.selectedOrder()).toBe(order);
    expect(component.selectedOrderReports().length).toBe(1);
    component.closeDetail();
    expect(component.selectedOrder()).toBeNull();
  });

  it('QA D1156: "Créer une Demande" on an empty form names the missing fields before any request', () => {
    const fixture = TestBed.createComponent(ImagingComponent);
    fixture.detectChanges();
    const cmp = fixture.componentInstance;
    cmp.openCreate();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('[data-testid="imaging-order-submit"]')!.click();
    fixture.detectChanges();
    expect(imagingSpy.createOrder).not.toHaveBeenCalled();
    expect(host.querySelector('#img-studyType')?.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('label[for="img-studyType"]')?.textContent).toContain('*');
  });

  it('QA D1156: a server field refusal is named by its label and marked, never the bare constraint text', fakeAsync(() => {
    const fixture = TestBed.createComponent(ImagingComponent);
    fixture.detectChanges();
    const cmp = fixture.componentInstance;
    cmp.openCreate();
    // QA D1245: the patient is picked (the picker's input is required while empty).
    cmp.onPatientPicked({ id: 'p1', firstName: 'Awa', lastName: 'Kaboré' } as never);
    cmp.form.studyType = 'Thorax';
    cmp.form.hospitalId = 'h1';
    fixture.detectChanges();
    // ngModel writes the model into the inputs a tick later; the guard reads them.
    tick();
    fixture.detectChanges();
    imagingSpy.createOrder.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          error: 'Validation Failed',
          message: 'ne doit pas être vide',
          fieldErrors: { studyType: 'ne doit pas être vide' },
        },
      })),
    );
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('[data-testid="imaging-order-submit"]')!.click();
    fixture.detectChanges();
    expect(imagingSpy.createOrder).toHaveBeenCalled();
    // The label key (TranslatePipe without translations echoes it) precedes the reason.
    expect(cmp.formError()).toBe('FIELD_LIMITS.FIELD_REASON');
    expect(host.querySelector('#img-studyType')?.getAttribute('aria-invalid')).toBe('true');
  }));

  it('submitForm creates an order and strips the empty laterality', () => {
    component.ngOnInit();
    imagingSpy.createOrder.and.returnValue(of(mockOrder()));
    component.openCreate();
    component.form.laterality = '';
    component.submitForm();
    const payload = imagingSpy.createOrder.calls.mostRecent().args[0];
    expect(payload.laterality).toBeUndefined();
    expect(component.showModal()).toBeFalse();
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('executeCancel flips the order to CANCELLED and reloads', () => {
    component.ngOnInit();
    imagingSpy.updateOrderStatus.and.returnValue(of(mockOrder({ status: 'CANCELLED' })));
    component.confirmCancel(component.orders()[0]);
    // QA D1098: the cancel states its reason (the test sent none before).
    component.cancelReason.set('Examen en double');
    component.executeCancel();
    const [id, req] = imagingSpy.updateOrderStatus.calls.mostRecent().args;
    expect(id).toBe('o1');
    expect(req['status']).toBe('CANCELLED');
    expect(req['cancellationReason']).toBe('Examen en double');
    expect(component.showDeleteConfirm()).toBeFalse();
  });

  // QA D1098 (round 19): a resulted order offered "Annuler la demande" and sent no reason.
  it('QA D1098: no cancel without a reason, and none on a resulted order', () => {
    component.ngOnInit();
    component.confirmCancel(component.orders()[0]);
    component.executeCancel();
    expect(imagingSpy.updateOrderStatus).not.toHaveBeenCalled();
    expect(component.showDeleteConfirm()).toBeTrue();
    for (const status of ['RESULTS_AVAILABLE', 'COMPLETED', 'CANCELLED'] as const) {
      expect(component.canCancelThisOrder(mockOrder({ status })))
        .withContext(status)
        .toBeFalse();
    }
  });

  it('setView(results) lazily loads reports scoped to the active hospital', () => {
    imagingSpy.getReportsByHospital.and.returnValue(of([mockReport()]));
    component.setView('results');
    const [hospitalId, params] = imagingSpy.getReportsByHospital.calls.mostRecent().args;
    expect(hospitalId).toBe('h1');
    expect(params?.status).toBe('FINAL');
    expect(component.reports().length).toBe(1);

    // Already loaded → switching back and forth does not re-fetch.
    imagingSpy.getReportsByHospital.calls.reset();
    component.setView('orders');
    component.setView('results');
    expect(imagingSpy.getReportsByHospital).not.toHaveBeenCalled();
  });

  it('visibleReports applies modality and critical-only filters', () => {
    component.reports.set([
      mockReport({ id: 'r1', modality: 'XRAY' }),
      mockReport({ id: 'r2', modality: 'CT', criticalResultFlaggedAt: '2026-08-18T10:00:00' }),
    ]);
    expect(component.visibleReports().length).toBe(2);
    component.onReportModalityChange('CT');
    expect(component.visibleReports().map((r) => r.id)).toEqual(['r2']);
    component.onReportModalityChange('');
    component.toggleCriticalOnly();
    expect(component.visibleReports().map((r) => r.id)).toEqual(['r2']);
  });

  it('shows an outstanding critical version before a later acknowledged one', () => {
    const first = mockReport({
      id: 'v1',
      reportVersion: 1,
      criticalResultFlaggedAt: '2026-08-18T10:00:00',
      criticalResultAcknowledgedAt: null,
    });
    const second = {
      ...first,
      id: 'v2',
      reportVersion: 2,
      criticalResultFlaggedAt: '2026-08-18T11:00:00',
      criticalResultAcknowledgedAt: '2026-08-18T11:30:00',
    };
    const current = mockReport({ id: 'v3', reportVersion: 3, criticalResultFlaggedAt: null });
    component.selectedReportVersions.set([first, second]);
    expect(component.earlierCritical(current)).toBe(first);

    component.selectedReportVersions.set([
      { ...first, criticalResultAcknowledgedAt: '2026-08-18T12:00:00' },
      second,
    ]);
    expect(component.earlierCritical(current)).toBe(second);
  });

  it('flags critical and unacknowledged-critical reports', () => {
    const flagged = mockReport({ criticalResultFlaggedAt: '2026-08-18T10:00:00' });
    const acked = mockReport({
      criticalResultFlaggedAt: '2026-08-18T10:00:00',
      criticalResultAcknowledgedAt: '2026-08-18T11:00:00',
    });
    expect(component.isCritical(flagged)).toBeTrue();
    expect(component.isCriticalUnacked(flagged)).toBeTrue();
    expect(component.isCriticalUnacked(acked)).toBeFalse();
    component.selectedReportVersions.set([{ ...acked, reportVersion: 1 }]);
    expect(
      component.earlierCritical({ ...acked, reportVersion: 2, criticalResultFlaggedAt: null })
        ?.criticalResultAcknowledgedAt,
    ).toBeTruthy();
    component.selectedReportVersions.set([
      { ...acked, reportVersion: 1 },
      { ...flagged, reportVersion: 2 },
    ]);
    expect(
      component.earlierCritical({ ...flagged, reportVersion: 3, criticalResultFlaggedAt: null })
        ?.reportVersion,
    ).toBe(2);
    expect(component.isCritical(mockReport())).toBeFalse();
  });

  it('acknowledgeCritical sends no staff id — the server stamps the caller', () => {
    imagingSpy.getReportsByHospital.and.returnValue(of([]));
    const updated = mockReport({ criticalResultAcknowledgedAt: '2026-08-18T11:00:00' });
    imagingSpy.acknowledgeCriticalReport.and.returnValue(of(updated));
    component.acknowledgeCritical(mockReport());
    expect(imagingSpy.acknowledgeCriticalReport).toHaveBeenCalledWith('r1');
    expect(component.selectedReport()).toBe(updated);
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('submitStatusUpdate voids the open report and closes the modal', () => {
    imagingSpy.getReportsByHospital.and.returnValue(of([]));
    const report = mockReport();
    const updated = mockReport({ reportStatus: 'CANCELLED' });
    imagingSpy.updateReportStatus.and.returnValue(of(updated));
    component.selectedReport.set(report);
    component.openStatusUpdate(report);
    component.statusForm.statusReason = 'study repeated';
    component.submitStatusUpdate();
    const [id, req] = imagingSpy.updateReportStatus.calls.mostRecent().args;
    expect(id).toBe('r1');
    expect(req.status).toBe('CANCELLED');
    expect(req.statusReason).toBe('study repeated');
    expect(component.selectedReport()).toBe(updated);
    expect(component.showStatusModal()).toBeFalse();
  });

  it('submitStatusUpdate refuses to void without a reason', () => {
    const report = mockReport();
    component.openStatusUpdate(report);
    component.statusForm.statusReason = '   ';
    component.submitStatusUpdate();
    expect(imagingSpy.updateReportStatus).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalled();
  });

  /* ── Authoring (Tier 2 item 26) ── */

  it('openAuthorReport seeds the form from the order and defaults to PRELIMINARY', () => {
    component.openAuthorReport(
      mockOrder({ studyType: 'CT Head', bodyRegion: 'Head', examTechnicalNote: 'Technique note' }),
    );
    expect(component.reportForm.technique).toBe('Technique note');
    expect(component.showReportModal()).toBeTrue();
    expect(component.reportEditId()).toBeNull();
    expect(component.reportForm.reportTitle).toBe('CT Head');
    expect(component.reportForm.bodyRegion).toBe('Head');
    expect(component.reportForm.reportStatus).toBe('PRELIMINARY');
  });

  it('openAuthorReport opens as ADDENDUM when the study already has a signed read', () => {
    component.openAuthorReport(mockOrder({ status: 'RESULTS_AVAILABLE' }), true);
    expect(component.reportForm.reportStatus).toBe('ADDENDUM');
  });

  it('openEditReport refuses a signed report rather than letting the server bounce it', () => {
    component.openEditReport(mockReport({ signed: true }));
    expect(component.showReportModal()).toBeFalse();
    expect(toastSpy.error).toHaveBeenCalled();
  });

  it('openEditReport falls back to PRELIMINARY for a status an author cannot assert', () => {
    component.openEditReport(mockReport({ reportStatus: 'FINAL', signed: false }));
    expect(component.reportForm.reportStatus).toBe('PRELIMINARY');
  });

  it('submitReport creates when there is no edit id and trims empties away', () => {
    imagingSpy.getReportsByHospital.and.returnValue(of([]));
    const saved = mockReport();
    imagingSpy.createReport.and.returnValue(of(saved));
    component.openAuthorReport(mockOrder());
    component.reportForm.impression = '  Acute appendicitis.  ';
    component.reportForm.findings = '   ';
    component.submitReport();
    const [req] = imagingSpy.createReport.calls.mostRecent().args;
    expect(req.imagingOrderId).toBe('o1');
    expect(req.impression).toBe('Acute appendicitis.');
    expect(req.findings).toBeUndefined();
    expect(component.showReportModal()).toBeFalse();
    expect(component.selectedReport()).toBe(saved);
  });

  it('submitReport updates when an edit id is set', () => {
    imagingSpy.getReportsByHospital.and.returnValue(of([]));
    imagingSpy.updateReport.and.returnValue(of(mockReport()));
    component.openEditReport(mockReport({ signed: false }));
    component.submitReport();
    expect(imagingSpy.updateReport).toHaveBeenCalled();
    expect(imagingSpy.createReport).not.toHaveBeenCalled();
  });

  it('signReport asks before signing and does nothing when declined', async () => {
    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    await component.signReport(mockReport());
    expect(imagingSpy.signReport).not.toHaveBeenCalled();
  });

  it('signReport signs and refreshes when confirmed', async () => {
    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
    imagingSpy.getReportsByHospital.and.returnValue(of([]));
    const signed = mockReport({ reportStatus: 'FINAL', signed: true });
    imagingSpy.signReport.and.returnValue(of(signed));
    await component.signReport(mockReport());
    expect(imagingSpy.signReport).toHaveBeenCalledWith('r1');
    expect(component.selectedReport()).toBe(signed);
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('canAuthorForOrder only admits orders whose study has been acquired', () => {
    expect(component.canAuthorForOrder(mockOrder({ status: 'COMPLETED' }))).toBeTrue();
    expect(component.canAuthorForOrder(mockOrder({ status: 'IN_PROGRESS' }))).toBeTrue();
    expect(component.canAuthorForOrder(mockOrder({ status: 'ORDERED' }))).toBeFalse();
    expect(component.canAuthorForOrder(mockOrder({ status: 'CANCELLED' }))).toBeFalse();
  });

  it('viewReportForOrder opens the latest report and closes the order detail', () => {
    const report = mockReport();
    imagingSpy.getLatestReportByOrder.and.returnValue(of(report));
    component.selectedOrder.set(mockOrder());
    component.viewReportForOrder(mockOrder());
    expect(component.selectedOrder()).toBeNull();
    expect(component.selectedReport()).toBe(report);
  });

  it('viewReportForOrder surfaces a toast when no report exists', () => {
    imagingSpy.getLatestReportByOrder.and.returnValue(throwError(() => new Error('404')));
    component.viewReportForOrder(mockOrder());
    expect(toastSpy.error).toHaveBeenCalled();
    expect(component.reportLoading()).toBeFalse();
  });

  it('QA R115: a report this reader may not open yet is a state, not an error', () => {
    imagingSpy.getLatestReportByOrder.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 404 })),
    );
    component.viewReportForOrder(mockOrder({ status: 'COMPLETED' }));
    expect(toastSpy.info).toHaveBeenCalledWith('IMAGING.REPORT_NOT_AVAILABLE_YET');
    expect(toastSpy.error).not.toHaveBeenCalled();
    expect(component.selectedReport()).toBeNull();
    expect(component.reportLoading()).toBeFalse();

    // A refusal or a failure still reads as one, with the server's reason when it gives one.
    imagingSpy.getLatestReportByOrder.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 403, error: { message: 'Refusé ici' } })),
    );
    component.viewReportForOrder(mockOrder({ status: 'COMPLETED' }));
    expect(toastSpy.error).toHaveBeenCalledWith('Refusé ici');
    expect(toastSpy.info).toHaveBeenCalledTimes(1);
  });

  it('QA R115: the image count of a row follows the strip, without reloading the page', () => {
    imagingSpy.getAllOrders.and.returnValue(
      of([
        mockOrder({ visibleImageCount: 0 }),
        mockOrder({ id: 'o2', status: 'COMPLETED', visibleImageCount: 1 }),
      ]),
    );
    component.load();
    const before = component.orders();
    expect(before[0].visibleImageCount).toBe(0);

    // Two images were sent on the first order; a new order arrived meanwhile.
    imagingSpy.getAllOrders.and.returnValue(
      of([
        mockOrder({ visibleImageCount: 2 }),
        mockOrder({ id: 'o2', status: 'COMPLETED', visibleImageCount: 1 }),
        mockOrder({ id: 'o9', visibleImageCount: 5 }),
      ]),
    );
    component.refreshImageCounts();

    expect(component.orders().map((o) => o.visibleImageCount)).toEqual([2, 1]);
    expect(component.orders()[1]).withContext('an unchanged row is kept as it is').toBe(before[1]);
    expect(component.filtered()[0].visibleImageCount).toBe(2);
    expect(component.loading()).toBeFalse();

    // A failed read leaves the list as it was, silently.
    imagingSpy.getAllOrders.and.returnValue(throwError(() => new Error('offline')));
    component.refreshImageCounts();
    expect(component.orders().map((o) => o.visibleImageCount)).toEqual([2, 1]);
    expect(toastSpy.error).not.toHaveBeenCalled();
  });

  it('review of #1751: every image strip of the page refreshes the list counts, the report viewer included', () => {
    const fixture = TestBed.createComponent(ImagingComponent);
    fixture.detectChanges();
    const cmp = fixture.componentInstance;
    const refresh = spyOn(cmp, 'refreshImageCounts');

    // The report viewer: images are still deleted or withdrawn from its strip.
    cmp.selectedReport.set(mockReport());
    fixture.detectChanges();
    const viewer = fixture.debugElement.queryAll(By.directive(ImagingImagesComponent));
    expect(viewer.length).withContext('the report viewer shows the study images').toBe(1);
    (viewer[0].componentInstance as ImagingImagesComponent).imagesChanged.emit();
    expect(refresh).toHaveBeenCalledTimes(1);

    // The order drawer, with the viewer: each strip shown answers.
    cmp.selectedOrder.set(cmp.orders()[0]);
    fixture.detectChanges();
    const strips = fixture.debugElement.queryAll(By.directive(ImagingImagesComponent));
    expect(strips.length).toBeGreaterThan(1);
    refresh.calls.reset();
    for (const strip of strips) {
      (strip.componentInstance as ImagingImagesComponent).imagesChanged.emit();
    }
    expect(refresh).toHaveBeenCalledTimes(strips.length);
  });

  it('maps statuses and priorities to css classes', () => {
    expect(component.getStatusClass('ORDERED')).toBe('status-ordered');
    expect(component.getStatusClass('RESULTS_AVAILABLE')).toBe('status-completed');
    expect(component.getStatusClass('CANCELLED')).toBe('status-cancelled');
    expect(component.getPriorityClass('STAT')).toBe('priority-stat');
    expect(component.getPriorityClass('ROUTINE')).toBe('priority-routine');
    expect(component.getReportStatusClass('FINAL')).toBe('status-completed');
    expect(component.getReportStatusClass('DRAFT')).toBe('status-preliminary');
    expect(component.getReportStatusClass('CANCELLED')).toBe('status-cancelled');
  });

  it('loader guards: a tab or the search never filters the orders while a date shows a refused day', () => {
    const fixture = TestBed.createComponent(ImagingComponent);
    fixture.detectChanges();
    const cmp = fixture.componentInstance;
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#imaging-date-from')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const filter = spyOn(cmp, 'applyFilter').and.callThrough();
    const tab = cmp.activeTab();
    cmp.filtered.set(cmp.orders().slice(0, 1));
    cmp.setTab('cancelled');
    expect(filter).not.toHaveBeenCalled();
    cmp.onSearch();
    // The search is held by the filter itself: nothing is shown with the refused range.
    expect(cmp.filtered()).toEqual([]);
    expect(cmp.activeTab()).toBe(tab);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    // The search left the focus where the reader types; the tab moved it to the date.
    from.value = '01/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    filter.calls.reset();
    cmp.setTab('cancelled');
    expect(filter).toHaveBeenCalled();
    expect(cmp.activeTab()).toBe('cancelled');
  });

  it('review of #1687: while a range date is refused, no path fills the list: the other bound, a late read', () => {
    const fixture = TestBed.createComponent(ImagingComponent);
    fixture.detectChanges();
    const cmp = fixture.componentInstance;
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#imaging-date-from')!;
    const to = host.querySelector<HTMLInputElement>('#imaging-date-to')!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input', { bubbles: true }));
      fixture.detectChanges();
    };
    type(to, '31/02/2026');
    cmp.searchTerm = 'term-b';
    cmp.onSearch();
    expect(cmp.filtered()).toEqual([]);
    // The start, a day the field accepts, emits its change: the list stays empty.
    type(from, '01/01/2020');
    expect(cmp.dateFrom).toBe('2020-01-01');
    expect(cmp.filtered()).toEqual([]);
    expect(cmp.matched()).toEqual([]);
    // A read of the orders answering now: still empty.
    cmp.load();
    expect(cmp.filtered()).toEqual([]);
    // The end cleared: the range is accepted and the list fills for the held term.
    const filter = spyOn(cmp, 'applyFilter').and.callThrough();
    type(to, '');
    expect(filter).toHaveBeenCalled();
    expect(invalidDateInputs(host.querySelector('.date-filters'))).toEqual([]);
  });

  it('review of #1687: a held search runs when the date is typed back to the day it held, with no model change', () => {
    const fixture = TestBed.createComponent(ImagingComponent);
    fixture.detectChanges();
    const cmp = fixture.componentInstance;
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#imaging-date-from')!;
    const type = (text: string) => {
      from.value = text;
      from.dispatchEvent(new Event('input', { bubbles: true }));
      fixture.detectChanges();
    };
    type('01/02/2026');
    type('31/02/2026');
    const filter = spyOn(cmp, 'applyFilter').and.callThrough();
    // Rows on screen, found for the earlier term.
    cmp.filtered.set(cmp.orders().slice(0, 1));
    expect(cmp.filtered().length).toBe(1);
    cmp.searchTerm = 'term-b';
    cmp.onSearch();
    // No order found for the earlier term (nor its actions) stays on screen under this one.
    expect(cmp.filtered()).toEqual([]);
    filter.calls.reset();
    type('01/02/2026');
    expect(filter).toHaveBeenCalledTimes(1);
    // Nothing held any more: typing again filters only through the field's own change.
    filter.calls.reset();
    cmp.onDateDraft();
    expect(filter).not.toHaveBeenCalled();
  });
});

/**
 * QA D427/D527: a midwife pressed Cancel on an imaging order and the page
 * turned into a 403 — PUT /imaging/orders/{id}/status admits SUPER_ADMIN,
 * DOCTOR and RADIOLOGIST only. Each order action follows core/action-permissions.
 */
describe('ImagingComponent — order actions by role (QA D527)', () => {
  function render(role: string, order: Partial<ImagingOrderResponse> = {}): HTMLElement {
    const imaging = jasmine.createSpyObj('ImagingService', [
      'getAllOrders',
      'getReportsByHospital',
    ]);
    imaging.getAllOrders.and.returnValue(of([mockOrder(order)]));
    imaging.getReportsByHospital.and.returnValue(of([]));
    const hospital = jasmine.createSpyObj('HospitalService', ['list', 'getMyHospitalAsResponse']);
    hospital.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'City Hospital' } as HospitalResponse),
    );
    const auth = jasmine.createSpyObj('AuthService', ['getHospitalId', 'getUserProfile']);
    auth.getHospitalId.and.returnValue('h1');
    auth.getUserProfile.and.returnValue({ id: 'u-me', staffId: 'st1' } as never);
    const patients = jasmine.createSpyObj('PatientService', ['list']);
    patients.list.and.returnValue(of([]));
    TestBed.configureTestingModule({
      imports: [ImagingComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: ImagingService, useValue: imaging },
        { provide: HospitalService, useValue: hospital },
        { provide: PatientService, useValue: patients },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: AuthService, useValue: auth },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => false,
            activeHospitalId: 'h1',
            hasAnyActiveRole: (roles: string[]) => roles.includes(role),
          } as unknown as RoleContextService,
        },
      ],
    });
    const fixture = TestBed.createComponent(ImagingComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  function titles(el: HTMLElement): string[] {
    return Array.from(el.querySelectorAll('.action-link')).map(
      (b) => b.getAttribute('title') ?? '',
    );
  }

  it('a midwife may edit an order but is offered no Cancel', () => {
    const el = render('ROLE_MIDWIFE');
    expect(titles(el)).toContain('IMAGING.EDIT_ORDER');
    expect(titles(el)).not.toContain('IMAGING.CANCEL_ORDER');
  });

  it('a doctor keeps Edit and Cancel', () => {
    const el = render('ROLE_DOCTOR');
    expect(titles(el)).toContain('IMAGING.EDIT_ORDER');
    expect(titles(el)).toContain('IMAGING.CANCEL_ORDER');
  });

  // QA D1081: DOCTOR2_A was offered "Annuler la Demande" on DOCTOR_A's order
  // and refused only after confirming.
  it('D1081: a doctor who did not write the order is offered no Cancel', () => {
    const el = render('ROLE_DOCTOR', { orderingProviderUserId: 'u-colleague' });
    expect(titles(el)).not.toContain('IMAGING.CANCEL_ORDER');
  });

  it('D1081: the order author keeps Cancel', () => {
    const mine = render('ROLE_DOCTOR', { orderingProviderUserId: 'u-me' });
    expect(titles(mine)).toContain('IMAGING.CANCEL_ORDER');
  });

  it('QA D611: a signed order offers no Edit, even to its ordering doctor', () => {
    const el = render('ROLE_DOCTOR', { providerSignedAt: '2026-10-23T09:00:00' });
    expect(titles(el)).not.toContain('IMAGING.EDIT_ORDER');
    expect(titles(el)).toContain('IMAGING.CANCEL_ORDER');
  });

  it("QA D611: another clinician's unsigned order offers no Edit", () => {
    const el = render('ROLE_DOCTOR', { orderingProviderUserId: 'someone-else' });
    expect(titles(el)).not.toContain('IMAGING.EDIT_ORDER');
  });

  it('QA D611: the ordering doctor keeps Edit on her own unsigned order', () => {
    const el = render('ROLE_DOCTOR', { orderingProviderUserId: 'u-me' });
    expect(titles(el)).toContain('IMAGING.EDIT_ORDER');
  });

  it('a radiologist may cancel but is offered no Edit or New order', () => {
    const el = render('ROLE_RADIOLOGIST');
    expect(titles(el)).toContain('IMAGING.CANCEL_ORDER');
    expect(titles(el)).not.toContain('IMAGING.EDIT_ORDER');
    expect(el.textContent).not.toContain('IMAGING.NEW_ORDER');
  });
});
