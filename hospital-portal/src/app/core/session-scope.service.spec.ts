import { TestBed } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';

import { AuthService, LoginUserProfile, SessionBootstrapResponse } from '../auth/auth.service';
import { RoleContextService } from './role-context.service';
import { SessionEndService } from './session-end.service';
import { SessionScopeService } from './session-scope.service';

/**
 * E9 #55b — the hospital scope is hydrated from the live session, never from
 * the token, and a non-admin's permitted set is applied exactly as the server
 * states it (the portal used to collapse it to one hospital).
 */
describe('SessionScopeService', () => {
  const h1 = '11111111-1111-1111-1111-111111111111';
  const h2 = '22222222-2222-2222-2222-222222222222';
  const h3 = '33333333-3333-3333-3333-333333333333';

  let auth: jasmine.SpyObj<AuthService>;
  let roleContext: RoleContextService;
  let service: SessionScopeService;
  let stored: LoginUserProfile | null;

  function bootstrap(overrides: Partial<SessionBootstrapResponse> = {}): SessionBootstrapResponse {
    return {
      userId: 'u-1',
      username: 'nurse.one',
      email: 'nurse@example.test',
      authSource: 'internal',
      roles: ['ROLE_NURSE'],
      superAdmin: false,
      hospitalAdmin: false,
      primaryHospitalId: h1,
      primaryHospitalName: 'CHU Yalgado',
      permittedHospitalIds: [h1, h2, h3],
      staffId: 's-1',
      staffRoleCode: 'ROLE_NURSE',
      ...overrides,
    };
  }

  beforeEach(() => {
    stored = null;
    auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'sessionBootstrap',
      'getRoles',
      'getUserProfile',
      'setUserProfile',
      'logout',
    ]);
    auth.getRoles.and.returnValue(['ROLE_NURSE']);
    auth.getUserProfile.and.callFake(() => stored);
    auth.setUserProfile.and.callFake((p: LoginUserProfile) => {
      stored = p;
    });
    TestBed.configureTestingModule({
      providers: [
        RoleContextService,
        SessionScopeService,
        { provide: AuthService, useValue: auth },
      ],
    });
    roleContext = TestBed.inject(RoleContextService);
    service = TestBed.inject(SessionScopeService);
  });

  it("keeps the person's staff record at each hospital the server names", () => {
    const staffRecords = [
      { hospitalId: h1, staffId: 's-1' },
      { hospitalId: h2, staffId: 's-2' },
    ];
    service.applyBootstrap(bootstrap({ staffRecords }));
    expect(stored?.staffRecords).toEqual(staffRecords);
  });

  describe('the session bootstrap belongs to the session that asked for it', () => {
    it('a sign-out cancels a pending bootstrap: its answer applies no profile, roles or scope', () => {
      const answer = new Subject<SessionBootstrapResponse>();
      auth.sessionBootstrap.and.returnValue(answer);
      const setRoles = spyOn(roleContext, 'setRoles').and.callThrough();
      let completed = false;
      service.hydrate().subscribe({ complete: () => (completed = true) });

      TestBed.inject(SessionEndService).end();
      answer.next(bootstrap());

      expect(answer.observed).toBeFalse();
      expect(completed).toBeTrue();
      expect(stored).toBeNull();
      expect(auth.setUserProfile).not.toHaveBeenCalled();
      expect(setRoles).not.toHaveBeenCalled();
      expect(roleContext.permittedHospitalIds).toEqual([]);
    });

    it('a support session started or stopped meanwhile: the earlier answer applies nothing', () => {
      const answer = new Subject<SessionBootstrapResponse>();
      auth.sessionBootstrap.and.returnValue(answer);
      service.hydrate().subscribe();

      TestBed.inject(SessionEndService).changeIdentity();
      answer.next(bootstrap());

      expect(auth.setUserProfile).not.toHaveBeenCalled();
    });

    it('a bootstrap asked after the sign-out is applied', () => {
      TestBed.inject(SessionEndService).end();
      auth.sessionBootstrap.and.returnValue(of(bootstrap()));

      service.hydrate().subscribe();

      expect(stored?.username).toBe('nurse.one');
    });
  });

  it('applies the permitted set exactly as the server states it — a nurse with three hospitals keeps three', () => {
    auth.sessionBootstrap.and.returnValue(of(bootstrap()));

    let emitted: SessionBootstrapResponse | null | undefined;
    service.hydrate().subscribe((b) => (emitted = b));

    expect(emitted?.userId).toBe('u-1');
    expect(roleContext.permittedHospitalIds).toEqual([h1, h2, h3]);
    expect(roleContext.activeHospitalId).toBe(h1);
    expect(roleContext.activeRoles).toEqual(['ROLE_NURSE']);
    expect(stored?.hospitalIds).toEqual([h1, h2, h3]);
    expect(stored?.primaryHospitalName).toBe('CHU Yalgado');
    expect(stored?.profileType).toBe('STAFF');
  });

  it('locks a single-hospital user to that hospital', () => {
    service.applyBootstrap(bootstrap({ permittedHospitalIds: [h2], primaryHospitalId: h1 }));

    expect(roleContext.activeHospitalId).toBe(h2);
  });

  it('keeps the login-only fields on the stored profile across a re-hydration', () => {
    service.applyBootstrap(bootstrap(), {
      forcePasswordChange: true,
      phoneNumber: '+22670000000',
      licenseNumber: 'BF-123',
    });
    service.applyBootstrap(bootstrap());

    expect(stored?.forcePasswordChange).toBeTrue();
    expect(stored?.phoneNumber).toBe('+22670000000');
    expect(stored?.licenseNumber).toBe('BF-123');
  });

  it('does not promote an internal selected role when bootstrap lists super-admin account assignments', () => {
    auth.getRoles.and.returnValue(['ROLE_DOCTOR']);
    service.applyBootstrap(
      bootstrap({ roles: ['ROLE_DOCTOR', 'ROLE_SUPER_ADMIN'], superAdmin: true }),
    );

    expect(roleContext.activeRoles).toEqual(['ROLE_DOCTOR']);
    expect(roleContext.activeRole).toBe('ROLE_DOCTOR');
    expect(roleContext.globalView()).toBeFalse();
    expect(roleContext.effectiveHospitalIdForRequest()).toBe(h1);
  });

  it('retains the live-role hydration contract for an SSO session', () => {
    auth.getRoles.and.returnValue(['ROLE_DOCTOR']);
    service.applyBootstrap(
      bootstrap({ authSource: 'keycloak', roles: ['ROLE_SUPER_ADMIN'], superAdmin: true }),
    );
    expect(roleContext.activeRoles).toEqual(['ROLE_SUPER_ADMIN']);
    expect(roleContext.globalView()).toBeTrue();
  });

  it('carries the provider-user flag into the role context, and clears it on the next bootstrap', () => {
    service.applyBootstrap(bootstrap({ providerUser: true }));
    expect(roleContext.providerUser()).toBeTrue();

    service.applyBootstrap(bootstrap());
    expect(roleContext.providerUser()).toBeFalse();
  });

  it('a clinician signs in after a pharmacy user, with a failed bootstrap: the broadcast gate opens for them', () => {
    // The pharmacy user's session.
    auth.getRoles.and.returnValue(['ROLE_PHARMACIST']);
    service.applyBootstrap(bootstrap({ roles: ['ROLE_PHARMACIST'], providerUser: true }));
    expect(roleContext.providerUser()).toBeTrue();

    // Sign-out (AuthService.logout clears the session flags).
    roleContext.clearSession();
    expect(roleContext.providerUser()).toBeFalse();
    expect(roleContext.sessionResolved()).toBeFalse();

    // The clinician's bootstrap fails: resolved from the stored profile, never the old flag.
    roleContext.setProviderUser(true); // even if something left it set
    auth.sessionBootstrap.and.returnValue(throwError(() => new Error('down')));
    service.hydrate().subscribe();

    // The shell's gate: resolved and not a provider user.
    expect(roleContext.sessionResolved()).toBeTrue();
    expect(roleContext.providerUser()).toBeFalse();
  });

  it('falls back to the stored profile when the server cannot be asked, and emits null', () => {
    stored = {
      id: 'u-1',
      username: 'nurse.one',
      email: '',
      roles: ['ROLE_NURSE'],
      active: true,
      primaryHospitalId: h2,
      hospitalIds: [h2, h3],
    };
    auth.sessionBootstrap.and.returnValue(throwError(() => new Error('offline')));

    let emitted: SessionBootstrapResponse | null | undefined = undefined;
    service.hydrate().subscribe((b) => (emitted = b));

    expect(emitted).toBeNull();
    expect(roleContext.permittedHospitalIds).toEqual([h2, h3]);
    expect(roleContext.activeHospitalId).toBe(h2);
  });

  it('keeps the current active hospital when it is still permitted and no primary is stated', () => {
    roleContext.activeHospitalId = h3;
    service.applyScope([h2, h3], null);

    expect(roleContext.activeHospitalId).toBe(h3);
  });

  it('drops an active hospital the session no longer permits', () => {
    roleContext.activeHospitalId = h1;
    service.applyScope([h2, h3], null);

    expect(roleContext.activeHospitalId).toBe(h2);
  });

  it('clears the scope when the session permits nothing', () => {
    roleContext.activeHospitalId = h1;
    service.applyScope([], null);

    expect(roleContext.permittedHospitalIds).toEqual([]);
    expect(roleContext.activeHospitalId).toBeNull();
  });

  describe('one role at several hospitals (QA r118, Y-1)', () => {
    const names = [
      { id: h1, name: 'Hospital 1' },
      { id: h2, name: 'Hospital 2' },
    ];

    beforeEach(() => {
      sessionStorage.removeItem('hms.chosenHospital');
      roleContext.forgetChosenHospital();
    });
    afterEach(() => sessionStorage.removeItem('hms.chosenHospital'));

    it('offers the hospitals the session works at, and owes a choice', () => {
      service.applyBootstrap(bootstrap({ permittedHospitalIds: [h1, h2], workHospitals: names }));

      expect(roleContext.hospitalChoices()).toEqual(names);
      expect(roleContext.hospitalChoicePending()).toBeTrue();
      expect(stored?.workHospitals).toEqual(names);
    });

    it('never offers a hospital outside the permitted set, whatever the answer lists', () => {
      service.applyBootstrap(
        bootstrap({
          permittedHospitalIds: [h1, h2],
          workHospitals: [...names, { id: h3, name: 'Not theirs' }],
        }),
      );

      expect(roleContext.hospitalChoices()).toEqual(names);
      expect(roleContext.chooseHospital(h3)).toBeFalse();
    });

    it('a re-hydration keeps the chosen hospital, not the primary one', () => {
      service.applyBootstrap(bootstrap({ permittedHospitalIds: [h1, h2], workHospitals: names }));
      roleContext.chooseHospital(h2);

      service.applyBootstrap(bootstrap({ permittedHospitalIds: [h1, h2], workHospitals: names }));

      expect(roleContext.activeHospitalId).toBe(h2);
      expect(roleContext.hospitalChoicePending()).toBeFalse();
    });

    it('a choice the session no longer permits is forgotten, and the scope falls back', () => {
      service.applyBootstrap(bootstrap({ permittedHospitalIds: [h1, h2], workHospitals: names }));
      roleContext.chooseHospital(h2);

      service.applyBootstrap(bootstrap({ permittedHospitalIds: [h1], workHospitals: [names[0]] }));

      expect(roleContext.activeHospitalId).toBe(h1);
      expect(roleContext.chosenHospitalId).toBeNull();
      expect(roleContext.hospitalChoices()).toEqual([]);
    });

    it('a hospital the server refused leaves the choice too', () => {
      service.applyBootstrap(bootstrap({ permittedHospitalIds: [h1, h2], workHospitals: names }));
      roleContext.chooseHospital(h2);

      service.forgetHospital(h2);

      expect(roleContext.chosenHospitalId).toBeNull();
      expect(roleContext.activeHospitalId).toBeNull();
      expect(roleContext.workHospitals).toEqual([names[0]]);
    });

    it('the stored profile stands in with the same hospitals when the server cannot be asked', () => {
      service.applyBootstrap(bootstrap({ permittedHospitalIds: [h1, h2], workHospitals: names }));
      roleContext.setWorkHospitals([]);

      service.applyStoredProfile();

      expect(roleContext.hospitalChoices()).toEqual(names);
    });
  });
});
