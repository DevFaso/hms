import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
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
import {
  cellContainmentProblems,
  Font,
  FONTS,
  leastWidth,
  listLayoutProblems,
  partedUnits,
  showInScreen,
  splitWords,
  useFont,
} from '../testing/list-layout';
import { closeScreens, openScreen } from '../testing/screen-frame';
import { AdmissionsComponent } from './admissions';
import { TranslateTestingModule } from '../testing/translate-testing.module';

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
    // A stay that holds a bed offers every action a row can have.
    bedId: 'b1',
    roomBed: 'MAT-SC/MAT-02',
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

/**
 * The most actions a row can offer: discharge, order sets, move the bed, free the bed, edit and
 * cancel, on an open stay that holds a bed.
 */
const MAX_ROW_ACTIONS = 6;

/**
 * QA r117 RT-G defect 5: at 1280 px the doctor's admissions list was wider than its box, so the
 * pinned « Actions » column covered « Statut » (and the date). Measured as the browser lays it
 * out, in a screen of the reported width (testing/screen-frame.ts).
 */
/**
 * Since QA r117 a word is never cut to make a list fit (« Paracétamo / l 500 mg »), so the room a
 * list needs follows the width of its words. Where that is more than the screen leaves, the list
 * scrolls sideways under its pinned last column, its words whole. These are the widths, by font,
 * where that is known and accepted; everywhere else the list must fit.
 */
const SCROLLS: Readonly<Record<Font, readonly number[]>> = {
  'the page font': [],
  'a wider font': [1024],
};

describe('admissions list: « Statut » is never under « Actions » (QA r117 defect 5)', () => {
  let fixture: ComponentFixture<AdmissionsComponent>;
  let host: HTMLElement;

  beforeEach(() => {
    const admissions = jasmine.createSpyObj('AdmissionService', ['getAll', 'leftInLabour']);
    admissions.getAll.and.returnValue(of(STAYS));
    admissions.leftInLabour.and.returnValue(of([]));
    TestBed.configureTestingModule({
      imports: [AdmissionsComponent, TranslateTestingModule.forRoot()],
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

  for (const screen of [1024, 1280, 1366, 1440, 1536, 1920]) {
    for (const font of FONTS) {
      it(`${screen} px, ${font}: every column is on screen, the status and the date clear of the actions`, async () => {
        useFont(await showInScreen(host, screen), font);
        const scroller = host.querySelector<HTMLElement>('.data-table')!;
        const table = scroller.querySelector('table')!;
        // The open stay offers its actions (else the spec would measure a list with no such column).
        const open = table.querySelector<HTMLTableRowElement>('tbody tr.data-row')!;
        expect(open.querySelectorAll('.action-group button').length).toBe(MAX_ROW_ACTIONS);

        // QA r117: no word is cut over two lines and no number has left its unit, in any font.
        expect(splitWords(scroller.querySelector('tbody')!)).toEqual([]);
        expect(partedUnits(scroller)).toEqual([]);
        // « Modéré » (QA r117: « Modéré / e » at 1280 and 1366 px) is on one line.
        const acuity = Array.from(table.querySelectorAll<HTMLElement>('.acuity-cell')).map(
          (cell) => cell.textContent?.trim() ?? '',
        );
        expect(acuity.some((label) => label.includes('Modéré')))
          .withContext(acuity.join(' | '))
          .toBeTrue();

        // Review of #1824: a list that scrolls sideways is excused its width, nothing else.
        expect(cellContainmentProblems(scroller)).toEqual([]);
        if (!SCROLLS[font].includes(screen)) {
          expect(leastWidth(scroller))
            .withContext('least width of the list')
            .toBeLessThanOrEqual(scroller.clientWidth);
          expect(listLayoutProblems(scroller)).toEqual([]);
          expect(scroller.scrollWidth).toBeLessThanOrEqual(scroller.clientWidth + 1);
        }

        const status = open.querySelector<HTMLElement>('.status-badge')!;
        expect(status.textContent?.trim()).toBe('Actif');
        // The reason is still told: two lines at most on screen (a height in line boxes, which
        // does not depend on the width of the glyphs), the whole of it in the title.
        const reason = table.querySelectorAll<HTMLElement>('.complaint-cell')[1];
        expect(reason.title).toContain('douleur thoracique à surveiller');
        const text = reason.querySelector<HTMLElement>('.complaint-text')!;
        const lineHeight = Number.parseFloat(
          text.ownerDocument.defaultView!.getComputedStyle(text).lineHeight,
        );
        expect(text.getBoundingClientRect().height).toBeLessThanOrEqual(
          2 * (Number.isNaN(lineHeight) ? 24 : lineHeight) + 1,
        );

        // r94 (e2e/layout-overflow.spec.ts « row actions keep a horizontal icon strip »): where
        // the list has the room (1440 px and wider) the row's actions are one line of icons;
        // on a laptop they wrap, inside their own cell (checked above).
        const tops = Array.from(open.querySelectorAll('.action-group button')).map(
          (button) => button.getBoundingClientRect().top,
        );
        const oneLine = Math.max(...tops) - Math.min(...tops) < 2;
        expect(oneLine)
          .withContext('one line of icons')
          .toBe(screen >= 1440);
      });
    }
  }

  // Review of #1808: the patient cell once carried the class `name-cell`, which the shared page
  // sheet lays out as a flex row; the `<td>` stopped being a table cell and the stay's reference
  // sat beside the name (D4304). Every cell of the list is a table cell, and the name is still
  // stacked over the reference, as before this list was given column floors.
  for (const screen of [1024, 1280, 1440]) {
    it(`${screen} px: every cell is a table cell; the name stays stacked over the stay's reference`, async () => {
      const doc = await showInScreen(host, screen);
      const view = doc.defaultView!;
      const table = host.querySelector<HTMLTableElement>('.data-table table')!;
      const boxes = Array.from(table.querySelectorAll<HTMLElement>('th, td'))
        .filter((cell) => view.getComputedStyle(cell).display !== 'table-cell')
        .map((cell) => `${cell.tagName} « ${cell.className} »`);
      expect(boxes).toEqual([]);

      const open = table.querySelector<HTMLTableRowElement>('tbody tr.data-row')!;
      const patient = open.querySelector<HTMLElement>('td.patient-cell')!;
      expect(view.getComputedStyle(patient).display).toBe('table-cell');
      const name = patient.querySelector<HTMLElement>('.cell-primary')!.getBoundingClientRect();
      const reference = patient
        .querySelector<HTMLElement>('.cell-secondary')!
        .getBoundingClientRect();
      expect(patient.textContent).toContain('ENC-20261224-736FF0');
      expect(reference.top)
        .withContext('reference under the name')
        .toBeGreaterThanOrEqual(name.bottom - 1);
      expect(Math.abs(reference.left - name.left))
        .withContext('same left edge')
        .toBeLessThan(2);
    });
  }

  it('below the desktop width the list still scrolls under its pinned column (unchanged)', async () => {
    const doc = await openScreen(800);
    host.style.width = '560px';
    doc.body.appendChild(host);
    const scroller = host.querySelector<HTMLElement>('.data-table')!;
    expect(scroller.scrollWidth).toBeGreaterThan(scroller.clientWidth);
    const actions = scroller.querySelector<HTMLElement>('tbody tr.data-row td:last-child')!;
    expect(getComputedStyle(actions).position).toBe('sticky');
  });
});
