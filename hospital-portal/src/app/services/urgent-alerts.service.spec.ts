import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { UrgentAlertsService } from './urgent-alerts.service';
import { SessionEndService } from '../core/session-end.service';

describe('UrgentAlertsService', () => {
  let service: UrgentAlertsService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(UrgentAlertsService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('reads an answer of another shape as no alert, never as a broken screen', () => {
    let lines: unknown[] | undefined;
    service.incidents().subscribe((read) => (lines = read));
    http.expectOne('/urgent-alerts/incidents').flush({ content: [], totalElements: 0 });
    expect(lines).toEqual([]);

    service.refreshMine();
    http.expectOne('/urgent-alerts/mine').flush({ content: [], totalElements: 0 });
    expect(service.mine().items).toEqual([]);
    expect(service.waiting()).toBe(0);

    service.refreshMarks();
    http.expectOne('/urgent-alerts/patients').flush({ content: [] });
    expect(service.marks().size).toBe(0);
  });

  it("a sign-out lets the alerts and the patients' marks go, and drops a read still on its way (review of #1729)", () => {
    service.refreshMine();
    http.expectOne('/urgent-alerts/mine').flush({
      toAcknowledge: 1,
      documentedWaiting: 0,
      oldestRaisedAt: '2026-12-01T08:00:00Z',
      items: [{ patientName: 'Patient Fictif' }],
    });
    service.refreshMarks();
    http.expectOne('/urgent-alerts/patients').flush([{ patientId: 'p-1' }]);
    expect(service.waiting()).toBe(1);
    expect(service.marks().size).toBe(1);

    service.refreshMine();
    const late = http.expectOne('/urgent-alerts/mine');
    TestBed.inject(SessionEndService).end();

    expect(service.waiting()).toBe(0);
    expect(service.mine().items).toEqual([]);
    expect(service.marks().size).toBe(0);
    late.flush({ toAcknowledge: 3, documentedWaiting: 0, oldestRaisedAt: null, items: [{}] });
    expect(service.waiting()).toBe(0);
  });
});
