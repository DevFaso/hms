import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { provideRouter } from '@angular/router';

import { PanelComponent } from './panel';
import {
  PanelAssignment,
  PanelOverviewRow,
  PanelPage,
  PanelService,
} from '../services/panel.service';
import { StaffResponse, StaffService } from '../services/staff.service';
import { PatientService } from '../services/patient.service';
import { HospitalService } from '../services/hospital.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function assignment(overrides: Partial<PanelAssignment> = {}): PanelAssignment {
  return {
    id: 'a1',
    patientId: 'p1',
    patientName: 'Awa Traore',
    providerStaffId: 's1',
    providerName: 'Dr. Diallo',
    panelRole: 'PRIMARY_PROVIDER',
    status: 'ACTIVE',
    assignedOn: '2026-08-01',
    ...overrides,
  };
}

function page(rows: PanelAssignment[]): PanelPage {
  return { content: rows, totalElements: rows.length, totalPages: 1, number: 0, size: 200 };
}

/**
 * Panel management (Tier 2 item 37). The two states worth pinning: a caller
 * with no staff profile gets a hint (their 400 is an expected state, not an
 * outage), and an overview failure renders "unavailable", never an empty
 * hospital.
 */
describe('PanelComponent', () => {
  let fixture: ComponentFixture<PanelComponent>;
  let component: PanelComponent;
  let panelService: jasmine.SpyObj<PanelService>;
  let toast: jasmine.SpyObj<ToastService>;
  /** The caller's active roles; the role context answers from them. */
  let heldRoles: string[];
  /** The single role picked at login, for the exact-role checks (none by default). */
  let pickedRoles: string[];
  let staffList: StaffResponse[];
  let scopedHospitalId: string | null;

  beforeEach(async () => {
    heldRoles = ['ROLE_SUPER_ADMIN'];
    pickedRoles = [];
    staffList = [];
    scopedHospitalId = 'h1';
    panelService = jasmine.createSpyObj<PanelService>('PanelService', [
      'myPanel',
      'providerPanel',
      'overview',
      'assign',
      'end',
      'patientAssignments',
    ]);
    panelService.myPanel.and.returnValue(of(page([assignment()])));
    panelService.overview.and.returnValue(of([]));
    panelService.assign.and.returnValue(of(assignment()));
    panelService.end.and.returnValue(of(assignment({ status: 'ENDED' })));

    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);

    const hospitalSpy = jasmine.createSpyObj('HospitalService', [
      'list',
      'getMyHospitalAsResponse',
    ]);
    hospitalSpy.list.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [PanelComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: PanelService, useValue: panelService },
        { provide: StaffService, useValue: { list: () => of(staffList) } },
        {
          provide: PatientService,
          useValue: { search: () => of([]), lookup: () => of([]), list: () => of([]) },
        },
        { provide: HospitalService, useValue: hospitalSpy },
        {
          provide: RoleContextService,
          useValue: {
            effectiveHospitalIdForRequest: () => scopedHospitalId,
            hasHospitalScope: () => scopedHospitalId != null,
            activeHospitalId: 'h1',
            isSuperAdmin: () => false,
            globalView: () => scopedHospitalId === null,
            selectedHospitalId: () => scopedHospitalId,
            permittedHospitalIds: ['h1'],
            hasAnyActiveRole: (roles: string[]) => roles.some((r) => heldRoles.includes(r)),
            hasAnyActiveRoleExactly: (roles: string[]) =>
              roles.some((r) => pickedRoles.includes(r)),
          },
        },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(PanelComponent);
    component = fixture.componentInstance;
  });

  it('r101 follow-up: Refresh and Retry never re-read the panel while the assign form shows a day the field refuses; a save re-reads', () => {
    fixture.detectChanges();
    component.openAssign();
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      'input[name="panelAssignedOn"]',
    )!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    const before = panelService.myPanel.calls.count();
    component.refresh();
    component.loadMyPanel();
    expect(panelService.myPanel.calls.count()).toBe(before);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    component.reloadMyPanelAfterChange();
    expect(panelService.myPanel.calls.count()).toBe(before + 1);
    type(input, '01/02/2026');
    component.loadMyPanel();
    expect(panelService.myPanel.calls.count()).toBe(before + 2);
  });

  it('a super-admin without a local staff profile sees management rather than a personal panel', () => {
    panelService.myPanel.and.returnValue(throwError(() => new HttpErrorResponse({ status: 400 })));
    panelService.overview.and.returnValue(
      of([{ providerStaffId: 's1', providerName: 'Team', panelRole: 'CHW', activeCount: 3 }]),
    );
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('#my-panel-heading')).toBeNull();
    expect(fixture.nativeElement.querySelector('#panel-overview-heading')).not.toBeNull();
    expect(component.activeAssignments()).toBe(3);
    expect(fixture.nativeElement.textContent).not.toContain('PANEL.NO_STAFF_PROFILE');
  });

  it('r96: without the patient-record capability the panels are read; no assignment, no ending', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="open-assign"]')).toBeNull();
    expect(component.canEmpanel()).toBeFalse();
    component.openAssign();
    expect(component.showAssign()).toBeFalse();
    component.openEnd(assignment());
    expect(component.ending()).toBeNull();
    component.submitAssign();
    component.submitEnd();
    expect(panelService.assign).not.toHaveBeenCalled();
    expect(panelService.end).not.toHaveBeenCalled();
  });

  it('offers one assignment action when the overview is empty', () => {
    fixture.detectChanges();
    const buttons = Array.from(
      fixture.nativeElement.querySelectorAll('button'),
    ) as HTMLButtonElement[];
    expect(buttons.filter((button) => button.textContent?.includes('PANEL.ASSIGN')).length).toBe(1);
    expect(fixture.nativeElement.querySelector('[data-testid="open-assign"]')).not.toBeNull();
  });

  it('a super-admin acting as such never asks for « my panel », which could only be refused (QA D2127)', () => {
    pickedRoles = ['ROLE_SUPER_ADMIN'];
    fixture.detectChanges();
    expect(panelService.myPanel).not.toHaveBeenCalled();
    expect(panelService.overview).toHaveBeenCalled();
    expect(component.noStaffProfile()).toBeTrue();
    expect(fixture.nativeElement.querySelector('#my-panel-heading')).toBeNull();
    expect(fixture.nativeElement.querySelector('#panel-overview-heading')).not.toBeNull();
  });

  it('provider role and name narrow the overview without changing its management totals', () => {
    component.overviewRows.set([
      { providerStaffId: 's1', providerName: 'Awa', panelRole: 'CHW', activeCount: 3 },
      { providerStaffId: 's2', providerName: 'Awa', panelRole: 'PRIMARY_PROVIDER', activeCount: 5 },
    ]);
    component.providerSearch.set('awa');
    component.providerRoleFilter.set('CHW');
    expect(component.visibleOverviewRows().map((row) => row.providerStaffId)).toEqual(['s1']);
    expect(component.activeAssignments()).toBe(8);
  });

  it('the provider search ignores accents and letter case (person-search guard)', () => {
    component.overviewRows.set([
      { providerStaffId: 's1', providerName: 'Testa Exemplé', panelRole: 'CHW', activeCount: 3 },
      { providerStaffId: 's2', providerName: 'Autre Fictif', panelRole: 'CHW', activeCount: 5 },
    ]);
    component.providerSearch.set('EXEMPLE');
    expect(component.visibleOverviewRows().map((row) => row.providerStaffId)).toEqual(['s1']);
    component.providerSearch.set('testa exemplé');
    expect(component.visibleOverviewRows().map((row) => row.providerStaffId)).toEqual(['s1']);
  });

  it('an administrator who also has a clinical panel retains its separate personal total', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      PANEL: {
        COUNT: '{{count}} patients',
        SHOWING_FIRST: '{{shown}} of {{total}} personal patients',
      },
    });
    translate.use('en');
    panelService.myPanel.and.returnValue(of(page([assignment()])));
    panelService.overview.and.returnValue(
      of([{ providerStaffId: 's1', panelRole: 'CHW', activeCount: 9 }]),
    );
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('#my-panel-heading')).not.toBeNull();
    expect(component.myPanelTotal()).toBe(1);
    expect(component.activeAssignments()).toBe(9);
    expect(fixture.nativeElement.querySelector('.count-line').textContent).toContain('1 patients');
    component.myPanelTotal.set(25);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('1 of 25 personal patients');
  });

  it('loads my panel (and, for admins, the overview) on init', () => {
    fixture.detectChanges();
    expect(panelService.myPanel).toHaveBeenCalledWith(0, 200);
    expect(panelService.overview).toHaveBeenCalled();
    expect(component.myPanelRows().length).toBe(1);
  });

  it('a 400 on my-panel renders the no-staff-profile hint, not an error toast', () => {
    panelService.myPanel.and.returnValue(throwError(() => new HttpErrorResponse({ status: 400 })));
    fixture.detectChanges();
    expect(component.noStaffProfile()).toBeTrue();
    expect(toast.error).not.toHaveBeenCalled();
  });

  it('an overview outage renders unavailable — never an empty hospital', () => {
    const overview = new Subject<never[]>();
    panelService.overview.and.returnValue(overview);
    fixture.detectChanges();
    expect(component.overviewLoading()).toBeTrue();
    overview.error(new HttpErrorResponse({ status: 500 }));
    fixture.detectChanges();
    expect(component.overviewLoading()).toBeFalse();
    expect(component.overviewFailed()).toBeTrue();
    expect(component.overviewRows().length).toBe(0);
    expect(fixture.nativeElement.textContent).toContain('PANEL.OVERVIEW_UNAVAILABLE');
    expect(fixture.nativeElement.textContent).not.toContain('PANEL.OVERVIEW_EMPTY');
  });

  it('replaces an overview outage with loading during an action-triggered retry', () => {
    const retry = new Subject<PanelOverviewRow[]>();
    panelService.overview.and.returnValues(
      throwError(() => new HttpErrorResponse({ status: 503 })),
      retry,
    );
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.textContent).toContain('PANEL.OVERVIEW_UNAVAILABLE');

    component.openAssign();
    component.onPatientSelected({ id: 'cdx-patient' } as never);
    component.formStaffId.set('s1');
    component.submitAssign();
    fixture.detectChanges();
    expect(root.textContent).toContain('COMMON.LOADING');
    expect(root.textContent).not.toContain('PANEL.OVERVIEW_UNAVAILABLE');
    expect(root.textContent).not.toContain('PANEL.OVERVIEW_EMPTY');

    retry.next([
      { providerStaffId: 's1', providerName: 'Cdx Recovery', panelRole: 'CHW', activeCount: 3 },
    ]);
    retry.complete();
    fixture.detectChanges();
    expect(root.textContent).toContain('Cdx Recovery');
    expect(root.textContent).not.toContain('COMMON.LOADING');
    expect(component.overviewLoading()).toBeFalse();
    expect(component.overviewFailed()).toBeFalse();
  });

  it('keeps both outage messages visually distinct from ordinary hints', () => {
    panelService.myPanel.and.returnValue(throwError(() => new HttpErrorResponse({ status: 503 })));
    panelService.overview.and.returnValue(throwError(() => new HttpErrorResponse({ status: 503 })));
    fixture.detectChanges();
    const errors = (fixture.nativeElement as HTMLElement).querySelectorAll('.hint.error-hint');
    expect(errors.length).toBe(2);
    for (const message of Array.from(errors)) {
      expect(getComputedStyle(message).color).toBe('rgb(180, 83, 9)');
    }
  });

  it('carries no scope chip or hint of its own: the route gate owns them', () => {
    // The route is flagged requiresHospitalScope: the shell shows the one
    // chip and builds this page only with a hospital pinned.
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('app-hospital-scope-chip')).toBeNull();
    expect(el.querySelector('app-hospital-scope-hint')).toBeNull();
  });

  it('the overview drilldown passes the row role so the cohort matches the count', () => {
    panelService.providerPanel.and.returnValue(of(page([assignment({ panelRole: 'CHW' })])));
    fixture.detectChanges();

    component.openDrilldown({
      providerStaffId: 's1',
      providerName: 'Dr. Diallo',
      panelRole: 'CHW',
      activeCount: 3,
    });

    expect(panelService.providerPanel).toHaveBeenCalledWith('s1', 'CHW', 0, 200);
  });

  it('empanelment submits patient + staff + role and refreshes the panel', () => {
    fixture.detectChanges();
    component.openAssign();
    component.onPatientSelected({ id: 'p9' } as never);
    component.formStaffId.set('s9');
    component.formRole.set('CHW');
    panelService.myPanel.calls.reset();

    component.submitAssign();

    expect(panelService.assign).toHaveBeenCalledWith('p9', {
      providerStaffId: 's9',
      panelRole: 'CHW',
      assignedOn: undefined,
    });
    expect(panelService.myPanel).toHaveBeenCalled();
    expect(toast.success).toHaveBeenCalled();
  });
  it('distinguishes a personal-panel outage from an empty panel', () => {
    panelService.myPanel.and.returnValue(throwError(() => new HttpErrorResponse({ status: 503 })));
    fixture.detectChanges();
    expect(component.myPanelFailed()).toBeTrue();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).not.toBeNull();
    expect(toast.error).not.toHaveBeenCalled();
    expect(component.noStaffProfile()).toBeFalse();
  });
  it('retries a personal-panel outage and replaces the alert with the loaded panel', () => {
    panelService.myPanel.and.returnValues(
      throwError(() => new HttpErrorResponse({ status: 503 })),
      of(page([assignment({ patientName: 'Cdx Retry' })])),
    );
    fixture.detectChanges();
    const retry = fixture.nativeElement.querySelector('[role="alert"] button') as HTMLButtonElement;
    expect(retry).not.toBeNull();
    retry.click();
    fixture.detectChanges();
    expect(panelService.myPanel).toHaveBeenCalledTimes(2);
    expect(component.myPanelLoading()).toBeFalse();
    expect(component.myPanelFailed()).toBeFalse();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('table')?.textContent).toContain('Cdx Retry');
  });
  it('filters the provider overview locally while preserving its source rows', () => {
    panelService.overview.and.returnValue(
      of([
        { providerStaffId: 's1', providerName: 'Cdx Example', panelRole: 'CHW', activeCount: 3 },
      ]),
    );
    fixture.detectChanges();
    component.providerSearch.set('missing');
    expect(component.visibleOverviewRows().length).toBe(0);
    expect(component.overviewRows().length).toBe(1);
    expect(component.loadedProviders()).toBe(1);
    expect(panelService.overview).toHaveBeenCalledTimes(1);
  });

  it('retains the populated overview and search input during an action-triggered refresh', () => {
    const rows: PanelOverviewRow[] = [
      { providerStaffId: 's1', providerName: 'Cdx Example', panelRole: 'CHW', activeCount: 3 },
    ];
    const refresh = new Subject<PanelOverviewRow[]>();
    panelService.overview.and.returnValues(of(rows), refresh);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const search = root.querySelector('.care-search input') as HTMLInputElement;
    search.value = 'Cdx';
    search.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const table = root.querySelector('[aria-labelledby="panel-overview-heading"]');
    component.openAssign();
    component.onPatientSelected({ id: 'cdx-patient' } as never);
    component.formStaffId.set('s1');
    component.submitAssign();
    fixture.detectChanges();
    expect(component.overviewLoading()).toBeTrue();
    expect(root.querySelector('.care-search input')).toBe(search);
    expect(root.querySelector('[aria-labelledby="panel-overview-heading"]')).toBe(table);
    expect(table?.getAttribute('aria-busy')).toBe('true');
    expect(table?.parentElement?.querySelector('.hint[role="status"]')).toBeNull();
    expect(search.value).toBe('Cdx');
    refresh.next([{ ...rows[0], activeCount: 4 }]);
    refresh.complete();
    fixture.detectChanges();
    expect(table?.getAttribute('aria-busy')).toBe('false');
    expect(component.overviewLoading()).toBeFalse();
    expect(table?.textContent).toContain('4');
  });

  it('does not describe the admin overview to a personal-panel-only clinician', () => {
    heldRoles = ['ROLE_DOCTOR'];
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.page-subtitle')).toBeNull();
    expect(fixture.nativeElement.querySelector('#my-panel-heading')).not.toBeNull();
    expect(panelService.overview).not.toHaveBeenCalled();
  });

  /**
   * QA D1612 (round 44): the hospital admin opens /panels for the overview, but the
   * server keeps that role off per-patient panels (E9 #67, decision D5). "Rattacher
   * un patient" answered 403 and landed on the access-denied page; the End buttons
   * in the drilldown did the same.
   */
  it('shows the hospital admin no assign or end action the server would refuse', () => {
    heldRoles = ['ROLE_HOSPITAL_ADMIN'];
    panelService.overview.and.returnValue(
      of([{ providerStaffId: 's1', providerName: 'Dr. Diallo', panelRole: 'CHW', activeCount: 1 }]),
    );
    panelService.providerPanel.and.returnValue(of(page([assignment()])));
    fixture.detectChanges();
    component.openDrilldown({
      providerStaffId: 's1',
      providerName: 'Dr. Diallo',
      panelRole: 'CHW',
      activeCount: 1,
    });
    fixture.detectChanges();

    const el: HTMLElement = fixture.nativeElement;
    expect(component.canEmpanel()).toBeFalse();
    expect(el.querySelector('[data-testid="open-assign"]')).toBeNull();
    expect(el.querySelector('[data-testid="drilldown-end"]')).toBeNull();
    expect(el.querySelectorAll('.btn-link.danger').length).toBe(0);
    // The overview and its drilldown stay: the server lets the admin read them.
    expect(el.textContent).toContain('Awa Traore');

    component.openAssign();
    component.openEnd(assignment());
    expect(component.showAssign()).toBeFalse();
    expect(component.ending()).toBeNull();
  });

  it('offers assign and end to a clinician', () => {
    heldRoles = ['ROLE_NURSE'];
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[data-testid="open-assign"]')).not.toBeNull();
    expect(el.querySelectorAll('.btn-link.danger').length).toBe(1);
  });

  /** QA D1614 (round 44): only clinical staff can own a panel; the server refuses the others. */
  it('offers only doctors, nurses and midwives as panel owners', () => {
    staffList = [
      { id: 'd', name: 'Dr. Diallo', roleCode: 'ROLE_DOCTOR' },
      { id: 's', name: 'Dr. Sawadogo', roleCode: 'ROLE_SURGEON' },
      { id: 'n', name: 'Nurse Ouédraogo', roleCode: 'NURSE' },
      { id: 'm', name: 'Midwife Kaboré', roleCode: 'ROLE_MIDWIFE' },
      { id: 'b', name: 'Estelle Kafando', roleCode: 'ROLE_BILLING_SPECIALIST' },
      { id: 'r', name: 'Clarisse Tapsoba', roleCode: 'ROLE_RECEPTIONIST' },
      { id: 'p', name: 'Pharmacist', roleCode: 'ROLE_PHARMACIST' },
      { id: 'a', name: 'Admin', roleCode: 'ROLE_HOSPITAL_ADMIN' },
      { id: 'x', name: 'No role' },
    ] as StaffResponse[];
    heldRoles = ['ROLE_DOCTOR'];
    fixture.detectChanges();
    component.openAssign();

    expect(component.filteredStaff().map((s) => s.id)).toEqual(['d', 's', 'n', 'm']);
  });
});
