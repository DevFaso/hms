import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { Subject, of, throwError } from 'rxjs';

import { RegistriesComponent } from './registries';
import {
  ProgramEnrollment,
  ProgramRegistryPage,
  ProgramRegistryService,
} from '../services/program-registry.service';
import { PatientService } from '../services/patient.service';
import { RoleContextService } from '../core/role-context.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { ToastService } from '../core/toast.service';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function enrollment(overrides: Partial<ProgramEnrollment> = {}): ProgramEnrollment {
  return {
    id: 'e1',
    hospitalId: 'h1',
    patientId: 'p1',
    patientName: 'Awa Traore',
    mrn: 'MRN-1',
    phoneNumber: '+22670000001',
    program: 'HIV',
    status: 'ACTIVE',
    enrolledOn: '2026-07-01',
    enrolledByName: 'Nurse One',
    visitCadenceDays: 30,
    lastVisitOn: '2026-07-20',
    nextExpectedVisit: '2026-08-19',
    overdueDays: 13,
    notes: null,
    closedOn: null,
    closureReason: null,
    createdAt: '2026-07-01T09:00:00',
    ...overrides,
  };
}

function page(rows: ProgramEnrollment[], total = rows.length): ProgramRegistryPage {
  return { content: rows, totalElements: total, totalPages: 1, number: 0, size: 200 };
}

/**
 * Disease registries (Tier 2 item 35).
 *
 * The failure-state tests guard the house defect class — an outage rendered
 * as an empty cohort or as zero counts is a clinical statement the screen
 * has no right to make. The race test pins the switchMap: a slow response
 * for the previous programme must never overwrite the current one.
 */
describe('RegistriesComponent', () => {
  let fixture: ComponentFixture<RegistriesComponent>;
  let component: RegistriesComponent;
  let registryService: jasmine.SpyObj<ProgramRegistryService>;
  let toast: jasmine.SpyObj<ToastService>;
  let scope: RoleContextStub;

  beforeEach(async () => {
    registryService = jasmine.createSpyObj<ProgramRegistryService>('ProgramRegistryService', [
      'registry',
      'counts',
      'enroll',
      'updateStatus',
      'recordVisit',
      'patientEnrollments',
    ]);
    registryService.registry.and.returnValue(of(page([])));
    registryService.counts.and.returnValue(of({}));
    registryService.enroll.and.returnValue(of(enrollment()));
    registryService.updateStatus.and.returnValue(of(enrollment()));
    registryService.recordVisit.and.returnValue(of(enrollment()));

    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    scope = roleContextStub({ superAdmin: false, hospitalId: 'h1', roles: ['ROLE_DOCTOR'] });

    await TestBed.configureTestingModule({
      imports: [RegistriesComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: ProgramRegistryService, useValue: registryService },
        {
          provide: PatientService,
          useValue: { search: () => of([]), lookup: () => of([]), list: () => of([]) },
        },
        {
          provide: RoleContextService,
          useValue: scope,
        },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(RegistriesComponent);
    component = fixture.componentInstance;
  });

  function root(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  it('QA D2120: offers a clinician enrolment, visits and status changes', () => {
    registryService.registry.and.returnValue(of(page([enrollment()])));
    fixture.detectChanges();

    expect(root().querySelector('[data-testid="open-enroll"]')).not.toBeNull();
    expect(root().querySelector('[data-testid="record-visit"]')).not.toBeNull();
    expect(root().querySelector('[data-testid="change-status"]')).not.toBeNull();
  });

  it('QA D2120: shows a super-admin the cohort and no clinical action on it', () => {
    scope.set({ superAdmin: true, hospitalId: 'h1', roles: ['ROLE_SUPER_ADMIN'] });
    registryService.registry.and.returnValue(of(page([enrollment()])));
    const readOnly = TestBed.createComponent(RegistriesComponent);
    readOnly.detectChanges();
    const el = readOnly.nativeElement as HTMLElement;

    expect(el.querySelectorAll('tbody tr').length).toBeGreaterThan(0);
    expect(el.querySelector('[data-testid="open-enroll"]')).toBeNull();
    expect(el.querySelector('[data-testid="record-visit"]')).toBeNull();
    expect(el.querySelector('[data-testid="change-status"]')).toBeNull();
  });

  it('combines explicit status pages for All because an omitted status defaults to ACTIVE on the server', () => {
    fixture.detectChanges();
    registryService.registry.calls.reset();
    registryService.registry.and.callFake((_program, status) =>
      of(page([enrollment({ id: status!, status: status! })])),
    );
    component.setStatusFilter('ALL');
    expect(registryService.registry.calls.count()).toBe(6);
    expect(
      registryService.registry.calls.allArgs().every((args) => args[1] !== undefined),
    ).toBeTrue();
    expect(component.rows().length).toBe(6);
    expect(component.totalRows()).toBe(6);
  });

  it('merges All and sorts names without crashing on missing patient display names', () => {
    fixture.detectChanges();
    registryService.registry.and.returnValue(
      of(page([enrollment({ patientName: null as unknown as string })])),
    );
    component.setStatusFilter('ALL');
    expect(component.rows().length).toBe(6);
    component.sortBy.set('name');
    expect(component.visibleRows().length).toBe(6);
  });

  it('filters overdue loaded patients and sorts dates only when selected, retaining source totals', () => {
    registryService.registry.and.returnValue(
      of(
        page(
          [
            enrollment({ id: 'later', nextExpectedVisit: '2026-10-20', overdueDays: 1 }),
            enrollment({ id: 'earlier', nextExpectedVisit: '2026-10-01', overdueDays: 10 }),
            enrollment({ id: 'ontime', overdueDays: 0 }),
          ],
          300,
        ),
      ),
    );
    fixture.detectChanges();
    expect(component.visibleRows()[0].id).toBe('later');
    component.overdueOnly.set(true);
    component.sortBy.set('nextVisit');
    expect(component.visibleRows().map((row) => row.id)).toEqual(['earlier', 'later']);
    expect(component.totalRows()).toBe(300);
    expect(component.rows().length).toBe(3);
  });

  it('merges large status cohorts in server priority order before limiting All to 200', () => {
    // Neither cohort is overdue: overdueDays cannot distinguish their dates.
    // The 201st ACTIVE row must not be required to construct the first 200.
    const active = Array.from({ length: 201 }, (_, i) =>
      enrollment({
        id: `active-${i}`,
        patientName: `Z ${i}`,
        nextExpectedVisit: i < 199 ? '2027-01-01' : '2027-03-01',
        overdueDays: 0,
      }),
    );
    const completed = Array.from({ length: 201 }, (_, i) =>
      enrollment({
        id: `closed-${i}`,
        status: 'COMPLETED',
        patientName: `A ${i}`,
        nextExpectedVisit: '2027-02-01',
        enrolledOn: i === 0 ? '2026-06-01' : '2026-07-01',
        overdueDays: 0,
      }),
    );
    registryService.registry.and.callFake((_program, status) => {
      const rows = status === 'ACTIVE' ? active : status === 'COMPLETED' ? completed : [];
      return of(page(rows.slice(0, 200), rows.length));
    });
    fixture.detectChanges();
    component.setStatusFilter('ALL');
    expect(component.rows().map((row) => row.id)).toEqual([
      ...active.slice(0, 199).map((row) => row.id),
      'closed-0',
    ]);
    expect(component.totalRows()).toBe(402);
    expect(component.truncated()).toBeTrue();
  });

  // Review #1196/#1198 L1: the hint claimed "overdue days then name"; the merge
  // sorts by next expected visit then enrolment date (the test above).
  it('describes the All order the merge really uses, in every locale', () => {
    const hints = [en, fr, es].map((t) => t.REGISTRIES.ALL_MERGED_HINT.toLowerCase());
    expect(hints[0]).toContain('next expected visit then enrolment date');
    expect(hints[1]).toContain('prochaine consultation attendue puis par date d’inscription');
    expect(hints[2]).toContain('próxima visita esperada y fecha de inscripción');
    for (const hint of hints) {
      expect(hint).not.toMatch(/overdue|retard|retraso|name|nom|nombre/);
    }
  });

  it('carries no scope chip or hint of its own: the route gate owns them', () => {
    // The route is flagged requiresHospitalScope: the shell shows the one
    // chip and builds this page only with a hospital pinned.
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('app-hospital-scope-chip')).toBeNull();
    expect(el.querySelector('app-hospital-scope-hint')).toBeNull();
  });

  it('loads the first page of the ACTIVE cohort of the first programme on init', () => {
    fixture.detectChanges();
    expect(registryService.registry).toHaveBeenCalledWith('HIV', 'ACTIVE', 0, 200);
    expect(registryService.counts).toHaveBeenCalledWith('HIV');
  });

  it('a stale response for the previous programme can never overwrite the current one', () => {
    const hivPage$ = new Subject<ProgramRegistryPage>();
    const tbPage$ = new Subject<ProgramRegistryPage>();
    registryService.registry.and.returnValues(hivPage$, tbPage$);
    registryService.counts.and.returnValue(of({}));
    fixture.detectChanges();

    component.setProgram('TB');
    // TB answers first, then the slow HIV response finally arrives.
    tbPage$.next(page([enrollment({ id: 'tb-row', program: 'TB' })]));
    tbPage$.complete();
    hivPage$.next(page([enrollment({ id: 'hiv-row' })]));
    hivPage$.complete();
    fixture.detectChanges();

    expect(component.rows().map((r) => r.id)).toEqual(['tb-row']);
  });

  it('renders an overdue row with its chip and the summary count', () => {
    registryService.registry.and.returnValue(of(page([enrollment()])));
    fixture.detectChanges();

    expect(root().querySelector('[data-testid="overdue-chip"]')).not.toBeNull();
    expect(root().querySelector('[data-testid="overdue-summary"]')).not.toBeNull();
    expect(root().querySelector('.overdue-row')).not.toBeNull();
  });

  it('a load failure renders the error state, never an empty cohort', () => {
    registryService.registry.and.returnValue(throwError(() => new Error('boom')));
    fixture.detectChanges();

    expect(root().querySelector('[data-testid="registry-error"]')).not.toBeNull();
    expect(root().querySelector('.empty-state')).toBeNull();
  });

  it('a failed counts request is marked unavailable, never rendered as zeros', () => {
    registryService.counts.and.returnValue(throwError(() => new Error('boom')));
    fixture.detectChanges();

    expect(root().querySelector('[data-testid="counts-unavailable"]')).not.toBeNull();
    expect(root().querySelector('.chip-count--unavailable')).not.toBeNull();
  });

  it('says so when the cohort is larger than the page it shows', () => {
    registryService.registry.and.returnValue(of(page([enrollment()], 450)));
    fixture.detectChanges();

    expect(root().querySelector('[data-testid="truncation-note"]')).not.toBeNull();
  });

  it('refuses to enrol without a patient and a cadence', () => {
    fixture.detectChanges();
    component.openEnrollForm();
    fixture.detectChanges();

    component.submitEnroll();

    expect(registryService.enroll).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalled();
  });

  it('enrols with what the clinician typed and no invented defaults', () => {
    fixture.detectChanges();
    component.openEnrollForm();
    component.onPatientSelected({ id: 'p9', firstName: 'Moussa', lastName: 'Kone' } as never);
    component.cadenceDays.set(14);
    component.notes.set('Referred from CSPS');

    component.submitEnroll();

    expect(registryService.enroll).toHaveBeenCalledWith('p9', {
      program: 'HIV',
      visitCadenceDays: 14,
      notes: 'Referred from CSPS',
    });
  });

  it('the cadence field starts empty rather than prefilled', () => {
    fixture.detectChanges();
    component.openEnrollForm();
    expect(component.cadenceDays()).toBeNull();
  });

  it('clearing the picker chip clears the selection the submit would use', () => {
    fixture.detectChanges();
    component.openEnrollForm();
    component.onPatientSelected({ id: 'p9', firstName: 'Moussa', lastName: 'Kone' } as never);
    component.onPatientSelected(null);

    component.cadenceDays.set(30);
    component.submitEnroll();

    expect(registryService.enroll).not.toHaveBeenCalled();
  });

  it('moves focus into the enrol dialog on open and back to the opener on close', async () => {
    fixture.detectChanges();
    const opener = root().querySelector('[data-testid="open-enroll"]') as HTMLButtonElement;
    opener.focus();
    opener.click();
    fixture.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 0));

    const dialog = root().querySelector('[data-testid="enroll-modal"]') as HTMLElement;
    expect(document.activeElement).toBe(dialog);

    component.closeEnrollForm();
    fixture.detectChanges();
    expect(document.activeElement).toBe(opener);
  });

  it('Escape closes the enrol dialog', async () => {
    fixture.detectChanges();
    const opener = root().querySelector('[data-testid="open-enroll"]') as HTMLButtonElement;
    opener.click();
    fixture.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 0));

    const dialog = root().querySelector('[data-testid="enroll-modal"]') as HTMLElement;
    dialog.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();

    expect(root().querySelector('[data-testid="enroll-modal"]')).toBeNull();
  });

  it('recording a visit posts against the row patient and reloads', () => {
    registryService.registry.and.returnValue(of(page([enrollment()])));
    fixture.detectChanges();
    registryService.registry.calls.reset();
    registryService.registry.and.returnValue(of(page([])));

    component.recordVisit(enrollment());

    expect(registryService.recordVisit).toHaveBeenCalledWith('p1', 'e1');
    expect(registryService.registry).toHaveBeenCalled();
  });

  it('closing an enrolment demands a reason before calling the server', () => {
    fixture.detectChanges();
    component.openStatusModal(enrollment());
    component.newStatus.set('LOST_TO_FOLLOW_UP');
    component.statusReason.set('   ');

    component.submitStatus();

    expect(registryService.updateStatus).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalled();
  });

  it('a move back to ACTIVE sends no reason field at all', () => {
    fixture.detectChanges();
    component.openStatusModal(enrollment({ status: 'WITHDRAWN' }));
    component.newStatus.set('ACTIVE');
    component.statusReason.set('should not be sent');

    component.submitStatus();

    expect(registryService.updateStatus).toHaveBeenCalledWith('p1', 'e1', { status: 'ACTIVE' });
  });

  it('surfaces the backend refusal verbatim rather than a generic failure', () => {
    fixture.detectChanges();
    component.openEnrollForm();
    component.onPatientSelected({ id: 'p9', firstName: 'Moussa', lastName: 'Kone' } as never);
    component.cadenceDays.set(30);
    registryService.enroll.and.returnValue(
      throwError(() => ({
        error: { message: 'The patient is already enrolled in this programme.' },
      })),
    );

    component.submitEnroll();

    expect(toast.error).toHaveBeenCalledWith('The patient is already enrolled in this programme.');
  });
  it('searches loaded identities without changing cohort totals or fetching again', () => {
    registryService.registry.and.returnValue(of(page([enrollment()])));
    fixture.detectChanges();
    const reads = registryService.registry.calls.count();
    const total = component.totalRows();
    component.patientSearch.set('MRN-1');
    expect(component.visibleRows().length).toBe(1);
    component.patientSearch.set('cdx-no-match');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.care-no-matches')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.registry-table')).toBeNull();
    expect(component.visibleRows().length).toBe(0);
    expect(component.totalRows()).toBe(total);
    expect(registryService.registry.calls.count()).toBe(reads);
  });
  it('does not imply a patient is unenrolled when a truncated cohort has no search match', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      CARE_DASH: {
        NO_MATCHES_TRUNCATED: 'First {{shown}} of {{total}}; patient may still be enrolled',
      },
    });
    translate.use('en');
    registryService.registry.and.returnValue(of(page([enrollment()], 250)));
    fixture.detectChanges();
    component.patientSearch.set('MRN-outside-loaded-page');
    fixture.detectChanges();
    expect(root().querySelector('.care-no-matches')?.textContent).toContain(
      'First 1 of 250; patient may still be enrolled',
    );
    expect(component.totalRows()).toBe(250);
    expect(component.truncated()).toBeTrue();
    expect(registryService.registry).toHaveBeenCalledTimes(1);
    expect(registryService.enroll).not.toHaveBeenCalled();
  });

  it('filters through the search input, clears through the button and disables search during outages', async () => {
    const response = new Subject<ProgramRegistryPage>();
    registryService.registry.and.returnValue(response);
    fixture.detectChanges();
    await fixture.whenStable();
    const search = root().querySelector('.care-search input') as HTMLInputElement;
    expect(search.disabled).toBeTrue();
    response.error(new Error('fixture outage'));
    fixture.detectChanges();
    expect(search.disabled).toBeTrue();

    registryService.registry.and.returnValue(of(page([enrollment()])));
    component.load();
    fixture.detectChanges();
    await fixture.whenStable();
    expect(search.disabled).toBeFalse();
    search.value = 'cdx-no-match';
    search.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(root().querySelector('.care-no-matches')).not.toBeNull();
    expect(root().querySelector('.registry-table')).toBeNull();
    (root().querySelector('.care-toolbar button') as HTMLButtonElement).click();
    fixture.detectChanges();
    await fixture.whenStable();
    expect(search.value).toBe('');
    expect(root().querySelector('.care-no-matches')).toBeNull();
    expect(root().querySelector('.registry-table')?.textContent).toContain('MRN-1');
    expect(registryService.registry).toHaveBeenCalledTimes(2);
    expect(registryService.recordVisit).not.toHaveBeenCalled();
    expect(registryService.enroll).not.toHaveBeenCalled();
    expect(registryService.updateStatus).not.toHaveBeenCalled();
  });

  it('renders unavailable metrics through loading and failure, then true counts on recovery', () => {
    const response = new Subject<ProgramRegistryPage>();
    registryService.registry.and.returnValue(response);
    fixture.detectChanges();
    const metrics = () =>
      Array.from(root().querySelectorAll('.care-metric strong'), (el) => el.textContent?.trim());
    expect(metrics()).toEqual(['—', '—', '—']);
    expect(root().querySelector('.care-visible-count')).toBeNull();
    response.error(new Error('fixture outage'));
    fixture.detectChanges();
    expect(metrics()).toEqual(['—', '—', '—']);
    expect(root().querySelector('.care-visible-count')).toBeNull();
    registryService.registry.and.returnValue(of(page([enrollment()], 250)));
    component.load();
    fixture.detectChanges();
    expect(metrics()).toEqual(['250', '1', '1']);
    expect(root().querySelector('.care-visible-count')).not.toBeNull();
  });
});
