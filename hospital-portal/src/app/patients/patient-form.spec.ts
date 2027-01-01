import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, Router } from '@angular/router';
import { of, throwError } from 'rxjs';

import { MATCH_DESCRIPTION_KEYS, PatientFormComponent } from './patient-form';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import {
  PatientService,
  PatientResponse,
  PhoneVerificationChallenge,
  RegistrationMatch,
} from '../services/patient.service';
import { UserService, UserDetail } from '../services/user.service';
import { AuthService } from '../auth/auth.service';
import { ToastService } from '../core/toast.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { RoleContextService } from '../core/role-context.service';
import { ReceptionService } from '../reception/reception.service';
import { RegistrationService, HospitalRegistration } from '../services/registration.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function mockMatch(overrides: Partial<RegistrationMatch> = {}): RegistrationMatch {
  return {
    patientId: 'p1',
    fullName: 'Jane Doe',
    birthYear: 1990,
    gender: 'FEMALE',
    maskedPhone: '+•••••••••70',
    maskedEmail: 'j•••@example.com',
    hospitalCount: 1,
    alreadyRegisteredHere: false,
    matchedOn: 'PHONE',
    ...overrides,
  };
}

describe('PatientFormComponent', () => {
  let component: PatientFormComponent;
  let patientSpy: jasmine.SpyObj<PatientService>;
  let userSpy: jasmine.SpyObj<UserService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let registrationSpy: jasmine.SpyObj<RegistrationService>;
  let receptionSpy: jasmine.SpyObj<ReceptionService>;
  let routerSpy: jasmine.SpyObj<Router>;

  beforeEach(async () => {
    patientSpy = jasmine.createSpyObj('PatientService', [
      'registrationMatch',
      'create',
      'phoneVerificationAvailability',
      'requestPhoneVerification',
      'confirmPhoneVerification',
    ]);
    patientSpy.registrationMatch.and.returnValue(of([]));
    patientSpy.create.and.returnValue(of({ id: 'p9' } as PatientResponse));
    patientSpy.phoneVerificationAvailability.and.returnValue(of({ available: false }));
    userSpy = jasmine.createSpyObj('UserService', ['adminRegister', 'delete']);
    userSpy.adminRegister.and.returnValue(of({ id: 'u1', patientId: 'p9' } as UserDetail));
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error']);
    registrationSpy = jasmine.createSpyObj('RegistrationService', ['create']);
    registrationSpy.create.and.returnValue(of({ id: 'r1' } as HospitalRegistration));
    receptionSpy = jasmine.createSpyObj('ReceptionService', ['getDuplicateCandidates']);
    receptionSpy.getDuplicateCandidates.and.returnValue(of([]));
    routerSpy = jasmine.createSpyObj('Router', ['navigate']);
    const authSpy = jasmine.createSpyObj('AuthService', ['getHospitalId']);
    authSpy.getHospitalId.and.returnValue('h1');
    const hospitalSpy = jasmine.createSpyObj('HospitalService', [
      'list',
      'getMyHospitalAsResponse',
    ]);
    hospitalSpy.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'City Hospital' } as HospitalResponse),
    );
    const roleCtx = {
      isSuperAdmin: () => false,
      hasAnyActiveRole: () => false,
      effectiveHospitalIdForRequest: () => 'h1',
    } as unknown as RoleContextService;

    await TestBed.configureTestingModule({
      imports: [PatientFormComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientSpy },
        { provide: UserService, useValue: userSpy },
        { provide: AuthService, useValue: authSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: HospitalService, useValue: hospitalSpy },
        { provide: RoleContextService, useValue: roleCtx },
        { provide: ReceptionService, useValue: receptionSpy },
        { provide: RegistrationService, useValue: registrationSpy },
        { provide: Router, useValue: routerSpy },
        { provide: ActivatedRoute, useValue: { snapshot: { queryParamMap: new Map() } } },
      ],
    }).compileComponents();

    component = TestBed.createComponent(PatientFormComponent).componentInstance;
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('queries registration-match with the typed phone after the debounce', (done) => {
    patientSpy.registrationMatch.and.returnValue(of([mockMatch()]));
    component.ngOnInit();
    component.form.phoneNumberPrimary = '+22670707070';
    component.onIdentifierChange();
    setTimeout(() => {
      expect(patientSpy.registrationMatch).toHaveBeenCalledWith({
        email: undefined,
        phone: '+22670707070',
        hospitalId: 'h1',
      });
      expect(component.registrationMatches.length).toBe(1);
      done();
    }, 700);
  });

  it('sends the national ID with the identity, so a record of another organisation can be proposed', (done) => {
    patientSpy.registrationMatch.and.returnValue(of([]));
    component.ngOnInit();
    Object.assign(component.form, {
      firstName: 'Awa',
      lastName: 'Ouedraogo',
      dateOfBirth: '1992-05-04',
      phoneNumberPrimary: '+22670707070',
    });
    component.onNationalUniqueIdUpdated({ nationalUniqueId: 'B1234567' });
    setTimeout(() => {
      expect(patientSpy.registrationMatch).toHaveBeenCalledWith({
        email: undefined,
        phone: '+22670707070',
        hospitalId: 'h1',
        firstName: 'Awa',
        lastName: 'Ouedraogo',
        dateOfBirth: '1992-05-04',
        nationalUniqueId: 'B1234567',
      });
      done();
    }, 700);
  });

  it('does not query registration-match for a too-short phone and no email', (done) => {
    component.ngOnInit();
    component.registrationMatches = [mockMatch()];
    component.form.phoneNumberPrimary = '070';
    component.form.email = 'not-an-email';
    component.onIdentifierChange();
    setTimeout(() => {
      expect(patientSpy.registrationMatch).not.toHaveBeenCalled();
      expect(component.registrationMatches.length).toBe(0);
      done();
    }, 700);
  });

  it('re-arms the match card when the identifier changes after a dismissal', (done) => {
    patientSpy.registrationMatch.and.returnValue(of([mockMatch()]));
    component.ngOnInit();
    component.form.phoneNumberPrimary = '+22670707070';
    component.onIdentifierChange();
    setTimeout(() => {
      component.dismissMatch();
      expect(component.matchDismissed).toBeTrue();
      patientSpy.registrationMatch.and.returnValue(of([mockMatch({ patientId: 'p2' })]));
      component.form.phoneNumberPrimary = '+22670707071';
      component.onIdentifierChange();
      setTimeout(() => {
        expect(component.matchDismissed).toBeFalse();
        expect(component.registrationMatches[0]?.patientId).toBe('p2');
        done();
      }, 700);
    }, 700);
  });

  it('links the matched patient to this hospital and navigates to their record', () => {
    component.form.hospitalId = 'h1';
    component.linkPresenceAttested = true;
    component.linkExistingPatient(mockMatch());
    expect(registrationSpy.create).toHaveBeenCalledWith({ patientId: 'p1', hospitalId: 'h1' });
    expect(toastSpy.success).toHaveBeenCalled();
    expect(routerSpy.navigate).toHaveBeenCalledWith(['/patients', 'p1']);
  });

  it('refuses a link until the desk states the patient is present', () => {
    component.form.hospitalId = 'h1';
    component.linkExistingPatient(mockMatch());
    expect(registrationSpy.create).not.toHaveBeenCalled();
    expect(component.linkError).toBe('PATIENTS.LINK_ATTESTATION_REQUIRED');
  });

  it('sends the typed identity and the presence statement with a link', () => {
    Object.assign(component.form, {
      hospitalId: 'h1',
      firstName: ' Jane ',
      lastName: 'Doe',
      dateOfBirth: '1990-01-01',
      phoneNumberPrimary: '+22670707070',
    });
    component.onNationalUniqueIdUpdated({ nationalUniqueId: 'B1234567' });
    component.linkPresenceAttested = true;
    component.linkExistingPatient(mockMatch());
    expect(registrationSpy.create).toHaveBeenCalledWith({
      patientId: 'p1',
      hospitalId: 'h1',
      firstName: 'Jane',
      lastName: 'Doe',
      dateOfBirth: '1990-01-01',
      phone: '+22670707070',
      nationalUniqueId: 'B1234567',
      patientPresentAttested: true,
    });
  });

  it("sends the guardian's phone with a link when the patient has none, as the match used it", () => {
    Object.assign(component.form, {
      hospitalId: 'h1',
      firstName: 'Ina',
      lastName: 'Doe',
      dateOfBirth: '2020-05-06',
      phoneNumberPrimary: '',
      emergencyContactPhone: '+22670717171',
    });
    component.linkPresenceAttested = true;
    component.linkExistingPatient(mockMatch());
    expect(registrationSpy.create).toHaveBeenCalledWith({
      patientId: 'p1',
      hospitalId: 'h1',
      firstName: 'Ina',
      lastName: 'Doe',
      dateOfBirth: '2020-05-06',
      phone: '+22670717171',
      patientPresentAttested: true,
    });
  });

  it('asks the presence statement again when the identity, the national ID or the matches change', (done) => {
    component.ngOnInit();
    component.linkPresenceAttested = true;
    component.form.lastName = 'Other';
    component.onNameOrDobChange();
    expect(component.linkPresenceAttested).toBeFalse();

    component.linkPresenceAttested = true;
    component.onNationalUniqueIdUpdated({ nationalUniqueId: 'B1234567' });
    expect(component.linkPresenceAttested).toBeFalse();

    patientSpy.registrationMatch.and.returnValue(of([mockMatch({ patientId: 'p2' })]));
    component.form.phoneNumberPrimary = '+22670707071';
    component.onIdentifierChange();
    component.linkPresenceAttested = true;
    setTimeout(() => {
      expect(component.registrationMatches[0]?.patientId).toBe('p2');
      expect(component.linkPresenceAttested).toBeFalse();
      done();
    }, 700);
  });

  it('asks the presence statement again after a refused link', () => {
    registrationSpy.create.and.returnValue(throwError(() => ({ status: 404 })));
    component.form.hospitalId = 'h1';
    component.linkPresenceAttested = true;
    component.linkExistingPatient(mockMatch());
    expect(component.linkPresenceAttested).toBeFalse();
  });

  it('sends no partial identity when there is no phone or national ID to match on', () => {
    Object.assign(component.form, {
      hospitalId: 'h1',
      firstName: 'Jane',
      lastName: 'Doe',
      dateOfBirth: '1990-01-01',
      phoneNumberPrimary: '',
    });
    component.linkPresenceAttested = true;
    component.linkExistingPatient(mockMatch());
    expect(registrationSpy.create).toHaveBeenCalledWith({ patientId: 'p1', hospitalId: 'h1' });
  });

  it('surfaces a conflict toast when the link registration returns 409', () => {
    registrationSpy.create.and.returnValue(throwError(() => ({ status: 409 })));
    component.form.hospitalId = 'h1';
    component.linkPresenceAttested = true;
    component.linkExistingPatient(mockMatch());
    expect(toastSpy.error).toHaveBeenCalled();
    expect(component.linking).toBeFalse();
    expect(routerSpy.navigate).not.toHaveBeenCalled();
  });

  it('QA D756: shows the server message on the card when the link fails with 404', () => {
    registrationSpy.create.and.returnValue(
      throwError(() => ({ status: 404, error: { message: 'Patient introuvable' } })),
    );
    component.form.hospitalId = 'h1';
    component.linkPresenceAttested = true;
    component.linkExistingPatient(mockMatch());
    expect(component.linkError).toBe('Patient introuvable');
    expect(toastSpy.error).toHaveBeenCalledWith('Patient introuvable');
    expect(component.linking).toBeFalse();
    expect(routerSpy.navigate).not.toHaveBeenCalled();
  });

  it('blocks submission while a match is neither linked nor dismissed', () => {
    Object.assign(component.form, {
      firstName: 'Jane',
      lastName: 'Doe',
      email: 'jane@example.com',
      phoneNumberPrimary: '+22670707070',
      gender: 'FEMALE',
      dateOfBirth: '1990-01-01',
      country: 'Burkina Faso',
      city: 'Ouagadougou',
      hospitalId: 'h1',
    });
    component.registrationMatches = [mockMatch()];
    component.onSubmit();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(userSpy.adminRegister).not.toHaveBeenCalled();
  });

  it('registers a patient without an email (phone-first) and omits it from both payloads', () => {
    Object.assign(component.form, {
      firstName: 'Awa',
      lastName: 'Ouedraogo',
      email: '',
      phoneNumberPrimary: '+22670707070',
      gender: 'FEMALE',
      dateOfBirth: '1992-05-04',
      country: 'Burkina Faso',
      city: 'Ouagadougou',
      hospitalId: 'h1',
    });
    component.onSubmit();
    expect(userSpy.adminRegister).toHaveBeenCalledWith(
      // QA D626: the server registers a patient only when the patient form says so.
      jasmine.objectContaining({
        email: undefined,
        roleNames: ['PATIENT'],
        patientRegistration: true,
        patient: jasmine.objectContaining({ email: undefined, dateOfBirth: '1992-05-04' }),
      }),
    );
    // QA D626: the record rides on the same call; no second create to fail.
    expect(patientSpy.create).not.toHaveBeenCalled();
    expect(routerSpy.navigate).toHaveBeenCalledWith(['/patients', 'p9']);
  });

  function fillValidForm(): void {
    Object.assign(component.form, {
      firstName: 'Awa',
      lastName: 'Ouedraogo',
      email: '',
      phoneNumberPrimary: '+22670707070',
      gender: 'FEMALE',
      dateOfBirth: '1992-05-04',
      country: 'Burkina Faso',
      city: 'Ouagadougou',
      hospitalId: 'h1',
    });
  }

  it('requires a keep-separate reason and sends it with the atomic registration', () => {
    fillValidForm();
    component.showDuplicateWarning = true;
    component.proceedDespiteDuplicate();
    expect(userSpy.adminRegister).not.toHaveBeenCalled();
    expect(component.serverFieldErrors['duplicateReviewReason']).toBeTruthy();
    component.duplicateReviewReason = '  cdx Documents et prénoms différents  ';
    component.proceedDespiteDuplicate();
    expect(userSpy.adminRegister.calls.mostRecent().args[0].patient?.duplicateReviewReason).toBe(
      'cdx Documents et prénoms différents',
    );
    expect(component.showDuplicateWarning).toBeFalse();
  });

  it('a changed identity clears the previous keep-separate reason', () => {
    component.duplicateReviewReason = 'cdx previous review';
    component.onNameOrDobChange();
    expect(component.duplicateReviewReason).toBe('');
  });

  it('waits for the IU duplicate decision, then includes the approved identity value in registration', () => {
    fillValidForm();
    component.nationalUniqueIdChange = { nationalUniqueId: '000123456789' };
    component.nationalUniqueIdReady = false;
    component.onSubmit();
    expect(userSpy.adminRegister).not.toHaveBeenCalled();
    component.nationalUniqueIdReady = true;
    component.onSubmit();
    expect(userSpy.adminRegister.calls.mostRecent().args[0].patient?.nationalUniqueId).toBe(
      '000123456789',
    );
  });

  it('QA D1403 + D1414: a future date, an impossible date and a digit name are refused on their field, in the same press', () => {
    for (const [field, value] of [
      ['dateOfBirth', '2999-01-01'],
      ['dateOfBirth', '1800-01-01'],
      ['lastName', '12345'],
      ['firstName', '12'],
    ]) {
      fillValidForm();
      Object.assign(component.form, { [field]: value });
      component.onSubmit();
      expect(component.serverFieldErrors[field])
        .withContext(field + value)
        .toBeTruthy();
      expect(userSpy.adminRegister).not.toHaveBeenCalled();
    }
  });

  it('QA D1414: a name with a digit and a letter stays accepted', () => {
    fillValidForm();
    Object.assign(component.form, { firstName: 'A1' });
    component.onSubmit();
    expect(component.serverFieldErrors['firstName']).toBeUndefined();
  });

  it('QA D626: a refused registration leaves nothing to compensate and keeps the form open', () => {
    userSpy.adminRegister.and.returnValue(throwError(() => ({ status: 400, error: {} })));
    fillValidForm();
    component.onSubmit();
    expect(userSpy.delete).not.toHaveBeenCalled();
    expect(patientSpy.create).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(routerSpy.navigate).not.toHaveBeenCalled();
  });

  it('QA D725: a 409 for an existing patient shows the server reason and offers the existing record', () => {
    // The round-10 click landed before the debounced match check answered.
    userSpy.adminRegister.and.returnValue(
      throwError(() => ({
        status: 409,
        error: { message: 'Un patient ... est déjà enregistré.' },
      })),
    );
    patientSpy.registrationMatch.and.returnValue(of([mockMatch()]));
    fillValidForm();
    component.onSubmit();

    expect(toastSpy.error).toHaveBeenCalledWith('Un patient ... est déjà enregistré.');
    // QA D1061 / D1064: the re-query also carries the identity typed in the form.
    expect(patientSpy.registrationMatch).toHaveBeenCalledWith({
      email: undefined,
      phone: '+22670707070',
      hospitalId: 'h1',
      firstName: 'Awa',
      lastName: 'Ouedraogo',
      dateOfBirth: '1992-05-04',
    });
    expect(component.registrationMatches.length).toBe(1);
    expect(component.matchDismissed).toBeFalse();
    expect(routerSpy.navigate).not.toHaveBeenCalled();
  });

  it('QA D1072: a client-side refusal marks every missing field and focuses the first', () => {
    const fixture = TestBed.createComponent(PatientFormComponent);
    const form = fixture.componentInstance;
    form.ngOnInit();
    document.body.appendChild(fixture.nativeElement);
    try {
      fixture.detectChanges();
      Object.assign(form.form, { firstName: 'Abdoul', lastName: '', hospitalId: 'h1' });
      form.onSubmit();
      fixture.detectChanges();

      const el = fixture.nativeElement as HTMLElement;
      const last = el.querySelector<HTMLInputElement>('#lastName')!;
      expect(last.getAttribute('aria-invalid')).toBe('true');
      expect(last.getAttribute('aria-describedby')).toBe('lastName-server-error');
      expect(el.querySelector('#lastName-server-error')?.textContent).toContain(
        'COMMON.FIELD_REQUIRED',
      );
      for (const id of ['phonePrimary', 'dob', 'gender', 'country', 'city']) {
        expect(el.querySelector(`#${id}`)?.getAttribute('aria-invalid'))
          .withContext(id)
          .toBe('true');
      }
      // The first refused field in reading order has the focus.
      expect(document.activeElement).toBe(last);
      expect(el.querySelector('#firstName')?.getAttribute('aria-invalid')).toBeNull();
      expect(userSpy.adminRegister).not.toHaveBeenCalled();
    } finally {
      fixture.nativeElement.remove();
    }
  });

  it('QA D1061: a child with no phone of their own is registered under the guardian phone', () => {
    fillValidForm();
    Object.assign(component.form, {
      firstName: 'Abdoul Aziz',
      lastName: 'Nikiéma',
      dateOfBirth: '2021-08-19',
      phoneNumberPrimary: '',
      emergencyContactName: 'Boukari Nikiéma',
      emergencyContactPhone: '+22676334455',
    });
    expect(component.phoneRequired).toBeFalse();
    component.onSubmit();
    expect(userSpy.adminRegister).toHaveBeenCalledWith(
      jasmine.objectContaining({
        phoneNumber: '+22676334455',
        patient: jasmine.objectContaining({ phoneNumberPrimary: '+22676334455' }),
      }),
    );
  });

  it('QA D1061: a match that only shares the contact does not block the registration', () => {
    fillValidForm();
    component.form.dateOfBirth = '2021-08-19';
    component.registrationMatches = [mockMatch({ sameIdentity: false, birthYear: 1985 })];
    expect(component.identityMatches.length).toBe(0);
    expect(component.sharedContactMatches.length).toBe(1);
    component.onSubmit();
    expect(userSpy.adminRegister).toHaveBeenCalled();
  });

  it('QA D1061 review: a phone match born the same year still asks (a spelling variant)', () => {
    fillValidForm();
    component.form.dateOfBirth = '1990-04-02';
    component.registrationMatches = [mockMatch({ sameIdentity: false, birthYear: 1990 })];
    component.onSubmit();
    expect(userSpy.adminRegister).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('PATIENTS.MATCH_DECIDE');
  });

  it('QA D1061 review: a shared e-mail still asks (an e-mail is one person)', () => {
    fillValidForm();
    component.form.dateOfBirth = '2021-08-19';
    component.registrationMatches = [
      mockMatch({ sameIdentity: false, birthYear: 1985, matchedOn: 'EMAIL' }),
    ];
    component.onSubmit();
    expect(userSpy.adminRegister).not.toHaveBeenCalled();
  });

  it('QA D1061 review: a refused submit leaves the blank phone blank (the guardian number goes into the request only)', () => {
    fillValidForm();
    Object.assign(component.form, {
      phoneNumberPrimary: '',
      emergencyContactPhone: '+22676334455',
      city: '',
    });
    component.onSubmit();
    expect(userSpy.adminRegister).not.toHaveBeenCalled();
    expect(component.form.phoneNumberPrimary).toBe('');
  });

  it('QA D1064: the same name and date of birth is looked up even with no phone match', (done) => {
    component.ngOnInit();
    Object.assign(component.form, {
      firstName: 'Rakiéta',
      lastName: 'Ouédraogo',
      dateOfBirth: '1993-05-14',
      phoneNumberPrimary: '',
    });
    component.onNameOrDobChange();
    setTimeout(() => {
      expect(patientSpy.registrationMatch).toHaveBeenCalledWith(
        jasmine.objectContaining({
          firstName: 'Rakiéta',
          lastName: 'Ouédraogo',
          dateOfBirth: '1993-05-14',
        }),
      );
      done();
    }, 700);
  });

  it('QA D1064: an IDENTITY match still asks the desk to link or dismiss', () => {
    fillValidForm();
    component.registrationMatches = [mockMatch({ matchedOn: 'IDENTITY', sameIdentity: true })];
    component.onSubmit();
    expect(userSpy.adminRegister).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('PATIENTS.MATCH_DECIDE');
  });

  it('QA D725: any other refusal does not re-query the match', () => {
    userSpy.adminRegister.and.returnValue(throwError(() => ({ status: 400, error: {} })));
    fillValidForm();
    component.onSubmit();
    expect(patientSpy.registrationMatch).not.toHaveBeenCalled();
  });

  it('sends and confirms an SMS verification code, then attaches the challenge to the create payload', () => {
    patientSpy.requestPhoneVerification.and.returnValue(
      of({
        challengeId: 'ch1',
        maskedPhone: '+•••••••••70',
        expiresAt: '2026-08-20T00:05:00',
        verified: false,
      } as PhoneVerificationChallenge),
    );
    patientSpy.confirmPhoneVerification.and.returnValue(
      of({
        challengeId: 'ch1',
        maskedPhone: '+•••••••••70',
        expiresAt: '2026-08-20T00:05:00',
        verified: true,
      } as PhoneVerificationChallenge),
    );
    component.form.phoneNumberPrimary = '+22670707070';
    component.sendPhoneVerification();
    expect(component.otpChallengeId).toBe('ch1');
    component.otpCode = '123456';
    component.confirmPhoneVerification();
    expect(component.phoneVerified).toBeTrue();

    Object.assign(component.form, {
      firstName: 'Awa',
      lastName: 'Ouedraogo',
      email: '',
      gender: 'FEMALE',
      dateOfBirth: '1992-05-04',
      country: 'Burkina Faso',
      city: 'Ouagadougou',
      hospitalId: 'h1',
    });
    component.onSubmit();
    expect(userSpy.adminRegister).toHaveBeenCalledWith(
      jasmine.objectContaining({
        patient: jasmine.objectContaining({ phoneVerificationId: 'ch1' }),
      }),
    );
  });

  it('invalidates a completed verification when the phone number changes', () => {
    component.ngOnInit();
    component.phoneVerified = true;
    component.otpChallengeId = 'ch1';
    component.form.phoneNumberPrimary = '+22670000000';
    component.onIdentifierChange();
    expect(component.phoneVerified).toBeFalse();
    expect(component.otpChallengeId).toBeNull();
  });

  it('proceeds with a fresh registration once the match is dismissed', () => {
    Object.assign(component.form, {
      firstName: 'Jane',
      lastName: 'Doe',
      email: 'jane@example.com',
      phoneNumberPrimary: '+22670707070',
      gender: 'FEMALE',
      dateOfBirth: '1990-01-01',
      country: 'Burkina Faso',
      city: 'Ouagadougou',
      hospitalId: 'h1',
    });
    component.registrationMatches = [mockMatch()];
    component.dismissMatch();
    component.onSubmit();
    expect(userSpy.adminRegister).toHaveBeenCalled();
    expect(routerSpy.navigate).toHaveBeenCalledWith(['/patients', 'p9']);
  });

  it('QA D986: the match sentence says where the matched records are', () => {
    component.registrationMatches = [{ ...mockMatch(), alreadyRegisteredHere: true }];
    expect(component.matchDescriptionKey()).toBe('PATIENTS.EXISTING_MATCH_DESC_HERE');
    component.registrationMatches = [{ ...mockMatch(), alreadyRegisteredHere: false }];
    expect(component.matchDescriptionKey()).toBe('PATIENTS.EXISTING_MATCH_DESC');
    component.registrationMatches = [
      { ...mockMatch(), alreadyRegisteredHere: true },
      { ...mockMatch(), patientId: 'p9', alreadyRegisteredHere: false },
    ];
    expect(component.matchDescriptionKey()).toBe('PATIENTS.EXISTING_MATCH_DESC_MIXED');
  });

  it('QA D1118: a same-name-and-birth-date match is not described as a phone or e-mail match', () => {
    component.registrationMatches = [mockMatch({ matchedOn: 'IDENTITY' })];
    expect(component.matchDescriptionKey()).toBe('PATIENTS.EXISTING_MATCH_DESC_IDENTITY');
    component.registrationMatches = [
      mockMatch({ matchedOn: 'IDENTITY', alreadyRegisteredHere: true }),
    ];
    expect(component.matchDescriptionKey()).toBe('PATIENTS.EXISTING_MATCH_DESC_IDENTITY_HERE');
    component.registrationMatches = [
      mockMatch({ matchedOn: 'IDENTITY', alreadyRegisteredHere: true }),
      mockMatch({ patientId: 'p9', matchedOn: 'IDENTITY' }),
    ];
    expect(component.matchDescriptionKey()).toBe('PATIENTS.EXISTING_MATCH_DESC_IDENTITY_MIXED');
    component.registrationMatches = [
      mockMatch({ matchedOn: 'IDENTITY' }),
      mockMatch({ patientId: 'p9', matchedOn: 'EMAIL' }),
    ];
    expect(component.matchDescriptionKey()).toBe('PATIENTS.EXISTING_MATCH_DESC_BOTH');
  });

  it('QA D1118 guard: every basis and place has its sentence in each language, naming the right basis', () => {
    const bundles: Record<string, Record<string, unknown>> = { en, fr, es };
    const lookup = (b: Record<string, unknown>, key: string): string =>
      key.split('.').reduce<unknown>((n, k) => (n as Record<string, unknown>)?.[k], b) as string;
    const phoneWords: Record<string, RegExp> = { en: /phone/i, fr: /téléphone/i, es: /teléfono/i };
    const birthWords: Record<string, RegExp> = {
      en: /date of birth/i,
      fr: /naissance/i,
      es: /nacimiento/i,
    };
    for (const [basis, places] of Object.entries(MATCH_DESCRIPTION_KEYS)) {
      for (const key of Object.values(places)) {
        for (const [lang, bundle] of Object.entries(bundles)) {
          const text = lookup(bundle, key);
          expect(typeof text)
            .withContext(`${lang}:${key}`)
            .toBe('string');
          if (basis === '_IDENTITY') {
            expect(text).withContext(`${lang}:${key}`).not.toMatch(phoneWords[lang]);
            expect(text).withContext(`${lang}:${key}`).toMatch(birthWords[lang]);
          } else if (basis === '') {
            expect(text).withContext(`${lang}:${key}`).toMatch(phoneWords[lang]);
          } else {
            expect(text).withContext(`${lang}:${key}`).toMatch(phoneWords[lang]);
            expect(text).withContext(`${lang}:${key}`).toMatch(birthWords[lang]);
          }
        }
      }
    }
  });
});
