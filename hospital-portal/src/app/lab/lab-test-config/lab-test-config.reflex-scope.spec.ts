import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';

import { LabTestConfigComponent } from './lab-test-config';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { roleContextStub } from '../../testing/role-context.stub';
import { LabReflexRule } from '../../services/lab.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * A reflex rule is maintained where its trigger test is defined: a rule on a
 * shared test by a super-admin only, a rule on a hospital's test by the lab
 * acting at that hospital. Controls the caller cannot use are not offered, and
 * a refusal reads as one.
 */
describe('LabTestConfigComponent - who maintains a reflex rule', () => {
  let fixture: ComponentFixture<LabTestConfigComponent>;
  let component: LabTestConfigComponent;
  let httpMock: HttpTestingController;

  const definition = (id: string, hospitalId: string | null) => ({
    id,
    hospitalId,
    testCode: id.toUpperCase(),
    testName: `Test ${id}`,
    description: '',
    category: 'Hematology',
    sampleType: 'Blood',
    unit: '',
    isActive: true,
    approvalStatus: 'ACTIVE',
    referenceRanges: [],
  });
  const catalogue = [
    definition('shared', null),
    definition('mine', 'h-1'),
    definition('mine2', 'h-1'),
  ];

  const rule = (id: string, triggerHospitalId: string | null): LabReflexRule => ({
    id,
    triggerTestDefinitionId: triggerHospitalId ? 'mine' : 'shared',
    triggerTestDefinitionName: 'Trigger',
    triggerHospitalId,
    condition: '{"severityFlag":"ABNORMAL"}',
    reflexTestDefinitionId: 'shared',
    reflexTestDefinitionName: 'Ordered',
    active: true,
    description: null,
    createdAt: '',
    updatedAt: '',
  });

  function setup(superAdmin: boolean, hospitalId: string | null, roles: string[]): void {
    TestBed.configureTestingModule({
      imports: [LabTestConfigComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: RoleContextService,
          useValue: roleContextStub({ superAdmin, hospitalId, roles }),
        },
      ],
    });
    fixture = TestBed.createComponent(LabTestConfigComponent);
    component = fixture.componentInstance;
    httpMock = TestBed.inject(HttpTestingController);
    fixture.detectChanges();
    httpMock
      .expectOne((r) => r.url.includes('/lab-test-definitions/search'))
      .flush({
        data: { content: catalogue, totalElements: catalogue.length, totalPages: 1, number: 0 },
      });
    httpMock.match((r) => r.url.includes('/assignments')).forEach((r) => r.flush([]));
    fixture.detectChanges();
  }

  function openWith(rules: LabReflexRule[]): HTMLElement {
    component.openReflexRules();
    httpMock
      .expectOne((r) => r.url.endsWith('/lab-reflex-rules'))
      .flush({ data: rules, success: true });
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  const optionValues = (host: HTMLElement, id: string): string[] =>
    Array.from(host.querySelectorAll<HTMLOptionElement>(`#${id} option`))
      .map((o) => o.value)
      .filter((v) => v !== '');

  afterEach(() => {
    // A super-admin in global view also loads the hospital names.
    httpMock.match((r) => r.url.endsWith('/hospitals')).forEach((r) => r.flush([]));
    httpMock.verify();
  });

  it('a lab manager edits their hospital rules, not the shared ones, and triggers on their own tests only', () => {
    setup(false, 'h-1', ['ROLE_LAB_MANAGER']);
    const host = openWith([rule('shared-rule', null), rule('own-rule', 'h-1')]);

    const rows = host.querySelectorAll('.reflex-table tbody tr');
    expect(rows[0].querySelectorAll('button').length).toBe(0);
    expect(rows[1].querySelectorAll('button').length).toBe(2);
    expect(optionValues(host, 'reflexTrigger')).toEqual(['mine', 'mine2']);
  });

  it('a rule orders a shared test or one of its trigger hospital', () => {
    setup(false, 'h-1', ['ROLE_LAB_MANAGER']);
    component.reflexForm.triggerTestDefinitionId = 'mine';
    expect(component.reflexTestOptions().map((d) => d.id)).toEqual(['shared', 'mine', 'mine2']);
    component.reflexForm.triggerTestDefinitionId = 'shared';
    expect(component.reflexTestOptions().map((d) => d.id)).toEqual(['shared']);
  });

  it('a super-admin in global view maintains the shared rules only', () => {
    setup(true, null, ['ROLE_SUPER_ADMIN']);
    expect(component.mayMaintainReflexRule(null)).toBeTrue();
    expect(component.mayMaintainReflexRule('h-1')).toBeFalse();
    expect(component.reflexTriggerOptions().map((d) => d.id)).toEqual(['shared']);
  });

  it('a super-admin who selected a hospital also maintains that hospital rules', () => {
    setup(true, 'h-1', ['ROLE_SUPER_ADMIN']);
    expect(component.mayMaintainReflexRule('h-1')).toBeTrue();
    expect(component.mayMaintainReflexRule('h-2')).toBeFalse();
  });

  it('a technician is offered no write control', () => {
    setup(false, 'h-1', ['ROLE_LAB_TECHNICIAN']);
    expect(component.mayMaintainReflexRule('h-1')).toBeFalse();
    expect(component.mayMaintainReflexRule(null)).toBeFalse();
  });

  it('an opaque 403 on a toggle reads as the reflex-rule refusal, not a save failure', () => {
    setup(false, 'h-1', ['ROLE_LAB_MANAGER']);
    const toast = TestBed.inject(ToastService);
    const error = spyOn(toast, 'error');
    component.toggleReflexRule(rule('own-rule', 'h-1'));
    httpMock
      .expectOne((r) => r.url.endsWith('/lab-reflex-rules/own-rule') && r.method === 'PUT')
      .flush(
        { code: 'ACCESS_DENIED', message: 'Accès refusé' },
        { status: 403, statusText: 'Forbidden' },
      );
    expect(error).toHaveBeenCalledWith('LAB_TEST_CONFIG.REFLEX_FORBIDDEN');
  });

  it('a 403 the server worded is shown as worded', () => {
    setup(false, 'h-1', ['ROLE_LAB_MANAGER']);
    const toast = TestBed.inject(ToastService);
    const error = spyOn(toast, 'error');
    component.toggleReflexRule(rule('own-rule', 'h-1'));
    httpMock
      .expectOne((r) => r.url.endsWith('/lab-reflex-rules/own-rule') && r.method === 'PUT')
      .flush(
        { message: 'Only a super-admin may change it.' },
        { status: 403, statusText: 'Forbidden' },
      );
    expect(error).toHaveBeenCalledWith('Only a super-admin may change it.');
  });
});
