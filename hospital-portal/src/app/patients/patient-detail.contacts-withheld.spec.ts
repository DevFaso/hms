import { TestBed, ComponentFixture } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';
import { PatientDetailComponent } from './patient-detail';
import { PatientResponse, PatientService } from '../services/patient.service';
import { EncounterService } from '../services/encounter.service';
import { NursingNoteService } from '../services/nursing-note.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { roleContextStub } from '../testing/role-context.stub';
import { contactsWithheld } from './contacts-withheld';
import fr from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA R109-03: on a record of another organisation the server leaves the emergency contact out and
 * says it did (`contactsWithheld`). The chart read « Aucun contact d’urgence enregistré », which sent
 * the desk to collect a contact the home facility holds.
 * QA R109-05: a link that opens the chart on a tab brings that tab into view and focuses it.
 */
describe('PatientDetailComponent — withheld contacts and the tab a link opens', () => {
  const HOSPITAL = '11111111-1111-4111-8111-111111111111';
  const base = {
    id: 'p1',
    firstName: 'Test',
    lastName: 'Patient',
    dateOfBirth: '1990-01-01',
    gender: 'FEMALE',
    hospitalId: HOSPITAL,
  } as unknown as PatientResponse;

  let fixture: ComponentFixture<PatientDetailComponent>;

  function open(patient: PatientResponse, tab: string | null = null): HTMLElement {
    const role = roleContextStub({
      superAdmin: false,
      hospitalId: HOSPITAL,
      roles: ['ROLE_RECEPTIONIST'],
    });
    // Untyped: the portal-activation card reads one of these two, depending on the server version.
    const patients = jasmine.createSpyObj('PatientService', [
      'getById',
      'getPortalActivationSmsStatus',
      'getPortalActivationState',
    ]);
    patients.getById.and.returnValue(of(patient));
    patients.getPortalActivationSmsStatus.and.returnValue(of(null));
    patients.getPortalActivationState.and.returnValue(of({ invitation: 'NONE' }));
    const encounters = jasmine.createSpyObj<EncounterService>('EncounterService', [
      'listForPatient',
    ]);
    encounters.listForPatient.and.returnValue(of({ items: [], withheld: false }));
    const notes = jasmine.createSpyObj<NursingNoteService>('NursingNoteService', ['listRecent']);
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
            snapshot: {
              paramMap: { get: () => 'p1' },
              queryParamMap: { get: (key: string) => (key === 'tab' ? tab : null) },
            },
          },
        },
        { provide: PatientService, useValue: patients as unknown as PatientService },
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
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  afterEach(() => fixture?.nativeElement.remove());

  it('reads the server’s flag only when it says the contacts were withheld', () => {
    expect(contactsWithheld({ ...base, contactsWithheld: true } as PatientResponse)).toBeTrue();
    expect(contactsWithheld(base)).toBeFalse();
    expect(contactsWithheld(null)).toBeFalse();
  });

  it('says the emergency contact is visible to the home facility only, never « none recorded »', () => {
    const page = open({
      ...base,
      demographicsEditable: false,
      contactsWithheld: true,
    } as PatientResponse);
    const card = page.querySelector<HTMLElement>('[data-testid="guardian-card"]')!;
    expect(card.textContent).toContain(
      'Visible uniquement par l’établissement d’origine du patient.',
    );
    expect(card.textContent).not.toContain('Aucun contact d’urgence enregistré');
  });

  it('a record of this organisation without a contact still reads « none recorded »', () => {
    const page = open(base);
    const card = page.querySelector<HTMLElement>('[data-testid="guardian-card"]')!;
    expect(card.textContent).toContain('Aucun contact d’urgence enregistré');
    expect(card.querySelector('[data-testid="guardian-withheld"]')).toBeNull();
  });

  it('QA R109-05: ?tab=… scrolls the chosen tab into view and focuses it', async () => {
    const scrolled = spyOn(HTMLElement.prototype, 'scrollIntoView');
    const page = open(base, 'appointments');
    await fixture.whenStable();
    fixture.detectChanges();
    await fixture.whenStable();
    // Its own sub-tab when its section shows several, else the section's button.
    const tab =
      page.querySelector<HTMLElement>('[data-testid="appointments-tab-button"]') ??
      page.querySelector<HTMLElement>('[data-testid="care-section-button"]');
    expect(tab).withContext('the tab the link chose is drawn').not.toBeNull();
    expect(fixture.componentInstance.activeTab()).toBe('appointments');
    expect(document.activeElement).toBe(tab);
    expect(scrolled.calls.mostRecent()?.object as unknown).toBe(tab);
    expect(fixture.componentInstance.arrivalTab()).toBeNull();
  });
});
