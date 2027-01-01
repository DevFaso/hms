import { signal } from '@angular/core';
import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { Observable, Subject, of, throwError } from 'rxjs';
import { PatientListComponent } from './patient-list';
import { PatientService, PatientResponse } from '../services/patient.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('PatientListComponent directory', () => {
  let patients: jasmine.SpyObj<PatientService>;
  let hospitals: jasmine.SpyObj<HospitalService>;
  let toast: jasmine.SpyObj<ToastService>;
  let permission: jasmine.Spy;
  let superAdmin: ReturnType<typeof signal<boolean>>;
  let iuAllowed: ReturnType<typeof signal<boolean>>;
  const row = (overrides: Partial<PatientResponse> = {}): PatientResponse => ({
    id: 'cdx-1',
    firstName: 'Cdx',
    lastName: 'Example',
    hospitalId: 'h1',
    active: true,
    ...overrides,
  });
  beforeEach(() => {
    patients = jasmine.createSpyObj('PatientService', [
      'list',
      'searchNationalUniqueId',
      'searchNationalHealthCode',
    ]);
    patients.searchNationalHealthCode.and.returnValue(of([]));
    patients.searchNationalUniqueId.and.returnValue(of([]));
    patients.list.and.returnValue(
      of([
        row(),
        row({
          id: 'cdx-2',
          lastName: 'Second',
          hospitalId: 'h2',
          active: false,
          email: 'cdx@example.test',
        }),
      ]),
    );
    hospitals = jasmine.createSpyObj('HospitalService', ['list', 'getMyHospitalAsResponse']);
    hospitals.list.and.returnValue(
      of([
        { id: 'h1', name: 'Cdx Hospital' },
        { id: 'h2', name: 'Cdx Clinic' },
      ] as HospitalResponse[]),
    );
    hospitals.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'Cdx Hospital' } as HospitalResponse),
    );
    toast = jasmine.createSpyObj('ToastService', ['error']);
    permission = jasmine.createSpy('hasPermission').and.returnValue(true);
    superAdmin = signal(true);
    iuAllowed = signal(true);
    TestBed.configureTestingModule({
      imports: [PatientListComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: PatientService, useValue: patients },
        { provide: HospitalService, useValue: hospitals },
        { provide: PermissionService, useValue: { hasPermission: permission } },
        {
          provide: RoleContextService,
          // hasAnyActiveRole: the RCPT-CLIN front-desk check (blood type column and filter).
          useValue: {
            isSuperAdmin: superAdmin,
            effectiveHospitalIdForRequest: () => null,
            scopeToHospital: () => undefined,
            hasAnyActiveRole: () => false,
            hasAnyActiveRoleExactly: () => iuAllowed(),
          },
        },
        { provide: ToastService, useValue: toast },
      ],
    });
  });
  const make = () => TestBed.createComponent(PatientListComponent);

  it('describes name search with the word-prefix hint', () => {
    const fixture = make();
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const hint = root.querySelector('#patient-name-search-help');
    expect(hint?.textContent).toContain('COMMON.NAME_WORD_PREFIX_HINT');
    expect(root.querySelector('[aria-describedby="patient-name-search-help"]')).not.toBeNull();
  });

  it('applies a valid hospital from a directory link before loading', () => {
    const hospitalId = '11111111-1111-4111-8111-111111111111';
    const route = TestBed.inject(ActivatedRoute);
    spyOnProperty(route.snapshot, 'queryParamMap', 'get').and.returnValue(
      convertToParamMap({ hospitalId }),
    );
    const ctx = TestBed.inject(RoleContextService);
    const apply = spyOn(ctx, 'scopeToHospital');
    patients.list.and.callFake(() => {
      expect(apply).toHaveBeenCalledOnceWith(hospitalId);
      return of([]);
    });
    const fixture = make();
    fixture.detectChanges();
    expect(patients.list).toHaveBeenCalled();
    fixture.destroy();
  });

  it('carries the selected hospital to the patient record, or uses the patient hospital in global view', () => {
    const fixture = make();
    const ctx = TestBed.inject(RoleContextService);
    const selected = '11111111-1111-4111-8111-111111111111';
    const registered = '22222222-2222-4222-8222-222222222222';
    const effective = spyOn(ctx, 'effectiveHospitalIdForRequest').and.returnValue(selected);
    expect(fixture.componentInstance.recordQuery(row({ hospitalId: registered }))).toEqual({
      hospitalId: selected,
    });
    fixture.detectChanges();
    const link = (fixture.nativeElement as HTMLElement).querySelector<HTMLAnchorElement>(
      'a[href^="/patients/cdx-1"]',
    );
    expect(link?.getAttribute('href')).toContain(`hospitalId=${selected}`);
    effective.and.returnValue(null);
    expect(fixture.componentInstance.recordQuery(row({ hospitalId: registered }))).toEqual({
      hospitalId: registered,
    });
    expect(
      fixture.componentInstance.recordQuery(
        row({ hospitalId: '00000000-0000-0000-0000-000000000000' }),
      ),
    ).toBeNull();
    superAdmin.set(false);
    expect(fixture.componentInstance.recordQuery(row({ hospitalId: registered }))).toBeNull();
    fixture.destroy();
  });

  it('D2521 finds a listed patient by the exact IU endpoint without losing leading zeros', fakeAsync(() => {
    patients.searchNationalUniqueId.and.returnValue(of([row({ id: 'cdx-2' })]));
    const fixture = make();
    fixture.detectChanges();
    fixture.componentInstance.onSearchChange('0012 3456 7890');
    tick(300);
    expect(patients.searchNationalUniqueId).toHaveBeenCalledOnceWith('001234567890');
    expect(fixture.componentInstance.filtered().map((patient) => patient.id)).toEqual(['cdx-2']);
    expect(fixture.componentInstance.patients().length).toBe(2);
    fixture.destroy();
  }));

  it('ignores an old IU response immediately when the typed term changes, before debounce', fakeAsync(() => {
    const delayed = new Subject<PatientResponse[]>();
    patients.searchNationalUniqueId.and.returnValue(delayed);
    const fixture = make();
    fixture.detectChanges();
    fixture.componentInstance.onSearchChange('001234567890');
    tick(300);
    fixture.componentInstance.onSearchChange('Second');
    delayed.next([row()]);
    expect(fixture.componentInstance.filtered()).toEqual([]);
    tick(300);
    expect(fixture.componentInstance.filtered().map((patient) => patient.id)).toEqual(['cdx-2']);
    fixture.destroy();
  }));

  it('never calls the protected IU endpoint for a disallowed role, and ignores a response after permission loss', fakeAsync(() => {
    const delayed = new Subject<PatientResponse[]>();
    patients.searchNationalUniqueId.and.returnValue(delayed);
    const fixture = make();
    fixture.detectChanges();
    iuAllowed.set(false);
    fixture.componentInstance.onSearchChange('001234567890');
    tick(300);
    expect(patients.searchNationalUniqueId).not.toHaveBeenCalled();
    iuAllowed.set(true);
    fixture.componentInstance.onSearchChange('001234567890');
    tick(300);
    iuAllowed.set(false);
    delayed.next([row()]);
    expect(fixture.componentInstance.filtered()).toEqual([]);
    fixture.destroy();
  }));

  it('r96: without the patient-record capability the directory is read; no registration link', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    const fixture = make();
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('tbody tr').length).toBe(2);
    expect(el.querySelector('.page-actions a')).toBeNull();
    expect(el.querySelector('a[href="/patients/new"]')).toBeNull();
  });

  it('r96: the name-search help sits in the card padding, under the search field', () => {
    const fixture = make();
    fixture.detectChanges();
    const hint = (fixture.nativeElement as HTMLElement).querySelector('#patient-name-search-help');
    expect(hint?.classList.contains('search-hint')).toBeTrue();
  });

  it('renders four registration metrics, grouped contacts and the existing chart destination', () => {
    const fixture = make();
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('.summary-card').length).toBe(4);
    expect(el.querySelectorAll('tbody tr').length).toBe(2);
    expect(el.querySelector('.action-link')?.getAttribute('href')).toBe('/patients/cdx-1');
    expect(el.querySelector('.page-actions a')?.getAttribute('href')).toBe('/patients/new');
    expect(el.querySelector('.contact-secondary')?.textContent).toContain('cdx@example.test');
    expect(permission).toHaveBeenCalledWith('Register Patients');
  });

  it('keeps registration permission and the non-admin hospital lookup intact', () => {
    permission.and.returnValue(false);
    superAdmin.set(false);
    const fixture = make();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.page-actions a')).toBeNull();
    expect(hospitals.list).not.toHaveBeenCalled();
    expect(hospitals.getMyHospitalAsResponse).toHaveBeenCalledTimes(1);
    expect(patients.list).toHaveBeenCalledWith();
  });

  it('QA R117-P-01: asks the server who is registered at the hospital, and shows them all', () => {
    // Registered at both hospitals: their row carries the first one only.
    const shared = row({ id: 'shared', hospitalId: 'h1', active: false });
    patients.list.and.callFake((hospitalId?: string) =>
      of(hospitalId === 'h2' ? [shared, row({ id: 'cdx-2', hospitalId: 'h2' })] : [row(), shared]),
    );
    const c = make().componentInstance;
    c.loadPatients();
    c.hospitalFilter = 'h2';
    c.onHospitalChange();
    expect(patients.list.calls.mostRecent().args).toEqual(['h2']);
    expect(c.directoryMetrics.find((m) => m.id === 'all')?.count).toBe(2);
    c.selectMetric('inactive');
    expect(c.hospitalFilter).toBe('h2');
    expect(c.filtered().map((p) => p.id)).toEqual(['shared']);
    expect(patients.list).toHaveBeenCalledTimes(2);
    c.removeFilter('hospital');
    expect(patients.list.calls.mostRecent().args).toEqual([]);
    c.hospitalFilter = 'h2';
    c.onHospitalChange();
    c.clearFilters();
    expect(patients.list.calls.mostRecent().args).toEqual([]);
    expect(c.filtered().map((p) => p.id)).toEqual(['cdx-1', 'shared']);
  });

  it('QA R117-P-02: names the one hospital listed instead of offering a filter that contradicts it', () => {
    const effective = spyOn(
      TestBed.inject(RoleContextService),
      'effectiveHospitalIdForRequest',
    ).and.returnValue('h2');
    const fixture = make();
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('[data-testid="listed-hospital"]')?.textContent).toContain(
      'Cdx Clinic',
    );
    expect(root.querySelector('#directoryHospital')).toBeNull();
    fixture.destroy();

    effective.and.returnValue(null);
    const all = make();
    all.detectChanges();
    expect(all.nativeElement.querySelector('#directoryHospital')).not.toBeNull();
    expect(all.nativeElement.querySelector('[data-testid="listed-hospital"]')).toBeNull();
    all.destroy();
  });

  it('marks all loaded records selected only without extra facets and resets them on metric click', () => {
    const fixture = make();
    fixture.detectChanges();
    const c = fixture.componentInstance;
    const all = (): HTMLButtonElement => fixture.nativeElement.querySelector('[data-metric="all"]');
    patients.list.and.returnValue(of([row()]));
    c.hospitalFilter = 'h1';
    c.onHospitalChange();
    fixture.detectChanges();
    expect(all().getAttribute('aria-pressed')).toBe('true');
    for (const facet of ['searchTerm', 'genderFilter', 'bloodTypeFilter'] as const) {
      c[facet] = facet === 'searchTerm' ? 'Second' : facet === 'genderFilter' ? 'FEMALE' : 'O+';
      c.onFilterChange();
      fixture.detectChanges();
      expect(all().getAttribute('aria-pressed')).toBe('false');
      all().click();
      fixture.detectChanges();
      expect(c[facet]).toBe('');
      expect(c.hospitalFilter).toBe('h1');
      expect(c.filtered().map((p) => p.id)).toEqual(['cdx-1']);
      expect(all().getAttribute('aria-pressed')).toBe('true');
    }
  });

  it('renders the shared local phone grouping and preserves other country numbers', () => {
    patients.list.and.returnValue(
      of([
        row({ phoneNumberPrimary: '+22670202020' }),
        row({ id: 'secondary', phoneNumberSecondary: '+22670112233' }),
        row({ id: 'foreign', phoneNumberPrimary: '+33123456789' }),
      ]),
    );
    const fixture = TestBed.createComponent(PatientListComponent);
    fixture.detectChanges();
    const numbers = Array.from(
      fixture.nativeElement.querySelectorAll('.contact-primary') as NodeListOf<HTMLElement>,
    ).map((el) => el.textContent?.replace(/\s/g, ' ').trim());
    expect(numbers).toEqual(['+226 70 20 20 20', '+226 70 11 22 33', '+33123456789']);
  });

  it('treats either phone or email as contact, including phone-first and secondary-only records', () => {
    const c = make().componentInstance;
    c.patients.set([
      row({ id: 'none', email: '  ', phoneNumberPrimary: ' ' }),
      row({ id: 'primary', phoneNumberPrimary: '123' }),
      row({ id: 'secondary', phoneNumberSecondary: '456' }),
      row({ id: 'email', email: 'cdx@example.test' }),
    ]);
    c.selectMetric('no-contact');
    expect(c.filtered().map((p) => p.id)).toEqual(['none']);
    expect(c.directoryMetrics.find((m) => m.id === 'no-contact')?.count).toBe(1);
    expect(c.activeFilterCount).toBe(1);
    c.removeFilter('contact');
    expect(c.filtered().length).toBe(4);
  });

  it('searches full names, MRNs and secondary phones with combined facets', () => {
    const c = make().componentInstance;
    c.patients.set([
      row({
        middleName: 'Test',
        mrn: 'CDX123',
        phoneNumberSecondary: '778899',
        gender: 'FEMALE',
        bloodType: 'O+',
      }),
      row({ id: 'other' }),
    ]);
    c.genderFilter = 'FEMALE';
    c.bloodTypeFilter = 'O+';
    c.statusFilter = 'active';
    for (const term of ['Cdx Test Example', 'Cdx Example', 'Example Cdx', 'cdx123', '778899']) {
      c.searchTerm = term;
      c.applyFilter();
      expect(c.filtered().map((p) => p.id)).toEqual(['cdx-1']);
    }
  });

  it('QA D3901: filters on the laboratory group, not the typed one behind it', () => {
    const c = make().componentInstance;
    c.patients.set([
      row({
        id: 'lab-b',
        bloodType: 'A+',
        bloodGroup: { declared: 'A+', confirmed: 'B+', discrepancy: true },
      }),
      row({ id: 'typed-a', bloodType: 'A+' }),
    ]);
    c.bloodTypeFilter = 'B+';
    c.applyFilter();
    expect(c.filtered().map((p) => p.id)).toEqual(['lab-b']);
    c.bloodTypeFilter = 'A+';
    c.applyFilter();
    expect(c.filtered().map((p) => p.id)).toEqual(['typed-a']);
  });

  it('displays a secondary phone when the primary is blank and suppresses blank contact lines', () => {
    patients.list.and.returnValue(
      of([
        row({ phoneNumberPrimary: ' ', phoneNumberSecondary: ' 456 ', email: ' ' }),
        row({ id: 'blank', phoneNumberPrimary: ' ', email: ' ' }),
      ]),
    );
    const fixture = make();
    fixture.detectChanges();
    const cells: NodeListOf<HTMLElement> = fixture.nativeElement.querySelectorAll('.contact-cell');
    expect(cells[0].querySelector('.contact-primary')?.textContent?.trim()).toBe('456');
    expect(cells[0].querySelector('.contact-secondary')).toBeNull();
    expect(cells[0].querySelector('.contact-missing')).toBeNull();
    expect(cells[1].querySelector('.contact-primary')).toBeNull();
    expect(cells[1].querySelector('.contact-secondary')).toBeNull();
    expect(cells[1].querySelector('.contact-missing')).not.toBeNull();
  });

  it('renders the retry state; metrics wait only on the request in flight (QA D1124)', () => {
    patients.list.and.returnValue(throwError(() => new Error('offline')));
    const fixture = make();
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('.load-error')?.getAttribute('role')).toBe('alert');
    // A failed load is said by the alert; the cards show "—" and stay pressable.
    const cards = [...el.querySelectorAll<HTMLButtonElement>('.summary-card')];
    expect(cards.every((b) => !b.disabled)).toBeTrue();
    expect(
      cards.every((b) => b.querySelector('.card-value')?.textContent?.trim() === '—'),
    ).toBeTrue();
    expect(toast.error).not.toHaveBeenCalled();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      PATIENTS: { MATCHING_RECORDS: '{{count}} dossiers correspondants' },
    });
    translate.use('fr').subscribe();
    const pending = new Subject<PatientResponse[]>();
    patients.list.and.returnValue(pending);
    el.querySelector<HTMLButtonElement>('.load-error button')!.click();
    fixture.detectChanges();
    expect(patients.list).toHaveBeenCalledTimes(2);
    expect(el.querySelector('.loading-state')).not.toBeNull();
    expect(
      [...el.querySelectorAll<HTMLButtonElement>('.summary-card')].every((b) => b.disabled),
    ).toBeTrue();
    pending.next([row()]);
    fixture.detectChanges();
    expect(el.querySelector('.load-error')).toBeNull();
    expect(
      [...el.querySelectorAll<HTMLButtonElement>('.summary-card')].every((b) => !b.disabled),
    ).toBeTrue();
  });

  it('cancels a superseded list request', () => {
    const pending = new Subject<PatientResponse[]>();
    const cancelled = jasmine.createSpy('cancelled');
    patients.list.and.returnValue(
      new Observable<PatientResponse[]>((subscriber) => {
        const subscription = pending.subscribe(subscriber);
        return () => {
          subscription.unsubscribe();
          cancelled();
        };
      }),
    );
    const c = make().componentInstance;
    c.loadPatients();
    patients.list.and.returnValue(of([row()]));
    c.loadPatients();
    expect(cancelled).toHaveBeenCalledTimes(1);
    expect(c.filtered().length).toBe(1);
  });

  it('reapplies a repeated search after clearing a metric without an extra request', fakeAsync(() => {
    const fixture = make();
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.onSearchChange('Second');
    tick(300);
    expect(c.filtered().length).toBe(1);
    c.selectMetric('all');
    expect(c.filtered().length).toBe(2);
    c.onSearchChange('Second');
    tick(300);
    expect(c.filtered().map((p) => p.id)).toEqual(['cdx-2']);
    expect(patients.list).toHaveBeenCalledTimes(1);
  }));

  it('clamps pagination after a smaller reload and resets pages when page size changes', () => {
    const c = make().componentInstance;
    c.patients.set(Array.from({ length: 45 }, (_, i) => row({ id: `cdx-${i}` })));
    c.applyFilter();
    c.goToPage(2);
    expect(c.pagedFiltered.length).toBe(5);
    c.loadPatients();
    expect(c.currentPage()).toBe(0);
    expect(c.pagedFiltered.length).toBe(2);
    c.changePageSize(10);
    expect(c.pageSize).toBe(10);
    c.changePageSize(0);
    expect(c.pageSize).toBe(10);
  });

  it('discards stale responses and errors and clears a current failed reload', () => {
    const c = make().componentInstance;
    const old = new Subject<PatientResponse[]>();
    const current = new Subject<PatientResponse[]>();
    patients.list.and.returnValues(old, current);
    c.loadPatients();
    c.loadPatients();
    current.next([row({ id: 'new' })]);
    old.next([row({ id: 'old' })]);
    old.error(new Error('stale'));
    expect(c.patients().map((p) => p.id)).toEqual(['new']);
    expect(c.loadError()).toBeFalse();
    expect(toast.error).not.toHaveBeenCalled();
    patients.list.and.returnValue(throwError(() => new Error('offline')));
    c.loadPatients();
    expect(c.patients()).toEqual([]);
    expect(c.filtered()).toEqual([]);
    expect(c.loadError()).toBeTrue();
    patients.list.and.returnValue(of([row()]));
    c.loadPatients();
    expect(c.loadError()).toBeFalse();
  });

  it('stops a pending list from updating the destroyed page', () => {
    const fixture = make();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      PATIENTS: { MATCHING_RECORDS: '{{count}} dossiers correspondants' },
    });
    translate.use('fr').subscribe();
    const pending = new Subject<PatientResponse[]>();
    patients.list.and.returnValue(pending);
    fixture.detectChanges();
    fixture.destroy();
    pending.next([row()]);
    expect(fixture.componentInstance.patients()).toEqual([]);
  });

  it('keeps the matching count unknown during loading and failure, then accepts a real empty result', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      PATIENTS: { MATCHING_RECORDS: '{{count}} dossiers correspondants' },
    });
    translate.use('fr').subscribe();
    const pending = new Subject<PatientResponse[]>();
    patients.list.and.returnValue(pending);
    const fixture = make();
    fixture.detectChanges();
    const status = () =>
      fixture.nativeElement.querySelector('.directory-heading [role="status"]') as HTMLElement;
    expect(status().textContent).toContain('—');
    pending.error(new Error('timeout'));
    fixture.detectChanges();
    expect(status().textContent).toContain('—');
    patients.list.and.returnValue(of([]));
    fixture.componentInstance.loadPatients();
    fixture.detectChanges();
    expect(status().textContent).toContain('0 dossiers correspondants');
  });

  it('sorts without mutating the response and resets pagination', () => {
    const c = make().componentInstance;
    c.loadPatients();
    c.sort('name');
    expect(c.filtered().map((p) => p.id)).toEqual(['cdx-2', 'cdx-1']);
    expect(c.patients().map((p) => p.id)).toEqual(['cdx-1', 'cdx-2']);
    c.sort('mrn');
    expect(c.sortDir()).toBe('asc');
    expect(c.currentPage()).toBe(0);
  });

  it('#1247: the card-mode « Trier par » drives the same sort as the headers', () => {
    const c = make().componentInstance;
    c.loadPatients();
    c.currentPage.set(1);
    c.onCardSort({ field: 'name', direction: 'desc' });
    expect(c.sortField()).toBe('name');
    expect(c.sortDir()).toBe('desc');
    expect(c.currentPage()).toBe(0);
    expect(c.filtered().map((p) => p.id)).toEqual(['cdx-2', 'cdx-1']);
    // A header click afterwards continues from the control's state.
    c.sort('name');
    expect(c.sortDir()).toBe('asc');
    // A field the headers do not sort by is ignored.
    c.onCardSort({ field: 'bloodType', direction: 'desc' });
    expect(c.sortField()).toBe('name');
    expect(c.sortDir()).toBe('asc');
  });

  it('#1247: the card-mode sort offers exactly the sortable headers', () => {
    const fixture = make();
    fixture.componentInstance.loadPatients();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const headerCount = el.querySelectorAll('thead th[aria-sort]').length;
    expect(headerCount).toBeGreaterThan(0);
    expect(el.querySelectorAll('app-card-sort option').length).toBe(headerCount);
  });
});
