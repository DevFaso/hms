import { TestBed } from '@angular/core/testing';
import { API_TIMEOUT_PROFILE } from '../core/api-request-timeout';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { SuperAdminGovernanceService } from './super-admin-governance.service';

describe('SuperAdminGovernanceService', () => {
  let service: SuperAdminGovernanceService;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        SuperAdminGovernanceService,
      ],
    });
    service = TestBed.inject(SuperAdminGovernanceService);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  it('POSTs a user import as JSON with embedded CSV', () => {
    service
      .importUsers({ csvContent: 'username,email\nj,j@x.org', forcePasswordChange: true })
      .subscribe((res) => expect(res.imported).toBe(1));
    const req = httpMock.expectOne('/super-admin/users/import');
    expect(req.request.context.get(API_TIMEOUT_PROFILE)).toBe('upload');
    expect(req.request.method).toBe('POST');
    expect(typeof req.request.body.csvContent).toBe('string');
    req.flush({ processed: 1, imported: 1, failed: 0, results: [] });
  });

  it('POSTs a force password reset with identifier lists', () => {
    service
      .forcePasswordReset({ emails: ['a@x.org'], usernames: ['bob'], sendEmail: true })
      .subscribe();
    const req = httpMock.expectOne('/super-admin/users/force-password-reset');
    expect(req.request.body.emails).toEqual(['a@x.org']);
    expect(req.request.body.usernames).toEqual(['bob']);
    req.flush({ requested: 2, succeeded: 2, results: [] });
  });

  it('GETs credential health as a bare array', () => {
    service.credentialHealth().subscribe((rows) => expect(rows.length).toBe(1));
    const req = httpMock.expectOne('/super-admin/credentials/health');
    expect(req.request.method).toBe('GET');
    req.flush([
      {
        userId: 'u1',
        active: true,
        forcePasswordChange: false,
        forceUsernameChange: false,
        mfaEnrolledCount: 0,
        verifiedMfaCount: 0,
        hasPrimaryMfa: false,
        recoveryContactCount: 0,
        verifiedRecoveryContacts: 0,
        hasPrimaryRecoveryContact: false,
        mfaEnrollments: [],
        recoveryContacts: [],
      },
    ]);
  });
});
