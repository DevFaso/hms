import { RoleContextService } from '../../core/role-context.service';
import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';
import { PatientDemographicsEditComponent } from './patient-demographics-edit.component';
import { PatientResponse, PatientService } from '../../services/patient.service';
import { ToastService } from '../../core/toast.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('PatientDemographicsEditComponent (QA D926)', () => {
  const patient: PatientResponse = {
    id: 'p-1',
    firstName: 'Ibrahim',
    lastName: 'Ouattara',
    gender: 'MALE',
    dateOfBirth: '2020-03-01',
    phoneNumberPrimary: '+22670001014',
    address: 'Secteur 15',
    emergencyContactName: 'Mariam Ouattara',
    emergencyContactPhone: '+22670001015',
    emergencyContactRelationship: 'Mère',
    active: true,
  };
  let patients: jasmine.SpyObj<PatientService>;
  let toast: jasmine.SpyObj<ToastService>;

  function create() {
    patients = jasmine.createSpyObj<PatientService>('PatientService', ['patchDemographics']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'warning']);
    TestBed.configureTestingModule({
      imports: [PatientDemographicsEditComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientService, useValue: patients },
        { provide: ToastService, useValue: toast },
      ],
    });
    const fixture = TestBed.createComponent(PatientDemographicsEditComponent);
    fixture.componentInstance.patient = patient;
    fixture.detectChanges();
    return fixture;
  }

  it('RCPT-CLIN: the blood type is not offered to a receptionist, and stays for a nurse', () => {
    const fixture = create();
    const roles = TestBed.inject(RoleContextService);
    const box = () => (fixture.nativeElement as HTMLElement).querySelector('#demoBloodType');
    roles.setRoles(['ROLE_NURSE']);
    fixture.componentRef.changeDetectorRef.markForCheck();
    fixture.detectChanges();
    expect(box()).not.toBeNull();
    roles.setRoles(['ROLE_RECEPTIONIST']);
    fixture.componentRef.changeDetectorRef.markForCheck();
    fixture.detectChanges();
    expect(box()).toBeNull();
  });

  it('QA D2120 review: the blood type is offered to a clinician, never to an admin or a super-admin alone', () => {
    const fixture = create();
    const roles = TestBed.inject(RoleContextService);
    const box = () => (fixture.nativeElement as HTMLElement).querySelector('#demoBloodType');
    for (const role of ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']) {
      roles.setRoles([role]);
      fixture.componentRef.changeDetectorRef.markForCheck();
      fixture.detectChanges();
      expect(box()).withContext(role).toBeNull();
    }
    roles.setRoles(['ROLE_MIDWIFE']);
    fixture.componentRef.changeDetectorRef.markForCheck();
    fixture.detectChanges();
    expect(box()).not.toBeNull();
  });

  it('opens on the chart as it stands, the legacy address included', () => {
    const c = create().componentInstance;
    expect(c.form.firstName).toBe('Ibrahim');
    expect(c.form.addressLine1).toBe('Secteur 15');
    expect(c.form.emergencyContactRelationship).toBe('Mère');
  });

  it('sends only what changed, and hands the corrected chart back', () => {
    const fixture = create();
    const c = fixture.componentInstance;
    const updated = { ...patient, lastName: 'Ouattara-Sanou' };
    patients.patchDemographics.and.returnValue(of(updated));
    const saved = jasmine.createSpy('saved');
    c.saved.subscribe(saved);

    c.form.lastName = ' Ouattara-Sanou ';
    c.form.emergencyContactPhone = '70 00 10 16';
    c.submit();

    expect(patients.patchDemographics).toHaveBeenCalledWith('p-1', {
      lastName: 'Ouattara-Sanou',
      emergencyContactPhone: '70 00 10 16',
    });
    expect(saved).toHaveBeenCalledWith(updated);
    expect(toast.success).toHaveBeenCalled();
  });

  it('keeps the masked contacts of a record from another organisation read-only and unsent', async () => {
    patients = jasmine.createSpyObj<PatientService>('PatientService', ['patchDemographics']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'warning']);
    TestBed.configureTestingModule({
      imports: [PatientDemographicsEditComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientService, useValue: patients },
        { provide: ToastService, useValue: toast },
      ],
    });
    const fixture = TestBed.createComponent(PatientDemographicsEditComponent);
    const masked: PatientResponse = {
      ...patient,
      phoneNumberPrimary: '+\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u202214',
      email: 'i\u2022\u2022\u2022@example.org',
      address: undefined,
      emergencyContactName: undefined,
      emergencyContactPhone: undefined,
      emergencyContactRelationship: undefined,
    };
    fixture.componentInstance.patient = masked;
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const c = fixture.componentInstance;
    const el = fixture.nativeElement as HTMLElement;
    expect(c.contactsHeldElsewhere).toBeTrue();
    expect(el.querySelector('[data-testid="demo-contacts-held-elsewhere"]')).not.toBeNull();
    for (const id of ['#demoPhone', '#demoEmail']) {
      const input = el.querySelector<HTMLInputElement>(id);
      expect(input).withContext(id).not.toBeNull();
      expect(input!.disabled).withContext(id).toBeTrue();
    }
    patients.patchDemographics.and.returnValue(of({ ...masked, city: 'Bobo-Dioulasso' }));
    c.form.city = 'Bobo-Dioulasso';
    c.submit();
    const body = patients.patchDemographics.calls.mostRecent().args[1];
    expect(body.city).toBe('Bobo-Dioulasso');
    expect('phoneNumberPrimary' in body).toBeFalse();
    expect('email' in body).toBeFalse();
  });

  it('locks every field but the shared clinical ones on a record another organisation holds, and says why', async () => {
    patients = jasmine.createSpyObj<PatientService>('PatientService', ['patchDemographics']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'warning']);
    TestBed.configureTestingModule({
      imports: [PatientDemographicsEditComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientService, useValue: patients },
        { provide: ToastService, useValue: toast },
      ],
    });
    TestBed.inject(RoleContextService).setRoles(['ROLE_NURSE']);
    const fixture = TestBed.createComponent(PatientDemographicsEditComponent);
    const held: PatientResponse = {
      ...patient,
      phoneNumberPrimary: '',
      demographicsEditable: false,
    };
    fixture.componentInstance.patient = held;
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const c = fixture.componentInstance;
    const el = fixture.nativeElement as HTMLElement;

    expect(el.querySelector('[data-testid="demo-home-facility-only"]')).not.toBeNull();
    expect(el.querySelector('app-national-unique-id-editor')).toBeNull();
    const locked = [
      '#demoFirstName',
      '#demoMiddleName',
      '#demoLastName',
      '#demoDob',
      '#demoGender',
      '#demoPhone',
      '#demoPhone2',
      '#demoEmail',
      '#demoAddress',
      '#demoCity',
      '#demoState',
      '#demoPostal',
      '#demoEthnicity',
      '#demoCountry',
      '#demoEcName',
      '#demoEcRelation',
      '#demoEcPhone',
    ];
    for (const id of locked) {
      const field = el.querySelector<HTMLInputElement | HTMLSelectElement>(id);
      expect(field).withContext(id).not.toBeNull();
      expect(field!.disabled).withContext(id).toBeTrue();
    }
    expect(el.querySelector<HTMLTextAreaElement>('#demoMedicalHistory')!.disabled).toBeFalse();

    // The blank stored phone is not this facility's to fill: the clinical change is sent alone.
    patients.patchDemographics.and.returnValue(of(held));
    c.form.medicalHistorySummary = 'HTA';
    c.submit();
    expect(patients.patchDemographics).toHaveBeenCalledWith('p-1', {
      medicalHistorySummary: 'HTA',
    });
  });

  describe("QA R109-02 / R109-03: another organisation's record", () => {
    async function open(record: PatientResponse, roles: string[] = ['ROLE_RECEPTIONIST']) {
      patients = jasmine.createSpyObj<PatientService>('PatientService', ['patchDemographics']);
      toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'warning']);
      TestBed.configureTestingModule({
        imports: [PatientDemographicsEditComponent, TranslateTestingModule.forRoot()],
        providers: [
          { provide: PatientService, useValue: patients },
          { provide: ToastService, useValue: toast },
        ],
      });
      TestBed.inject(RoleContextService).setRoles(roles);
      const fixture = TestBed.createComponent(PatientDemographicsEditComponent);
      fixture.componentInstance.patient = record;
      document.body.appendChild(fixture.nativeElement);
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      return fixture;
    }
    const held = {
      ...patient,
      phoneNumberPrimary: '+\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u202214',
      address: undefined,
      emergencyContactName: undefined,
      emergencyContactPhone: undefined,
      emergencyContactRelationship: undefined,
      demographicsEditable: false,
      contactsWithheld: true,
    } as PatientResponse;

    it('« Enregistrer » with nothing changed sends nothing, keeps the dialog open and says why', async () => {
      const fixture = await open(held);
      const el = fixture.nativeElement as HTMLElement;
      const dismissed = jasmine.createSpy('dismissed');
      fixture.componentInstance.dismissed.subscribe(dismissed);
      try {
        el.querySelector<HTMLButtonElement>('button[type="submit"]')!.click();
        fixture.detectChanges();

        expect(patients.patchDemographics).not.toHaveBeenCalled();
        expect(dismissed).not.toHaveBeenCalled();
        const status = el.querySelector<HTMLElement>(
          '[role="status"][data-testid="demo-nothing-changed"]',
        )!;
        expect(status.textContent!.trim()).toBe('PATIENTS.EDIT_NOTHING_CHANGED_HOME_ONLY');
      } finally {
        el.remove();
      }
    });

    it('the locked fields look locked, and their group names the reason', async () => {
      const fixture = await open(held);
      const el = fixture.nativeElement as HTMLElement;
      try {
        const name = el.querySelector<HTMLInputElement>('#demoFirstName')!;
        const history = el.querySelector<HTMLInputElement>('#demoEcName')!;
        for (const field of [name, history]) {
          expect(field.disabled).toBeTrue();
          const style = getComputedStyle(field);
          expect(style.borderTopStyle).withContext(field.id).toBe('dashed');
          expect(style.cursor).withContext(field.id).toBe('not-allowed');
          expect(style.backgroundColor).withContext(field.id).not.toBe('rgb(255, 255, 255)');
          expect(style.backgroundColor).withContext(field.id).not.toBe('rgba(0, 0, 0, 0)');
        }
        const groups = Array.from(el.querySelectorAll<HTMLFieldSetElement>('fieldset'));
        for (const group of groups) {
          const describedBy = group.getAttribute('aria-describedby');
          expect(describedBy).withContext(group.querySelector('legend')!.textContent!).toBeTruthy();
          const hint = el.querySelector<HTMLElement>('#' + describedBy);
          expect(hint).withContext(describedBy!).not.toBeNull();
          expect(hint!.textContent!.trim()).withContext(describedBy!).not.toBe('');
        }
      } finally {
        el.remove();
      }
    });

    it('the emergency contact reads « visible only to the home facility », not blank', async () => {
      const fixture = await open(held);
      const el = fixture.nativeElement as HTMLElement;
      try {
        expect(el.querySelector('[data-testid="demo-ec-withheld"]')!.textContent!.trim()).toBe(
          'PATIENTS.EC_WITHHELD',
        );
      } finally {
        el.remove();
      }
    });

    it('a record of this organisation: no lock, no withheld note; nothing changed is said too', async () => {
      const fixture = await open(patient);
      const el = fixture.nativeElement as HTMLElement;
      const dismissed = jasmine.createSpy('dismissed');
      fixture.componentInstance.dismissed.subscribe(dismissed);
      try {
        const name = el.querySelector<HTMLInputElement>('#demoFirstName')!;
        expect(name.disabled).toBeFalse();
        expect(getComputedStyle(name).borderTopStyle).toBe('solid');
        expect(el.querySelector('[data-testid="demo-ec-withheld"]')).toBeNull();
        expect(
          Array.from(el.querySelectorAll('fieldset')).map((f) =>
            f.getAttribute('aria-describedby'),
          ),
        ).toEqual([null, null, null]);

        el.querySelector<HTMLButtonElement>('button[type="submit"]')!.click();
        fixture.detectChanges();
        expect(dismissed).not.toHaveBeenCalled();
        expect(el.querySelector('[data-testid="demo-nothing-changed"]')!.textContent!.trim()).toBe(
          'PATIENTS.EDIT_NOTHING_CHANGED',
        );
        // Typing again clears the note.
        name.value = 'Ibrahima';
        name.dispatchEvent(new Event('input', { bubbles: true }));
        fixture.detectChanges();
        expect(el.querySelector('[data-testid="demo-nothing-changed"]')!.textContent!.trim()).toBe(
          '',
        );
      } finally {
        el.remove();
      }
    });
  });

  it('leaves the identity editable on a record of this organisation', () => {
    const fixture = create();
    const el = fixture.nativeElement as HTMLElement;
    expect(fixture.componentInstance.identityLocked).toBeFalse();
    expect(el.querySelector('[data-testid="demo-home-facility-only"]')).toBeNull();
    expect(el.querySelector<HTMLInputElement>('#demoFirstName')!.disabled).toBeFalse();
  });

  it('leaves the contacts editable on a record of this organisation', () => {
    const c = create().componentInstance;
    expect(c.contactsHeldElsewhere).toBeFalse();
  });

  it('D-SMS-1: tells the desk when the sign-in account kept its number, and why', () => {
    const cases: [PatientResponse['accountPhoneSyncIssue'], string][] = [
      ['PHONE_ON_ANOTHER_ACCOUNT', 'PATIENTS.ACCOUNT_PHONE_KEPT_TAKEN'],
      ['STAFF_ACCOUNT', 'PATIENTS.ACCOUNT_PHONE_KEPT_STAFF'],
      ['ACCOUNT_HAS_ITS_OWN_NUMBER', 'PATIENTS.ACCOUNT_PHONE_KEPT_OWN'],
      ['ACCOUNT_ACTIVE_VERIFY_REQUIRED', 'PATIENTS.ACCOUNT_PHONE_KEPT_ACTIVE'],
      ['NOT_A_SIGN_IN_NUMBER', 'PATIENTS.ACCOUNT_PHONE_KEPT'],
      [null, 'PATIENTS.ACCOUNT_PHONE_KEPT'],
    ];
    for (const [issue, key] of cases) {
      TestBed.resetTestingModule();
      const c = create().componentInstance;
      patients.patchDemographics.and.returnValue(
        of({ ...patient, accountPhoneSynced: false, accountPhoneSyncIssue: issue }),
      );
      c.form.phoneNumberPrimary = '70 00 10 99';
      c.submit();

      // The record IS saved: the success stays, the notice comes with it.
      expect(toast.success).withContext(String(issue)).toHaveBeenCalledWith('PATIENTS.EDIT_SAVED');
      expect(toast.warning).withContext(String(issue)).toHaveBeenCalledOnceWith(key);
    }
  });

  it('D-SMS-1: says the account took the number, and says nothing when the phone did not change', () => {
    let c = create().componentInstance;
    patients.patchDemographics.and.returnValue(of({ ...patient, accountPhoneSynced: true }));
    c.form.phoneNumberPrimary = '70 00 10 99';
    c.submit();
    expect(toast.success).toHaveBeenCalledWith('PATIENTS.EDIT_SAVED_ACCOUNT_PHONE');
    expect(toast.warning).not.toHaveBeenCalled();

    TestBed.resetTestingModule();
    c = create().componentInstance;
    patients.patchDemographics.and.returnValue(of({ ...patient, lastName: 'Sanou' }));
    c.form.lastName = 'Sanou';
    c.submit();
    expect(toast.success).toHaveBeenCalledWith('PATIENTS.EDIT_SAVED');
    expect(toast.warning).not.toHaveBeenCalled();
  });

  it('an IU-only correction waits for confirmation and does not clear other identity fields', () => {
    const c = create().componentInstance;
    patients.patchDemographics.and.returnValue(
      of({ ...patient, nationalUniqueIdMasked: '•••• •••• 6789' }),
    );
    c.nationalUniqueIdChange = { nationalUniqueId: '000123456789' };
    c.nationalUniqueIdReady = false;
    c.submit();
    expect(patients.patchDemographics).not.toHaveBeenCalled();
    c.nationalUniqueIdReady = true;
    c.submit();
    expect(patients.patchDemographics).toHaveBeenCalledWith('p-1', {
      nationalUniqueId: '000123456789',
    });
  });

  for (const change of [
    { dateOfBirth: '2999-01-01' },
    { dateOfBirth: '1800-01-01' },
    { lastName: '12345' },
  ]) {
    it(`QA D1403 + D1414: ${JSON.stringify(change)} is refused before the request`, () => {
      const c = create().componentInstance;
      Object.assign(c.form, change);
      c.submit();
      expect(c.error()).toBeTruthy();
      expect(patients.patchDemographics).not.toHaveBeenCalled();
    });
  }

  it('refuses a blank required field without calling the server', () => {
    const c = create().componentInstance;
    c.form.phoneNumberPrimary = '  ';
    c.submit();
    expect(patients.patchDemographics).not.toHaveBeenCalled();
    expect(c.error()).toBeTruthy();
  });

  it('shows the server refusal (a number another record holds)', () => {
    const c = create().componentInstance;
    patients.patchDemographics.and.returnValue(
      throwError(() => ({
        status: 409,
        error: { message: 'Un autre dossier patient utilise déjà ce numéro.' },
      })),
    );
    c.form.phoneNumberPrimary = '+22670001002';
    c.submit();
    expect(c.error()).toBe('Un autre dossier patient utilise déjà ce numéro.');
    expect(c.saving()).toBeFalse();
  });

  it('is a modal dialog with the keyboard contract', () => {
    const el: HTMLElement = create().nativeElement;
    const dialog = el.querySelector('[role="dialog"]');
    expect(dialog?.getAttribute('aria-modal')).toBe('true');
    expect(dialog?.hasAttribute('appdialogfocus')).toBeTrue();
  });

  it('review: a legacy address-only record keeps its street when the city is edited', () => {
    const c = create().componentInstance;
    patients.patchDemographics.and.returnValue(of(patient));
    c.form.city = 'Koudougou';
    c.submit();
    expect(patients.patchDemographics).toHaveBeenCalledWith('p-1', {
      city: 'Koudougou',
      addressLine1: 'Secteur 15',
    });
  });

  it('review round 10: a cleared date of birth is refused, never sent as a silent no-op', () => {
    const c = create().componentInstance;
    c.form.dateOfBirth = '';
    c.submit();
    expect(patients.patchDemographics).not.toHaveBeenCalled();
    // QA D1358: the refusal names the blank field (it was a fixed sentence).
    expect(c.error()).toBe('COMMON.MISSING_REQUIRED_FIELDS');
  });

  it('QA D1358: the refusal names exactly the blank fields, the date of birth included', () => {
    const fixture = create();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      COMMON: { MISSING_REQUIRED_FIELDS: 'Champs obligatoires manquants : {{fields}}' },
      PATIENTS: { FIRST_NAME: 'Prénom', DOB: 'Date de naissance', PHONE: 'Téléphone' },
    });
    translate.use('fr');
    const c = fixture.componentInstance;
    c.form.dateOfBirth = '';
    c.submit();
    expect(c.error()).toBe('Champs obligatoires manquants : Date de naissance');
    c.form.firstName = ' ';
    c.submit();
    expect(c.error()).toBe('Champs obligatoires manquants : Prénom, Date de naissance');
    expect(patients.patchDemographics).not.toHaveBeenCalled();
  });

  it('review round 8: a legacy composed address sends only its street, never the city and country again', () => {
    patients = jasmine.createSpyObj<PatientService>('PatientService', ['patchDemographics']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'warning']);
    TestBed.configureTestingModule({
      imports: [PatientDemographicsEditComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientService, useValue: patients },
        { provide: ToastService, useValue: toast },
      ],
    });
    const fixture = TestBed.createComponent(PatientDemographicsEditComponent);
    fixture.componentInstance.patient = {
      ...patient,
      address: 'Secteur 15, Ouagadougou, Burkina Faso',
      city: 'Ouagadougou',
      country: 'Burkina Faso',
    };
    fixture.detectChanges();
    const c = fixture.componentInstance;
    expect(c.form.addressLine1).toBe('Secteur 15');
    patients.patchDemographics.and.returnValue(of(patient));
    c.form.city = 'Bobo-Dioulasso';
    c.submit();
    expect(patients.patchDemographics).toHaveBeenCalledWith('p-1', {
      city: 'Bobo-Dioulasso',
      addressLine1: 'Secteur 15',
    });
  });

  describe('QA D1422: a refused identity is marked on its field', () => {
    const marked = (fixture: ReturnType<typeof create>): string[] =>
      Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('[aria-invalid="true"]'),
      ).map((el) => el.id);

    // Today is pinned: 1 January 2030 is refused as a birth date only while it is in the future.
    beforeEach(() => {
      jasmine.clock().install();
      jasmine.clock().mockDate(new Date(2026, 10, 7, 10, 0));
    });
    afterEach(() => jasmine.clock().uninstall());

    for (const dob of ['2030-01-01', '1800-01-01']) {
      it(`the birth date ${dob}: aria-invalid, described and focused, nothing sent`, () => {
        const fixture = create();
        fixture.detectChanges();
        fixture.componentInstance.form.dateOfBirth = dob;
        fixture.componentInstance.submit();
        fixture.detectChanges();

        expect(patients.patchDemographics).not.toHaveBeenCalled();
        expect(marked(fixture)).toEqual(['demoDob']);
        const el = (fixture.nativeElement as HTMLElement).querySelector('#demoDob') as HTMLElement;
        expect(el.getAttribute('aria-describedby')).toContain('demoDob');
        expect(document.activeElement).toBe(el);
        expect(fixture.componentInstance.error()).toBeTruthy();
      });
    }

    it('a digit-only name: each one marked; correcting it clears the mark and saves', () => {
      const fixture = create();
      fixture.detectChanges();
      const c = fixture.componentInstance;
      c.form.firstName = '12345';
      c.form.lastName = '678';
      c.submit();
      fixture.detectChanges();
      expect(marked(fixture)).toEqual(['demoFirstName', 'demoLastName']);
      expect(patients.patchDemographics).not.toHaveBeenCalled();

      c.form.firstName = 'Awa';
      c.form.lastName = 'Traoré';
      patients.patchDemographics.and.returnValue(of({} as PatientResponse));
      c.submit();
      fixture.detectChanges();
      expect(marked(fixture)).toEqual([]);
      expect(patients.patchDemographics).toHaveBeenCalled();
    });
  });
});
