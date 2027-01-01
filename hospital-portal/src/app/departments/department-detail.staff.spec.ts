import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { DepartmentDetailComponent } from './department-detail';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { roleContextStub } from '../testing/role-context.stub';
import { NavAccessService } from '../core/nav-access.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The staff tab read `res.staff` with {name, email, active}; the backend's
 * DepartmentWithStaffDTO sends `staffMembers` of StaffMinimalDTO {id,
 * fullName, jobTitle}, so the tab was always empty. Asserted through the DOM
 * in French: the job title is an enum token and must render translated.
 */
describe('DepartmentDetailComponent — staff tab', () => {
  let fixture: ComponentFixture<DepartmentDetailComponent>;
  let http: HttpTestingController;

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;

  function open(
    withStaff: object,
    opts: { sidebar?: string[]; dept?: object; stats?: object } = {},
  ): void {
    TestBed.configureTestingModule({
      imports: [DepartmentDetailComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: new Map([['id', 'd-1']]) } } },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_DOCTOR'],
          }),
        },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PORTAL: { ENUM: { JOB_TITLE: { NURSE: 'Infirmier(ère)' } } },
      DEPARTMENTS: {
        NO_STAFF_ASSIGNED: 'Aucun personnel affecté',
        HEAD_NOT_ASSIGNED: 'Non désigné',
        DOCTORS: 'Médecins',
        NURSES: 'Infirmiers et infirmières',
        TOTAL_STAFF: 'Personnel total',
      },
    });
    if (opts.sidebar) TestBed.inject(NavAccessService).publish(opts.sidebar);
    fixture = TestBed.createComponent(DepartmentDetailComponent);
    http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();
    http
      .expectOne('/departments/d-1')
      .flush(opts.dept ?? { id: 'd-1', name: 'Pédiatrie', active: true });
    http.expectOne('/departments/d-1/with-staff').flush(withStaff);
    http
      .expectOne('/departments/d-1/stats')
      .flush(opts.stats ?? { totalStaff: 1, totalDoctors: 0, totalNurses: 1 });
    fixture.componentInstance.setTab('staff');
    fixture.detectChanges();
  }

  afterEach(() => http.verify());

  it('lists staffMembers with their full name and translated job title', () => {
    open({
      departmentId: 'd-1',
      departmentName: 'Pédiatrie',
      staffMembers: [
        { id: 's-1', fullName: 'Awa Traoré', jobTitle: 'NURSE' },
        { id: 's-2', fullName: 'Idrissa Sawadogo', jobTitle: null },
      ],
    });

    const rows = Array.from(host().querySelectorAll('.data-table tbody tr')).map((tr) =>
      Array.from(tr.querySelectorAll('td')).map((td) => td.textContent?.trim()),
    );
    expect(rows).toEqual([
      ['Awa Traoré', 'Infirmier(ère)'],
      ['Idrissa Sawadogo', '—'],
    ]);
  });

  it('shows the empty state when the department has no staff', () => {
    open({ departmentId: 'd-1', staffMembers: [] });
    expect(host().querySelector('.data-table')).toBeNull();
    expect(host().querySelector('.empty-state h3')?.textContent?.trim()).toBe(
      'Aucun personnel affecté',
    );
  });

  // QA D6301 (r94): a department's staff open their record, where the role may open /staff.
  it('links each member to their staff record when the sidebar offers /staff', () => {
    open(
      {
        departmentId: 'd-1',
        staffMembers: [{ id: 's-1', fullName: 'Awa Traoré', jobTitle: 'NURSE' }],
      },
      { sidebar: ['/staff', '/departments'] },
    );
    const link = host().querySelector<HTMLAnchorElement>('.data-table tbody a');
    expect(link?.getAttribute('href')).toBe('/staff/s-1');
  });

  it('shows the name without a link to a role that cannot open /staff', () => {
    open(
      {
        departmentId: 'd-1',
        staffMembers: [{ id: 's-1', fullName: 'Awa Traoré', jobTitle: 'NURSE' }],
      },
      { sidebar: ['/departments'] },
    );
    expect(host().querySelector('.data-table tbody a')).toBeNull();
    expect(host().querySelector('.data-table tbody td')?.textContent?.trim()).toBe('Awa Traoré');
  });

  // QA D6306 (r94): the head reads « Non désigné » when blank, and every tile shows the server's counts.
  it('names an unassigned head and shows the counts the server sends', () => {
    open(
      { departmentId: 'd-1', staffMembers: [] },
      {
        dept: { id: 'd-1', name: 'Laboratoire', active: true, headOfDepartmentName: '' },
        stats: { totalStaff: 5, totalDoctors: 0, totalNurses: 2 },
      },
    );
    fixture.componentInstance.setTab('overview');
    fixture.detectChanges();
    expect(host().textContent).toContain('Non désigné');
    const values = Array.from(host().querySelectorAll('.stat-item .stat-value')).map((e) =>
      e.textContent?.trim(),
    );
    expect(values).toEqual(['5', '0', '2']);
    fixture.componentInstance.setTab('stats');
    fixture.detectChanges();
    const cards = Array.from(host().querySelectorAll('.stat-card h4')).map((e) =>
      e.textContent?.trim(),
    );
    expect(cards).toEqual(['5', '0', '2']);
  });
});
