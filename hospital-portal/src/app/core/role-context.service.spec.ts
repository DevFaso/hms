import { TestBed } from '@angular/core/testing';
import { RoleContextService } from './role-context.service';

describe('RoleContextService', () => {
  let svc: RoleContextService;

  beforeEach(() => {
    TestBed.configureTestingModule({});
    svc = TestBed.inject(RoleContextService);
  });

  // ── isReceptionist (the bug fix this branch is built around) ──

  it('isReceptionist() returns true for the prefixed JWT shape (ROLE_RECEPTIONIST)', () => {
    svc.setRoles(['ROLE_RECEPTIONIST']);
    expect(svc.isReceptionist()).toBeTrue();
  });

  it('isReceptionist() returns true for the bare legacy shape (RECEPTIONIST)', () => {
    svc.setRoles(['RECEPTIONIST']);
    expect(svc.isReceptionist()).toBeTrue();
  });

  it('isReceptionist() returns false when neither shape is present', () => {
    svc.setRoles(['ROLE_DOCTOR', 'ROLE_NURSE']);
    expect(svc.isReceptionist()).toBeFalse();
  });

  it('isReceptionist() returns false on an empty role set', () => {
    svc.setRoles([]);
    expect(svc.isReceptionist()).toBeFalse();
  });

  // ── isSuperAdmin signal ─────────────────────────────────────

  it('isSuperAdmin computes true for ROLE_SUPER_ADMIN', () => {
    svc.setRoles(['ROLE_SUPER_ADMIN']);
    expect(svc.isSuperAdmin()).toBeTrue();
  });

  it('isSuperAdmin computes false for non-admin roles', () => {
    svc.setRoles(['ROLE_DOCTOR']);
    expect(svc.isSuperAdmin()).toBeFalse();
  });

  // ── activeRole auto-set on single-role users ────────────────

  it('setRoles auto-selects activeRole when exactly one role is provided', () => {
    svc.setRoles(['ROLE_NURSE']);
    expect(svc.activeRole).toBe('ROLE_NURSE');
  });

  it('setRoles does not auto-select activeRole for multi-role users', () => {
    svc.setRoles(['ROLE_DOCTOR', 'ROLE_NURSE']);
    expect(svc.activeRole).toBeNull();
  });

  it('activeRole setter and getter round-trip', () => {
    svc.activeRole = 'ROLE_DOCTOR';
    expect(svc.activeRole).toBe('ROLE_DOCTOR');
    svc.activeRole = null;
    expect(svc.activeRole).toBeNull();
  });

  // ── activeHospitalId setter/getter ──────────────────────────

  it('activeHospitalId setter and getter round-trip', () => {
    expect(svc.activeHospitalId).toBeNull();
    svc.activeHospitalId = 'h-1';
    expect(svc.activeHospitalId).toBe('h-1');
    expect(svc.activeHospitalIdSignal()).toBe('h-1');
  });

  // ── permittedHospitalIds ────────────────────────────────────

  it('setPermittedHospitalIds is reflected by the getter', () => {
    expect(svc.permittedHospitalIds).toEqual([]);
    svc.setPermittedHospitalIds(['h-1', 'h-2']);
    expect(svc.permittedHospitalIds).toEqual(['h-1', 'h-2']);
  });

  // ── activeRoles getter ──────────────────────────────────────

  it('activeRoles getter returns the current role list', () => {
    svc.setRoles(['ROLE_DOCTOR', 'ROLE_HOSPITAL_ADMIN']);
    expect(svc.activeRoles).toEqual(['ROLE_DOCTOR', 'ROLE_HOSPITAL_ADMIN']);
  });

  // ── hasRole ─────────────────────────────────────────────────

  it('hasRole returns true for a present role and false otherwise', () => {
    svc.setRoles(['ROLE_DOCTOR']);
    expect(svc.hasRole('ROLE_DOCTOR')).toBeTrue();
    expect(svc.hasRole('ROLE_NURSE')).toBeFalse();
  });

  // ── hasAnyActiveRole: the same doctor equivalence as RoleGuard ──

  it('hasAnyActiveRole admits a surgeon to a list naming ROLE_DOCTOR, as RoleGuard does', () => {
    svc.setRoles(['ROLE_SURGEON']); // single role → pinned as the active role
    expect(svc.hasAnyActiveRole(['ROLE_DOCTOR'])).toBeTrue();
  });

  it('hasAnyActiveRole admits a multi-role physician with no pinned role', () => {
    svc.setRoles(['ROLE_PHYSICIAN', 'ROLE_HOSPITAL_ADMIN']);
    expect(svc.activeRole).toBeNull();
    expect(svc.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_NURSE'])).toBeTrue();
  });

  it('hasAnyActiveRole never widens a list that names no doctor', () => {
    // The pharmacist-verify gate: expansion is of the HELD roles, so a
    // prescriber is never offered the verify button.
    const verifierRoles = ['ROLE_PHARMACIST', 'ROLE_PHARMACY_VERIFIER', 'ROLE_SUPER_ADMIN'];
    svc.setRoles(['ROLE_DOCTOR', 'ROLE_SURGEON']);
    expect(svc.hasAnyActiveRole(verifierRoles)).toBeFalse();
    svc.activeRole = 'ROLE_PHYSICIAN';
    expect(svc.hasAnyActiveRole(verifierRoles)).toBeFalse();
  });

  it('hasAnyActiveRoleExactly keeps the raw comparison for the isDoctor-backed gates', () => {
    svc.setRoles(['ROLE_SURGEON']);
    expect(svc.hasAnyActiveRoleExactly(['ROLE_DOCTOR'])).toBeFalse();
    expect(svc.hasAnyActiveRoleExactly(['ROLE_SURGEON'])).toBeTrue();
    svc.setRoles(['ROLE_PHYSICIAN', 'ROLE_NURSE']);
    expect(svc.hasAnyActiveRoleExactly(['ROLE_DOCTOR'])).toBeFalse();
  });

  it('hasAnyActiveRole still honours a pinned non-doctor role over held doctor roles', () => {
    svc.setRoles(['ROLE_SURGEON', 'ROLE_NURSE']);
    svc.activeRole = 'ROLE_NURSE';
    expect(svc.hasAnyActiveRole(['ROLE_DOCTOR'])).toBeFalse();
  });

  // ── Cross-tenant scope (super-admin global view) ────────────
  //   docs/super-admin-cross-tenant-design.md

  it('starts with globalView=false and selectedHospitalId=null by default', () => {
    expect(svc.globalView()).toBeFalse();
    expect(svc.selectedHospitalId()).toBeNull();
  });

  it('markSuperAdminGlobalDefaults flips globalView for SUPER_ADMIN only', () => {
    svc.setRoles(['ROLE_SUPER_ADMIN']);
    svc.markSuperAdminGlobalDefaults();
    expect(svc.globalView()).toBeTrue();
    expect(svc.selectedHospitalId()).toBeNull();
  });

  it('markSuperAdminGlobalDefaults is a no-op for non-super-admin roles', () => {
    svc.setRoles(['ROLE_DOCTOR']);
    svc.markSuperAdminGlobalDefaults();
    expect(svc.globalView()).toBeFalse();
  });

  it('scopeToHospital pins the user to a hospital and clears globalView', () => {
    svc.setRoles(['ROLE_SUPER_ADMIN']);
    svc.markSuperAdminGlobalDefaults();
    svc.scopeToHospital('hosp-42');
    expect(svc.globalView()).toBeFalse();
    expect(svc.selectedHospitalId()).toBe('hosp-42');
  });

  it('scopeToHospital ignores empty hospital IDs', () => {
    svc.setRoles(['ROLE_SUPER_ADMIN']);
    svc.scopeToHospital('hosp-42');
    svc.scopeToHospital('');
    expect(svc.selectedHospitalId()).toBe('hosp-42');
  });

  it('enableGlobalView clears the selected hospital', () => {
    svc.setRoles(['ROLE_SUPER_ADMIN']);
    svc.scopeToHospital('hosp-42');
    svc.enableGlobalView();
    expect(svc.globalView()).toBeTrue();
    expect(svc.selectedHospitalId()).toBeNull();
  });

  // ── effectiveHospitalIdForRequest (auth interceptor contract) ──
  //   The interceptor uses this signal as the X-Hospital-Id header
  //   value. A null result means "omit the header entirely".

  it('effectiveHospitalIdForRequest is null for super-admin in global view', () => {
    svc.setRoles(['ROLE_SUPER_ADMIN']);
    svc.markSuperAdminGlobalDefaults();
    expect(svc.effectiveHospitalIdForRequest()).toBeNull();
  });

  it('effectiveHospitalIdForRequest returns the selected hospital for scoped super-admin', () => {
    svc.setRoles(['ROLE_SUPER_ADMIN']);
    svc.scopeToHospital('hosp-42');
    expect(svc.effectiveHospitalIdForRequest()).toBe('hosp-42');
  });

  it('effectiveHospitalIdForRequest returns activeHospitalId for non-super-admin', () => {
    svc.setRoles(['ROLE_DOCTOR']);
    svc.activeHospitalId = 'hosp-7';
    expect(svc.effectiveHospitalIdForRequest()).toBe('hosp-7');
  });

  it('effectiveHospitalIdForRequest never leaks selectedHospitalId for non-super-admin', () => {
    // Defensive: even if selectedHospitalId somehow got set on a non-super-admin
    // (it shouldn't — `scopeToHospital` is gated by the chip, which only renders
    // for super-admins — but the signal's mutator doesn't itself check the role),
    // the computed must still return the user's regular activeHospitalId.
    svc.setRoles(['ROLE_NURSE']);
    svc.activeHospitalId = 'hosp-7';
    svc.scopeToHospital('hosp-99');
    expect(svc.effectiveHospitalIdForRequest()).toBe('hosp-7');
  });

  // ── D7: which held role would have opened a refused page ──

  describe('roleThatWouldAllow', () => {
    afterEach(() => svc.clearSession());

    it('names ROLE_SUPER_ADMIN on a server refusal when the account holds it', () => {
      svc.setHeldRoles(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']);
      svc.activeRole = 'ROLE_HOSPITAL_ADMIN';
      svc.noteRefusal(null);
      expect(svc.roleThatWouldAllow()).toBe('ROLE_SUPER_ADMIN');
    });

    it('names the held role a refused route asked for', () => {
      svc.setHeldRoles(['ROLE_NURSE', 'ROLE_DOCTOR']);
      svc.activeRole = 'ROLE_NURSE';
      svc.noteRefusal(['ROLE_DOCTOR']);
      expect(svc.roleThatWouldAllow()).toBe('ROLE_DOCTOR');
    });

    it('names nothing when no other held role satisfies the route', () => {
      svc.setHeldRoles(['ROLE_NURSE', 'ROLE_SUPER_ADMIN']);
      svc.activeRole = 'ROLE_NURSE';
      svc.noteRefusal(['ROLE_DOCTOR']);
      expect(svc.roleThatWouldAllow()).toBeNull();
    });

    it('names nothing when the active role already is the super-admin', () => {
      svc.setHeldRoles(['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN']);
      svc.activeRole = 'ROLE_SUPER_ADMIN';
      svc.noteRefusal(null);
      expect(svc.roleThatWouldAllow()).toBeNull();
    });

    it('keeps the held roles across a reload and forgets them at sign-out', () => {
      svc.setHeldRoles(['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN']);
      expect(JSON.parse(sessionStorage.getItem('hms.heldRoles') ?? '[]')).toEqual([
        'ROLE_SUPER_ADMIN',
        'ROLE_HOSPITAL_ADMIN',
      ]);
      svc.clearSession();
      expect(svc.heldRoles).toEqual([]);
      expect(sessionStorage.getItem('hms.heldRoles')).toBeNull();
    });
  });

  // ── QA D2121: a late session bootstrap never undoes the URL's or the chip's choice ──
  describe('super-admin scope choice', () => {
    const HOSPITAL_B = '22222222-2222-4222-8222-222222222222';

    beforeEach(() => {
      svc.setRoles(['ROLE_SUPER_ADMIN']);
      svc.markSuperAdminGlobalDefaults();
    });

    it('lands in global view when nothing was chosen', () => {
      expect(svc.globalView()).toBeTrue();
    });

    it('keeps a hospital pick through a later re-hydration', () => {
      svc.scopeToHospital(HOSPITAL_B);
      svc.markSuperAdminGlobalDefaults();
      expect(svc.globalView()).toBeFalse();
      expect(svc.effectiveHospitalIdForRequest()).toBe(HOSPITAL_B);
    });

    it('a fresh login forgets the earlier pick', () => {
      svc.scopeToHospital(HOSPITAL_B);
      svc.resetSuperAdminScope();
      expect(svc.globalView()).toBeTrue();
      expect(svc.selectedHospitalId()).toBeNull();
    });

    it('sign-out forgets the pick, so the next super-admin starts global', () => {
      svc.scopeToHospital(HOSPITAL_B);
      svc.clearSession();
      svc.setRoles(['ROLE_SUPER_ADMIN']);
      svc.markSuperAdminGlobalDefaults();
      expect(svc.globalView()).toBeTrue();
    });

    it('leaving the super-admin role (impersonation) forgets the pick', () => {
      svc.scopeToHospital(HOSPITAL_B);
      svc.setRoles(['ROLE_NURSE']);
      svc.setRoles(['ROLE_SUPER_ADMIN']);
      svc.markSuperAdminGlobalDefaults();
      expect(svc.globalView()).toBeTrue();
    });
  });

  // ── QA r118 (Y-1): one role at several hospitals ──────────────

  describe('the hospital a person with several chooses (QA r118, Y-1)', () => {
    const A = { id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', name: 'Hospital A' };
    const B = { id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', name: 'Hospital B' };
    const ELSEWHERE = 'cccccccc-cccc-4ccc-8ccc-cccccccccccc';

    beforeEach(() => {
      sessionStorage.removeItem('hms.chosenHospital');
      svc.forgetChosenHospital();
      svc.setRoles(['ROLE_DOCTOR']);
    });
    afterEach(() => sessionStorage.removeItem('hms.chosenHospital'));

    // Review of #1837: the reload path (a service built afresh from the tab's storage).
    it('a reload keeps the stored hospital: a service built afresh reads the choice of the tab', () => {
      svc.setWorkHospitals([A, B]);
      svc.chooseHospital(B.id);

      TestBed.resetTestingModule();
      TestBed.configureTestingModule({});
      const reloaded = TestBed.inject(RoleContextService);
      expect(reloaded).not.toBe(svc);

      expect(reloaded.chosenHospitalId).toBe(B.id);
      reloaded.setRoles(['ROLE_DOCTOR']);
      reloaded.setWorkHospitals([A, B]);
      expect(reloaded.hospitalChoicePending()).withContext('no second question').toBeFalse();
    });

    it('a reload with nothing stored owes the choice again', () => {
      svc.setWorkHospitals([A, B]);

      TestBed.resetTestingModule();
      TestBed.configureTestingModule({});
      const reloaded = TestBed.inject(RoleContextService);
      reloaded.setRoles(['ROLE_DOCTOR']);
      reloaded.setWorkHospitals([A, B]);

      expect(reloaded.chosenHospitalId).toBeNull();
      expect(reloaded.hospitalChoicePending()).toBeTrue();
    });

    it('offers nothing to somebody with one hospital', () => {
      svc.setWorkHospitals([A]);
      expect(svc.hospitalChoices()).toEqual([]);
      expect(svc.hospitalChoicePending()).toBeFalse();
    });

    it('owes a choice to somebody with two, until they pick', () => {
      svc.setWorkHospitals([A, B]);
      svc.activeHospitalId = A.id;
      expect(svc.hospitalChoices()).toEqual([A, B]);
      expect(svc.hospitalChoicePending()).toBeTrue();

      expect(svc.chooseHospital(B.id)).toBeTrue();

      expect(svc.hospitalChoicePending()).toBeFalse();
      expect(svc.activeHospitalId).toBe(B.id);
      expect(svc.effectiveHospitalIdForRequest()).toBe(B.id);
      expect(svc.activeHospitalName()).toBe('Hospital B');
      expect(sessionStorage.getItem('hms.chosenHospital')).toBe(B.id);
    });

    it('picking the hospital already on screen settles the choice and moves nothing', () => {
      svc.setWorkHospitals([A, B]);
      svc.activeHospitalId = A.id;
      expect(svc.chooseHospital(A.id)).toBeFalse();
      expect(svc.hospitalChoicePending()).toBeFalse();
      expect(svc.activeHospitalId).toBe(A.id);
    });

    it('refuses a hospital the session does not list', () => {
      svc.setWorkHospitals([A, B]);
      svc.activeHospitalId = A.id;
      expect(svc.chooseHospital(ELSEWHERE)).toBeFalse();
      expect(svc.activeHospitalId).toBe(A.id);
      expect(svc.chosenHospitalId).toBeNull();
      expect(sessionStorage.getItem('hms.chosenHospital')).toBeNull();
    });

    it('a super-admin scopes with the chip, never with this choice', () => {
      svc.setRoles(['ROLE_SUPER_ADMIN']);
      svc.setWorkHospitals([A, B]);
      expect(svc.hospitalChoices()).toEqual([]);
      expect(svc.chooseHospital(B.id)).toBeFalse();
    });

    it('the sign-out forgets the choice and the hospitals', () => {
      svc.setWorkHospitals([A, B]);
      svc.chooseHospital(B.id);
      svc.clearSession();
      expect(svc.chosenHospitalId).toBeNull();
      expect(svc.workHospitals).toEqual([]);
      expect(sessionStorage.getItem('hms.chosenHospital')).toBeNull();
    });
  });
});
