import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { RoleContextService } from '../../core/role-context.service';
import { HospitalOfPipe } from './hospital-of.pipe';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * QA r82 D5152 (« cards that do not name their hospital »): a catalogue or stock row names its
 * hospital in the super-admin's global view, where rows of every hospital are listed together,
 * and nowhere else.
 */
describe('HospitalOfPipe (QA r82 D5152)', () => {
  let http: HttpTestingController;

  function pipeFor(roles: string[], hospitalScope: boolean): HospitalOfPipe {
    TestBed.configureTestingModule({
      imports: [TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        {
          provide: RoleContextService,
          useValue: {
            hasAnyActiveRoleExactly: (wanted: string[]) => wanted.some((r) => roles.includes(r)),
            hasHospitalScope: () => hospitalScope,
          },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    return TestBed.runInInjectionContext(() => new HospitalOfPipe());
  }

  afterEach(() => http.verify());

  it('names the hospital of a row in the global view, once the hospitals are read', () => {
    const pipe = pipeFor(['ROLE_SUPER_ADMIN'], false);

    expect(pipe.transform('h-1')).toBe('PHARMACY.CATALOG_SCOPE.HOSPITAL_UNNAMED');
    http
      .expectOne((r) => r.url === '/hospitals')
      .flush([{ id: 'h-1', name: 'Hôpital A (FICTIF)' }]);
    expect(pipe.transform('h-1')).toBe('Hôpital A (FICTIF)');
    // Read once.
    expect(pipe.transform('h-1')).toBe('Hôpital A (FICTIF)');
    http.expectNone((r) => r.url === '/hospitals');
  });

  it('names a row with no hospital with the key given, in the global view only', () => {
    const pipe = pipeFor(['ROLE_SUPER_ADMIN'], false);
    expect(pipe.transform(null, 'LAB_TEST_CONFIG.PLATFORM_DEFINITION')).toBe(
      'LAB_TEST_CONFIG.PLATFORM_DEFINITION',
    );
    expect(pipe.transform(null)).toBe('');
  });

  it('names nothing at one hospital: every row is that hospital’s', () => {
    const pipe = pipeFor(['ROLE_SUPER_ADMIN'], true);
    expect(pipe.transform('h-1')).toBe('');
    expect(pipe.transform(null, 'LAB_TEST_CONFIG.PLATFORM_DEFINITION')).toBe('');
    http.expectNone((r) => r.url === '/hospitals');
  });

  it('names nothing for a hospital user', () => {
    const pipe = pipeFor(['ROLE_PHARMACIST'], false);
    expect(pipe.transform('h-1')).toBe('');
    http.expectNone((r) => r.url === '/hospitals');
  });
});
