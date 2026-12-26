import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Subject, of } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { PatientPortalService } from '../services/patient-portal.service';
import { MinorReadOnlyService } from './minor-read-only.service';
import { PortalRights } from './minor-rights';

const TEEN: PortalRights = {
  band: 'AGE_13_14',
  grantFamilyAccess: false,
  revokeFamilyAccess: false,
  closeSharing: false,
  reopenSharing: false,
  withdrawContactConsent: false,
  giveContactConsent: false,
  writeOwnRecord: false,
};
const ADULT: PortalRights = {
  band: 'ADULT',
  grantFamilyAccess: true,
  revokeFamilyAccess: true,
  closeSharing: true,
  reopenSharing: true,
  withdrawContactConsent: true,
  giveContactConsent: true,
  writeOwnRecord: true,
};

describe('Review of #1533: the minors read-only state never outlives the session that read it', () => {
  const profile = signal<{ id: string } | null>(null);
  const activeRole = signal<string | null>(null);
  const sessionEnded = new Subject<void>();
  const rightsByAccount: Record<string, PortalRights> = { teen: TEEN, adult: ADULT };
  let service: MinorReadOnlyService;

  function signIn(accountId: string, role = 'ROLE_PATIENT'): void {
    profile.set({ id: accountId });
    activeRole.set(role);
    service.ensureLoaded();
  }

  function signOut(): void {
    sessionEnded.next();
    profile.set(null);
    activeRole.set(null);
  }

  beforeEach(() => {
    profile.set(null);
    activeRole.set(null);
    TestBed.configureTestingModule({
      providers: [
        {
          provide: PatientPortalService,
          useValue: {
            getMyProfile: () => of({ id: 'p', portalRights: rightsByAccount[profile()!.id] }),
          },
        },
        {
          provide: AuthService,
          useValue: { currentProfile: profile, identityEnded$: sessionEnded.asObservable() },
        },
        {
          provide: RoleContextService,
          useValue: {
            get activeRole() {
              return activeRole();
            },
          },
        },
      ],
    });
    service = TestBed.inject(MinorReadOnlyService);
  });

  it('a teen signs in, signs out, and the adult who signs in next is offered the writes', () => {
    signIn('teen');
    expect(service.readOnly()).toBeTrue();
    signOut();
    expect(service.readOnly()).toBeFalse();
    expect(service.bannerKey()).toBeNull();
    signIn('adult');
    expect(service.readOnly()).toBeFalse();
  });

  it('an adult signs in, signs out, and the teen who signs in next is read-only', () => {
    signIn('adult');
    expect(service.readOnly()).toBeFalse();
    signOut();
    signIn('teen');
    expect(service.readOnly()).toBeTrue();
    expect(service.bannerKey()).toBe('MINOR_RIGHTS.READ_ONLY_BANNER');
  });

  it('rights read for one account never apply to another, even without a sign-out event', () => {
    signIn('teen');
    expect(service.readOnly()).toBeTrue();
    profile.set({ id: 'adult' });
    expect(service.readOnly()).withContext('before the new account is read').toBeFalse();
    service.ensureLoaded();
    expect(service.readOnly()).toBeFalse();
  });

  it('staff signing in after a teen are never read-only', () => {
    signIn('teen');
    signOut();
    signIn('nurse', 'ROLE_NURSE');
    expect(service.readOnly()).toBeFalse();
  });
});
