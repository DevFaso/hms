import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import fr from '../../assets/i18n/fr.json';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { PatientService } from '../services/patient.service';
import {
  CommunityPharmacyService,
  PrescriptionResponse,
  PrescriptionService,
} from '../services/prescription.service';
import { StaffService } from '../services/staff.service';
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
import { closeScreens } from '../testing/screen-frame';
import { PrescriptionsComponent } from './prescriptions';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const order = (over: Partial<PrescriptionResponse>): PrescriptionResponse =>
  ({
    hospitalId: 'h-1',
    hospitalName: 'Centre Médical Test Nongr-Massom — FICTIF',
    patientFullName: 'Daouda FICTIF-R117',
    medicationName: 'Paracétamol 120 mg/5 mL sirop',
    medicationCatalogItemId: 'm1',
    dosage: '15 mg/kg',
    frequency: '3 fois par jour',
    duration: '3 jours',
    createdAt: '2026-12-24T15:59:00',
    staffId: 'me',
    staffFullName: 'Test Médecin TNM',
    status: 'DRAFT',
    ...over,
  }) as PrescriptionResponse;

/** The doctor's list of the report: drafts with their actions, and a signed order. */
const ORDERS: PrescriptionResponse[] = [
  order({ id: 'r1' }),
  order({
    id: 'r2',
    patientFullName: 'Boukary Test-TNM',
    medicationName: 'Artéméther-luméfantrine 20/120 mg comprimé',
    dosage: '4 comprimés',
    frequency: '2 fois par jour',
  }),
  // QA r117 (dev, 1440 px): « Paracétamo / l 500 mg ». The names of the report and two names
  // joined by a sign, with their strengths.
  order({ id: 'r4', medicationName: 'Paracétamol 500 mg comprimé', dosage: '1 000 mg' }),
  order({
    id: 'r5',
    patientFullName: 'Boukary Test-TNM',
    medicationName: 'Amoxicilline/acide clavulanique 500 mg/125 mg',
    dosage: '1 comprimé',
  }),
  order({ id: 'r6', medicationName: 'Artéméther-luméfantrine 20/120 mg', dosage: '15 mg/kg' }),
  // Review of #1824: rows longer than the report's. Two long names joined by a slash with two
  // strengths, a strength in millions, and a long patient with a long prescriber.
  order({
    id: 'r7',
    medicationName: 'Sulfaméthoxazole/triméthoprime 800 mg/160 mg comprimé',
    dosage: '1 comprimé',
  }),
  order({
    id: 'r8',
    medicationName: 'Phénoxyméthylpénicilline 1 000 000 UI',
    dosage: '1 000 000 UI',
  }),
  order({
    id: 'r9',
    patientFullName: 'Nabonswendé Ouédraogo-Compaoré',
    staffFullName: 'Wendpanga Christophe Sawadogo',
  }),
  // The row with the most actions: the prescriber's own signed order, still to be verified.
  order({
    id: 'r3',
    patientFullName: 'Yacouba FICTIF-R117',
    status: 'SIGNED',
    signedByStaffId: 'me',
    requiresPharmacistVerification: true,
  }),
];

/**
 * Since QA r117 a word is never cut to make a list fit (« Paracétamo / l 500 mg »), so the room a
 * list needs follows the width of its words. Where that is more than the screen leaves, the list
 * scrolls sideways under its pinned last column, its words whole. These are the widths, by font,
 * where that is known and accepted; everywhere else the list must fit.
 * This list has the least room. On a laptop its six buttons are two rows of three (review of
 * #1824), and on a 1024 one it still does not fit in the page font: 852 px for 712.
 */
const VIEWS = ['one hospital', 'every hospital'] as const;
const SCROLLS: Readonly<Record<(typeof VIEWS)[number], Record<Font, readonly number[]>>> = {
  'one hospital': {
    'the page font': [1024],
    'a wider font': [1024, 1280, 1366, 1440, 1536, 1600, 1680, 1760],
  },
  // One column more, « Établissement »: the platform's view.
  'every hospital': {
    'the page font': [1024],
    'a wider font': [1024, 1280, 1366, 1440, 1760, 1920],
  },
};

/**
 * The most actions a row can offer.
 */
const MAX_ROW_ACTIONS = 6;

/**
 * QA r117 RT-H Low 5: at 1280 px « Prescrit par » and « Statut » of the prescription list were
 * under the pinned « Actions » column: this list's own compact layout stopped at 1200 px and
 * the portal's at 1279 px. Measured in a screen of each width (testing/screen-frame.ts).
 */
describe('prescription list: every column is on screen at a laptop width (QA r117 RT-H Low 5)', () => {
  let fixture: ComponentFixture<PrescriptionsComponent>;
  let host: HTMLElement;
  /** The platform's view of every hospital: one column more, « Établissement ». */
  const superAdmin = signal(false);

  beforeEach(async () => {
    const prescriptions = jasmine.createSpyObj('PrescriptionService', ['list', 'page']);
    prescriptions.list.and.returnValue(of(ORDERS));
    prescriptions.page.and.returnValue(
      of({ content: ORDERS, totalElements: ORDERS.length, totalPages: 1, number: 0, size: 20 }),
    );
    await TestBed.configureTestingModule({
      imports: [PrescriptionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PrescriptionService, useValue: prescriptions },
        { provide: StaffService, useValue: { list: () => of([]) } },
        { provide: PatientService, useValue: { list: () => of([]) } },
        { provide: CommunityPharmacyService, useValue: { list: () => of([]) } },
        { provide: HospitalScopeUrlService, useValue: { applyUrlScopeSync: () => undefined } },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: superAdmin,
            globalView: superAdmin,
            activeHospitalId: 'h-1',
            effectiveHospitalIdForRequest: signal('h-1'),
            hasAnyActiveRole: () => true,
            activeRoles: ['ROLE_DOCTOR'],
            activeRole: 'ROLE_DOCTOR',
          },
        },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: convertToParamMap({}) },
            queryParamMap: of(convertToParamMap({})),
          },
        },
      ],
    }).compileComponents();
    const translate = TestBed.inject(TranslateService);
    // The real French: the widths measured are those of the labels a reader gets.
    translate.setTranslation('fr', fr);
    translate.use('fr');
    fixture = TestBed.createComponent(PrescriptionsComponent);
    host = fixture.nativeElement as HTMLElement;
    spyOn(fixture.componentInstance, 'ownPrescriberStaffId').and.returnValue('me');
    fixture.detectChanges();
  });

  afterEach(() => closeScreens());

  for (const view of VIEWS) {
    for (const screen of [1024, 1280, 1366, 1440, 1536, 1600, 1680, 1760, 1920]) {
      for (const font of FONTS) {
        it(`${view}, ${screen} px, ${font}: the prescriber and the status are clear of the actions`, async () => {
          superAdmin.set(view === 'every hospital');
          fixture.detectChanges();
          useFont(await showInScreen(host, screen), font);
          const scroller = host.querySelector<HTMLElement>('div.data-table')!;
          const row = scroller.querySelector<HTMLTableRowElement>('tbody tr.data-row')!;
          // A draft offers its actions, and names its prescriber and its status.
          expect(row.querySelectorAll('.action-group button').length).toBeGreaterThanOrEqual(2);
          expect(row.textContent).toContain('Test Médecin TNM');
          expect(row.querySelector('.status-badge')?.textContent?.trim()).not.toBe('');

          const fullest =
            scroller.querySelectorAll<HTMLTableRowElement>('tbody tr.data-row')[ORDERS.length - 1];
          expect(fullest.querySelectorAll('.action-group button').length).toBe(MAX_ROW_ACTIONS);
          // From 1440 px the actions are one line of icons (r94; e2e/layout-overflow.spec.ts). On a
          // laptop they are two ordered rows of three, a grid: the columns of both rows line up.
          const strip = fullest.querySelector<HTMLElement>('.action-group')!;
          const boxes = Array.from(strip.querySelectorAll('button')).map((button) =>
            button.getBoundingClientRect(),
          );
          // No button is wider than its 32 px place, over its neighbour.
          expect(Math.max(...boxes.map((box) => box.width))).toBeLessThanOrEqual(32.5);
          const tops = [...new Set(boxes.map((box) => Math.round(box.top)))];
          const lefts = [...new Set(boxes.map((box) => Math.round(box.left)))];
          if (screen >= (view === 'every hospital' ? 1760 : 1440)) {
            expect(tops.length).withContext('one line of buttons').toBe(1);
          } else {
            expect(tops.length).withContext('two rows of buttons').toBe(2);
            expect(lefts.length).withContext('three columns of buttons').toBe(3);
            expect(boxes.filter((box) => Math.round(box.top) === tops[0]).length).toBe(3);
          }

          // QA r117: no word is cut over two lines and no number has left its unit, in any font.
          expect(splitWords(scroller.querySelector('tbody')!)).toEqual([]);
          expect(partedUnits(scroller)).toEqual([]);
          // The names of the report, each word whole and each strength with its unit.
          const names = Array.from(scroller.querySelectorAll('.medicine-name')).map(
            (name) => name.textContent?.trim() ?? '',
          );
          expect(names).toContain('Paracétamol 500\u00a0mg comprimé');
          expect(names).toContain(
            'Amoxicilline/\u200bacide clavulanique 500\u00a0mg/\u200b125\u00a0mg',
          );
          expect(names).toContain('Artéméther-luméfantrine 20/120\u00a0mg');
          for (const name of Array.from(scroller.querySelectorAll<HTMLElement>('.medicine-name'))) {
            const style = name.ownerDocument.defaultView!.getComputedStyle(name);
            expect(style.overflowWrap).not.toBe('anywhere');
            expect(style.wordBreak).not.toBe('break-all');
          }

          // Review of #1824: a list that scrolls sideways is excused its width, nothing else.
          expect(cellContainmentProblems(scroller)).toEqual([]);
          if (SCROLLS[view][font].includes(screen)) return;
          expect(listLayoutProblems(scroller)).toEqual([]);
          expect(leastWidth(scroller))
            .withContext('least width of the list')
            .toBeLessThanOrEqual(scroller.clientWidth);
        });
      }
    }
  }
});
