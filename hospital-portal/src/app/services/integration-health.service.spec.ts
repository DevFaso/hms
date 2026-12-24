import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { IntegrationHealthService } from './integration-health.service';

/** QA R117-P-07: a partner connector's id holds a slash, which the server refuses inside a path. */
describe('IntegrationHealthService', () => {
  const SENDER = 'MLLP:ROCHE_COBAS/LAB_A';
  let service: IntegrationHealthService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(IntegrationHealthService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('names the connector in the query of every call, never in the path', () => {
    service.getIntegration(SENDER).subscribe();
    service.getHistory(SENDER).subscribe();
    service.probe(SENDER).subscribe();
    service.resync(SENDER).subscribe();
    for (const action of ['detail', 'history', 'probe', 'resync']) {
      const call = http.expectOne((r) => r.url === `/super-admin/integrations/${action}`);
      expect(call.request.params.get('integrationId')).toBe(SENDER);
      call.flush(null);
    }
  });

  it('asks the history of the last 24 hours by default', () => {
    service.getHistory('partner.nhis').subscribe();
    const call = http.expectOne((r) => r.url === '/super-admin/integrations/history');
    expect(call.request.params.get('windowHours')).toBe('24');
    call.flush([]);
  });
});
