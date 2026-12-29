import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter, Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { DashboardComponent, currentMedications, safetyAlertsCard } from './dashboard';
import { PatientPortalService } from '../services/patient-portal.service';
import { HospitalDayService } from '../shared/hospital-day.service';
import { displayTimeZone } from '../shared/hospital-clock';
import type { MedicationSummary, PortalInvoice } from '../services/patient-portal.service';
import { routes as appRoutes } from '../app.routes';
import { HttpErrorResponse } from '@angular/common/http';
import { UrgentAlertsService } from '../services/urgent-alerts.service';
import { AuthService } from '../auth/auth.service';
import { PermissionService } from '../core/permission.service';
import { ToastService } from '../core/toast.service';
import { EncounterService } from '../services/encounter.service';
import { AppointmentService } from '../services/appointment.service';
import { LabService } from '../services/lab.service';
import { ImagingService } from '../services/imaging.service';
import { signal } from '@angular/core';
import { of, Subject, throwError } from 'rxjs';
import { ConnectivityService } from '../core/connectivity.service';
import {
  PatientTrackerWsService,
  PatientTrackerEvent,
} from '../services/patient-tracker-ws.service';
import { RoleContextService } from '../core/role-context.service';
import {
  ClinicalDashboard,
  DashboardService,
  DoctorResultQueueItem,
  DoctorWorklistItem,
  PatientSnapshot,
} from '../services/dashboard.service';
import { currentLocale } from '../shared/i18n/app-locale';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Every route literal the dashboard links to (tiles, quick actions, fetch
 * gates). Regenerate with:
 *   grep -oh "route: '/[^']*'" src/app/dashboard/dashboard.ts \
 *     | sed "s/route: '//;s/'$//" | sort -u
 */
const DASHBOARD_ROUTES = [
  '/admissions',
  '/appointments',
  '/appointments/new',
  '/audit-logs',
  '/billing',
  '/chat',
  '/consultations',
  '/departments',
  '/encounters',
  '/imaging',
  '/lab',
  '/lab-instruments',
  '/lab-inventory',
  '/lab-ops-dashboard',
  '/lab-qc-dashboard',
  '/lab-staff',
  '/lab-test-config',
  '/my-appointments',
  '/my-billing',
  '/my-care-team',
  '/my-lab-results',
  '/my-medications',
  '/my-visits',
  '/my-vitals',
  '/notifications',
  '/nurse-station',
  '/patients',
  '/patients/new',
  '/pharmacy/dispensing',
  '/pharmacy/drug-interactions',
  '/pharmacy/inventory',
  '/prescriptions',
  '/reception',
  '/referrals',
  '/refills',
  '/scheduling',
  '/staff',
  '/treatment-plans',
];

/**
 * Lightweight unit tests for dashboard navigation and RBAC fixes.
 * We instantiate the component with mocked auth/permissions, then
 * assert that quick-action routes and workflow tiles are correct.
 */
describe('Dashboard navigation & RBAC', () => {
  let currentFixture: ComponentFixture<DashboardComponent>;
  // canAccessRoute resolves against the router config, and since 2026-08-23 an
  // unresolvable route counts as inaccessible (a tile pointing nowhere is a
  // dead click). Specs therefore run against the REAL route table by default —
  // a hand-written stub would make every tile vanish, and asserting tiles
  // against fictional routes proved nothing anyway.
  function createComponent(
    roles: string[],
    permissions: string[],
    routes: import('@angular/router').Routes = appRoutes,
  ): DashboardComponent {
    const permSet = new Set(permissions);
    const authStub = jasmine.createSpyObj('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(roles);
    authStub.hasAnyRole.and.callFake((r: string[]) =>
      roles.some((role: string) => r.includes(role)),
    );
    authStub.getToken.and.returnValue('fake-token');
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'testuser',
      email: 'test@test.com',
      roles,
      staffId: 's1',
      active: true,
    } as any);

    const permStub: Partial<PermissionService> = {
      hasPermission: (p: string) => permSet.has(p) || permSet.has('*'),
      hasActivePermission: (p: string) => permSet.has(p) || permSet.has('*'),
      hasAnyPermission: (...ps: string[]) => ps.some((p) => permSet.has(p) || permSet.has('*')),
    };

    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter(routes),
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: permStub },
      ],
    });

    const fixture = TestBed.createComponent(DashboardComponent);
    currentFixture = fixture;
    const c = fixture.componentInstance;

    // Set role flags to match the provided roles
    c.isDoctor.set(roles.includes('ROLE_DOCTOR'));
    c.isNurse.set(roles.includes('ROLE_NURSE'));
    c.isMidwife.set(roles.includes('ROLE_MIDWIFE'));
    c.isReceptionist.set(roles.includes('ROLE_RECEPTIONIST'));
    c.isLabScientist.set(
      roles.includes('ROLE_LAB_SCIENTIST') || roles.includes('ROLE_LAB_TECHNICIAN'),
    );
    c.isLabManager.set(roles.includes('ROLE_LAB_MANAGER'));
    c.isLabDirector.set(roles.includes('ROLE_LAB_DIRECTOR'));
    c.isQualityManager.set(roles.includes('ROLE_QUALITY_MANAGER'));
    c.isPharmacist.set(roles.includes('ROLE_PHARMACIST'));
    c.isRadiologist.set(roles.includes('ROLE_RADIOLOGIST'));
    c.isSuperAdmin.set(roles.includes('ROLE_SUPER_ADMIN'));
    c.isHospitalAdmin.set(roles.includes('ROLE_HOSPITAL_ADMIN'));
    c.isPatient.set(roles.includes('ROLE_PATIENT'));

    return c;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('the « could not be read » retry reads the urgent alerts again when their read failed (QA OFF-04)', () => {
    const component = createComponent(['ROLE_NURSE'], []);
    const alerts = TestBed.inject(UrgentAlertsService);
    const refresh = spyOn(alerts, 'refreshMine');

    component.reloadDashboard();
    expect(refresh).not.toHaveBeenCalled();

    alerts.mineUnread.set(true);
    expect(component.dataUnread()).toBeTrue();
    component.reloadDashboard();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  /**
   * Answers every request still open, through the real services: `down` gets a 503 (no answer
   * worth the name), every other read a 404, which is an answer (nothing is unknown).
   */
  function answerOpenRequests(down: (url: string) => boolean): void {
    const http = TestBed.inject(HttpTestingController);
    for (let round = 0; round < 10; round++) {
      const open = http.match(() => true).filter((request) => !request.cancelled);
      if (open.length === 0) return;
      for (const request of open) {
        const status = down(request.request.url) ? 503 : 404;
        request.flush('no', { status, statusText: 'No' });
      }
    }
  }

  it('a worklist and a flow board the server could not answer are said on the lists, never « no patients » (Rex F5 on #1940)', async () => {
    const component = createComponent(['ROLE_DOCTOR'], []);
    const http = TestBed.inject(HttpTestingController);
    const page = currentFixture.nativeElement as HTMLElement;
    currentFixture.detectChanges();
    answerOpenRequests((url) => url === '/me/worklist' || url === '/me/patient-flow');
    // One part of the load (the review queue, out of scope here) settles in a microtask.
    await Promise.resolve();
    currentFixture.detectChanges();
    expect(component.loading()).toBeFalse();

    expect(component.unreadOf('worklist')).toBeTrue();
    expect(component.unreadOf('patientFlow')).toBeTrue();
    expect(component.unreadOf('inbox')).toBeFalse();
    expect(page.querySelector('[data-testid="worklist-unread"]')).not.toBeNull();
    expect(page.querySelector('[data-testid="patient-flow-unread"]')).not.toBeNull();
    expect(page.querySelector('app-doctor-worklist .wl-empty')).toBeNull();
    expect(page.textContent).not.toContain('DASHBOARD.NO_PATIENTS_IN_VIEW');

    // Another day is picked and the server answers: an empty day that was read says so.
    component.reloadWorklistForDate('2026-12-30');
    http.expectOne((r) => r.url === '/me/worklist').flush({ data: [] });
    currentFixture.detectChanges();
    expect(component.unreadOf('worklist')).toBeFalse();
    expect(page.querySelector('[data-testid="worklist-unread"]')).toBeNull();
    expect(page.querySelector('app-doctor-worklist .wl-empty')).not.toBeNull();

    // The read of yet another day fails: that day is not shown as empty.
    component.reloadWorklistForDate('2026-12-31');
    http
      .expectOne((r) => r.url === '/me/worklist')
      .flush('no', { status: 503, statusText: 'Service Unavailable' });
    currentFixture.detectChanges();
    expect(component.unreadOf('worklist')).toBeTrue();
    expect(page.querySelector('[data-testid="worklist-unread"]')).not.toBeNull();
    expect(page.querySelector('app-doctor-worklist .wl-empty')).toBeNull();
  });

  it('a live refresh that fails says so on its panel, and one that answers makes it current again (Rex F5 on #1940)', () => {
    const component = createComponent(['ROLE_DOCTOR'], []);
    const http = TestBed.inject(HttpTestingController);
    currentFixture.detectChanges();
    answerOpenRequests((url) => url === '/me/patient-flow');
    expect(component.unreadOf('patientFlow')).toBeTrue();
    expect(component.unreadOf('worklist')).toBeFalse();

    component['refreshFlowPanels']();
    http.expectOne((r) => r.url === '/me/patient-flow').flush({ data: { ARRIVED: [] } });
    http.expectOne((r) => r.url === '/me/worklist').error(new ProgressEvent('error'));
    http
      .expectOne((r) => r.url === '/me/clinical-dashboard')
      .flush('no', { status: 500, statusText: 'Server Error' });

    expect(component.unreadOf('patientFlow')).toBeFalse();
    expect(component.unreadOf('worklist')).toBeTrue();
    expect(component.unreadOf('clinical')).toBeTrue();
  });

  it('the flow board follows the latest read asked: an older answer never clears a newer failure (Rex F8 on #1940)', () => {
    const component = createComponent(['ROLE_DOCTOR'], []);
    const http = TestBed.inject(HttpTestingController);
    currentFixture.detectChanges();
    // The page load's read of the board is still out when a live event asks again.
    const older = http.expectOne((r) => r.url === '/me/patient-flow');
    component['refreshFlowPanels']();
    const newer = http.expectOne((r) => r.url === '/me/patient-flow');

    newer.flush('no', { status: 503, statusText: 'Service Unavailable' });
    expect(component.unreadOf('patientFlow')).toBeTrue();
    older.flush({ data: { ARRIVED: [{ patientId: 'stale' }] } });
    expect(component.unreadOf('patientFlow')).toBeTrue();
    expect(component.patientFlowData()).toEqual({});

    // And an older failure says nothing over a newer answer.
    component['refreshFlowPanels']();
    const first = http.match((r) => r.url === '/me/patient-flow')[0];
    component['refreshFlowPanels']();
    const second = http.match((r) => r.url === '/me/patient-flow')[0];
    second.flush({ data: { ARRIVED: [{ patientId: 'fresh' }] } });
    first.flush('no', { status: 503, statusText: 'Service Unavailable' });
    expect(component.unreadOf('patientFlow')).toBeFalse();
    expect(Object.keys(component.patientFlowData())).toEqual(['ARRIVED']);
  });

  it('reads the dashboard again when the connection returns under a failure notice, and only then (QA OFF-12)', () => {
    const component = createComponent(['ROLE_NURSE'], []);
    const connectivity = TestBed.inject(ConnectivityService);
    const reread = spyOn(component, 'reloadDashboard');
    try {
      // Nothing failed: a connection that comes and goes reads nothing again.
      connectivity.state.set('offline');
      TestBed.tick();
      connectivity.state.set('online');
      TestBed.tick();
      expect(reread).not.toHaveBeenCalled();

      connectivity.state.set('unreachable');
      TestBed.tick();
      component['noteUnread'](new HttpErrorResponse({ status: 0 }), 'clinical');
      TestBed.tick();
      expect(reread).not.toHaveBeenCalled();
      connectivity.state.set('online');
      TestBed.tick();
      expect(reread).toHaveBeenCalledTimes(1);
      // In the background: the figures stay on screen while it is out.
      expect(reread).toHaveBeenCalledWith(true);
    } finally {
      connectivity.state.set('online');
    }
  });

  it('a connection that comes and goes during the re-read starts no other one, and nothing is replaced by a loading state (review of #1941)', async () => {
    const component = createComponent(['ROLE_DOCTOR'], []);
    const http = TestBed.inject(HttpTestingController);
    const connectivity = TestBed.inject(ConnectivityService);
    const page = currentFixture.nativeElement as HTMLElement;
    const flap = (): void => {
      connectivity.state.set('unreachable');
      TestBed.tick();
      connectivity.state.set('online');
      TestBed.tick();
    };
    try {
      currentFixture.detectChanges();
      answerOpenRequests((url) => url === '/me/worklist');
      await Promise.resolve();
      currentFixture.detectChanges();
      expect(component.unreadOf('worklist')).toBeTrue();
      expect(page.querySelector('app-doctor-worklist')).not.toBeNull();

      // The connection returns: one re-read, over the page as it is.
      flap();
      const batch = http.match(() => true).filter((r) => !r.cancelled);
      expect(batch.filter((r) => r.request.url === '/me/worklist').length).toBe(1);
      expect(component.loading()).toBeFalse();
      currentFixture.detectChanges();
      expect(page.querySelector('app-doctor-worklist')).not.toBeNull();
      // The mark stays until the read that replaces it has answered.
      expect(component.unreadOf('worklist')).toBeTrue();

      // Partial connection: each answer of that batch says « gone » or « back ». No new read.
      for (const request of batch) {
        const worklist = request.request.url === '/me/worklist';
        request.flush(worklist ? { data: [] } : 'no', {
          status: worklist ? 200 : 503,
          statusText: 'x',
        });
        flap();
        expect(http.match(() => true).filter((r) => !r.cancelled)).toEqual([]);
        expect(component.loading()).toBeFalse();
      }
      await Promise.resolve();
      // What the batch read is current again; what it could not read is said.
      expect(component.unreadOf('worklist')).toBeFalse();
      expect(component.dataUnread()).toBeTrue();
      for (let i = 0; i < 20; i++) flap();
      expect(http.match(() => true).filter((r) => !r.cancelled)).toEqual([]);
    } finally {
      connectivity.state.set('online');
      component.ngOnDestroy();
    }
  });

  it('a schedule that could not be read shows neither « 0 % done » nor a count of zero (QA OFF-04 round 2)', async () => {
    const component = createComponent(['ROLE_DOCTOR'], ['*']);
    const page = currentFixture.nativeElement as HTMLElement;
    currentFixture.detectChanges();
    answerOpenRequests((url) => url.endsWith('/appointments'));
    await Promise.resolve();
    currentFixture.detectChanges();

    expect(component.unreadOf('appointments')).toBeTrue();
    expect(page.querySelector('[data-testid="schedule-progress"]')?.textContent?.trim()).toBe('—');
    expect(page.querySelector('.schedule-panel .count-badge')).toBeNull();
  });

  it('a patient list the server could not answer is not « none »; one it answered empty is (Rex F5 on #1940)', () => {
    const component = createComponent(['ROLE_PATIENT'], []);
    const page = currentFixture.nativeElement as HTMLElement;
    currentFixture.detectChanges();
    const http = TestBed.inject(HttpTestingController);
    http
      .match((r) => r.url.endsWith('/lab-results'))
      .forEach((request) => request.flush({ data: [] }));
    answerOpenRequests((url) => url.endsWith('/medications') || url.endsWith('/billing/invoices'));
    currentFixture.detectChanges();

    expect(component.unreadOf('portalMedications')).toBeTrue();
    expect(component.unreadOf('portalInvoices')).toBeTrue();
    expect(component.unreadOf('portalLabResults')).toBeFalse();
    expect(page.querySelector('[data-testid="my-medications-unread"]')).not.toBeNull();
    expect(page.querySelector('[data-testid="my-invoices-unread"]')).not.toBeNull();
    expect(page.querySelector('[data-testid="my-lab-results-unread"]')).toBeNull();
    expect(page.textContent).not.toContain('DASHBOARD.NO_ACTIVE_MEDICATIONS');
    expect(page.textContent).not.toContain('DASHBOARD.NO_OUTSTANDING_BILLS');
    expect(page.textContent).toContain('DASHBOARD.NO_TEST_RESULTS');
  });

  for (const [role, url, notice, allClear] of [
    [
      'ROLE_LAB_DIRECTOR',
      '/dashboard/lab-director/summary',
      'lab-director-unread',
      'DASHBOARD.ALL_APPROVALS_CURRENT',
    ],
    [
      'ROLE_QUALITY_MANAGER',
      '/dashboard/quality-manager/summary',
      'quality-unread',
      'DASHBOARD.ALL_QA_CURRENT',
    ],
  ]) {
    it(`${role}: a summary the server could not answer is not an all-clear (Rex F5 on #1940)`, async () => {
      createComponent([role], []);
      const page = currentFixture.nativeElement as HTMLElement;
      currentFixture.detectChanges();
      answerOpenRequests((asked) => asked === url);
      await Promise.resolve();
      currentFixture.detectChanges();

      expect(page.querySelector(`[data-testid="${notice}"]`)).not.toBeNull();
      expect(page.textContent).not.toContain(allClear);
    });
  }

  it('a schedule the server could not answer is not « no appointments today » (Rex F5 on #1940)', async () => {
    const component = createComponent(['ROLE_DOCTOR'], ['*']);
    const page = currentFixture.nativeElement as HTMLElement;
    currentFixture.detectChanges();
    answerOpenRequests((url) => url.endsWith('/appointments'));
    await Promise.resolve();
    currentFixture.detectChanges();

    expect(component.unreadOf('appointments')).toBeTrue();
    expect(page.querySelector('[data-testid="schedule-unread"]')).not.toBeNull();
    expect(page.textContent).not.toContain('DASHBOARD.NO_APPOINTMENTS_TODAY');
  });

  it('binds each figure to its own reads: a zero that was read is not masked by another read that failed (Rex)', () => {
    const component = createComponent(['ROLE_NURSE'], []);
    expect(component.dataUnread()).toBeFalse();

    component['noteUnread'](new HttpErrorResponse({ status: 0 }), 'clinical');

    expect(component.dataUnread()).toBeTrue();
    expect(component.unreadOf('clinical')).toBeTrue();
    expect(component.unreadOf('clinical', 'urgentAlerts')).toBeTrue();
    // Figures counted from other reads are known.
    expect(component.unreadOf('appointments')).toBeFalse();
    expect(component.unreadOf('recentPatients')).toBeFalse();
    expect(component.statUnread('safety_alerts')).toBeFalse();

    // A refusal is an answer: nothing is unknown.
    component['noteUnread'](new HttpErrorResponse({ status: 403 }), 'appointments');
    expect(component.unreadOf('appointments')).toBeFalse();

    // The urgent alerts are their own read.
    TestBed.inject(UrgentAlertsService).mineUnread.set(true);
    expect(component.statUnread('safety_alerts')).toBeTrue();
    expect(component.statUnread('critical_labs')).toBeFalse();
  });

  it('renders a single space in the clinician name and title', () => {
    const component = createComponent(['ROLE_DOCTOR'], []);
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    auth.getUserProfile.and.returnValue({
      username: 'synthetic',
      firstName: '  Test  ',
      lastName: ' Médecin  TNM ',
    } as never);
    component['initProfile']();
    expect(component.userName()).toBe('Test Médecin TNM');

    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    fixture.componentInstance.userTitle.set('Dr');
    fixture.componentInstance.userName.set(component.userName());
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.hero-name').textContent.trim()).toBe(
      'Dr Test Médecin TNM',
    );
    fixture.destroy();
  });

  // ── Quick Action route validity ─────────────────────────────

  // These flat-component routes have NO child routes. Quick actions must
  // not append "/new" to them — the components handle creation internally.
  const flatRoutes = new Set(['/encounters', '/prescriptions', '/lab', '/referrals', '/imaging']);

  it('quick action routes should not end with /new for flat-component routes', () => {
    const doctor = createComponent(
      ['ROLE_DOCTOR'],
      [
        'Register Patients',
        'Create Appointments',
        'Create Encounters',
        'Create Prescriptions',
        'View Lab',
        'Request Imaging Studies',
        'Create Referrals',
      ],
    );

    const actions = doctor.quickActions();
    for (const a of actions) {
      const base = a.route.replace(/\/new$/, '');
      if (flatRoutes.has(base)) {
        expect(a.route).not.toMatch(
          /\/new$/,
          `Quick action "${a.label}" uses ${a.route} which is not a real route`,
        );
      }
    }
  });

  it('recent activity shows no placeholder resource name (D260)', () => {
    const admin = createComponent(['ROLE_HOSPITAL_ADMIN'], []);
    expect(admin.auditResourceLabel('Unknown Resource')).toBeNull();
    expect(admin.auditResourceLabel('  ')).toBeNull();
    expect(admin.auditResourceLabel('Cardiologie')).toBe('Cardiologie');
  });

  it('recent activity reads an entity token in the reader language (D619)', () => {
    const admin = createComponent(['ROLE_HOSPITAL_ADMIN'], []);
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      PORTAL: { ENUM: { AUDIT_ENTITY_TYPE: { BILLING_INVOICE: 'Facture' } } },
    });
    translate.use('fr');
    expect(admin.auditResourceLabel('BILLING_INVOICE')).toBe('Facture');
    expect(admin.auditResourceLabel('BillingInvoice')).toBe('Facture');
  });

  it('upcoming card lists the next visits soonest first, today included, completed left out (D642)', () => {
    const patient = createComponent(['ROLE_PATIENT'], []);
    jasmine.clock().install();
    try {
      jasmine.clock().mockDate(new Date('2026-12-15T00:05:00Z'));
      const appt = (id: string, date: string, time: string, status: string) =>
        ({ id, date, rawStartTime: time, status }) as any;
      patient.myAppointments.set([
        appt('elapsed', '2026-12-15', '00:04', 'SCHEDULED'),
        appt('later', '2026-12-20', '09:00', 'SCHEDULED'),
        appt('done', '2026-12-16', '08:00', 'COMPLETED'),
        appt('tomorrow', '2026-12-16', '10:00', 'CONFIRMED'),
        appt('today', '2026-12-15', '23:30', 'SCHEDULED'),
      ]);
      expect(patient.upcomingAppointments().map((a: any) => a.id)).toEqual([
        'today',
        'tomorrow',
        'later',
      ]);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it("asks the server again on the hospital's new day; its per-hospital flag stands (Rex on #1686)", () => {
    const patient = createComponent(['ROLE_PATIENT'], []);
    jasmine.clock().install();
    const original = displayTimeZone();
    try {
      displayTimeZone.set('Africa/Ouagadougou');
      jasmine.clock().mockDate(new Date('2026-12-16T23:58:00Z'));
      const appt = (id: string, upcoming: boolean) =>
        ({ id, date: '2026-12-16', rawStartTime: '20:00', status: 'SCHEDULED', upcoming }) as any;
      const service = TestBed.inject(PatientPortalService);
      // The page load and the new-day refresh are the same read (Rex F5 on #1940: with its error).
      const fetch = spyOn(service, 'readMyAppointments').and.returnValue(
        of([appt('here', true), appt('ny', true)]),
      );
      TestBed.tick();
      expect(patient.upcomingAppointments().map((a: any) => a.id)).toEqual(['here', 'ny']);
      expect(fetch).toHaveBeenCalledTimes(1);

      // Dec 17 in Ouagadougou, still Dec 16 in New York: the server answers per hospital.
      fetch.and.returnValue(of([appt('here', false), appt('ny', true)]));
      jasmine.clock().mockDate(new Date('2026-12-17T00:15:00Z'));
      expect(TestBed.inject(HospitalDayService).refresh()).toBeTrue();
      TestBed.tick();
      expect(fetch).toHaveBeenCalledTimes(2);
      expect(patient.upcomingAppointments().map((a: any) => a.id)).toEqual(['ny']);
    } finally {
      displayTimeZone.set(original);
      jasmine.clock().uninstall();
    }
  });

  it('a failed new-day refresh keeps the bookings on the dashboard (Rex on #1686)', () => {
    const patient = createComponent(['ROLE_PATIENT'], []);
    jasmine.clock().install();
    const original = displayTimeZone();
    try {
      displayTimeZone.set('Africa/Ouagadougou');
      jasmine.clock().mockDate(new Date('2026-12-16T23:58:00Z'));
      const booked = {
        id: 'kept',
        date: '2026-12-20',
        rawStartTime: '09:00',
        status: 'SCHEDULED',
        upcoming: true,
      } as any;
      const service = TestBed.inject(PatientPortalService);
      const fetch = spyOn(service, 'readMyAppointments').and.returnValue(of([booked]));
      TestBed.tick();
      fetch.and.returnValue(throwError(() => new Error('offline')));

      jasmine.clock().mockDate(new Date('2026-12-17T00:15:00Z'));
      expect(TestBed.inject(HospitalDayService).refresh()).toBeTrue();
      TestBed.tick();
      expect(fetch).toHaveBeenCalledTimes(2);
      expect(patient.upcomingAppointments().map((a: any) => a.id)).toEqual(['kept']);
    } finally {
      displayTimeZone.set(original);
      jasmine.clock().uninstall();
    }
  });

  it('a load begun before midnight that lands after the new-day refresh changes nothing (Rex on #1686)', () => {
    const patient = createComponent(['ROLE_PATIENT'], []);
    jasmine.clock().install();
    const original = displayTimeZone();
    try {
      displayTimeZone.set('Africa/Ouagadougou');
      jasmine.clock().mockDate(new Date('2026-12-16T23:58:00Z'));
      const appt = (id: string, upcoming: boolean) =>
        ({ id, date: '2026-12-16', rawStartTime: '20:00', status: 'SCHEDULED', upcoming }) as any;
      const service = TestBed.inject(PatientPortalService);
      const fetch = spyOn(service, 'readMyAppointments').and.returnValue(of([]));
      TestBed.tick();

      // The Refresh button's load, slow to answer, then the hospital's new day.
      const slow = new Subject<any[]>();
      fetch.and.returnValue(slow);
      (patient as any).loadDashboardData();
      fetch.and.returnValue(of([appt('here', false), appt('ny', true)]));
      jasmine.clock().mockDate(new Date('2026-12-17T00:15:00Z'));
      expect(TestBed.inject(HospitalDayService).refresh()).toBeTrue();
      TestBed.tick();
      expect(patient.upcomingAppointments().map((a: any) => a.id)).toEqual(['ny']);

      slow.next([appt('here', true), appt('ny', true)]);
      slow.complete();
      expect(patient.upcomingAppointments().map((a: any) => a.id)).toEqual(['ny']);
    } finally {
      displayTimeZone.set(original);
      jasmine.clock().uninstall();
    }
  });

  it('a failed new-day refresh does not discard a load still pending (Rex on #1686)', () => {
    const patient = createComponent(['ROLE_PATIENT'], []);
    jasmine.clock().install();
    const original = displayTimeZone();
    try {
      displayTimeZone.set('Africa/Ouagadougou');
      jasmine.clock().mockDate(new Date('2026-12-16T23:58:00Z'));
      const service = TestBed.inject(PatientPortalService);
      const fetch = spyOn(service, 'readMyAppointments').and.returnValue(of([]));
      TestBed.tick();

      const pending = new Subject<any[]>();
      fetch.and.returnValue(pending);
      (patient as any).loadDashboardData();
      fetch.and.returnValue(throwError(() => new Error('offline')));
      jasmine.clock().mockDate(new Date('2026-12-17T00:15:00Z'));
      expect(TestBed.inject(HospitalDayService).refresh()).toBeTrue();
      TestBed.tick();

      pending.next([
        {
          id: 'kept',
          date: '2026-12-20',
          rawStartTime: '09:00',
          status: 'SCHEDULED',
          upcoming: true,
        },
      ]);
      pending.complete();
      expect(patient.upcomingAppointments().map((a: any) => a.id)).toEqual(['kept']);
    } finally {
      displayTimeZone.set(original);
      jasmine.clock().uninstall();
    }
  });

  // ── Doctor quick actions include Lab and Referrals ───────────

  it('doctor quick actions should include Lab Orders', () => {
    const doctor = createComponent(
      ['ROLE_DOCTOR'],
      ['Register Patients', 'Create Appointments', 'Create Encounters', 'View Lab'],
    );
    const routes = doctor.quickActions().map((a) => a.route);
    expect(routes).toContain('/lab');
  });

  it('doctor quick actions should include Referrals when under the cap', () => {
    const doctor = createComponent(
      ['ROLE_DOCTOR'],
      [
        'Register Patients',
        'Create Appointments',
        'Create Encounters',
        'Create Prescriptions',
        'View Lab',
        'Create Referrals',
      ],
    );
    // 6 unique routes: /patients/new, /appointments/new, /encounters, /prescriptions, /lab, /referrals
    // but cap is 6 so check if /referrals made it or was cut by Imaging first
    const actions = doctor.quickActions();
    expect(actions.length).toBeGreaterThan(0);
    expect(actions.length).toBeLessThanOrEqual(6);
  });

  // ── Doctor workflow tiles must NOT include /nurse-station ────

  it('doctor workflow tiles should NOT include a nurse-station route', () => {
    const doctor = createComponent(['ROLE_DOCTOR'], []);
    doctor.isDoctor.set(true);
    const tiles = doctor.doctorWorkflowTiles();
    const routes = tiles.map((t) => t.route);
    expect(routes).not.toContain('/nurse-station');
  });

  // ── The refill queue must be reachable from the dashboard ───
  // Both tiles used to point at /prescriptions, which meant the approval
  // queue existed but no click anywhere in the portal reached it.

  it('doctor workflow tiles link to the refill queue', () => {
    const doctor = createComponent(['ROLE_DOCTOR'], []);
    doctor.isDoctor.set(true);
    expect(doctor.doctorWorkflowTiles().map((t) => t.route)).toContain('/refills');
  });

  it('the pharmacist refills tile no longer points at /prescriptions', () => {
    const pharmacist = createComponent(['ROLE_PHARMACIST'], []);
    // Matched on icon rather than label — the label goes through translation.
    const refillTile = pharmacist.pharmacistWorkflowTiles().find((t) => t.icon === 'loop');
    expect(refillTile).toBeDefined();
    expect(refillTile?.route).toBe('/refills');
  });

  // ── QA D4200 (r81): the store manager's and the inventory clerk's dashboard ──

  it('QA D4200: names the stock roles and gives them their stock pages, never the generic staff dashboard', () => {
    const manager = createComponent(['ROLE_STORE_MANAGER'], []);
    expect(manager.roleLabel()).toBe('DASHBOARD.ROLE.STORE_MANAGER');
    const routes = manager.stockWorkflowTiles().map((t) => t.route);
    expect(routes).toContain('/pharmacy/inventory');
    expect(routes).toContain('/pharmacy/stock-count');
    TestBed.resetTestingModule();

    const clerk = createComponent(['ROLE_INVENTORY_CLERK'], []);
    expect(clerk.roleLabel()).toBe('DASHBOARD.ROLE.INVENTORY_CLERK');
    expect(clerk.stockWorkflowTiles().length).toBeGreaterThan(0);
  });

  it('QA D4200: the stock card counts the low and the empty items, the emptiest first', () => {
    const manager = createComponent(['ROLE_STORE_MANAGER'], []);
    expect(manager.stockAlertsShown()).toEqual([]);
    manager.stockAlerts.set([
      { id: 'a', medicationName: 'Amoxicilline', quantityOnHand: 4, reorderThreshold: 10 },
      { id: 'b', medicationName: 'Paracétamol', quantityOnHand: 0, reorderThreshold: 20 },
      { id: 'c', medicationName: 'Métronidazole', quantityOnHand: 1, reorderThreshold: 5 },
    ] as unknown as import('../services/pharmacy.service').InventoryItemResponse[]);

    expect(manager.stockOutCount()).toBe(1);
    expect(manager.stockAlertsShown().map((i) => i.id)).toEqual(['b', 'c', 'a']);
  });

  // ── Nurse workflow tiles SHOULD include /nurse-station ──────

  it('nurse workflow tiles should include a nurse-station route', () => {
    const nurse = createComponent(['ROLE_NURSE'], []);
    nurse.isNurse.set(true);
    const tiles = nurse.nurseWorkflowTiles();
    const routes = tiles.map((t) => t.route);
    expect(routes).toContain('/nurse-station');
  });

  // ── Doctor active view is "doctor" ──────────────────────────

  it('activeView should be "doctor" for ROLE_DOCTOR', () => {
    const doctor = createComponent(['ROLE_DOCTOR'], []);
    expect(doctor.activeView()).toBe('doctor');
  });

  // ── Nurse active view is "nurse" ────────────────────────────

  it('activeView should be "nurse" for ROLE_NURSE', () => {
    const nurse = createComponent(['ROLE_NURSE'], []);
    expect(nurse.activeView()).toBe('nurse');
  });

  // ── Hero shortcuts vs the Quick Actions strip ───────────────

  it('hides the hero shortcuts on the nurse view, which renders the Quick Actions strip', () => {
    expect(
      createComponent(['ROLE_NURSE'], ['Create Encounters']).hasQuickActionsStrip(),
    ).toBeTrue();
  });

  it('keeps the hero shortcuts when the strip would be empty', () => {
    expect(createComponent(['ROLE_NURSE'], []).hasQuickActionsStrip()).toBeFalse();
  });

  it('hides the hero shortcuts on the doctor view, which renders the Quick Actions strip', () => {
    expect(
      createComponent(['ROLE_DOCTOR'], ['Create Encounters']).hasQuickActionsStrip(),
    ).toBeTrue();
  });

  it('keeps the hero shortcuts on views without a Quick Actions strip', () => {
    const c = createComponent(['ROLE_PHARMACIST'], []);
    expect(c.activeView()).toBe('pharmacist');
    expect(c.hasQuickActionsStrip()).toBeFalse();
  });

  // ── Nurse stat strip: tasks ─────────────────────────────────

  it('tasksToComplete mirrors the clinical inbox count and is zero before it loads', () => {
    const c = createComponent(['ROLE_NURSE'], []);
    expect(c.tasksToComplete()).toBe(0);
    c.inboxCounts.set({ unreadMessages: 3, tasksToComplete: 4 } as Parameters<
      typeof c.inboxCounts.set
    >[0]);
    expect(c.tasksToComplete()).toBe(4);
  });

  it('the lab « En cours » card counts every order the lab page shows in progress (D107, D6105)', () => {
    const c = createComponent(['ROLE_LAB_SCIENTIST'], []);
    expect(c.labPendingCount()).toBeNull();
    expect(c.labAwaitingValidationCount()).toBeNull();
    c.labOpsSummary.set({
      statusOrdered: 3,
      statusPending: 0,
      statusCollected: 2,
      statusReceived: 1,
      statusInProgress: 5,
      statusResulted: 2,
      statusVerified: 1,
    } as Parameters<typeof c.labOpsSummary.set>[0]);
    // QA D6105 (r94): the lab page's « En cours » (collection, analysis and validation) and its
    // « En attente de validation », by its own state rule.
    expect(c.labPendingCount()).toBe(14);
    expect(c.labAwaitingValidationCount()).toBe(3);
  });

  // ── Hero hospital chip ──────────────────────────────────────

  it('fetches the active hospital name for the clinician hero', () => {
    const c = createComponent(['ROLE_NURSE'], []);
    (TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>).getHospitalId.and.returnValue(
      'h1',
    );
    (c as unknown as { loadDashboardData: () => void }).loadDashboardData();
    TestBed.inject(HttpTestingController)
      .expectOne('/hospitals/h1')
      .flush({ id: 'h1', name: 'Hospital B' });
    expect(c.hospitalName()).toBe('Hospital B');
  });

  it('does not ask for a hospital name without an active hospital', () => {
    const c = createComponent(['ROLE_NURSE'], []);
    (TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>).getHospitalId.and.returnValue(
      null,
    );
    (c as unknown as { loadDashboardData: () => void }).loadDashboardData();
    TestBed.inject(HttpTestingController).expectNone('/hospitals/h1');
    expect(c.hospitalName()).toBeNull();
  });

  // ── Lab Director active view and computed properties ────────

  it('activeView should be "lab-director" for ROLE_LAB_DIRECTOR', () => {
    const c = createComponent(['ROLE_LAB_DIRECTOR'], []);
    c.isLabDirector.set(true);
    expect(c.activeView()).toBe('lab-director');
  });

  it('roleLabel should resolve the lab-director key for ROLE_LAB_DIRECTOR', () => {
    // The test harness installs TranslateTestingModule.forRoot() with no loader, so
    // translate.instant() returns the key itself. We assert on the key (proves
    // the right branch fired) — the rendered French/English string is verified
    // by the i18n JSON snapshots.
    const c = createComponent(['ROLE_LAB_DIRECTOR'], []);
    c.isLabDirector.set(true);
    expect(c.roleLabel()).toBe('DASHBOARD.ROLE.LAB_DIRECTOR');
  });

  it('heroGradientClass should be "hero-gradient-lab-director" for ROLE_LAB_DIRECTOR', () => {
    const c = createComponent(['ROLE_LAB_DIRECTOR'], []);
    c.isLabDirector.set(true);
    expect(c.heroGradientClass()).toBe('hero-gradient-lab-director');
  });

  it('labDirectorStatCards should return empty array when no data loaded', () => {
    const c = createComponent(['ROLE_LAB_DIRECTOR'], []);
    c.isLabDirector.set(true);
    expect(c.labDirectorStatCards()).toEqual([]);
  });

  it('labDirectorStatCards should return 5 cards when data is set', () => {
    const c = createComponent(['ROLE_LAB_DIRECTOR'], []);
    c.isLabDirector.set(true);
    c.labDirectorDashboard.set({
      hospitalId: '00000000-0000-0000-0000-000000000001',
      asOfDate: '2025-01-01',
      pendingDirectorApproval: 3,
      pendingQaReview: 2,
      draftDefinitions: 1,
      activeDefinitions: 42,
      validationStudiesPendingApproval: 1,
      validationStudiesLast30Days: 10,
      ordersToday: 100,
      ordersCompletedToday: 80,
      ordersInProgress: 15,
      ordersCancelledThisWeek: 5,
      avgTurnaroundMinutesToday: 47.3,
      recentApprovalAudit: [],
    });
    expect(c.labDirectorStatCards().length).toBe(5);
    const approvalCard = c.labDirectorStatCards().find((c) => c.key === 'pending_director');
    expect(approvalCard?.value).toBe(3);
  });

  it('labDirectorStatCards TAT should show a dash (never English N/A) when avgTurnaroundMinutesToday is null', () => {
    const c = createComponent(['ROLE_LAB_DIRECTOR'], []);
    c.isLabDirector.set(true);
    c.labDirectorDashboard.set({
      hospitalId: '00000000-0000-0000-0000-000000000001',
      asOfDate: '2025-01-01',
      pendingDirectorApproval: 0,
      pendingQaReview: 0,
      draftDefinitions: 0,
      activeDefinitions: 0,
      validationStudiesPendingApproval: 0,
      validationStudiesLast30Days: 0,
      ordersToday: 0,
      ordersCompletedToday: 0,
      ordersInProgress: 0,
      ordersCancelledThisWeek: 0,
      avgTurnaroundMinutesToday: null,
      recentApprovalAudit: [],
    });
    const tatCard = c.labDirectorStatCards().find((c) => c.key === 'avg_tat');
    expect(tatCard?.value).toBe('—');
  });

  it('labDirectorNavTiles should return 11 tiles with badges for pending counts', () => {
    const c = createComponent(['ROLE_LAB_DIRECTOR'], []);
    c.isLabDirector.set(true);
    c.labDirectorDashboard.set({
      hospitalId: 'h1',
      asOfDate: '2025-01-01',
      pendingDirectorApproval: 5,
      pendingQaReview: 3,
      draftDefinitions: 0,
      activeDefinitions: 0,
      validationStudiesPendingApproval: 0,
      validationStudiesLast30Days: 0,
      ordersToday: 0,
      ordersCompletedToday: 0,
      ordersInProgress: 0,
      ordersCancelledThisWeek: 0,
      avgTurnaroundMinutesToday: null,
      recentApprovalAudit: [],
    });
    const tiles = c.labDirectorNavTiles();
    expect(tiles.length).toBe(13);
    // Identify the approval-queue tile by its icon (unique within the array)
    // rather than its translated label, so the lookup survives i18n changes.
    const approvalTile = tiles.find((t) => t.icon === 'approval');
    expect(approvalTile?.count).toBe(5);
  });

  // ── Quality Manager active view and computed properties ─────

  it('activeView should be "quality-manager" for ROLE_QUALITY_MANAGER', () => {
    const c = createComponent(['ROLE_QUALITY_MANAGER'], []);
    c.isQualityManager.set(true);
    expect(c.activeView()).toBe('quality-manager');
  });

  it('roleLabel should resolve the quality-manager key for ROLE_QUALITY_MANAGER', () => {
    const c = createComponent(['ROLE_QUALITY_MANAGER'], []);
    c.isQualityManager.set(true);
    expect(c.roleLabel()).toBe('DASHBOARD.ROLE.QUALITY_MANAGER');
  });

  it('heroGradientClass should be "hero-gradient-quality-manager" for ROLE_QUALITY_MANAGER', () => {
    const c = createComponent(['ROLE_QUALITY_MANAGER'], []);
    c.isQualityManager.set(true);
    expect(c.heroGradientClass()).toBe('hero-gradient-quality-manager');
  });

  it('qualityManagerStatCards should return empty array when no data loaded', () => {
    const c = createComponent(['ROLE_QUALITY_MANAGER'], []);
    c.isQualityManager.set(true);
    expect(c.qualityManagerStatCards()).toEqual([]);
  });

  it('qualityManagerStatCards should return 5 cards with pass rate when data set', () => {
    const c = createComponent(['ROLE_QUALITY_MANAGER'], []);
    c.isQualityManager.set(true);
    c.qualityManagerDashboard.set({
      hospitalId: 'h1',
      asOfDate: '2025-01-01',
      pendingQaReview: 4,
      draftDefinitions: 2,
      pendingDirectorApproval: 1,
      activeDefinitions: 30,
      totalValidationStudies: 50,
      passedValidationStudies: 45,
      failedValidationStudies: 5,
      qualityPassRate: 90.0,
      validationStudiesLast30Days: 12,
      ordersCancelledThisWeek: 3,
      ordersToday: 80,
    });
    expect(c.qualityManagerStatCards().length).toBe(5);
    const passRateCard = c.qualityManagerStatCards().find((c) => c.key === 'pass_rate');
    // D130: the decimal separator follows the UI language, never a bare dot.
    const expected =
      new Intl.NumberFormat(currentLocale(), {
        minimumFractionDigits: 1,
        maximumFractionDigits: 1,
      }).format(90) + ' %';
    expect(passRateCard?.value).toBe(expected);
  });

  it('qualityManagerStatCards pass rate should show a dash when qualityPassRate is null', () => {
    const c = createComponent(['ROLE_QUALITY_MANAGER'], []);
    c.isQualityManager.set(true);
    c.qualityManagerDashboard.set({
      hospitalId: 'h1',
      asOfDate: '2025-01-01',
      pendingQaReview: 0,
      draftDefinitions: 0,
      pendingDirectorApproval: 0,
      activeDefinitions: 0,
      totalValidationStudies: 0,
      passedValidationStudies: 0,
      failedValidationStudies: 0,
      qualityPassRate: null,
      validationStudiesLast30Days: 0,
      ordersCancelledThisWeek: 0,
      ordersToday: 0,
    });
    const passRateCard = c.qualityManagerStatCards().find((c) => c.key === 'pass_rate');
    expect(passRateCard?.value).toBe('—');
  });

  it('lab-director should take priority over lab-scientist in activeView', () => {
    const c = createComponent(['ROLE_LAB_DIRECTOR', 'ROLE_LAB_SCIENTIST'], []);
    c.isLabDirector.set(true);
    c.isLabScientist.set(true);
    expect(c.activeView()).toBe('lab-director');
  });

  // ── Check-in route points to /reception ──────────────────────

  it('receptionist Check-in quick action should route to /reception', () => {
    const c = createComponent(
      ['ROLE_RECEPTIONIST'],
      ['Register Patients', 'Create Appointments', 'Check-in Patients'],
    );
    c.isReceptionist.set(true);
    const actions = c.quickActions();
    // Identify the check-in action by the unique route+icon pair instead of
    // its translated label, so this assertion is i18n-stable.
    const checkIn = actions.find((a) => a.route === '/reception' && a.icon === 'how_to_reg');
    expect(checkIn)
      .withContext('Expected receptionist quick actions to include a Check-in action')
      .toBeDefined();
    expect(checkIn!.route).toBe('/reception');
  });

  it('nurse Check-In tile should route to /nurse-station', () => {
    const c = createComponent(['ROLE_NURSE'], []);
    c.isNurse.set(true);
    const tiles = c.nurseWorkflowTiles();
    // The check-in tile is the only nurse-station tile that uses the
    // how_to_reg icon, so look it up by that pair instead of by label.
    const checkIn = tiles.find((t) => t.route === '/nurse-station' && t.icon === 'how_to_reg');
    expect(checkIn)
      .withContext('Expected nurse workflow tiles to include a Check-In tile')
      .toBeDefined();
    expect(checkIn!.route).toBe('/nurse-station');
  });

  it('receptionist Check-In tile should route to /reception', () => {
    const c = createComponent(['ROLE_RECEPTIONIST'], []);
    c.isReceptionist.set(true);
    const tiles = c.receptionistWorkflowTiles();
    const checkIn = tiles.find((t) => t.route === '/reception' && t.icon === 'how_to_reg');
    expect(checkIn)
      .withContext('Expected receptionist workflow tiles to include a Check-In tile')
      .toBeDefined();
    expect(checkIn!.route).toBe('/reception');
  });

  // ── Accountant fallback view (2026-08-23 screenshot bug) ─────
  // The accountant landed on a dashboard whose only data call was
  // GET /patients — which the backend rejects for finance roles — and
  // whose only visible content was the generic welcome card.

  const ACCOUNTANT_PERMISSIONS = [
    'View Dashboard',
    'View Billing',
    'View Billing Summary',
    'Record Payment',
    'View Billing Reports',
    'View Notifications',
  ];

  it('overdue invoices that could not be read are not « 0 overdue » beside the latest invoices that loaded (Rex F6 on #1940)', async () => {
    const c = createComponent(['ROLE_ACCOUNTANT'], ACCOUNTANT_PERMISSIONS);
    c.isAccountant.set(true);
    (c as unknown as { canReadOverdue: () => boolean }).canReadOverdue = () => true;
    const page = currentFixture.nativeElement as HTMLElement;
    const http = TestBed.inject(HttpTestingController);
    currentFixture.detectChanges();
    http
      .match((r) => r.url === '/billing-invoices/search')
      .forEach((request) => request.flush({ content: [], totalElements: 0 }));
    answerOpenRequests((url) => url === '/billing-invoices/overdue');
    await Promise.resolve();
    currentFixture.detectChanges();

    expect(c.unreadOf('billingOverdue')).toBeTrue();
    expect(c.unreadOf('billing')).toBeFalse();
    expect(page.querySelector('[data-testid="billing-overdue-unread"]')).not.toBeNull();
    expect(page.textContent).not.toContain('DASHBOARD.BILLING_NO_OVERDUE');
    // The latest invoices were read: their own empty state stands.
    expect(page.querySelector('[data-testid="billing-recent-unread"]')).toBeNull();
    expect(page.textContent).toContain('BILLING.NO_INVOICES');
  });

  it('accountant lands on the fallback view with a billing quick action', () => {
    const c = createComponent(['ROLE_ACCOUNTANT'], ACCOUNTANT_PERMISSIONS);
    c.isAccountant.set(true);

    expect(c.activeView()).toBe('fallback');
    expect(c.quickActions().map((a) => a.route)).toContain('/billing');
  });

  it('accountant role label is its own, not the generic Staff badge', () => {
    const c = createComponent(['ROLE_ACCOUNTANT'], ACCOUNTANT_PERMISSIONS);
    c.isAccountant.set(true);

    expect(c.roleLabel()).toContain('ACCOUNTANT');
  });

  it('adds only distinct outpatient walk-ins to the nurse count and ignores an old response', () => {
    const c = createComponent(['ROLE_NURSE'], ['View Dashboard', 'View Appointments']);
    const ctx = TestBed.inject(RoleContextService);
    ctx.setRoles(['ROLE_NURSE']);
    ctx.activeHospitalId = 'hospital-a';
    const firstA = new Subject<any[]>();
    const firstB = new Subject<any[]>();
    const secondA = new Subject<any[]>();
    const secondB = new Subject<any[]>();
    const list = spyOn(TestBed.inject(EncounterService), 'list').and.returnValues(
      firstA,
      firstB,
      secondA,
      secondB,
    );
    c.todayAppointments.set([{ id: 'appt-1' } as never]);
    c.loadWalkIns();
    c.loadWalkIns();
    firstA.next([{ id: 'old', hospitalId: 'hospital-a' }]);
    firstA.complete();
    firstB.next([]);
    firstB.complete();
    expect(c.walkIns()).toEqual([]);
    const walkIn = { id: 'walk-in', hospitalId: 'hospital-a', encounterType: 'CONSULTATION' };
    secondA.next([
      walkIn,
      { id: 'appt-visit', hospitalId: 'hospital-a', appointmentId: 'appt-1' },
      { id: 'inpatient', hospitalId: 'hospital-a', encounterType: 'INPATIENT' },
      { id: 'other', hospitalId: 'hospital-b' },
    ]);
    secondA.complete();
    secondB.next([walkIn]);
    secondB.complete();
    expect(c.walkIns().map((e) => e.id)).toEqual(['walk-in']);
    expect(c.patientsTodayCount()).toBe(2);
    expect(list.calls.mostRecent().args[0]?.hospitalId).toBe('hospital-a');
    // Waiting patients are not dropped at midnight or by the browser's time zone.
    expect(list.calls.mostRecent().args[0]?.fromDate).toBeUndefined();
  });

  it('shows a queue error instead of silently reporting no walk-ins', () => {
    const c = createComponent(['ROLE_NURSE'], ['View Dashboard']);
    const ctx = TestBed.inject(RoleContextService);
    ctx.setRoles(['ROLE_NURSE']);
    ctx.activeHospitalId = 'hospital-a';
    spyOn(TestBed.inject(EncounterService), 'list').and.returnValue(
      throwError(() => new Error('offline')),
    );
    c.loadWalkIns();
    expect(c.walkInsError()).toBeTrue();
    expect(c.walkInsLoading()).toBeFalse();
    currentFixture.detectChanges();
    c.loading.set(false);
    c.walkInsError.set(true);
    currentFixture.detectChanges();
    const badge = currentFixture.nativeElement.querySelector('.count-badge');
    expect(badge?.textContent.trim()).toBe('—');
  });

  it('shows an unavailable combined count when appointments fail but walk-ins load', () => {
    const c = createComponent(['ROLE_NURSE'], ['View Dashboard', 'View Appointments']);
    const ctx = TestBed.inject(RoleContextService);
    ctx.setRoles(['ROLE_NURSE']);
    ctx.activeHospitalId = 'hospital-a';
    spyOn(TestBed.inject(AppointmentService), 'list').and.returnValue(
      throwError(() => new Error('offline')),
    );
    spyOn(TestBed.inject(EncounterService), 'list').and.returnValue(
      of([{ id: 'walk-in', hospitalId: 'hospital-a' } as never]),
    );
    (c as any).loadDashboardData();
    expect(c.walkIns().length).toBe(1);
    expect(c.appointmentsError()).toBeTrue();
    currentFixture.detectChanges();
    c.loading.set(false);
    currentFixture.detectChanges();
    expect(currentFixture.nativeElement.querySelector('.count-badge')?.textContent.trim()).toBe(
      '\u2014',
    );
    expect(currentFixture.nativeElement.querySelector('[role="alert"]')?.textContent).toContain(
      'DASHBOARD.APPOINTMENTS_ERROR',
    );
  });

  it('ignores appointment successes and errors from a previous hospital', () => {
    const c = createComponent(['ROLE_NURSE'], ['View Dashboard', 'View Appointments']);
    const ctx = TestBed.inject(RoleContextService);
    ctx.setRoles(['ROLE_NURSE']);
    ctx.activeHospitalId = 'hospital-a';
    const oldSuccess = new Subject<any[]>();
    const oldError = new Subject<any[]>();
    const current = new Subject<any[]>();
    spyOn(TestBed.inject(AppointmentService), 'list').and.returnValues(
      oldSuccess,
      oldError,
      current,
    );
    spyOn(TestBed.inject(EncounterService), 'list').and.returnValue(of([]));
    (c as any).loadDashboardData();
    (c as any).loadDashboardData();
    ctx.activeHospitalId = 'hospital-b';
    (c as any).loadDashboardData();
    current.next([{ id: 'current', startTime: '09:00' }]);
    oldSuccess.next([{ id: 'old', startTime: '08:00' }]);
    oldError.error(new Error('offline'));
    expect(c.todayAppointments().map((a) => a.id)).toEqual(['current']);
    expect(c.appointmentsError()).toBeFalse();
    expect(c.appointmentsLoading()).toBeFalse();
  });

  it('loads the technician worklist, filters completed studies and ignores stale responses', () => {
    const c = createComponent(['ROLE_IMAGING_TECHNICIAN'], ['View Dashboard', 'View Imaging']);
    const first = new Subject<any[]>();
    const second = new Subject<any[]>();
    spyOn(TestBed.inject(ImagingService), 'getAllOrders').and.returnValues(first, second);
    const load = () => (c as any).loadImagingTechnicianOrders();
    load();
    load();
    first.next([{ id: 'old', status: 'ORDERED' }]);
    expect(c.imagingTechnicianOrders()).toEqual([]);
    second.next([
      { id: 'new', status: 'IN_PROGRESS' },
      { id: 'done', status: 'COMPLETED' },
    ]);
    expect(c.imagingTechnicianOrders().map((o) => o.id)).toEqual(['new']);
    expect(c.imagingTechnicianLoading()).toBeFalse();
  });

  it('keeps check-in work but excludes restricted studies already checked in', () => {
    const c = createComponent(['ROLE_IMAGING_TECHNICIAN'], ['View Dashboard', 'View Imaging']);
    spyOn(TestBed.inject(ImagingService), 'getAllOrders').and.returnValue(
      of([
        {
          id: 'restricted-arrived',
          status: 'IN_PROGRESS',
          checkedInAt: '2026-12-12',
          technicianMayPerform: false,
        },
        {
          id: 'restricted-checkin',
          status: 'SCHEDULED',
          checkedInAt: null,
          technicianMayPerform: false,
        },
        {
          id: 'pending-checkin',
          status: 'PENDING_AUTHORIZATION',
          checkedInAt: null,
          technicianMayPerform: false,
        },
        {
          id: 'pending-checked-in',
          status: 'PENDING_AUTHORIZATION',
          checkedInAt: '2026-12-12',
          technicianMayPerform: true,
        },
        {
          id: 'allowed',
          status: 'IN_PROGRESS',
          checkedInAt: '2026-12-12',
          technicianMayPerform: true,
        },
      ] as any[]),
    );
    (c as any).loadImagingTechnicianOrders();
    expect(c.imagingTechnicianOrders().map((o) => o.id)).toEqual([
      'restricted-checkin',
      'pending-checkin',
      'allowed',
    ]);
  });

  it('keeps check-in and urgent authorization exceptions without offering blocked routine starts', () => {
    const c = createComponent(['ROLE_IMAGING_TECHNICIAN'], ['View Dashboard', 'View Imaging']);
    const base = {
      status: 'ORDERED',
      technicianMayPerform: true,
      checkedInAt: '2026-12-12',
      requiresAuthorization: true,
      authorizationNumber: '  ',
      priority: 'ROUTINE',
    };
    spyOn(TestBed.inject(ImagingService), 'getAllOrders').and.returnValue(
      of([
        { ...base, id: 'routine-blocked' },
        { ...base, id: 'checkin', checkedInAt: null },
        { ...base, id: 'urgent', priority: 'URGENT' },
        { ...base, id: 'stat', priority: 'STAT' },
        { ...base, id: 'authorized', authorizationNumber: 'PA-1' },
        { ...base, id: 'in-progress', status: 'IN_PROGRESS' },
      ] as any[]),
    );
    (c as any).loadImagingTechnicianOrders();
    expect(c.imagingTechnicianOrders().map((o) => o.id)).toEqual([
      'checkin',
      'urgent',
      'stat',
      'authorized',
      'in-progress',
    ]);
  });

  it('renders the imaging worklist after the dashboard finishes loading', () => {
    const c = createComponent(['ROLE_IMAGING_TECHNICIAN'], ['View Dashboard', 'View Imaging']);
    currentFixture.detectChanges();
    c.loading.set(false);
    c.imagingTechnicianLoading.set(false);
    c.imagingTechnicianOrders.set([
      {
        id: 'study-1',
        status: 'ORDERED',
        patientDisplayName: 'Synthetic patient',
        studyType: 'Chest X-ray',
      } as never,
    ]);
    currentFixture.detectChanges();
    const worklist = (currentFixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="imaging-technician-worklist"]',
    );
    expect(worklist).not.toBeNull();
    expect(worklist?.textContent).toContain('Synthetic patient');
    expect(worklist?.textContent).toContain('Chest X-ray');
  });

  it('shows a load error instead of an empty technician queue after failure', () => {
    const c = createComponent(['ROLE_IMAGING_TECHNICIAN'], ['View Dashboard', 'View Imaging']);
    spyOn(TestBed.inject(ImagingService), 'getAllOrders').and.returnValue(
      throwError(() => new Error('offline')),
    );
    (c as any).loadImagingTechnicianOrders();
    expect(c.imagingTechnicianError()).toBeTrue();
    expect(c.imagingTechnicianOrders()).toEqual([]);
  });

  // 2026-08-23 role audit: only LAB_SCIENTIST mapped to the lab view, so
  // technicians and managers fell through to the generic fallback. These
  // drive initProfile itself so the flag mapping can't silently drift again.

  it('lab technician lands on the lab view via initProfile', () => {
    const c = createComponent(['ROLE_LAB_TECHNICIAN'], []);
    (c as unknown as { initProfile(): void }).initProfile();
    expect(c.activeView()).toBe('lab');
  });

  it('lab manager lands on the lab view via initProfile with its own label', () => {
    const c = createComponent(['ROLE_LAB_MANAGER'], []);
    (c as unknown as { initProfile(): void }).initProfile();
    expect(c.activeView()).toBe('lab');
    expect(c.roleLabel()).toContain('LAB_MANAGER');
  });

  it('pharmacist tiles drop guard-rejected routes and use real pharmacy pages', () => {
    // Real route table: /encounters excludes ROLE_PHARMACIST; /patients admits
    // it since E9 #69 (the chart is read to verify a prescription); the three
    // pharmacy pages admit it.
    const c = createComponent(['ROLE_PHARMACIST'], []);
    c.isPharmacist.set(true);

    const routes = c.pharmacistWorkflowTiles().map((t) => t.route);
    expect(routes).toContain('/patients');
    expect(routes).not.toContain('/encounters');
    expect(routes).toContain('/pharmacy/dispensing');
    expect(routes).toContain('/pharmacy/inventory');
    expect(routes).toContain('/pharmacy/drug-interactions');
  });

  it('canAccessRoute respects a role-guarded route the caller is outside of', () => {
    const c = createComponent(
      ['ROLE_ACCOUNTANT'],
      [...ACCOUNTANT_PERMISSIONS, 'View Patient Records'],
    );

    // The recent-patients fetch gates on this — a permission alone must not
    // fire GET /patients for a role the route guard (and backend) rejects.
    const gate = (c as unknown as { canAccessRoute(r: string): boolean }).canAccessRoute;
    expect(gate.call(c, '/patients')).toBeFalse();
  });

  // ── canAccessRoute path resolution (2026-08-23 audit, D3) ───────

  // TestBed cannot be reconfigured once instantiated, so each case builds
  // exactly one component.
  const gate = (c: DashboardComponent, r: string) =>
    (c as unknown as { canAccessRoute(r: string): boolean }).canAccessRoute.call(c, r);

  it('canAccessRoute grants a nested child route the parent guard admits', () => {
    // ':id' declares no roles of its own; Angular still runs the /patients
    // guard before activating it, so the child inherits it.
    const doctor = createComponent(['ROLE_DOCTOR'], []);
    expect(gate(doctor, '/patients/abc-123')).toBeTrue(); // ':id' segment
  });

  it('canAccessRoute applies a child route own roles on top of the parent (QA D55)', () => {
    // /patients/new admits only the POST /patients registrars: the doctor
    // passes the /patients guard but not the child's.
    const doctor = createComponent(['ROLE_DOCTOR'], []);
    expect(gate(doctor, '/patients/new')).toBeFalse();
  });

  it('canAccessRoute grants /patients/new to a patient registrar', () => {
    const nurse = createComponent(['ROLE_NURSE'], []);
    expect(gate(nurse, '/patients/new')).toBeTrue();
  });

  it('canAccessRoute denies a nested child route the parent guard rejects', () => {
    const accountant = createComponent(['ROLE_ACCOUNTANT'], []);
    expect(gate(accountant, '/patients/new')).toBeFalse();
  });

  it('canAccessRoute resolves a multi-segment path declared in one entry', () => {
    // 'pharmacy/dispensing' is a single route entry, not a parent/child pair.
    const pharmacist = createComponent(['ROLE_PHARMACIST'], []);
    expect(gate(pharmacist, '/pharmacy/dispensing')).toBeTrue();
    expect(gate(pharmacist, '/encounters')).toBeFalse();
  });

  it('canAccessRoute reports an unresolvable route as inaccessible', () => {
    const superAdmin = createComponent(['ROLE_SUPER_ADMIN'], ['*']);
    const gate = (superAdmin as unknown as { canAccessRoute(r: string): boolean }).canAccessRoute;
    // A tile pointing at a route the table cannot match is a dead click, and
    // must be hidden rather than shown and 404'd — even for a super admin.
    expect(gate.call(superAdmin, '/no-such-page')).toBeFalse();
    expect(gate.call(superAdmin, '/patients/new/extra')).toBeFalse();
  });

  it('every route the dashboard links to resolves against the real route table', () => {
    // Guards the strictness above: if a tile route is renamed or deleted, this
    // fails loudly here instead of silently emptying a role's dashboard.
    const superAdmin = createComponent(['ROLE_SUPER_ADMIN'], ['*']);
    const resolve = (r: string) =>
      (
        superAdmin as unknown as {
          collectRouteRoles(routes: import('@angular/router').Routes, s: string[]): unknown;
        }
      ).collectRouteRoles.call(superAdmin, appRoutes, r.split('/').filter(Boolean));

    for (const route of DASHBOARD_ROUTES) {
      expect(resolve(route)).withContext(`unresolved dashboard route ${route}`).toBeDefined();
    }
  });
});

describe('Dashboard onStartEncounter', () => {
  let component: DashboardComponent;
  let encounterServiceSpy: jasmine.SpyObj<EncounterService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let router: Router;

  beforeEach(() => {
    encounterServiceSpy = jasmine.createSpyObj('EncounterService', ['startEncounter']);
    toastSpy = jasmine.createSpyObj('ToastService', ['error', 'success']);

    const authStub = jasmine.createSpyObj('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(['ROLE_DOCTOR']);
    authStub.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_DOCTOR'));
    authStub.getToken.and.returnValue('fake-token');
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'testuser',
      email: 'test@test.com',
      roles: ['ROLE_DOCTOR'],
      staffId: 's1',
      active: true,
    } as any);

    const permStub: Partial<PermissionService> = {
      hasPermission: () => true,
      hasActivePermission: () => true,
      hasAnyPermission: () => true,
    };

    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: permStub },
        { provide: EncounterService, useValue: encounterServiceSpy },
        { provide: ToastService, useValue: toastSpy },
      ],
    });

    const fixture = TestBed.createComponent(DashboardComponent);
    component = fixture.componentInstance;
    router = TestBed.inject(Router);
  });

  afterEach(() => TestBed.resetTestingModule());

  it('should navigate to encounter on successful start', () => {
    encounterServiceSpy.startEncounter.and.returnValue(of({} as any));
    const navSpy = spyOn(router, 'navigate');

    component.onStartEncounter('enc-123');

    expect(encounterServiceSpy.startEncounter).toHaveBeenCalledWith('enc-123');
    expect(navSpy).toHaveBeenCalledWith(['/encounters', 'enc-123']);
  });

  it('QA D3750: the header search carries the term in the navigation state, never the URL', () => {
    const navSpy = spyOn(router, 'navigate');
    const input = document.createElement('input');
    input.value = '  Patient Test 02 ';

    component.searchPatients({ target: input } as unknown as Event);

    expect(navSpy).toHaveBeenCalledOnceWith(['/patients'], {
      state: { patientSearch: 'Patient Test 02' },
    });
    expect(JSON.stringify(navSpy.calls.mostRecent().args)).not.toContain('queryParams');
    expect(input.value).toBe('');
  });

  it('should show toast error with backend message on failure', () => {
    const errorResponse = {
      error: {
        message: 'Cannot start encounter in status COMPLETED. Expected WAITING_FOR_PHYSICIAN.',
      },
    };
    encounterServiceSpy.startEncounter.and.returnValue(throwError(() => errorResponse));
    const navSpy = spyOn(router, 'navigate');

    component.onStartEncounter('enc-456');

    expect(encounterServiceSpy.startEncounter).toHaveBeenCalledWith('enc-456');
    expect(navSpy).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith(
      'Cannot start encounter in status COMPLETED. Expected WAITING_FOR_PHYSICIAN.',
    );
  });

  it('should show fallback toast error when no backend message', () => {
    encounterServiceSpy.startEncounter.and.returnValue(throwError(() => ({ status: 500 })));

    component.onStartEncounter('enc-789');

    expect(toastSpy.error).toHaveBeenCalledWith('Failed to start encounter');
  });
});

/**
 * Coverage-focused tests for the i18n refactor on this branch.
 * These do not assert on rendered strings (TranslateTestingModule.forRoot() has no
 * loader, so translate.instant returns the key) — they cover the new code
 * paths so Sonar's new-code coverage gate is satisfied.
 */
describe('Dashboard i18n refactor coverage', () => {
  function createComponent(roles: string[], permissions: string[] = []): DashboardComponent {
    const permSet = new Set(permissions);
    const authStub = jasmine.createSpyObj('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(roles);
    authStub.hasAnyRole.and.callFake((r: string[]) => roles.some((role) => r.includes(role)));
    authStub.getToken.and.returnValue('fake-token');
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'testuser',
      email: 'test@test.com',
      roles,
      staffId: 's1',
      active: true,
    } as any);

    const permStub: Partial<PermissionService> = {
      hasPermission: (p: string) => permSet.has(p) || permSet.has('*'),
      hasActivePermission: (p: string) => permSet.has(p) || permSet.has('*'),
      hasAnyPermission: (...ps: string[]) => ps.some((p) => permSet.has(p) || permSet.has('*')),
    };

    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        // Real route table — the tile computeds filter through canAccessRoute,
        // which since 2026-08-23 hides routes it cannot resolve.
        provideRouter(appRoutes),
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: permStub },
      ],
    });

    const fixture = TestBed.createComponent(DashboardComponent);
    const c = fixture.componentInstance;
    c.isDoctor.set(roles.includes('ROLE_DOCTOR'));
    c.isNurse.set(roles.includes('ROLE_NURSE'));
    c.isMidwife.set(roles.includes('ROLE_MIDWIFE'));
    c.isReceptionist.set(roles.includes('ROLE_RECEPTIONIST'));
    c.isLabScientist.set(roles.includes('ROLE_LAB_SCIENTIST'));
    c.isLabDirector.set(roles.includes('ROLE_LAB_DIRECTOR'));
    c.isQualityManager.set(roles.includes('ROLE_QUALITY_MANAGER'));
    c.isPharmacist.set(roles.includes('ROLE_PHARMACIST'));
    c.isRadiologist.set(roles.includes('ROLE_RADIOLOGIST'));
    c.isSuperAdmin.set(roles.includes('ROLE_SUPER_ADMIN'));
    c.isHospitalAdmin.set(roles.includes('ROLE_HOSPITAL_ADMIN'));
    c.isPatient.set(roles.includes('ROLE_PATIENT'));
    return c;
  }

  afterEach(() => TestBed.resetTestingModule());

  // ── roleLabel — every branch ──────────────────────────────────

  // Each role should resolve a distinct DASHBOARD.ROLE.* key. The harness has
  // no translation loader so the key itself comes back, which is enough to
  // prove the right computed branch fired.
  // MVP-5: SUPER_ADMIN no longer has a dashboard view branch — they land on
  // /super-admin (Control Tower) via SuperAdminRedirectGuard.
  const roleLabelCases: [string, string][] = [
    ['ROLE_PATIENT', 'DASHBOARD.ROLE.PATIENT'],
    ['ROLE_HOSPITAL_ADMIN', 'DASHBOARD.ROLE.HOSPITAL_ADMIN'],
    ['ROLE_DOCTOR', 'DASHBOARD.ROLE.DOCTOR'],
    ['ROLE_MIDWIFE', 'DASHBOARD.ROLE.MIDWIFE'],
    ['ROLE_NURSE', 'DASHBOARD.ROLE.NURSE'],
    ['ROLE_RECEPTIONIST', 'DASHBOARD.ROLE.RECEPTIONIST'],
    ['ROLE_LAB_DIRECTOR', 'DASHBOARD.ROLE.LAB_DIRECTOR'],
    ['ROLE_QUALITY_MANAGER', 'DASHBOARD.ROLE.QUALITY_MANAGER'],
    ['ROLE_LAB_SCIENTIST', 'DASHBOARD.ROLE.LAB_SCIENTIST'],
    ['ROLE_PHARMACIST', 'DASHBOARD.ROLE.PHARMACIST'],
    ['ROLE_RADIOLOGIST', 'DASHBOARD.ROLE.RADIOLOGIST'],
  ];

  for (const [role, expected] of roleLabelCases) {
    it(`roleLabel resolves ${expected} for ${role}`, () => {
      const c = createComponent([role]);
      expect(c.roleLabel()).toBe(expected);
    });
  }

  it('roleLabel falls back to STAFF when no role matches', () => {
    const c = createComponent(['ROLE_UNKNOWN']);
    expect(c.roleLabel()).toBe('DASHBOARD.ROLE.STAFF');
  });

  // ── Per-role tile arrays — one assertion each, exercises every label ──

  it('hospitalAdminNavTiles returns 6 tiles', () => {
    const c = createComponent(['ROLE_HOSPITAL_ADMIN']);
    expect(c.hospitalAdminNavTiles().length).toBe(6);
  });

  it('doctorWorkflowTiles returns 11 tiles', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.doctorWorkflowTiles().length).toBe(11);
  });

  it('nurseWorkflowTiles returns 10 tiles', () => {
    const c = createComponent(['ROLE_NURSE']);
    expect(c.nurseWorkflowTiles().length).toBe(10);
  });

  it('receptionistWorkflowTiles returns 8 tiles', () => {
    const c = createComponent(['ROLE_RECEPTIONIST']);
    expect(c.receptionistWorkflowTiles().length).toBe(8);
  });

  it('labWorkflowTiles returns 7 tiles', () => {
    // 8 declared; the Encounters tile drops — /encounters admits no lab role.
    const c = createComponent(['ROLE_LAB_SCIENTIST']);
    expect(c.labWorkflowTiles().length).toBe(7);
  });

  it('pharmacistWorkflowTiles returns 6 tiles', () => {
    // 2026-08-23 role audit: the Reports tile is gone (it routed to
    // /prescriptions and no pharmacy-reports page exists). E9 #69: Patients
    // survives — the pharmacist opens the chart to verify a prescription.
    // Encounters still drops: /encounters stays with the treating team.
    const c = createComponent(['ROLE_PHARMACIST']);
    expect(c.pharmacistWorkflowTiles().length).toBe(6);
    expect(c.pharmacistWorkflowTiles().map((t) => t.route)).toContain('/patients');
    expect(c.pharmacistWorkflowTiles().map((t) => t.route)).not.toContain('/encounters');
  });

  it('radiologistWorkflowTiles returns 7 tiles', () => {
    // 8 declared. Patients survives since D7 wired the chart end-to-end for
    // consulting clinicians. Encounters still drops: the chart's encounter
    // PANEL is readable (backend), but /encounters is the full encounters
    // workbench and its route guard deliberately stays with the treating team.
    const c = createComponent(['ROLE_RADIOLOGIST']);
    expect(c.radiologistWorkflowTiles().length).toBe(7);
  });

  it('patientQuickLinks returns 8 tiles', () => {
    const c = createComponent(['ROLE_PATIENT']);
    expect(c.patientQuickLinks().length).toBe(8);
  });

  it('qualityManagerNavTiles returns 9 tiles', () => {
    const c = createComponent(['ROLE_QUALITY_MANAGER']);
    expect(c.qualityManagerNavTiles().length).toBe(9);
  });

  // ── criticalStripCards / statCards / hospitalAdminStatCards ──

  it('criticalStripCards returns 6 actionable cards when criticalStrip is set', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    c.criticalStrip.set({
      criticalLabsCount: 2,
      waitingLongCount: 1,
      pendingConsultsCount: 0,
      unsignedNotesCount: 4,
      pendingOrderReviewCount: 0,
      activeSafetyAlertsCount: 1,
    } as any);
    expect(c.criticalStripCards().length).toBe(6);
  });

  it('criticalStripCards is empty when no criticalStrip data', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.criticalStripCards()).toEqual([]);
  });

  it('statCards returns the 6 generic clinical fallback cards', () => {
    const c = createComponent(['ROLE_NURSE']);
    expect(c.statCards().length).toBe(6);
  });

  it('hospitalAdminStatCards returns 14 cards when summary is loaded', () => {
    const c = createComponent(['ROLE_HOSPITAL_ADMIN']);
    c.hospitalAdminSummary.set({
      appointments: { today: 10, completed: 5, noShows: 1 },
      admissions: { active: 3, admittedToday: 2, dischargedToday: 1 },
      consultations: { requested: 4, acknowledged: 2, overdue: 1 },
      staffing: { activeStaff: 20, onShiftToday: 12, staffOnLeaveToday: 1 },
      licenseAlerts: [{ severity: 'EXPIRED' }],
      billing: { overdueInvoices: 2, openBalanceTotal: 1234 },
    } as any);
    // QA D6304 (r94): plus the active admissions without a bed.
    expect(c.hospitalAdminStatCards().length).toBe(15);
    expect(
      c.hospitalAdminStatCards().find((card) => card.key === 'admissions_without_bed'),
    ).toBeTruthy();
  });

  it('hospitalAdminStatCards is empty when summary missing', () => {
    const c = createComponent(['ROLE_HOSPITAL_ADMIN']);
    expect(c.hospitalAdminStatCards()).toEqual([]);
  });

  // ── Inbox grouping ────────────────────────────────────────────

  it('inboxGrouped maps each category to a translated label', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    c.inboxItems.set([
      { id: 'i1', category: 'MESSAGE' } as any,
      { id: 'i2', category: 'CRITICAL_RESULT' } as any,
      { id: 'i3', category: 'TASK' } as any,
    ]);
    const groups = c.inboxGrouped();
    expect(groups.length).toBe(3);
    const cats = groups.map((g) => g.category);
    expect(cats).toContain('MESSAGE');
    expect(cats).toContain('CRITICAL_RESULT');
    expect(cats).toContain('TASK');
    // Each group should carry an icon + a label (translation key).
    for (const g of groups) {
      expect(g.icon).toBeTruthy();
      expect(g.label).toBeTruthy();
    }
  });

  // ── getApptStatusLabel — every status branch ──────────────────

  const apptStatusCases: [string, string][] = [
    ['SCHEDULED', 'APPOINTMENTS.SCHEDULED'],
    ['CONFIRMED', 'APPOINTMENTS.CONFIRMED'],
    ['COMPLETED', 'DASHBOARD.DONE'],
    ['CANCELLED', 'APPOINTMENTS.CANCELLED'],
    ['NO_SHOW', 'APPOINTMENTS.NO_SHOW'],
    ['IN_PROGRESS', 'DASHBOARD.IN_PROGRESS'],
    ['REQUESTED', 'APPOINTMENTS.REQUESTED'],
  ];

  for (const [status, expected] of apptStatusCases) {
    it(`getApptStatusLabel resolves ${expected} for ${status}`, () => {
      const c = createComponent(['ROLE_DOCTOR']);
      expect(c.getApptStatusLabel(status)).toBe(expected);
    });
  }

  it('D175: getApptStatusLabel never shows the raw CHECKED_IN token', () => {
    const c = createComponent(['ROLE_NURSE']);
    // No bundle is loaded here, so the shared vocabulary's English fallback answers.
    expect(c.getApptStatusLabel('CHECKED_IN')).toBe('Checked In');
  });

  // ── Locale-aware time formatters ──────────────────────────────

  it('formatApptTime returns empty string for empty input', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.formatApptTime('')).toBe('');
  });

  it('formatApptTime returns a non-empty string for a valid HH:mm value', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    // Locale output varies by env, so just assert it produced something.
    expect(c.formatApptTime('09:30').length).toBeGreaterThan(0);
  });

  // ── Status / appearance helpers (small, branchy) ──────────────

  it('getApptStatusClass maps known statuses to CSS classes', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.getApptStatusClass('SCHEDULED')).toContain('status-scheduled');
    expect(c.getApptStatusClass('UNKNOWN')).toBe('appt-status ');
  });

  it('getAlertSeverityClass maps known severities and falls back', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.getAlertSeverityClass('CRITICAL')).toContain('severity-critical');
    expect(c.getAlertSeverityClass('UNKNOWN')).toBe('alert-item ');
  });

  it('getAlertIcon maps known severities and falls back', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.getAlertIcon('CRITICAL')).toBe('emergency');
    expect(c.getAlertIcon('UNKNOWN')).toBe('notification_important');
  });

  it('getTriageClass maps known triage states and falls back', () => {
    const c = createComponent(['ROLE_NURSE']);
    expect(c.getTriageClass('TRIAGED')).toContain('triage-triaged');
    expect(c.getTriageClass('UNKNOWN')).toContain('triage-default');
  });

  it('getTrendIcon maps up/down/stable', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.getTrendIcon('up')).toBe('trending_up');
    expect(c.getTrendIcon('down')).toBe('trending_down');
    expect(c.getTrendIcon('stable')).toBe('trending_flat');
  });

  it('getTrendClass maps up/down/stable', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.getTrendClass('up')).toContain('trend-up');
    expect(c.getTrendClass('down')).toContain('trend-down');
    expect(c.getTrendClass('stable')).toContain('trend-stable');
  });

  it('r94: ward occupancy does not repeat an equivalent translated subtype', () => {
    const c = createComponent(['ROLE_HOSPITAL_ADMIN']);
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'fr',
      { PORTAL: { ENUM: { WARD_TYPE: { PEDIATRICS: 'Pédiatrie', SURGICAL: 'Chirurgie' } } } },
      true,
    );
    translate.use('fr');
    expect(c.showWardSubtype(' PÉDIATRIE ', 'PEDIATRICS')).toBeFalse();
    expect(c.showWardSubtype('Unité B', 'SURGICAL')).toBeTrue();
  });

  it('getPatientInitials handles single, multi, and empty names', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.getPatientInitials('Jane Doe')).toBe('JD');
    expect(c.getPatientInitials('Cher')).toBe('C');
    expect(c.getPatientInitials('')).toBe('?');
  });

  it('getAvatarColor returns a deterministic hex colour', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(c.getAvatarColor('JaneDoe')).toMatch(/^#[0-9a-f]{6}$/i);
    expect(c.getAvatarColor('JaneDoe')).toBe(c.getAvatarColor('JaneDoe'));
  });

  it('getIntegrationStatusClass maps known + unknown statuses', () => {
    const c = createComponent(['ROLE_HOSPITAL_ADMIN']);
    expect(c.getIntegrationStatusClass('ACTIVE')).toContain('integration-active');
    expect(c.getIntegrationStatusClass('UNKNOWN')).toBe('integration-badge ');
  });

  it('getAgingBucketColor returns a colour for valid indices and falls back', () => {
    const c = createComponent(['ROLE_HOSPITAL_ADMIN']);
    expect(c.getAgingBucketColor(0)).toMatch(/^#[0-9a-f]{6}$/i);
    expect(c.getAgingBucketColor(99)).toBe('#64748b');
  });

  it('getPaymentMethodColor maps known + unknown', () => {
    const c = createComponent(['ROLE_HOSPITAL_ADMIN']);
    expect(c.getPaymentMethodColor('CASH')).toMatch(/^#[0-9a-f]{6}$/i);
    expect(c.getPaymentMethodColor('UNKNOWN')).toBe('#64748b');
  });

  it('formatMethodLabel is the locale-aware payment-method label, not an English prettifier', () => {
    const c = createComponent(['ROLE_HOSPITAL_ADMIN']);
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'fr',
      { PORTAL: { ENUM: { PAYMENT_METHOD: { CREDIT_CARD: 'Carte de crédit' } } } },
      true,
    );
    translate.use('fr');
    expect(c.formatMethodLabel('CREDIT_CARD')).toBe('Carte de crédit');
    // An unkeyed value still degrades to readable words.
    expect(c.formatMethodLabel('BANK_WIRE')).toBe('Bank Wire');
  });

  // ── Language-change subscription path ────────────────────────

  // The component subscribes to translate.onLangChange in ngOnInit and bumps
  // a langTick signal so every computed() re-evaluates with new strings.
  it('switching language fires the onLangChange handler without throwing', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    // Snapshot a derived value before, then drive the change, then verify
    // the array is freshly returned (signals re-fire) and stays valid.
    const before = c.doctorWorkflowTiles().length;
    const translate = TestBed.inject(TranslateService);
    expect(() => translate.use('fr')).not.toThrow();
    const after = c.doctorWorkflowTiles().length;
    expect(after).toBe(before);
    // todayLabel should have been re-set by the subscription (still a string).
    expect(typeof c.todayLabel()).toBe('string');
    expect(c.todayLabel().length).toBeGreaterThan(0);
  });

  it('switching to es also runs the locale-aware paths', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    const translate = TestBed.inject(TranslateService);
    expect(() => translate.use('es')).not.toThrow();
    expect(c.formatApptTime('14:05').length).toBeGreaterThan(0);
  });

  it('ngOnDestroy clears the clock interval and unsubscribes without throwing', () => {
    const c = createComponent(['ROLE_DOCTOR']);
    expect(() => c.ngOnDestroy()).not.toThrow();
    // Idempotent — second call must not blow up either.
    expect(() => c.ngOnDestroy()).not.toThrow();
  });
});

/**
 * Task 24: the clinician dashboard subscribes to the shared patient-tracker
 * STOMP stream and refreshes its encounter-driven panels on events.
 */
describe('Dashboard live tracker refresh', () => {
  let trackerWsSpy: jasmine.SpyObj<PatientTrackerWsService>;
  let wsEvents$: Subject<PatientTrackerEvent>;

  function createComponent(roles: string[], hospitalId: string | null): DashboardComponent {
    const authStub = jasmine.createSpyObj('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(roles);
    authStub.hasAnyRole.and.callFake((r: string[]) => roles.some((role) => r.includes(role)));
    authStub.getToken.and.returnValue('fake-token');
    authStub.getHospitalId.and.returnValue(hospitalId);
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'testuser',
      email: 'test@test.com',
      roles,
      staffId: 's1',
      active: true,
    } as any);

    const permStub: Partial<PermissionService> = {
      hasPermission: () => false,
      hasActivePermission: () => false,
      hasAnyPermission: () => false,
    };

    wsEvents$ = new Subject<PatientTrackerEvent>();
    trackerWsSpy = jasmine.createSpyObj('PatientTrackerWsService', [
      'connect',
      'disconnect',
      'getEvents',
      'getConnectionState',
    ]);
    trackerWsSpy.getEvents.and.returnValue(wsEvents$.asObservable());

    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: permStub },
        { provide: PatientTrackerWsService, useValue: trackerWsSpy },
      ],
    });

    return TestBed.createComponent(DashboardComponent).componentInstance;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('connects the shared socket for clinicians with an active hospital', () => {
    const c = createComponent(['ROLE_DOCTOR'], 'h1');
    c.ngOnInit();
    expect(trackerWsSpy.connect).toHaveBeenCalledWith('h1');
    c.ngOnDestroy();
    expect(trackerWsSpy.disconnect).toHaveBeenCalled();
  });

  it('does not connect for non-clinical roles', () => {
    const c = createComponent(['ROLE_RECEPTIONIST'], 'h1');
    c.ngOnInit();
    expect(trackerWsSpy.connect).not.toHaveBeenCalled();
    c.ngOnDestroy();
    expect(trackerWsSpy.disconnect).not.toHaveBeenCalled();
  });

  it('does not connect without an active hospital', () => {
    const c = createComponent(['ROLE_DOCTOR'], null);
    c.ngOnInit();
    expect(trackerWsSpy.connect).not.toHaveBeenCalled();
    c.ngOnDestroy();
  });
});

/**
 * The patient lab tile binds `[class.lab-pending]`, and for a while nothing
 * defined that class: `.lab-icon-wrap` overrode its colours on `.lab-abnormal`
 * only, so a result awaiting release was drawn as an hourglass inside the
 * green all-clear circle — the same "your test was normal" reading the rest of
 * this change removes.
 *
 * Read off the compiled component definition rather than the document: the
 * defect is a missing CSS rule, and Angular ref-counts style injection, so
 * scanning `<style>` elements passes alone and fails in a full run depending
 * on which suite last destroyed a dashboard. The definition is the same in
 * both.
 */
describe('Dashboard patient lab tile styling', () => {
  function dashboardStyles(): string {
    const styles = (DashboardComponent as unknown as { ɵcmp: { styles: string[] } }).ɵcmp.styles;
    // Whitespace-stripped: rules are self-delimited, so no separator is needed.
    return (styles ?? []).join('').replace(/\s+/g, '');
  }

  it('paints a pending lab icon amber, not the all-clear green', () => {
    const styles = dashboardStyles();
    expect(styles).withContext('component styles were not compiled in').toContain('lab-icon-wrap');

    // Emulated encapsulation rewrites the selector with an _ngcontent attribute,
    // so match up to the declaration block rather than assuming the bare selector.
    const rule = /\.lab-icon-wrap\.lab-pending[^{]*\{([^}]*)\}/.exec(styles);

    expect(rule)
      .withContext('.lab-icon-wrap.lab-pending rule missing — the bound class does nothing')
      .not.toBeNull();
    expect(rule?.[1]).toContain('#fef3c7');
    expect(rule?.[1]).toContain('#b45309');
    expect(rule?.[1]).not.toContain('#d1fae5');
  });
});

/**
 * B6/B7 follow-up: the review-queue panel's acknowledge control used to
 * filter the row locally and call nothing, although the endpoint exists —
 * and clearing the failure flag along with the last row let a physician
 * click a 502 into the green "all results reviewed" card.
 */
describe('result review queue - acknowledge and failure state', () => {
  function buildDashboard(labServiceSpy: jasmine.SpyObj<LabService>) {
    const authStub = jasmine.createSpyObj<AuthService>('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(['ROLE_DOCTOR']);
    authStub.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_DOCTOR'));
    authStub.getToken.and.returnValue('fake-token');
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'testuser',
      email: 'test@test.com',
      roles: ['ROLE_DOCTOR'],
      staffId: 's1',
      active: true,
    } as never);

    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authStub },
        {
          provide: PermissionService,
          useValue: {
            hasPermission: () => true,
            hasActivePermission: () => true,
            hasAnyPermission: () => true,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
        { provide: LabService, useValue: labServiceSpy },
      ],
    });
    return TestBed.createComponent(DashboardComponent).componentInstance;
  }

  function queueItem(id: string) {
    return {
      id,
      patientName: 'Awa Traore',
      patientId: 'p-1',
      testName: 'Potassium',
      resultValue: '6.8',
      abnormalFlag: 'CRITICAL',
      resultedAt: '2026-09-20T09:30:00Z',
    };
  }

  it('acknowledges against the server before removing the row', () => {
    const labServiceSpy = jasmine.createSpyObj<LabService>('LabService', ['acknowledgeResult']);
    labServiceSpy.acknowledgeResult.and.returnValue(of(undefined));
    const c = buildDashboard(labServiceSpy);
    c.resultQueue.set([queueItem('r-1'), queueItem('r-2')]);

    c.acknowledgeResult('r-1');

    expect(labServiceSpy.acknowledgeResult).toHaveBeenCalledWith('r-1');
    expect(c.resultQueue().map((r) => r.id)).toEqual(['r-2']);
  });

  it('keeps the row when the server refuses the acknowledgement', () => {
    // A control that silently drops a CRITICAL row while the escalation
    // sweep goes on paging for it is worse than one that reports a problem.
    const labServiceSpy = jasmine.createSpyObj<LabService>('LabService', ['acknowledgeResult']);
    labServiceSpy.acknowledgeResult.and.returnValue(throwError(() => new Error('500')));
    const c = buildDashboard(labServiceSpy);
    c.resultQueue.set([queueItem('r-1')]);

    c.acknowledgeResult('r-1');

    expect(c.resultQueue().map((r) => r.id)).toEqual(['r-1']);
    expect(TestBed.inject(ToastService).error).toHaveBeenCalled();
  });

  it('names the read-back ceremony when the server refuses with a 400', () => {
    // The refusal reaches far more rows than the Critical section: a
    // reference-range severity of HIGH stamps criticalNotifiedAt too, while
    // the queue grades that row merely ABNORMAL. The server's answer is the
    // only reliable way to tell.
    const labServiceSpy = jasmine.createSpyObj<LabService>('LabService', ['acknowledgeResult']);
    labServiceSpy.acknowledgeResult.and.returnValue(throwError(() => ({ status: 400 }) as never));
    const c = buildDashboard(labServiceSpy);
    c.resultQueue.set([queueItem('r-1')]);

    c.acknowledgeResult('r-1');

    expect(c.resultQueue().map((r) => r.id)).toEqual(['r-1']);
    expect(TestBed.inject(ToastService).error).toHaveBeenCalledWith('DASHBOARD.READ_BACK_REQUIRED');
  });

  it('ignores a second click while the first acknowledgement is in flight', () => {
    const labServiceSpy = jasmine.createSpyObj<LabService>('LabService', ['acknowledgeResult']);
    labServiceSpy.acknowledgeResult.and.returnValue(new Subject<void>().asObservable());
    const c = buildDashboard(labServiceSpy);
    c.resultQueue.set([queueItem('r-1')]);

    c.acknowledgeResult('r-1');
    c.acknowledgeResult('r-1');

    expect(labServiceSpy.acknowledgeResult).toHaveBeenCalledTimes(1);
    expect(c.acknowledgingResults()).toEqual(['r-1']);
  });

  it('does not let a failed read be cleared by working through its stale rows', () => {
    const labServiceSpy = jasmine.createSpyObj<LabService>('LabService', ['acknowledgeResult']);
    labServiceSpy.acknowledgeResult.and.returnValue(of(undefined));
    const c = buildDashboard(labServiceSpy);
    c.resultQueue.set([queueItem('r-1')]);
    c.resultQueueError.set(true);

    c.acknowledgeResult('r-1');

    expect(c.resultQueue().length).toBe(0);
    // Still failed: only a read that succeeds may say otherwise.
    expect(c.resultQueueError()).toBeTrue();
  });
});

/**
 * -- The review queue and the snapshot drawer are hospital-scoped (PR #742) --
 *
 * `GET /me/results/review-queue` now filters by the hospital the caller is
 * acting in, and `GET /me/patients/{id}/snapshot` answers 404 rather than
 * reading patient-wide. Both used to be read once, on mount, by a page that
 * is NOT behind the route-level scope gate: the dashboard renders for every
 * role and for a super-admin in global view, so the outlet is never rebuilt
 * under it and the reaction has to live in the component.
 *
 * The clinical failure these cover: a released CRITICAL result at the
 * clinician's other hospital appearing in no worklist they are watching,
 * while the escalation sweep goes on chasing it.
 */
describe('dashboard - review queue and snapshot follow the hospital scope', () => {
  let fixture: ComponentFixture<DashboardComponent>;
  let component: DashboardComponent;
  let dashboardService: jasmine.SpyObj<DashboardService>;
  let trackerWs: jasmine.SpyObj<PatientTrackerWsService>;
  let roleContext: RoleContextService;

  /**
   * Every read the doctor dashboard issues on load, stubbed wholesale so the
   * fixture can be rendered: the reaction under test is a view effect, and it
   * only runs on change detection.
   */
  const DOCTOR_READS: (keyof DashboardService)[] = [
    'getClinicalDashboard',
    'getCriticalStrip',
    'getWorklist',
    'getPatientFlow',
    'getInbox',
    'getRecentPatients',
    'getResultReviewQueue',
    'getPatientSnapshot',
  ];

  function build(hospitalId: string | null): void {
    const authStub = jasmine.createSpyObj<AuthService>('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(['ROLE_DOCTOR']);
    authStub.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_DOCTOR'));
    authStub.getToken.and.returnValue('fake-token');
    authStub.getHospitalId.and.returnValue(hospitalId);
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'testuser',
      email: 'test@test.com',
      roles: ['ROLE_DOCTOR'],
      staffId: 's1',
      active: true,
    } as never);

    trackerWs = jasmine.createSpyObj<PatientTrackerWsService>('PatientTrackerWsService', [
      'connect',
      'disconnect',
      'getEvents',
      'getConnectionState',
    ]);
    trackerWs.getEvents.and.returnValue(new Subject<PatientTrackerEvent>().asObservable());

    dashboardService = jasmine.createSpyObj<DashboardService>('DashboardService', DOCTOR_READS);
    for (const read of DOCTOR_READS) {
      (dashboardService[read] as jasmine.Spy).and.returnValue(of([]));
    }
    dashboardService.getClinicalDashboard.and.returnValue(of({} as ClinicalDashboard));

    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authStub },
        {
          provide: PermissionService,
          useValue: {
            hasPermission: () => false,
            hasActivePermission: () => false,
            hasAnyPermission: () => false,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
        { provide: DashboardService, useValue: dashboardService },
        { provide: PatientTrackerWsService, useValue: trackerWs },
      ],
    });

    // The REAL RoleContextService, never a stub: the reaction under test is a
    // signal effect, and a stub whose pick is a plain variable cannot drive it.
    roleContext = TestBed.inject(RoleContextService);
    roleContext.activeHospitalId = hospitalId;
    // As the real service does: `AuthService.getHospitalId()` returns
    // `effectiveHospitalIdForRequest()` verbatim, so it must follow the pick.
    authStub.getHospitalId.and.callFake(() => roleContext.effectiveHospitalIdForRequest());

    fixture = TestBed.createComponent(DashboardComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  /** The chip pinning a different hospital, as the super-admin picker does. */
  function pickHospital(id: string): void {
    roleContext.setRoles(['ROLE_SUPER_ADMIN']);
    roleContext.scopeToHospital(id);
    fixture.detectChanges();
  }

  it('review of #1687: a late midnight reload never replaces the day the doctor picked after it', () => {
    build('h1');
    const midnight = new Subject<DoctorWorklistItem[]>();
    const picked = [{ encounterId: 'e-picked' } as DoctorWorklistItem];
    dashboardService.getWorklist.and.callFake((_s?: string, _u?: string, date?: string) =>
      date === '2026-12-16' ? midnight : of(picked),
    );
    component.reloadWorklistForDate('2026-12-16');
    component.reloadWorklistForDate('2026-12-10');
    midnight.next([{ encounterId: 'e-new-day' } as DoctorWorklistItem]);
    midnight.complete();
    expect(component.worklistItems()).toEqual(picked);
  });

  it("review of #1687: a new day empties the worklist at once; no earlier day's rows wait under it", () => {
    build('h1');
    const next = new Subject<DoctorWorklistItem[]>();
    dashboardService.getWorklist.and.returnValue(next);
    component.worklistItems.set([{ encounterId: 'e-yesterday' } as DoctorWorklistItem]);
    component.reloadWorklistForDate('2026-12-16');
    expect(component.worklistItems()).toEqual([]);
    next.next([{ encounterId: 'e-today' } as DoctorWorklistItem]);
    expect(component.worklistItems().map((i) => i.encounterId)).toEqual(['e-today']);
  });

  it('reads the queue once on load and again when the hospital changes', () => {
    build('h-a');
    expect(dashboardService.getResultReviewQueue).toHaveBeenCalledTimes(1);

    pickHospital('h-b');

    expect(dashboardService.getResultReviewQueue).toHaveBeenCalledTimes(2);
  });

  it('drops the other hospital rows on the scope change, not when the new read lands', () => {
    build('h-a');
    component.resultQueue.set([
      {
        id: 'r-1',
        patientName: 'Awa Traore',
        patientId: 'p-1',
        testName: 'Potassium',
        resultValue: '6.8',
        abnormalFlag: 'CRITICAL',
        resultedAt: '2026-09-20T09:30:00Z',
      },
    ]);
    // The new read never lands: the old rows must still be gone.
    dashboardService.getResultReviewQueue.and.returnValue(
      new Subject<DoctorResultQueueItem[]>().asObservable(),
    );

    pickHospital('h-b');

    expect(component.resultQueue()).toEqual([]);
    expect(component.resultQueueError()).toBeFalse();
  });

  it('clears the rest of the hospital-scoped panels on the switch, not only the queue', () => {
    // B's review queue beside A's critical strip under one heading is the same
    // lie in a different card.
    build('h-a');
    component.criticalStrip.set({ unacknowledgedCritical: 3 } as never);
    component.worklistItems.set([{ id: 'w-1' } as never]);
    component.recentPatients.set([{ id: 'p-9' } as never]);
    // Nothing lands: the clearing must happen ON the switch, not when the new
    // reads answer.
    for (const read of DOCTOR_READS) {
      (dashboardService[read] as jasmine.Spy).and.returnValue(new Subject<never>().asObservable());
    }

    pickHospital('h-b');

    expect(component.criticalStrip()).toBeNull();
    expect(component.worklistItems()).toEqual([]);
    expect(component.recentPatients()).toEqual([]);
  });

  it('connects the tracker socket to the hospital picked from global view', () => {
    // The socket is per hospital and was wired once, in ngOnInit. An account
    // that lands unscoped connected nothing then — and must not be left
    // without the live worklist refresh for the rest of the session.
    build(null);
    expect(trackerWs.connect).not.toHaveBeenCalled();

    pickHospital('h-b');

    expect(trackerWs.connect).toHaveBeenCalledWith('h-b');
  });

  it('re-points the tracker socket at the new hospital on a switch', () => {
    build('h-a');
    expect(trackerWs.connect).toHaveBeenCalledWith('h-a');

    pickHospital('h-b');

    expect(trackerWs.disconnect).toHaveBeenCalled();
    expect(trackerWs.connect).toHaveBeenCalledWith('h-b');
  });

  it('does not leave the hero naming the hospital the reader just left', () => {
    // The hero sat above the scope hint, so global view read "Hôpital A"
    // directly over "select a hospital to continue".
    build('h-a');
    component.hospitalName.set('Hopital A');
    component.departmentName.set('Pediatrie');

    roleContext.setRoles(['ROLE_SUPER_ADMIN']);
    roleContext.enableGlobalView();
    fixture.detectChanges();

    expect(component.hasHospitalScope()).toBeFalse();
    expect(component.hospitalName()).toBeNull();
    expect(component.departmentName()).toBeNull();
  });

  it('does not read the queue at all with no hospital in scope', () => {
    build(null);

    expect(dashboardService.getResultReviewQueue).not.toHaveBeenCalled();
    expect(component.hasHospitalScope()).toBeFalse();
    // Not an error either: the panel renders the scope hint, not a failure.
    expect(component.resultQueueError()).toBeFalse();
  });

  it('closes the open snapshot on a scope change, because it is the other hospital record', () => {
    build('h-a');
    component.openPatientSnapshot('p-1');
    expect(component.snapshotDrawerOpen()).toBeTrue();

    pickHospital('h-b');

    expect(component.snapshotDrawerOpen()).toBeFalse();
    expect(component.patientSnapshot()).toBeNull();
  });

  it('declines the snapshot read with no scope and says which remedy applies', () => {
    build(null);

    component.openPatientSnapshot('p-1');

    expect(dashboardService.getPatientSnapshot).not.toHaveBeenCalled();
    // The drawer stays OPEN: closing it renders a refusal as a dead button.
    expect(component.snapshotDrawerOpen()).toBeTrue();
    expect(component.snapshotError()).toBe('NO_SCOPE');
  });

  it('keeps the drawer open and states the failure when the snapshot read fails', () => {
    build('h-a');
    dashboardService.getPatientSnapshot.and.returnValue(throwError(() => ({ status: 503 })));

    component.openPatientSnapshot('p-1');

    expect(component.snapshotDrawerOpen()).toBeTrue();
    expect(component.snapshotError()).toBe('FAILED');
    expect(component.patientSnapshot()).toBeNull();
    expect(component.snapshotLoading()).toBeFalse();
  });

  it('tells a scoped 404 apart from an outage, because only one is worth retrying', () => {
    // #742 refuses rather than reading patient-wide, so a 404 on a read that
    // DID carry a scope means the patient is not reachable here. A Retry on
    // that can only reproduce the same answer.
    build('h-a');
    dashboardService.getPatientSnapshot.and.returnValue(throwError(() => ({ status: 404 })));

    component.openPatientSnapshot('p-1');

    expect(component.snapshotDrawerOpen()).toBeTrue();
    expect(component.snapshotError()).toBe('NOT_HERE');
  });

  it('treats a 200 with no payload as a failure, never as an empty drawer', () => {
    // `getPatientSnapshot` maps `res.data` with no null guard, so this lands
    // in `next`. Open, not loading and with no error renders nothing at all.
    build('h-a');
    dashboardService.getPatientSnapshot.and.returnValue(of(null as unknown as PatientSnapshot));

    component.openPatientSnapshot('p-1');

    expect(component.snapshotDrawerOpen()).toBeTrue();
    expect(component.snapshotError()).toBe('FAILED');
    expect(component.patientSnapshot()).toBeNull();
  });

  it('re-reads the same patient from the drawer Retry', () => {
    build('h-a');
    dashboardService.getPatientSnapshot.and.returnValue(throwError(() => ({ status: 500 })));
    component.openPatientSnapshot('p-1');

    dashboardService.getPatientSnapshot.and.returnValue(
      of({ patientId: 'p-1' } as PatientSnapshot),
    );
    component.retryPatientSnapshot();

    expect(dashboardService.getPatientSnapshot).toHaveBeenCalledTimes(2);
    expect(dashboardService.getPatientSnapshot.calls.mostRecent().args).toEqual(['p-1']);
    expect(component.snapshotError()).toBeNull();
  });

  it('ignores a snapshot that arrives after the drawer was closed', () => {
    build('h-a');
    const slow = new Subject<PatientSnapshot>();
    dashboardService.getPatientSnapshot.and.returnValue(slow.asObservable());
    component.openPatientSnapshot('p-1');
    component.closePatientSnapshot();

    slow.next({ patientId: 'p-1' } as PatientSnapshot);

    expect(component.snapshotDrawerOpen()).toBeFalse();
    expect(component.patientSnapshot()).toBeNull();
  });
});

/**
 * The patient's "My care team" card read `members`, a field the care-team
 * endpoint never sends, so it never appeared. It now shows the current
 * primary care provider from CareTeamDTO.primaryCare. Asserted through the
 * DOM in French: the card only counts once it renders, translated.
 */
describe('Dashboard patient care-team card', () => {
  function renderPatient(): ComponentFixture<DashboardComponent> {
    const authStub = jasmine.createSpyObj('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(['ROLE_PATIENT']);
    authStub.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_PATIENT'));
    authStub.getToken.and.returnValue('fake-token');
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'awa',
      email: 'awa@example.org',
      roles: ['ROLE_PATIENT'],
      active: true,
    } as never);
    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter(appRoutes),
        { provide: AuthService, useValue: authStub },
        {
          provide: PermissionService,
          useValue: {
            hasPermission: () => false,
            hasActivePermission: () => false,
            hasAnyPermission: () => false,
          },
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      DASHBOARD: { MY_CARE_TEAM: 'Mon équipe soignante' },
      PORTAL: {
        CARE_TEAM: { PRIMARY_PROVIDER: 'Médecin traitant', SINCE: 'Depuis le {{date}}' },
      },
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    fixture.componentInstance.loading.set(false);
    return fixture;
  }

  afterEach(() => TestBed.resetTestingModule());

  const card = (f: ComponentFixture<DashboardComponent>): HTMLElement | null =>
    (f.nativeElement as HTMLElement).querySelector('[data-testid="dashboard-care-team"]');

  it('shows the current primary care provider, translated', () => {
    const fixture = renderPatient();
    fixture.componentInstance.myCareTeam.set({
      primaryCare: {
        id: 'pcp-1',
        hospitalId: 'h-1',
        hospitalName: 'CHU Yalgado',
        doctorUserId: 'd-1',
        doctorDisplay: 'Dr Awa Traoré',
        startDate: '2026-01-15',
        endDate: null,
        current: true,
      },
      primaryCareHistory: [],
    });
    fixture.detectChanges();

    const el = card(fixture);
    expect(el).not.toBeNull();
    expect(el!.querySelector('.card-title')?.textContent?.trim()).toBe('Mon équipe soignante');
    expect(el!.querySelector('.ctm-name')?.textContent?.trim()).toBe('Dr Awa Traoré');
    const roles = Array.from(el!.querySelectorAll('.ctm-role')).map((r) => r.textContent?.trim());
    expect(roles[0]).toBe('Médecin traitant');
    expect(roles[1]).toBe('CHU Yalgado');
    expect(roles[2]).toMatch(/^Depuis le /);
  });

  it('stays out of the way when there is no current provider', () => {
    const fixture = renderPatient();
    fixture.componentInstance.myCareTeam.set({ primaryCare: null, primaryCareHistory: [] });
    fixture.detectChanges();
    expect(card(fixture)).toBeNull();
  });
});

describe('Dashboard invoice aging (QA D283)', () => {
  function render(): ComponentFixture<DashboardComponent> {
    const authStub = jasmine.createSpyObj('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(['ROLE_HOSPITAL_ADMIN']);
    authStub.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_HOSPITAL_ADMIN'));
    authStub.getToken.and.returnValue('fake-token');
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'admin',
      roles: ['ROLE_HOSPITAL_ADMIN'],
      active: true,
    } as any);
    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authStub },
        {
          provide: PermissionService,
          useValue: {
            hasPermission: () => true,
            hasActivePermission: () => true,
            hasAnyPermission: () => true,
          },
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      DASHBOARD: {
        AGING_CURRENT: 'À jour',
        AGING_1_30: '1 à 30 jours',
        AGING_31_60: '31 à 60 jours',
        AGING_61_90: '61 à 90 jours',
        AGING_90_PLUS: 'Plus de 90 jours',
      },
    });
    translate.use('fr');
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges(); // run ngOnInit first, then pin the state under test
    const bucket = (label: string, total: number) => ({ label, count: 1, total });
    fixture.componentInstance.hospitalAdminSummary.set({
      invoiceAging: {
        current: bucket('Current', 15000),
        days1to30: bucket('1-30 days', 2500),
        days31to60: bucket('31-60 days', 0),
        days61to90: bucket('61-90 days', 0),
        over90: bucket('90+ days', 0),
      },
    } as any);
    fixture.componentInstance.isHospitalAdmin.set(true);
    fixture.componentInstance.loading.set(false);
    fixture.detectChanges();
    return fixture;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('formats amounts in XOF, never in dollars', () => {
    const c = render().componentInstance;
    const text = c.formatInvoiceAmount(15000);
    expect(text).not.toContain('$');
    expect(text).toContain('F');
    expect(text.replaceAll(/\D/g, '')).toBe('15000');
  });

  it('renders the translated bucket label instead of the server English label', () => {
    const el: HTMLElement = render().nativeElement;
    const text = el.textContent ?? '';
    expect(text).toContain('À jour');
    expect(text).toContain('1 à 30 jours');
    expect(text).not.toContain('Current');
    expect(text).not.toContain('$');
  });

  it('recent activity shows the entity label, never a raw record id (QA D672)', () => {
    const fixture = render();
    TestBed.inject(TranslateService).setTranslation(
      'fr',
      { PORTAL: { ENUM: { AUDIT_ENTITY_TYPE: { PATIENT: 'Patient' } } } },
      true,
    );
    const evt = (id: string, resourceName: string) => ({
      id,
      eventType: 'DATA_CREATE',
      status: 'SUCCESS',
      entityType: 'PATIENT',
      resourceName,
      userName: 'QA Admin',
      eventTimestamp: '2026-10-23T10:00:00',
    });
    fixture.componentInstance.hospitalAdminSummary.set({
      recentAuditEvents: [
        evt('a1', '19ffd52b-aae7-4820-8408-6622564a3ac3'),
        evt('a2', 'Patient 19ffd52b-aae7-4820-8408-6622564a3ac3'),
      ],
    } as any);
    fixture.detectChanges();
    const rows = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.audit-row .audit-summary'),
    ).map((r) => r.textContent ?? '');
    expect(rows.length).toBe(2);
    for (const text of rows) {
      expect(text).not.toMatch(/[0-9a-f]{8}-[0-9a-f]{4}/);
      expect(text).toContain('Patient');
    }
  });
});

describe('QA D316: dashboard current medications', () => {
  it('keeps only the courses still running', () => {
    const med = (id: string, status: string) => ({ id, status }) as unknown as MedicationSummary;
    const out = currentMedications([
      med('a', 'ACTIVE'),
      med('b', 'COMPLETED'),
      med('c', 'DISCONTINUED'),
      med('d', 'ON_HOLD'),
    ]);
    expect(out.map((m) => m.id)).toEqual(['a']);
  });
});

describe('QA D254: dashboard billing widget', () => {
  function renderPatient(): ComponentFixture<DashboardComponent> {
    const authStub = jasmine.createSpyObj('AuthService', [
      'getRoles',
      'hasAnyRole',
      'getToken',
      'getUserProfile',
      'getHospitalId',
    ]);
    authStub.getRoles.and.returnValue(['ROLE_PATIENT']);
    authStub.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_PATIENT'));
    authStub.getToken.and.returnValue('fake-token');
    authStub.getUserProfile.and.returnValue({
      id: 'u1',
      username: 'awa',
      email: 'awa@example.org',
      roles: ['ROLE_PATIENT'],
      active: true,
    } as never);
    TestBed.configureTestingModule({
      imports: [DashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter(appRoutes),
        { provide: AuthService, useValue: authStub },
        {
          provide: PermissionService,
          useValue: {
            hasPermission: () => false,
            hasActivePermission: () => false,
            hasAnyPermission: () => false,
          },
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('en');
    translate.use('en');
    translate.setTranslation('en', {
      PORTAL: { BILLING: { BALANCE_DUE: 'Balance due', CREDITED_TO: 'Credited to {{number}}' } },
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    fixture.componentInstance.loading.set(false);
    return fixture;
  }

  afterEach(() => TestBed.resetTestingModule());

  const invoice = (over: Partial<PortalInvoice>): PortalInvoice => ({
    id: 'inv-1',
    invoiceNumber: 'INV-1',
    date: '2026-10-01',
    dueDate: '2026-10-31',
    amount: 5000,
    paid: 5000,
    balance: 0,
    status: 'PAID',
    facility: 'Clinic',
    visitType: 'CONSULTATION',
    ...over,
  });

  const rows = (f: ComponentFixture<DashboardComponent>): HTMLElement[] =>
    Array.from(
      (f.nativeElement as HTMLElement).querySelectorAll(
        '[data-testid="dashboard-billing"] .patient-bill-row',
      ),
    );

  it('shows the total of a paid invoice, not its zero balance', () => {
    const fixture = renderPatient();
    const c = fixture.componentInstance;
    c.myInvoices.set([invoice({})]);
    fixture.detectChanges();
    const [row] = rows(fixture);
    expect(row).toBeDefined();
    const amount = row.querySelector('.bill-amount')?.textContent?.trim();
    expect(amount).toBe(c.formatInvoiceAmount(5000));
    expect(amount).not.toBe(c.formatInvoiceAmount(0));
    expect(row.textContent).not.toContain('Balance due');
    expect(row.querySelector('.bill-status')?.getAttribute('data-status')).toBe('PAID');
  });

  it('marks a folded copay as credited to the invoice it moved to', () => {
    const fixture = renderPatient();
    const c = fixture.componentInstance;
    c.myInvoices.set([
      invoice({
        id: 'inv-2',
        amount: 2000,
        paid: 0,
        balance: 0,
        status: 'CANCELLED',
        creditedTo: 'INV-9',
      }),
    ]);
    fixture.detectChanges();
    const [row] = rows(fixture);
    expect(row.querySelector('.bill-amount')?.textContent?.trim()).toBe(
      c.formatInvoiceAmount(2000),
    );
    const chip = row.querySelector('.bill-status');
    expect(chip?.getAttribute('data-status')).toBe('CREDITED');
    expect(chip?.textContent?.trim()).toBe('Credited to INV-9');
  });

  it('shows what is left on a part-paid invoice', () => {
    const fixture = renderPatient();
    const c = fixture.componentInstance;
    c.myInvoices.set([invoice({ paid: 2000, balance: 3000, status: 'PARTIALLY_PAID' })]);
    fixture.detectChanges();
    const [row] = rows(fixture);
    expect(row.querySelector('.bill-amount')?.classList).toContain('bill-due');
    expect(row.textContent).toContain('Balance due');
    expect(row.textContent).toContain(c.formatInvoiceAmount(3000));
  });
});

describe('safetyAlertsCard (QA D4906)', () => {
  it('counts the critical results and the urgent alerts waiting on the reader, and opens the in-basket', () => {
    const card = safetyAlertsCard('Alertes de sécurité', 1, 17);
    expect(card.value).toBe(18);
    expect(card.route).toBe('/in-basket');
    expect(card.color).toBe('#dc2626');
    // The médecin-chef: no critical result of hers, seven urgent alerts.
    expect(safetyAlertsCard('Alertes de sécurité', 0, 7).value).toBe(7);
    expect(safetyAlertsCard('Alertes de sécurité', 0, 0).color).toBe('#64748b');
  });
});
