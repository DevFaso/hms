import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Observable } from 'rxjs';
import { DashboardService } from './dashboard.service';

/**
 * Rex F5 on #1940: a clinical read of the dashboard that fails is an error for the page that
 * asked. Answered `[]` or `{}`, it reached the page as a successful empty answer: a doctor saw a
 * worklist of zero patients during an outage.
 */
describe('DashboardService: a failed clinical read is an error, never an empty answer', () => {
  let service: DashboardService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(DashboardService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  const reads: [string, string, (s: DashboardService) => Observable<unknown>][] = [
    ['the physician worklist', '/me/worklist', (s) => s.getWorklist()],
    ['the patient flow board', '/me/patient-flow', (s) => s.getPatientFlow()],
    ['the clinical inbox', '/me/inbox', (s) => s.getInbox()],
    ['the recent patients', '/me/recent-patients', (s) => s.getRecentPatients()],
    ['the roomed patients', '/me/roomed-patients', (s) => s.getRoomedPatients()],
    ['the critical alerts', '/me/critical-alerts', (s) => s.getCriticalAlerts()],
    ['the clinical dashboard', '/me/clinical-dashboard', (s) => s.getClinicalDashboard()],
    ['the critical strip', '/me/critical-strip', (s) => s.getCriticalStrip()],
    [
      'the hospital administrator summary',
      '/dashboard/hospital-admin/summary',
      (s) => s.getHospitalAdminSummary(),
    ],
    [
      'the laboratory director summary',
      '/dashboard/lab-director/summary',
      (s) => s.getLabDirectorSummary(),
    ],
    [
      'the quality manager summary',
      '/dashboard/quality-manager/summary',
      (s) => s.getQualityManagerSummary(),
    ],
  ];

  for (const [name, url, read] of reads) {
    for (const status of [0, 503]) {
      it(`${name}: status ${status} reaches the caller as an error`, () => {
        const answers: unknown[] = [];
        let failure: { status?: number } | undefined;
        read(service).subscribe({
          next: (answer) => answers.push(answer),
          error: (err) => (failure = err),
        });

        const request = http.expectOne((r) => r.url === url);
        if (status === 0) request.error(new ProgressEvent('error'));
        else request.flush('unavailable', { status, statusText: 'Service Unavailable' });

        expect(answers).toEqual([]);
        expect(failure?.status).toBe(status);
      });
    }
  }

  it('an empty worklist that WAS read is still an empty list', () => {
    let rows: unknown;
    service.getWorklist().subscribe((answer) => (rows = answer));
    http.expectOne((r) => r.url === '/me/worklist').flush({ data: [] });
    expect(rows).toEqual([]);
  });
});
