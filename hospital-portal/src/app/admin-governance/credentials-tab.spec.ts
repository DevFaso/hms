import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';
import { CredentialsTabComponent } from './credentials-tab';
import {
  CredentialHealth,
  SuperAdminGovernanceService,
} from '../services/super-admin-governance.service';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('D2006: recovery types on the administrator detail', () => {
  for (const [language, bundle] of [
    ['en', en],
    ['fr', fr],
    ['es', es],
  ] as const) {
    it('hides stored recovery contacts in ' + language, () => {
      TestBed.configureTestingModule({
        imports: [CredentialsTabComponent, TranslateTestingModule.forRoot()],
        providers: [
          { provide: SuperAdminGovernanceService, useValue: { credentialHealth: () => of([]) } },
        ],
      });
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(language, bundle);
      translate.use(language);
      const fixture = TestBed.createComponent(CredentialsTabComponent);
      fixture.detectChanges();
      const health: CredentialHealth = {
        userId: 'synthetic-user',
        username: 'synthetic.test',
        active: true,
        forcePasswordChange: false,
        forceUsernameChange: false,
        mfaEnrolledCount: 0,
        verifiedMfaCount: 0,
        hasPrimaryMfa: false,
        recoveryContactCount: 5,
        verifiedRecoveryContacts: 0,
        hasPrimaryRecoveryContact: false,
        mfaEnrollments: [],
        recoveryContacts: (
          ['EMAIL', 'PHONE', 'SECURITY_KEY', 'PERSONAL_CONTACT', 'OTHER'] as const
        ).map((contactType) => ({
          contactType,
          contactValue: 'synthetic@example.test',
          verified: false,
          primaryContact: false,
        })),
      };
      fixture.componentInstance.openDetail(health);
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      expect(host.querySelector('[role="dialog"]')).not.toBeNull();
      expect(host.textContent).not.toContain('synthetic@example.test');
      fixture.destroy();
    });
  }
});
