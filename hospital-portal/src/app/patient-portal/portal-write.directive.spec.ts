import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { PatientPortalService } from '../services/patient-portal.service';
import { MinorReadOnlyBannerComponent } from './minor-read-only-banner.component';
import { MinorReadOnlyService } from './minor-read-only.service';
import { PortalRights, isPortalReadOnly, readOnlyBannerKey } from './minor-rights';
import { PortalWriteDirective } from './portal-write.directive';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function rights(band: PortalRights['band'], writeOwnRecord?: boolean): PortalRights {
  return {
    band,
    grantFamilyAccess: band === 'ADULT',
    revokeFamilyAccess: band === 'ADULT' || band === 'AGE_15_17',
    closeSharing: band === 'ADULT' || band === 'AGE_15_17',
    reopenSharing: band === 'ADULT',
    withdrawContactConsent: band === 'ADULT' || band === 'AGE_15_17',
    giveContactConsent: band === 'ADULT',
    writeOwnRecord,
  };
}

@Component({
  standalone: true,
  imports: [PortalWriteDirective, MinorReadOnlyBannerComponent],
  template: `
    <app-minor-read-only-banner />
    <button *appPortalWrite="'note'" data-testid="book">Book</button>
    <button *appPortalWrite data-testid="cancel">Cancel</button>
  `,
})
class HostComponent {}

describe('QA D6403: a read-only minor is not offered the portal writes', () => {
  const profile = signal<PortalRights | null>(null);
  let profileCalls = 0;
  let activeRole: string | null = 'ROLE_PATIENT';

  function render(): HTMLElement {
    const fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  beforeEach(() => {
    profileCalls = 0;
    activeRole = 'ROLE_PATIENT';
    TestBed.configureTestingModule({
      imports: [HostComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: PatientPortalService,
          useValue: {
            getMyProfile: () => {
              profileCalls++;
              return of({ id: 'p-1', portalRights: profile() });
            },
          },
        },
        { provide: AuthService, useValue: { currentProfile: () => ({ id: 'u-1' }) } },
        {
          provide: RoleContextService,
          useValue: {
            get activeRole() {
              return activeRole;
            },
          },
        },
      ],
    });
  });

  it('a 13-14-year-old sees the banner and the explanation, never the actions', () => {
    profile.set(rights('AGE_13_14', false));
    const page = render();
    expect(page.querySelector('[data-testid="minor-read-only-banner"]')).not.toBeNull();
    expect(page.querySelector('[data-testid="book"]')).toBeNull();
    expect(page.querySelector('[data-testid="cancel"]')).toBeNull();
    expect(page.querySelectorAll('[data-testid="minor-action-note"]').length).toBe(1);
    expect(profileCalls).toBe(1);
  });

  it('an under-13 account is read-only too', () => {
    profile.set(rights('UNDER_13', false));
    const page = render();
    expect(page.querySelector('[data-testid="book"]')).toBeNull();
    expect(page.querySelector('[data-testid="minor-read-only-banner"]')).not.toBeNull();
  });

  it('from 15, and for adults, the actions are offered and nothing is explained', () => {
    for (const band of ['AGE_15_17', 'ADULT'] as const) {
      TestBed.inject(MinorReadOnlyService)['loadedFor'] = null;
      profile.set(rights(band, true));
      const page = render();
      expect(page.querySelector('[data-testid="book"]')).withContext(band).not.toBeNull();
      expect(page.querySelector('[data-testid="cancel"]')).withContext(band).not.toBeNull();
      expect(page.querySelector('[data-testid="minor-action-note"]')).withContext(band).toBeNull();
      expect(page.querySelector('[data-testid="minor-read-only-banner"]'))
        .withContext(band)
        .toBeNull();
    }
  });

  it('staff are never asked for a patient profile and keep the actions (the messages page is shared)', () => {
    activeRole = 'ROLE_DOCTOR';
    profile.set(rights('AGE_13_14', false));
    const page = render();
    expect(profileCalls).toBe(0);
    expect(page.querySelector('[data-testid="book"]')).not.toBeNull();
  });

  it('reads the band when an older server sends no writeOwnRecord', () => {
    expect(isPortalReadOnly(rights('AGE_13_14'))).toBeTrue();
    expect(isPortalReadOnly(rights('UNDER_13'))).toBeTrue();
    expect(isPortalReadOnly(rights('AGE_15_17'))).toBeFalse();
    expect(isPortalReadOnly(null)).toBeFalse();
    expect(readOnlyBannerKey(rights('UNDER_13'))).toBe('MINOR_RIGHTS.READ_ONLY_BANNER_UNDER_13');
    expect(readOnlyBannerKey(rights('AGE_13_14'))).toBe('MINOR_RIGHTS.READ_ONLY_BANNER');
    expect(readOnlyBannerKey(rights('ADULT'))).toBeNull();
  });
});
