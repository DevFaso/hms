import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import fr from '../../assets/i18n/fr.json';

import { AuthService } from '../auth/auth.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { AdmissionResponse, AdmissionService } from '../services/admission.service';
import { BedService } from '../services/bed.service';
import { DepartmentLookupService } from '../services/department-lookup.service';
import { DischargeService } from '../services/discharge.service';
import { HospitalService } from '../services/hospital.service';
import { PatientService } from '../services/patient.service';
import { PrescriptionService } from '../services/prescription.service';
import { StaffService } from '../services/staff.service';
import { roleContextStub } from '../testing/role-context.stub';
import { closeScreens, openScreen } from '../testing/screen-frame';
import { AdmissionsComponent } from './admissions';

const stay = (over: Partial<AdmissionResponse>): AdmissionResponse =>
  ({
    hospitalId: 'h1',
    patientId: 'p1',
    admissionType: 'LABOR_DELIVERY',
    acuityLevel: 'LEVEL_3_MAJOR',
    admissionDateTime: '2026-12-24T09:00:00',
    ...over,
  }) as AdmissionResponse;

/** The list as the doctor of the report had it: an open stay with every action, and closed ones. */
const STAYS: AdmissionResponse[] = [
  stay({
    id: 'a1',
    patientName: 'Fanta FICTIF-R117',
    encounterCode: 'ENC-20261224-736FF0',
    status: 'ACTIVE',
    chiefComplaint: 'Travail',
  }),
  stay({
    id: 'a2',
    patientId: 'p2',
    patientName: 'Boureima FICTIF-R117',
    encounterCode: 'ENC-20261224-E28365',
    status: 'DISCHARGED',
    admissionType: 'OBSERVATION',
    acuityLevel: 'LEVEL_2_MODERATE',
    chiefComplaint: 'Surveillance courte après une chute, douleur thoracique à surveiller',
  }),
  stay({
    id: 'a3',
    patientId: 'p3',
    patientName: 'Fanta FICTIF-R117',
    encounterCode: 'ENC-20261224-EE5CC4',
    // The longest status of the list (« Clôturé par un décès saisi par erreur »).
    status: 'CLOSED_IN_ERROR',
    roomBed: 'MAT-SC/MAT-02',
    chiefComplaint: 'Travail',
  }),
];

function overlap(a: DOMRect, b: DOMRect): boolean {
  return a.left < b.right - 0.5 && b.left < a.right - 0.5 && a.top < b.bottom && b.top < a.bottom;
}

/**
 * QA r117 RT-G defect 5: at 1280 px the doctor's admissions list was wider than its box, so the
 * pinned « Actions » column covered « Statut » (and the date). Measured as the browser lays it
 * out, in a screen of the reported width (testing/screen-frame.ts).
 */
describe('admissions list: « Statut » is never under « Actions » (QA r117 defect 5)', () => {
  let fixture: ComponentFixture<AdmissionsComponent>;
  let host: HTMLElement;

  beforeEach(() => {
    const admissions = jasmine.createSpyObj('AdmissionService', ['getAll', 'leftInLabour']);
    admissions.getAll.and.returnValue(of(STAYS));
    admissions.leftInLabour.and.returnValue(of([]));
    TestBed.configureTestingModule({
      imports: [AdmissionsComponent, TranslateModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        {
          provide: DepartmentLookupService,
          useValue: { getActiveDepartments: () => of([{ id: 'd1', name: 'Médecine' }]) },
        },
        { provide: AdmissionService, useValue: admissions },
        {
          provide: DischargeService,
          useValue: { summaryForEncounter: () => of(null), openAlerts: () => of([]) },
        },
        { provide: PrescriptionService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: {
            list: () => of([{ id: 'h1', name: 'A' }]),
            getMyHospitalAsResponse: () => of({ id: 'h1', name: 'Hôpital A' }),
          },
        },
        { provide: StaffService, useValue: { list: () => of([]) } },
        { provide: PatientService, useValue: { list: () => of([]) } },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['success']) },
        { provide: AuthService, useValue: { getUserProfile: () => ({ staffId: 's1' }) } },
        { provide: BedService, useValue: { getAvailableBeds: () => of([{ id: 'b1' }]) } },
        { provide: HospitalScopeUrlService, useValue: { applyUrlScopeSync: () => undefined } },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h1',
            roles: ['ROLE_DOCTOR'],
          }),
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    // The real French: the widths measured are those of the labels a reader gets.
    translate.setTranslation('fr', fr);
    translate.use('fr');
    fixture = TestBed.createComponent(AdmissionsComponent);
    host = fixture.nativeElement as HTMLElement;
    host.style.display = 'block';
    fixture.detectChanges();
  });

  afterEach(() => closeScreens());

  /** The list in a screen `screen` px wide, its page `width` px wide. */
  async function show(screen: number, width: number): Promise<HTMLElement> {
    const doc = await openScreen(screen);
    host.style.width = `${width}px`;
    doc.body.appendChild(host);
    // The glyph font is not loaded in a test: its ligature name would be measured as text.
    host.querySelectorAll<HTMLElement>('.data-table .material-symbols-outlined').forEach((icon) => {
      icon.style.cssText = 'display:inline-block;width:24px;height:24px;overflow:hidden';
    });
    return host.querySelector<HTMLElement>('.data-table')!;
  }

  // The page's width in the report: 899 px at 1280 (TNM), 905 px (TKG); wider at 1440.
  for (const [screen, width] of [
    [1280, 899],
    [1366, 985],
    [1440, 1059],
  ]) {
    it(`${screen} px: every column is on screen, the status and the date clear of the actions`, async () => {
      const scroller = await show(screen, width);
      const table = scroller.querySelector('table')!;
      // The open stay offers its actions (else the spec would measure a list with no such column).
      const open = table.querySelector<HTMLTableRowElement>('tbody tr.data-row')!;
      expect(open.querySelectorAll('.action-group button').length).toBeGreaterThanOrEqual(3);

      expect(table.getBoundingClientRect().width)
        .withContext('the table fits its box: nothing scrolls under the pinned column')
        .toBeLessThanOrEqual(scroller.clientWidth + 1);
      expect(scroller.scrollWidth).toBeLessThanOrEqual(scroller.clientWidth + 1);

      for (const row of Array.from(table.querySelectorAll<HTMLTableRowElement>('tr'))) {
        const cells = Array.from(row.cells);
        const actions = cells.at(-1)!.getBoundingClientRect();
        for (const cell of cells.slice(-3, -1)) {
          expect(overlap(cell.getBoundingClientRect(), actions))
            .withContext(`« ${cell.textContent?.trim()} » under the actions column`)
            .toBeFalse();
        }
      }
      // Read in one piece: a short status and a day are one line each.
      const status = open.querySelector<HTMLElement>('.status-badge')!;
      expect(status.textContent?.trim()).toBe('Actif');
      expect(status.getBoundingClientRect().height).toBeLessThan(32);
      expect(open.querySelector<HTMLElement>('.admitted-cell')!.clientHeight).toBeLessThan(
        open.querySelector<HTMLElement>('.action-group')!.clientHeight + 40,
      );
      // The reason is still told: two lines at most on screen, the whole of it in the title.
      const reason = table.querySelectorAll<HTMLElement>('.complaint-cell')[1];
      expect(reason.title).toContain('douleur thoracique à surveiller');
      expect(reason.querySelector('.complaint-text')!.getBoundingClientRect().height).toBeLessThan(
        48,
      );
      expect(reason.getBoundingClientRect().width).toBeGreaterThanOrEqual(100);
    });
  }

  it('below the desktop width the list still scrolls under its pinned column (unchanged)', async () => {
    const scroller = await show(800, 560);
    expect(scroller.scrollWidth).toBeGreaterThan(scroller.clientWidth);
    const actions = scroller.querySelector<HTMLElement>('tbody tr.data-row td:last-child')!;
    expect(getComputedStyle(actions).position).toBe('sticky');
  });
});
