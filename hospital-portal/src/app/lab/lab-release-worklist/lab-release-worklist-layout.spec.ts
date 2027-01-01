import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';

import fr from '../../../assets/i18n/fr.json';
import { AuthService } from '../../auth/auth.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { LabResultResponse } from '../../services/lab.service';
import {
  cellContainmentProblems,
  leastWidth,
  listLayoutProblems,
  showInScreen,
  splitWords,
  useFont,
} from '../../testing/list-layout';
import { roleContextStub } from '../../testing/role-context.stub';
import { closeScreens } from '../../testing/screen-frame';
import { LabReleaseWorklistComponent } from './lab-release-worklist';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const result = (over: Partial<LabResultResponse>): LabResultResponse =>
  ({
    labOrderId: 'order-1',
    labOrderCode: 'LAB-20261224-0042',
    patientId: 'patient-1',
    patientFullName: 'Ousmane Abdoul Rasmane FICTIF-R117',
    hospitalName: 'Centre Médical Test — FICTIF',
    labTestName: 'Protéine C réactive ultrasensible',
    resultValue: '128.4',
    resultUnit: 'mg/L',
    resultDate: '2026-12-24T08:00:00',
    notes: '',
    referenceRanges: [],
    severityFlag: 'HIGH',
    acknowledged: false,
    released: false,
    createdAt: '2026-12-24T09:10:00',
    updatedAt: '2026-12-24T09:10:00',
    workflowVersion: 1,
    ...over,
  }) as LabResultResponse;

/**
 * The lab director's queue of the report: a row with both actions, a critical row the reader
 * entered (a sentence in place of the buttons), and a short row.
 */
const ROWS: LabResultResponse[] = [
  result({ id: 'r1', enteredByUserId: 'someone-else' }),
  result({ id: 'r2', enteredByUserId: 'me', severityFlag: 'CRITICAL' }),
  result({
    id: 'r3',
    enteredByUserId: 'someone-else',
    patientFullName: 'Awa FICTIF-R117',
    labTestName: 'Glycémie',
  }),
  // Review of #1824: the widest row there is. A STAT result that has waited more than an hour
  // (a chip that is a whole sentence), sent by an analyser (its message id, « Préliminaire »),
  // with a rejected quality control holding its release.
  result({
    id: 'r4',
    enteredByUserId: 'someone-else',
    orderPriority: 'STAT',
    createdAt: '2026-01-05T09:10:00',
    sourceMessageControlId: 'MSG-20260105-000123',
    observationResultStatus: 'P',
    qcHold: { runId: 'run-1', qcLevel: 'N2', recordedAt: null, recordedBy: null, sdFlag: '1-3s' },
  }),
];

/**
 * QA r117 (RT-L 4): at 1280 px « File de validation » was cut: the list kept a 60rem floor, so
 * it scrolled sideways, the pinned « Actions » column covered the result date, « Renvoyer pour
 * correction » ran past the edge, and the row without buttons did not line up with the others.
 * Measured in a screen of each width (testing/screen-frame.ts), in French and in the page font.
 * (Not in the wider font of the invoice list's spec: these columns have no pixel floors yet, so
 * how little room they need still follows the reader's font; the list has 100 px to spare.
 * Not at 1024 px either: the list still needs 738 px there and has ~656, see the stylesheet.)
 */
describe('release worklist: the list fits a laptop (QA r117 RT-L 4)', () => {
  let fixture: ComponentFixture<LabReleaseWorklistComponent>;
  let host: HTMLElement;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [LabReleaseWorklistComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_LAB_SCIENTIST'],
          }),
        },
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warning']),
        },
        { provide: AuthService, useValue: { getUserId: () => 'me' } },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    // The real French: the widths measured are those of the labels a reader gets.
    translate.setTranslation('fr', fr);
    translate.use('fr');
    fixture = TestBed.createComponent(LabReleaseWorklistComponent);
    host = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();
    TestBed.inject(HttpTestingController)
      .expectOne((r) => r.url === '/lab-results/pending-release')
      .flush({
        success: true,
        data: { content: ROWS, totalElements: ROWS.length, totalPages: 1, number: 0 },
      });
    fixture.detectChanges();
  });

  afterEach(() => closeScreens());

  // Pinned, not fixed (review of #1824): on a 1024-class laptop the list needs 812 px and has
  // ~656, so it still scrolls sideways under its pinned « Actions » column; the table's width and
  // the columns under that column are the only things it is excused there. Every cell holds its
  // own, no word is cut, and both actions of a row are on screen.
  it('1024 px: the list scrolls under its pinned column; every cell holds its own, the actions are on screen', async () => {
    const doc = await showInScreen(host, 1024);
    useFont(doc, 'the page font');
    const scroller = host.querySelector<HTMLElement>('.table-wrap')!;
    const rows = Array.from(scroller.querySelectorAll<HTMLTableRowElement>('tbody tr'));
    expect(rows.length).toBe(ROWS.length);
    expect(
      scroller.querySelectorAll('[data-testid="release-row-r1"] td.actions-cell button').length,
    ).toBe(2);

    expect(splitWords(scroller.querySelector('tbody')!)).toEqual([]);
    expect(cellContainmentProblems(scroller)).toEqual([]);
    const box = scroller.getBoundingClientRect();
    const view = doc.defaultView!;
    for (const row of rows) {
      const cell = row.querySelector<HTMLElement>('td.actions-cell')!;
      expect(view.getComputedStyle(cell).position).toBe('sticky');
      const actions = cell.getBoundingClientRect();
      expect(actions.left).toBeGreaterThanOrEqual(box.left - 1);
      expect(actions.right).toBeLessThanOrEqual(box.right + 1);
    }
  });

  for (const screen of [1280, 1366, 1440, 1536]) {
    it(`${screen} px: every column is on screen and both actions are inside their cell`, async () => {
      const doc = await showInScreen(host, screen);
      useFont(doc, 'the page font');
      const scroller = host.querySelector<HTMLElement>('.table-wrap')!;
      const rows = scroller.querySelectorAll<HTMLTableRowElement>('tbody tr');
      // One row offers both actions; the reader's own result says why it offers none.
      const row = (id: string) => scroller.querySelector(`[data-testid="release-row-${id}"]`)!;
      expect(rows.length).toBe(ROWS.length);
      const overdue = row('r4');
      expect(overdue.querySelector('[data-testid="release-stat-waiting-r4"]')?.textContent).toBe(
        fr.LAB_RELEASE.STAT_WAITING,
      );
      expect(overdue.querySelector('[data-testid="release-qc-hold-r4"]')).not.toBeNull();
      expect(overdue.querySelector('[data-testid="release-status-r4"]')?.textContent).toContain(
        fr.LAB_RELEASE.STATUS_PRELIMINARY,
      );
      expect(row('r1').querySelectorAll('td.actions-cell button').length).toBe(2);
      expect(row('r2').querySelector('td.actions-cell .no-action')?.textContent?.trim()).toBe(
        fr.LAB_RELEASE.SECOND_REVIEWER,
      );

      // QA r117: no word of a name, a test or a chip is cut over two lines.
      expect(splitWords(scroller.querySelector('tbody')!)).toEqual([]);
      expect(listLayoutProblems(scroller)).toEqual([]);
      expect(leastWidth(scroller))
        .withContext('least width of the list')
        .toBeLessThanOrEqual(scroller.clientWidth);
      // Every row's last cell is pinned the same way, buttons or not.
      const view = doc.defaultView!;
      for (const row of Array.from(rows)) {
        const cell = row.querySelector<HTMLElement>('td.actions-cell')!;
        expect(view.getComputedStyle(cell).display).toBe('table-cell');
        expect(view.getComputedStyle(cell).position).toBe('sticky');
      }
    });
  }
});
