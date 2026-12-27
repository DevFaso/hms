import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { StaffSchedulingService } from './staff-scheduling.service';

describe('StaffSchedulingService: cancelling a leave', () => {
  let service: StaffSchedulingService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(StaffSchedulingService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('sends the state shown and the act confirmed, so the server can refuse another act', () => {
    // Review of #1870: the server acts on its own date; it is told what the person confirmed.
    service.cancelLeave('l1', 'APPROVED', 'END_EARLY').subscribe();

    const request = http.expectOne((req) => req.url === '/staff/scheduling/leaves/l1/cancel');
    expect(request.request.method).toBe('PATCH');
    expect(request.request.params.get('expectedStatus')).toBe('APPROVED');
    expect(request.request.params.get('expectedKind')).toBe('END_EARLY');
    request.flush({});
  });
});
