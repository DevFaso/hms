import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { UrgentRegisterAccessService } from './urgent-register-access.service';

/** QA D6007 (r94): the menu offers the register to a doctor only on the server's answer. */
describe('UrgentRegisterAccessService', () => {
  let service: UrgentRegisterAccessService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(UrgentRegisterAccessService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('is closed until the server says the register opens', () => {
    expect(service.canRead()).toBeFalse();
    service.load('h-1');
    http.expectOne('/urgent-alerts/incidents/access').flush({ canRead: true });
    expect(service.canRead()).toBeTrue();
  });

  it('stays closed for a doctor who is not the médecin-chef', () => {
    service.load('h-1');
    http.expectOne('/urgent-alerts/incidents/access').flush({ canRead: false });
    expect(service.canRead()).toBeFalse();
  });

  it('asks once per hospital, and again when the acting hospital changes', () => {
    service.load('h-1');
    http.expectOne('/urgent-alerts/incidents/access').flush({ canRead: true });
    service.load('h-1');
    http.expectNone('/urgent-alerts/incidents/access');
    service.load('h-2');
    expect(service.canRead()).toBeFalse();
    http.expectOne('/urgent-alerts/incidents/access').flush({ canRead: false });
    expect(service.canRead()).toBeFalse();
  });

  it('hides the entry on a failed read and asks again next time', () => {
    service.load('h-1');
    http
      .expectOne('/urgent-alerts/incidents/access')
      .flush(null, { status: 500, statusText: 'Server Error' });
    expect(service.canRead()).toBeFalse();
    service.load('h-1');
    http.expectOne('/urgent-alerts/incidents/access').flush({ canRead: true });
    expect(service.canRead()).toBeTrue();
  });
});
