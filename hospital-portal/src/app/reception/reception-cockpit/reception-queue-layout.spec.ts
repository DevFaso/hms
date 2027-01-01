import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import fr from '../../../assets/i18n/fr.json';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { ToastService } from '../../core/toast.service';
import {
  cellContainmentProblems,
  Font,
  FONTS,
  leastWidth,
  listLayoutProblems,
  PAGE_WIDTH,
  showInScreen,
  splitWords,
  useFont,
} from '../../testing/list-layout';
import { closeScreens } from '../../testing/screen-frame';
import { ReceptionQueueItem, ReceptionService } from '../reception.service';
import { ReceptionCockpitComponent } from './reception-cockpit.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * The desk's queue of the report: a visit with every alert and the check-in button, a long
 * patient with a long practitioner and a reason of one long word, a walk-in (the longest
 * status there is, « Enregistrement sans rendez-vous »), and a visit in progress.
 */
const visit = (over: Partial<ReceptionQueueItem>): ReceptionQueueItem =>
  ({
    appointmentId: 'a-1',
    patientId: 'p-1',
    patientName: 'Fanta FICTIF-R117',
    mrn: 'MRN-TNM-2026-000123',
    dateOfBirth: '1988-03-14',
    appointmentTime: '09:30',
    providerName: 'Test Médecin TNM',
    departmentName: 'Médecine générale',
    appointmentReason: 'Consultation de suivi',
    status: 'SCHEDULED',
    waitMinutes: 0,
    encounterId: null,
    hasInsuranceIssue: false,
    hasOutstandingBalance: false,
    ...over,
  }) as ReceptionQueueItem;

/**
 * The room the desk's page gets beside the sidebar: a list's room (`PAGE_WIDTH`) plus the inset
 * of the shared page container around a list (16 px a side; 28 px from 1440 px), which this page
 * does not use: it has its own inset.
 */
const pageWidth = (screen: number): number => PAGE_WIDTH[screen] + (screen >= 1440 ? 56 : 32);

/**
 * Where the queue is not asked to fit (it scrolls sideways under its pinned last column, its
 * words whole, every cell holding its own). In the page font, a 1024-class laptop: the queue
 * needs 825 px of the ~674 it has there (929 before QA r117). In a font about 40 % wider, every
 * laptop width: how wide that font is follows the machine the spec runs on.
 */
const SCROLLS: Readonly<Record<Font, readonly number[]>> = {
  'the page font': [1024],
  'a wider font': [1024, 1280, 1366, 1440, 1536],
};

const VISITS: ReceptionQueueItem[] = [
  visit({
    hasInsuranceIssue: true,
    insuranceIssueType: 'EXPIRED_INSURANCE' as never,
    hasOutstandingBalance: true,
    preCheckedIn: true,
  }),
  visit({
    patientId: 'p-2',
    appointmentId: 'a-2',
    patientName: 'Nabonswendé Ouédraogo-Compaoré',
    providerName: 'Wendpanga Christophe Sawadogo',
    departmentName: 'Gynécologie-obstétrique',
    appointmentReason: 'Électroencéphalographie de contrôle après hospitalisation',
    status: 'CONFIRMED',
    hasInsuranceIssue: true,
    insuranceIssueType: 'MISSING_INSURANCE' as never,
  }),
  visit({
    patientId: 'p-3',
    appointmentId: null,
    appointmentReason: null,
    status: 'WALK_IN' as never,
    waitMinutes: 135,
    hasOutstandingBalance: true,
  }),
  visit({
    patientId: 'p-4',
    appointmentId: 'a-4',
    status: 'IN_PROGRESS' as never,
    waitMinutes: 42,
  }),
];

/**
 * QA r117: at 1280 px the « Alertes » column of the desk's queue was under the pinned last
 * column: a status was kept on one line, and « Enregistrement sans rendez-vous » made « Statut »
 * 225 px wide. Measured in a screen of each width (testing/screen-frame.ts), in French.
 */
describe('reception queue: « Alertes » is on screen on a laptop (QA r117)', () => {
  let fixture: ComponentFixture<ReceptionCockpitComponent>;
  let host: HTMLElement;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ReceptionCockpitComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        {
          provide: ReceptionService,
          useValue: {
            getDashboardSummary: () =>
              of({
                totalAppointments: 4,
                arrived: 0,
                inProgress: 1,
                waiting: 1,
                completed: 0,
                noShow: 0,
                walkInsToday: 1,
                avgWaitMinutes: 12,
                insuranceIssueCount: 2,
                pendingPayments: 2,
              }),
            getQueue: () => of(VISITS),
            getInsuranceIssues: () => of([]),
            getPaymentsPending: () => of([]),
            getFlowBoard: () => of({ columns: [] }),
            getPendingNewborns: () => of([]),
            updateEncounterStatus: () => of({}),
          },
        },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
      ],
    }).compileComponents();
    const translate = TestBed.inject(TranslateService);
    // The real French: the widths measured are those of the labels a reader gets.
    translate.setTranslation('fr', fr);
    translate.use('fr');
    fixture = TestBed.createComponent(ReceptionCockpitComponent);
    host = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();
  });

  afterEach(() => closeScreens());

  for (const screen of [1024, 1280, 1366, 1440, 1536]) {
    for (const font of FONTS) {
      it(`${screen} px, ${font}: the alerts are clear of the actions, every word whole`, async () => {
        const doc = await showInScreen(host, screen);
        useFont(doc, font);
        host.style.width = `${pageWidth(screen)}px`;
        const scroller = host.querySelector<HTMLElement>('.queue-scroll')!;
        const rows = Array.from(scroller.querySelectorAll<HTMLTableRowElement>('tbody tr'));
        expect(rows.length).toBe(VISITS.length);
        // The first visit has its three alerts and both actions; the walk-in its long status.
        expect(rows[0].querySelectorAll('.flag-chip').length).toBe(3);
        expect(rows[0].querySelectorAll('td:last-child button').length).toBe(2);
        expect(rows[2].querySelector('.status-badge')?.textContent?.trim()).toBe(
          fr.RECEPTION.WALK_IN,
        );

        // No word of a name, a reason, a status or an alert is cut over two lines.
        expect(splitWords(scroller.querySelector('tbody')!)).toEqual([]);
        // What a cell holds stays inside it, whether the queue fits or scrolls sideways.
        expect(cellContainmentProblems(scroller)).toEqual([]);
        // The row's actions are on screen: its last cell is pinned, inside the queue's box.
        const box = scroller.getBoundingClientRect();
        const view = doc.defaultView!;
        for (const row of rows) {
          const actions = row.cells[row.cells.length - 1];
          expect(view.getComputedStyle(actions).position).toBe('sticky');
          const cell = actions.getBoundingClientRect();
          expect(cell.left).toBeGreaterThanOrEqual(box.left - 1);
          expect(cell.right).toBeLessThanOrEqual(box.right + 1);
        }

        if (SCROLLS[font].includes(screen)) return;
        expect(listLayoutProblems(scroller)).toEqual([]);
        expect(leastWidth(scroller))
          .withContext('least width of the queue')
          .toBeLessThanOrEqual(scroller.clientWidth);
      });
    }
  }
});
