import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { HospitalService } from './hospital.service';

describe('HospitalService current hospital', () => {
  it('preserves the effective time zone returned for staff', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const service = TestBed.inject(HospitalService);
    const http = TestBed.inject(HttpTestingController);
    let zone: string | null | undefined;
    service.getMyHospitalAsResponse().subscribe((hospital) => (zone = hospital.effectiveTimeZone));
    http
      .expectOne('/me/hospital')
      .flush({ id: 'h1', name: 'Hospital', timeZone: 'America/New_York' });
    expect(zone).toBe('America/New_York');
    http.verify();
  });
});
