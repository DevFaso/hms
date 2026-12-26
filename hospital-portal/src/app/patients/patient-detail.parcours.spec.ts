import { TestBed, ComponentFixture } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';
import { PatientDetailComponent } from './patient-detail';
import { PatientResponse, PatientService } from '../services/patient.service';
import { EncounterResponse, EncounterService } from '../services/encounter.service';
import { NursingNoteService } from '../services/nursing-note.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import fr from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA PR12 and the journey tab's empty text. The record knows the hospital the patient is
 * registered at, so the care notes embedded under « Consultations » must not ask a platform
 * super-admin for one; and with no consultation, the tab says so and shows nothing else.
 */
describe('PatientDetailComponent — journey tab (QA PR12)', () => {
  const HOSPITAL = '11111111-1111-4111-8111-111111111111';
  const patient = {
    id: 'p1',
    firstName: 'Test',
    lastName: 'Patient',
    dateOfBirth: '1990-01-01',
    gender: 'FEMALE',
    hospitalId: HOSPITAL,
  } as unknown as PatientResponse;
  const visit = {
    id: 'e1',
    encounterDate: '2026-12-01T09:00:00',
    status: 'COMPLETED',
  } as unknown as EncounterResponse;

  let fixture: ComponentFixture<PatientDetailComponent>;
  let role: RoleContextStub;
  let encounters: jasmine.SpyObj<EncounterService>;
  let notes: jasmine.SpyObj<NursingNoteService>;

  function open(
    items: EncounterResponse[],
    tab: 'encounters' | 'documents' | 'medical' = 'encounters',
    roles: string[] = ['ROLE_SUPER_ADMIN'],
  ): HTMLElement {
    role = roleContextStub({ superAdmin: true, hospitalId: HOSPITAL, roles });
    const patients = jasmine.createSpyObj<PatientService>('PatientService', [
      'getById',
      'getPortalActivationState',
    ]);
    patients.getById.and.returnValue(of(patient));
    patients.getPortalActivationState.and.returnValue(of({ invitation: 'NONE' }));
    encounters = jasmine.createSpyObj<EncounterService>('EncounterService', ['listForPatient']);
    encounters.listForPatient.and.returnValue(of({ items, withheld: false }));
    notes = jasmine.createSpyObj<NursingNoteService>('NursingNoteService', ['listRecent']);
    notes.listRecent.and.returnValue(of([]));
    TestBed.configureTestingModule({
      imports: [PatientDetailComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { paramMap: { get: () => 'p1' }, queryParamMap: { get: () => null } },
          },
        },
        { provide: PatientService, useValue: patients },
        { provide: EncounterService, useValue: encounters },
        { provide: NursingNoteService, useValue: notes },
        { provide: RoleContextService, useValue: role },
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    fixture = TestBed.createComponent(PatientDetailComponent);
    fixture.detectChanges();
    // What the Documents tab's chip did when cleared: the session has no hospital any more.
    if (tab === 'encounters') role.enableGlobalView();
    fixture.componentInstance.setTab(tab);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('reads the care notes with the record’s hospital instead of asking for one', () => {
    const page = open([visit]);
    expect(role.effectiveHospitalIdForRequest()).toBeNull();
    expect(fixture.componentInstance.recordHospitalId()).toBe(HOSPITAL);
    expect(page.querySelector('[data-testid="nursing-notes-panel"]')).not.toBeNull();
    expect(page.querySelector('.nursing-notes__scope')).toBeNull();
    expect(page.textContent).not.toContain('Choisir un hôpital');
    expect(notes.listRecent).toHaveBeenCalledWith('p1', HOSPITAL);
  });

  it('says the patient has no care note under consultations that exist', () => {
    const page = open([visit]);
    expect(page.querySelector('[data-testid="nursing-notes-panel"]')?.textContent).toContain(
      'Aucune note de soins pour ce patient.',
    );
    expect(page.textContent).not.toContain('pour cette consultation');
  });

  it('shows the no-consultation message alone when the patient has no consultation', () => {
    const page = open([]);
    expect(page.querySelector('.empty-state h3')?.textContent).toContain('Aucune consultation');
    expect(page.querySelector('[data-testid="nursing-notes-panel"]')).toBeNull();
    expect(page.textContent).not.toContain('Aucune note de soins');
    expect(notes.listRecent).not.toHaveBeenCalled();
  });

  it('asks for the hospital once, and only when the record has none', () => {
    const page = open([visit]);
    fixture.componentInstance.patient.set({
      ...patient,
      hospitalId: null,
    } as unknown as PatientResponse);
    fixture.detectChanges();
    expect(fixture.componentInstance.recordHospitalId()).toBeNull();
    expect(page.querySelectorAll('.nursing-notes__scope').length).toBe(1);
    const prompts = (page.textContent ?? '').split('Choisir un hôpital').length - 1;
    expect(prompts).toBe(1);
  });

  it('gives a staff member no hospital other than their own', () => {
    open([visit]);
    role.set({ superAdmin: false, hospitalId: null, roles: ['ROLE_NURSE'] });
    expect(fixture.componentInstance.recordHospitalId()).toBeNull();
    role.set({ hospitalId: 'h-own' });
    expect(fixture.componentInstance.recordHospitalId()).toBe('h-own');
  });

  it('offers no way to clear the hospital from the record’s own chip', () => {
    const page = open([], 'documents');
    expect(page.querySelector('[data-testid="hospital-scope-chip"]')).not.toBeNull();
    expect(page.querySelector('[data-testid="hospital-scope-chip-clear"]')).toBeNull();
    expect(role.effectiveHospitalIdForRequest()).toBe(HOSPITAL);
  });

  it('spells out the abbreviated « E/S » tab in its tooltip and accessible name', () => {
    const page = open([], 'medical', ['ROLE_SUPER_ADMIN', 'ROLE_NURSE']);
    const tab = page.querySelector('[data-testid="fluid-balance-tab-button"]') as HTMLElement;
    expect(tab.textContent?.trim()).toBe('E/S');
    expect(tab.getAttribute('title')).toBe('Entrées / sorties');
    expect(tab.getAttribute('aria-label')).toBe('E/S (Entrées / sorties)');
    const other = page.querySelector('[data-testid="medical-tab-button"]') as HTMLElement;
    expect(other.hasAttribute('title')).toBeFalse();
    expect(other.hasAttribute('aria-label')).toBeFalse();
  });
});
