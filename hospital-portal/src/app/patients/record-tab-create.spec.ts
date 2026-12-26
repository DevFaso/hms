import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { of } from 'rxjs';

import { PatientDetailComponent } from './patient-detail';
import { PatientRecordTab, RECORD_TAB_CREATE } from './record-tab-create';
import { PatientService } from '../services/patient.service';
import { VitalSignService } from '../services/vital-sign.service';
import { EncounterService } from '../services/encounter.service';
import { AppointmentService } from '../services/appointment.service';
import { ToastService } from '../core/toast.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { BpaService } from '../services/bpa.service';
import { CdsAcknowledgementService } from '../services/cds-acknowledgement.service';
import { StoryboardService } from '../services/storyboard.service';
import { BreakGlassService } from '../services/break-glass.service';
import { AuthService } from '../auth/auth.service';
import { FluidBalanceService } from '../services/fluid-balance.service';
import { MicroService } from '../services/micro.service';
import { AdvanceDirectiveService } from '../services/advance-directive.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA D6008 guard: every record tab that lists entries a care role writes offers
 * that role its create action in the tab (RECORD_TAB_CREATE). The vitals and
 * care-notes tabs said « none recorded » with no way to record one.
 */
describe('Patient record tabs: the create action for each role that may create (QA D6008)', () => {
  let activeRoles: string[] = [];

  beforeEach(async () => {
    activeRoles = [];
    const patientSpy = jasmine.createSpyObj('PatientService', [
      'getById',
      'addressHistory',
      'downloadRecordPdf',
      'getPortalActivationState',
    ]);
    patientSpy.getById.and.returnValue(
      of({ id: 'p1', firstName: 'A', lastName: 'B', dateOfBirth: '1990-01-01', gender: 'MALE' }),
    );
    patientSpy.getPortalActivationState.and.returnValue(of({ invitation: 'NONE' }));
    const vitalSpy = jasmine.createSpyObj('VitalSignService', ['getRecent', 'getGrowthChart']);
    vitalSpy.getRecent.and.returnValue(of({ items: [], withheld: false }));
    const encounterSpy = jasmine.createSpyObj('EncounterService', ['list', 'listForPatient']);
    encounterSpy.listForPatient.and.returnValue(of({ items: [], withheld: false }));
    const appointmentSpy = jasmine.createSpyObj('AppointmentService', ['list']);
    appointmentSpy.list.and.returnValue(of([]));
    const permissionSpy = jasmine.createSpyObj('PermissionService', [
      'hasPermission',
      'hasAnyPermission',
    ]);
    permissionSpy.hasPermission.and.returnValue(true);
    permissionSpy.hasAnyPermission.and.returnValue(true);
    const roleContext = jasmine.createSpyObj(
      'RoleContextService',
      ['isSuperAdmin', 'hasAnyActiveRole', 'effectiveHospitalIdForRequest'],
      { activeHospitalId: 'h1', activeRole: null, activeRoles: [] as string[] },
    );
    roleContext.isSuperAdmin.and.returnValue(false);
    roleContext.effectiveHospitalIdForRequest.and.returnValue('h1');
    roleContext.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.some((r) => activeRoles.includes(r)),
    );
    const bpaSpy = jasmine.createSpyObj('BpaService', ['evaluate']);
    bpaSpy.evaluate.and.returnValue(of([]));
    const cdsAckSpy = jasmine.createSpyObj('CdsAcknowledgementService', ['record', 'active']);
    cdsAckSpy.active.and.returnValue(of([]));
    const storyboardSpy = jasmine.createSpyObj('StoryboardService', ['getStoryboard']);
    storyboardSpy.getStoryboard.and.returnValue(
      of({
        patient: { id: 'p1' },
        allergies: [],
        problems: [],
        activeEncounter: null,
        codeStatus: null,
        hasHighSeverityAllergy: false,
        hasChronicProblem: false,
      }),
    );
    const breakGlassSpy = jasmine.createSpyObj('BreakGlassService', [
      'declare',
      'revoke',
      'findMyLiveSession',
      'listLiveForPatient',
      'listForHospital',
    ]);
    breakGlassSpy.findMyLiveSession.and.returnValue(of(null));
    const authSpy = jasmine.createSpyObj('AuthService', ['getRoles']);
    authSpy.getRoles.and.returnValue([]);
    const fluidSpy = jasmine.createSpyObj('FluidBalanceService', ['record', 'getSummary']);
    fluidSpy.getSummary.and.returnValue(
      of({
        patientId: 'p1',
        windowFrom: '2026-08-21T08:00:00',
        windowTo: '2026-08-22T08:00:00',
        totalIntakeMl: 0,
        totalOutputMl: 0,
        balanceMl: 0,
        entries: [],
      }),
    );
    const microSpy = jasmine.createSpyObj('MicroService', ['listForPatient']);
    microSpy.listForPatient.and.returnValue(of([]));
    const directiveSpy = jasmine.createSpyObj('AdvanceDirectiveService', [
      'listForPatient',
      'create',
      'update',
      'revoke',
    ]);
    directiveSpy.listForPatient.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [PatientDetailComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { paramMap: { get: () => 'p1' }, queryParamMap: { get: () => null } },
          },
        },
        { provide: PatientService, useValue: patientSpy },
        { provide: VitalSignService, useValue: vitalSpy },
        { provide: EncounterService, useValue: encounterSpy },
        { provide: AppointmentService, useValue: appointmentSpy },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warn']),
        },
        { provide: PermissionService, useValue: permissionSpy },
        { provide: RoleContextService, useValue: roleContext },
        // The hospital's write capabilities are open; these specs test the per-role rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: BpaService, useValue: bpaSpy },
        { provide: CdsAcknowledgementService, useValue: cdsAckSpy },
        { provide: StoryboardService, useValue: storyboardSpy },
        { provide: BreakGlassService, useValue: breakGlassSpy },
        { provide: AuthService, useValue: authSpy },
        { provide: FluidBalanceService, useValue: fluidSpy },
        { provide: MicroService, useValue: microSpy },
        { provide: AdvanceDirectiveService, useValue: directiveSpy },
      ],
    }).compileComponents();
  });

  function renderTab(tab: PatientRecordTab, role: string): HTMLElement {
    activeRoles = [role];
    const fixture = TestBed.createComponent(PatientDetailComponent);
    fixture.detectChanges();
    fixture.componentInstance.setTab(tab);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  const declared = Object.entries(RECORD_TAB_CREATE).filter(([, create]) => !!create) as [
    PatientRecordTab,
    NonNullable<(typeof RECORD_TAB_CREATE)[PatientRecordTab]>,
  ][];

  it('declares at least the vitals and the care-notes tabs', () => {
    expect(declared.map(([tab]) => tab)).toEqual(
      jasmine.arrayContaining(['vitals', 'nursing-notes']),
    );
  });

  for (const [tab, create] of declared) {
    for (const role of create.roles) {
      it(`the ${tab} tab offers ${role} its create action (${create.testId})`, () => {
        const host = renderTab(tab, role);
        const action = host.querySelector<HTMLElement>(`[data-testid="${create.testId}"]`);
        expect(action).withContext(`${tab} for ${role}`).not.toBeNull();
        // Keyboard reachable: a link with an href or a button, never a bare element.
        const reachable =
          action instanceof HTMLButtonElement ||
          (action instanceof HTMLAnchorElement && action.hasAttribute('href'));
        expect(reachable).withContext(`${create.testId} is a button or a link`).toBeTrue();
        // An accessible name: its visible label.
        expect((action?.textContent ?? '').trim().length).toBeGreaterThan(0);
      });
    }
  }

  it('the vitals and care-notes actions are not offered to a role the server refuses', () => {
    // A super-admin alone reads both tabs; the server refuses its write (holdsOwnRole).
    for (const [tab, testId, content] of [
      ['vitals', 'record-vitals', '.empty-state, .loading-state, .vitals-grid'],
      ['nursing-notes', 'record-care-note', 'app-nursing-notes-panel'],
    ] as const) {
      const host = renderTab(tab, 'ROLE_SUPER_ADMIN');
      // The tab itself is shown (read), only its create action is not.
      expect(host.querySelector(content)).withContext(`${tab} content`).not.toBeNull();
      expect(host.querySelector(`[data-testid="${testId}"]`))
        .withContext(tab)
        .toBeNull();
    }
  });

  it('the vitals link opens the nurse station form for this patient and comes back to the tab', () => {
    const host = renderTab('vitals', 'ROLE_NURSE');
    const href = host.querySelector('[data-testid="record-vitals"]')?.getAttribute('href') ?? '';
    const url = new URL(href, 'http://x');
    expect(url.pathname).toBe('/nurse-station');
    expect(url.searchParams.get('record')).toBe('vitals');
    expect(url.searchParams.get('patientId')).toBe('p1');
    expect(url.searchParams.get('returnTo')).toBe('/patients/p1?tab=vitals');
    // Only ids travel: no name in the link.
    expect(href).not.toContain('A%20B');
  });
});
