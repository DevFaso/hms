import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Subject, of, throwError } from 'rxjs';

import { AppointmentListComponent } from './appointment-list';
import { AppointmentResponse, AppointmentService } from '../services/appointment.service';
import { HospitalService } from '../services/hospital.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function appt(id: string, patientName: string): AppointmentResponse {
  return {
    id,
    patientName,
    staffName: 'Dr Ouédraogo',
    reason: 'Contrôle',
    hospitalName: 'CHU',
    hospitalId: 'h1',
    appointmentDate: '2026-11-03',
    startTime: '09:00',
    status: 'SCHEDULED',
  } as AppointmentResponse;
}

describe('AppointmentListComponent — QA D1322 (round 29): the search asks the server', () => {
  let fixture: ComponentFixture<AppointmentListComponent>;
  let component: AppointmentListComponent;
  let list: jasmine.Spy;

  beforeEach(async () => {
    list = jasmine
      .createSpy('list')
      .and.callFake((filters?: { search?: string }) =>
        of(
          filters?.search
            ? [appt('a2', 'Awa Kaboré')]
            : [appt('a1', 'Boukaré Sawadogo'), appt('a2', 'Awa Kaboré')],
        ),
      );
    await TestBed.configureTestingModule({
      imports: [AppointmentListComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: AppointmentService, useValue: { list } },
        {
          provide: HospitalService,
          useValue: { list: () => of([]), getMyHospitalAsResponse: () => of({ id: 'h1' }) },
        },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
        { provide: RoleContextService, useValue: { isSuperAdmin: () => false } },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(AppointmentListComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('QA r117: a list that could not be read says so with « Réessayer », never « no appointment »', () => {
    list.and.returnValue(throwError(() => ({ status: 504 })));
    const failing = TestBed.createComponent(AppointmentListComponent);
    failing.detectChanges();
    const el = failing.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('appointments-load-failed')).not.toBeNull();
    expect(shown('appointments-empty')).toBeNull();
    expect(el.querySelector('.page-subtitle')?.textContent).not.toContain('0');

    list.and.returnValue(of([appt('a1', 'Patient A')]));
    shown('appointments-load-failed')!.querySelector('button')!.click();
    failing.detectChanges();
    expect(shown('appointments-load-failed')).toBeNull();
    expect(failing.componentInstance.filtered().map((a) => a.id)).toEqual(['a1']);

    // An answer with nothing is the empty state.
    list.and.returnValue(of([]));
    failing.componentInstance.loadAppointments();
    failing.detectChanges();
    expect(shown('appointments-empty')).not.toBeNull();
  });

  it('QA r117: a search the server refused is not « no appointment »; « Réessayer » stays, busy, until the answer lands', fakeAsync(() => {
    let search$ = new Subject<AppointmentResponse[]>();
    list.and.callFake((filters?: { search?: string }) =>
      filters?.search ? search$ : of([appt('a1', 'Patient A')]),
    );
    component.loadAppointments();
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    const header = (): string => el.querySelector('.page-subtitle')?.textContent ?? '';

    component.onSearchChange('zzz');
    tick(300);
    fixture.detectChanges();
    // On its way: the page's own matches (none) are not yet the answer.
    expect(component.searching()).toBeTrue();
    expect(shown('appointments-empty')).toBeNull();
    expect(header()).not.toContain('APPOINTMENTS.APPT_COUNT');

    search$.error({ status: 504 });
    fixture.detectChanges();
    expect(component.filtered()).toEqual([]);
    expect(shown('appointments-load-failed')).not.toBeNull();
    expect(shown('appointments-empty')).toBeNull();
    // Only the search failed: the header still does not count 0 appointments.
    expect(header()).not.toContain('APPOINTMENTS.APPT_COUNT');

    search$ = new Subject<AppointmentResponse[]>();
    const retry = shown('appointments-load-failed')!.querySelector('button')!;
    retry.click();
    tick(300);
    fixture.detectChanges();
    // The retry is in flight: the failure block stays with a busy button, never the empty state.
    expect(shown('appointments-load-failed')).not.toBeNull();
    expect(retry.getAttribute('aria-busy')).toBe('true');
    expect(shown('appointments-empty')).toBeNull();
    expect(header()).not.toContain('APPOINTMENTS.APPT_COUNT');

    search$.next([appt('a9', 'Patient Z')]);
    search$.complete();
    fixture.detectChanges();
    expect(shown('appointments-load-failed')).toBeNull();
    expect(component.filtered().map((a) => a.id)).toEqual(['a9']);
    expect(header()).toContain('APPOINTMENTS.APPT_COUNT');

    // A search that answers with nothing is the empty state.
    search$ = new Subject<AppointmentResponse[]>();
    component.onSearchChange('none');
    tick(300);
    search$.next([]);
    fixture.detectChanges();
    expect(component.searching()).toBeFalse();
    expect(shown('appointments-empty')).not.toBeNull();
  }));

  it('shows both date filters when the list first opens', () => {
    expect(fixture.nativeElement.querySelector('#apptDateFrom')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('#apptDateTo')).not.toBeNull();
  });

  it('offers and applies every appointment status, including arrived and pending', () => {
    const rows = component.filterStatuses.map((status, i) => ({
      ...appt('status-' + i, 'Demo'),
      status,
    }));
    component.appointments.set(rows);
    component.showFilters.set(true);
    fixture.detectChanges();
    const select: HTMLSelectElement = fixture.nativeElement.querySelector('#apptStatus');
    expect(
      Array.from(select.options)
        .slice(1)
        .map((option) => option.value),
    ).toEqual([...component.filterStatuses]);
    for (const row of rows) {
      component.statusFilter = row.status;
      component.onFilterChange();
      expect(component.filtered().map((item) => item.id)).toEqual([row.id]);
    }
  });

  it('shows the hospital column only when the view covers more than one hospital', () => {
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="appointments-hospital-heading"]')).toBeNull();
    component.hospitals.set([{ id: 'h1' }, { id: 'h2' }] as never);
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="appointments-hospital-heading"]')).not.toBeNull();
    expect(host.querySelectorAll('[data-testid="appointments-hospital-cell"]').length).toBe(2);
    component.hospitals.set([{ id: 'h1' }] as never);
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="appointments-hospital-heading"]')).toBeNull();
    expect(host.querySelector('[data-testid="appointments-hospital-cell"]')).toBeNull();
  });

  it('keeps hospital names visible when rows span hospitals but the hospital lookup fails', () => {
    component.hospitals.set([]);
    component.appointments.set([
      appt('a1', 'Patient A'),
      { ...appt('a2', 'Patient B'), hospitalId: 'h2', hospitalName: 'Clinic B' },
    ]);
    component.applyFilter();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="appointments-hospital-heading"]')).not.toBeNull();
    expect(host.querySelectorAll('[data-testid="appointments-hospital-cell"]').length).toBe(2);
  });

  it('shows the hospital column when a server search finds a row at another hospital', fakeAsync(() => {
    component.hospitals.set([]);
    list.and.returnValue(
      of([{ ...appt('a3', 'Other'), hospitalId: 'h2', hospitalName: 'Clinic B' }]),
    );
    component.onSearchChange('Other');
    tick(300);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="appointments-hospital-heading"]'),
    ).not.toBeNull();
    expect(
      fixture.nativeElement.querySelector('[data-testid="appointments-hospital-cell"]')
        ?.textContent,
    ).toContain('Clinic B');
  }));

  it('keeps appointments visible but hides booking when the hospital denies writes', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    expect(component.canCreate).toBeFalse();
    expect(fixture.nativeElement.querySelector('a[href="/appointments/new"]')).toBeNull();
    expect(component.filtered().length).toBeGreaterThan(0);
  });

  it('an MRN, phone, e-mail or birth date finds the row through the server search', fakeAsync(() => {
    for (const term of ['CHW1112', '70291801', '14/08/1979', 'awa.kabore@example.test']) {
      list.calls.reset();
      component.onSearchChange(term);
      tick(300);
      expect(list).toHaveBeenCalledWith({ search: term });
      expect(component.filtered().map((a) => a.id))
        .withContext(term)
        .toEqual(['a2']);
      component.onSearchChange('');
      tick(300);
    }
  }));

  it('a name the page holds still matches, and clearing the term lists everything again', fakeAsync(() => {
    component.onSearchChange('Boukaré');
    tick(300);
    expect(component.filtered().map((a) => a.id)).toContain('a1');
    component.clearFilters();
    tick(300);
    expect(component.filtered().length).toBe(2);
  }));

  it('loader guards: a status, a chip or the search never filters while a date of the row shows a refused day', async () => {
    component.showFilters.set(true);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#apptDateFrom')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const filter = spyOn(component as unknown as { applyFilter(): void }, 'applyFilter');
    component.statusFilter = 'CANCELLED';
    component.onFilterChange();
    component.removeFilter('hospital');
    const searches = list.calls.count();
    component.onSearchChange('abc');
    expect(filter).not.toHaveBeenCalled();
    expect(from.getAttribute('aria-invalid')).toBe('true');
    // The search waits for the dates: a day the field accepts runs it.
    from.value = '01/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(filter).toHaveBeenCalled();
    expect(list.calls.count()).toBeGreaterThanOrEqual(searches);
  });

  it('review of #1687: search A answering after a held search B never shows under B; B runs once the date is typed back', fakeAsync(() => {
    const answerA = new Subject<AppointmentResponse[]>();
    list.and.callFake((filters?: { search?: string }) =>
      filters?.search === 'alpha'
        ? answerA
        : of(filters?.search ? [appt('b1', 'Patient Beta')] : [appt('a1', 'Patient Alpha')]),
    );
    component.showFilters.set(true);
    fixture.detectChanges();
    tick();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#apptDateFrom')!;
    const type = (text: string) => {
      from.value = text;
      from.dispatchEvent(new Event('input', { bubbles: true }));
      fixture.detectChanges();
    };
    type('01/02/2026');
    tick();
    component.onSearchChange('alpha');
    tick(300);
    expect(list).toHaveBeenCalledWith({ search: 'alpha' });
    // A is in flight; a refused date, then B typed: B waits, A's answer is no longer wanted.
    type('31/02/2026');
    component.onSearchChange('beta');
    answerA.next([appt('a1', 'Patient Alpha')]);
    answerA.complete();
    expect(component.filtered().some((r) => r.id === 'a1' && component.searchTerm === 'beta'))
      .withContext("A's server matches under B")
      .toBeFalse();
    expect(list).not.toHaveBeenCalledWith({ search: 'beta' });
    // Typed back to the day the model already holds: no model change, yet B runs, once.
    type('01/02/2026');
    tick(300);
    expect(list.calls.allArgs().filter(([f]) => f?.search === 'beta').length).toBe(1);
    expect(component.filtered().map((r) => r.id)).not.toContain('a1');
  }));

  it('review of #1687: A still in its debounce when B is held is never requested; B runs once after correction', fakeAsync(() => {
    list.and.callFake((filters?: { search?: string }) =>
      of(
        filters?.search === 'alpha'
          ? [appt('a1', 'Patient Alpha')]
          : filters?.search
            ? [appt('b1', 'Patient Beta')]
            : [appt('a1', 'Patient Alpha'), appt('b1', 'Patient Beta')],
      ),
    );
    component.showFilters.set(true);
    fixture.detectChanges();
    tick();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#apptDateFrom')!;
    const type = (text: string) => {
      from.value = text;
      from.dispatchEvent(new Event('input', { bubbles: true }));
      fixture.detectChanges();
    };
    type('01/02/2026');
    tick();
    // A, a refused date and B, all inside A's 300 ms debounce.
    component.onSearchChange('alpha');
    tick(100);
    type('31/02/2026');
    component.onSearchChange('beta');
    tick(350);
    // A was never asked: no match of A's can reach the list (it shows the unfiltered load while B waits).
    expect(list).not.toHaveBeenCalledWith({ search: 'alpha' });
    type('01/02/2026');
    tick(350);
    expect(list.calls.allArgs().filter(([f]) => f?.search === 'beta').length).toBe(1);
    expect(list).not.toHaveBeenCalledWith({ search: 'alpha' });
  }));

  it('review of #1687: a held search shows no earlier rows, and runs when the filter row is folded away', fakeAsync(() => {
    component.showFilters.set(true);
    fixture.detectChanges();
    tick();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#apptDateFrom')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(component.filtered().length).toBeGreaterThan(0);
    component.onSearchChange('beta');
    expect(component.filtered()).toEqual([]);
    expect(list).not.toHaveBeenCalledWith({ search: 'beta' });
    component.toggleFilters();
    fixture.detectChanges();
    tick(350);
    expect(host.querySelector('#apptDateFrom')).toBeNull();
    expect(list.calls.allArgs().filter(([f]) => f?.search === 'beta').length).toBe(1);
    expect(component.filtered().length).toBeGreaterThan(0);
  }));

  it('review of #1687: a start changed while the end is refused applies once the end is typed back unchanged', async () => {
    component.showFilters.set(true);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#apptDateFrom')!;
    const to = host.querySelector<HTMLInputElement>('#apptDateTo')!;
    const type = async (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input', { bubbles: true }));
      fixture.detectChanges();
      await fixture.whenStable();
    };
    await type(from, '01/01/2026');
    await type(to, '31/12/2026');
    expect(component.dateTo).toBe('2026-12-31');
    await type(to, '31/02/2026');
    const filter = spyOn(component as unknown as { applyFilter(): void }, 'applyFilter');
    await type(from, '01/03/2026');
    expect(component.dateFrom).toBe('2026-03-01');
    expect(filter).not.toHaveBeenCalled();
    // The end typed back to the day the model holds: no model change, yet the start is applied.
    await type(to, '31/12/2026');
    expect(filter).toHaveBeenCalledTimes(1);
  });

  it('review of #1687: a list read answering while a row date is refused shows nothing until it is fixed', async () => {
    component.showFilters.set(true);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#apptDateFrom')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    component.loadAppointments();
    expect(component.filtered()).toEqual([]);
    from.value = '';
    from.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(component.filtered().length).toBeGreaterThan(0);
  });

  it('review of #1687: a start held by a refused end is applied when the row is folded away', async () => {
    component.showFilters.set(true);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#apptDateFrom')!;
    const to = host.querySelector<HTMLInputElement>('#apptDateTo')!;
    const type = async (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input', { bubbles: true }));
      fixture.detectChanges();
      await fixture.whenStable();
    };
    await type(to, '31/02/2026');
    await type(from, '01/01/2020');
    // A read answering now is held by the refused end: the list stays empty.
    component.loadAppointments();
    expect(component.filtered()).toEqual([]);
    component.toggleFilters();
    fixture.detectChanges();
    await fixture.whenStable();
    expect(host.querySelector('.filter-row')).toBeNull();
    expect(component.filtered().length).toBeGreaterThan(0);
  });

  it('review of #1687: a status chosen while a date is refused is not taken, by pill or select', async () => {
    component.showFilters.set(true);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('#apptDateFrom')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const filter = spyOn(component as unknown as { applyFilter(): void }, 'applyFilter');
    component.setStatus('CANCELLED');
    fixture.detectChanges();
    expect(component.statusFilter).toBe('');
    // The « All » pill, the status the list is filtered with, stays the lit one.
    expect(host.querySelector('.status-pill')!.classList.contains('active')).toBeTrue();
    expect(host.querySelectorAll('.status-pill.active').length).toBe(1);
    const select = host.querySelector<HTMLSelectElement>('#apptStatus')!;
    select.value = select.options[select.options.length - 1].value;
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(component.statusFilter).toBe('');
    expect(select.value).toBe('');
    expect(filter).not.toHaveBeenCalled();
    // Accepted dates: the choice is taken and filters.
    from.value = '01/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    component.setStatus('CANCELLED');
    expect(component.statusFilter).toBe('CANCELLED');
    expect(filter).toHaveBeenCalled();
  });
});

describe('AppointmentListComponent — #1247: the card-mode sort', () => {
  it('drives the same sort state as a header click', async () => {
    await TestBed.configureTestingModule({
      imports: [AppointmentListComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        {
          provide: AppointmentService,
          useValue: { list: () => of([appt('a1', 'Boukaré Sawadogo'), appt('a2', 'Awa Kaboré')]) },
        },
        {
          provide: HospitalService,
          useValue: { list: () => of([]), getMyHospitalAsResponse: () => of({ id: 'h1' }) },
        },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
        { provide: RoleContextService, useValue: { isSuperAdmin: () => false } },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
      ],
    }).compileComponents();
    const fixture = TestBed.createComponent(AppointmentListComponent);
    const c = fixture.componentInstance;
    fixture.detectChanges();
    c.currentPage.set(1);
    c.onCardSort({ field: 'patient', direction: 'asc' });
    expect(c.sortField()).toBe('patient');
    expect(c.sortDir()).toBe('asc');
    expect(c.currentPage()).toBe(0);
    expect(c.filtered().map((a) => a.id)).toEqual(['a2', 'a1']);
    c.onCardSort({ field: 'patient', direction: 'desc' });
    expect(c.filtered().map((a) => a.id)).toEqual(['a1', 'a2']);
    c.sort('patient');
    expect(c.sortDir()).toBe('asc');
    c.onCardSort({ field: 'reason', direction: 'desc' });
    expect(c.sortField()).toBe('patient');
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelectorAll('app-card-sort option').length).toBe(
      el.querySelectorAll('thead th[aria-sort]').length,
    );
  });
});
