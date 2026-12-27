import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { EligibilityAvailability, EligibilityService } from './eligibility.service';

describe('EligibilityService.availability', () => {
  let service: EligibilityService;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withXhr()), provideHttpClientTesting(), EligibilityService],
    });
    service = TestBed.inject(EligibilityService);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  it('passes the server answer through', () => {
    let seen: EligibilityAvailability | undefined;
    service.availability().subscribe((a) => (seen = a));
    httpMock.expectOne('/eligibility/availability').flush({ available: true, simulated: true });
    expect(seen).toEqual({ available: true, simulated: true });
  });

  it('reads a failed call as unavailable, and asks again the next time', () => {
    let seen: EligibilityAvailability | undefined;
    service.availability().subscribe((a) => (seen = a));
    httpMock
      .expectOne('/eligibility/availability')
      .flush('down', { status: 503, statusText: 'Service Unavailable' });
    expect(seen).toEqual({ available: false, simulated: true });

    service.availability().subscribe((a) => (seen = a));
    httpMock.expectOne('/eligibility/availability').flush({ available: true, simulated: false });
    expect(seen).toEqual({ available: true, simulated: false });
  });

  it('never reads a malformed answer as an available, insurer-backed check', () => {
    let seen: EligibilityAvailability | undefined;
    service.availability().subscribe((a) => (seen = a));
    httpMock.expectOne('/eligibility/availability').flush({});
    expect(seen).toEqual({ available: false, simulated: true });
  });
});
