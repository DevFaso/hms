import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';
import { UsersTabComponent } from './users-tab';
import { SuperAdminGovernanceService } from '../services/super-admin-governance.service';
import { HospitalService } from '../services/hospital.service';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('password rotation age labels', () => {
  for (const [language, bundle, labels] of [
    ['en', en, ['0 days', '1 day', '2 days']],
    ['fr', fr, ['0 jour', '1 jour', '2 jours']],
    ['es', es, ['0 d\u00edas', '1 d\u00eda', '2 d\u00edas']],
  ] as const) {
    it(`renders singular and plural ages in ${language}`, () => {
      const rows = [0, 1, 2].map((age) => ({
        userId: `user-${age}`,
        passwordAgeDays: age,
        daysUntilDue: 10,
        forcePasswordChange: false,
        status: 'HEALTHY',
      }));
      TestBed.configureTestingModule({
        imports: [UsersTabComponent, TranslateTestingModule.forRoot()],
        providers: [
          { provide: SuperAdminGovernanceService, useValue: { passwordRotation: () => of(rows) } },
          { provide: HospitalService, useValue: { list: () => of([]) } },
        ],
      });
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(language, bundle);
      translate.use(language);
      const fixture = TestBed.createComponent(UsersTabComponent);
      fixture.detectChanges();
      const rendered = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr'),
      ).map((row) => row.querySelectorAll('td')[1]?.textContent?.trim());
      expect(rendered).toEqual([...labels]);
      fixture.destroy();
    });
  }
});

/**
 * QA r82 D4710: « 3 jours · 23 févr. 2027 · 87 · Forçage requis ». A pending
 * reset with the rotation date ahead reads as a pending reset, and every
 * status the server sends has a label in each language and a filter option.
 */
describe('password rotation status says the real reason (QA r82 D4710)', () => {
  const STATUSES = ['HEALTHY', 'WARNING', 'RESET_PENDING', 'FORCE_REQUIRED'] as const;

  for (const [language, bundle] of [
    ['fr', fr],
    ['en', en],
    ['es', es],
  ] as const) {
    it(`labels every status in ${language}`, () => {
      const gov = (bundle as unknown as { ADMIN_GOV: Record<string, string> }).ADMIN_GOV;
      for (const status of STATUSES) {
        expect(gov[`ROT_${status}`]).withContext(`${language} ROT_${status}`).toBeTruthy();
      }
    });
  }

  it('shows « Réinitialisation en attente » next to a date still ahead, and offers it as a filter', () => {
    const rows = [
      {
        userId: 'u-1',
        passwordAgeDays: 3,
        daysUntilDue: 87,
        rotationDueOn: '2027-02-23',
        forcePasswordChange: true,
        status: 'RESET_PENDING',
      },
    ];
    TestBed.configureTestingModule({
      imports: [UsersTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: SuperAdminGovernanceService, useValue: { passwordRotation: () => of(rows) } },
        { provide: HospitalService, useValue: { list: () => of([]) } },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const fixture = TestBed.createComponent(UsersTabComponent);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const badge = root.querySelector('tbody .badge');
    expect(badge?.textContent?.trim()).toBe('Réinitialisation en attente');
    expect(badge?.classList.contains('badge-danger')).toBeFalse();
    const options = Array.from(root.querySelectorAll('select.filter-select option')).map(
      (o) => (o as HTMLOptionElement).value,
    );
    expect(options).toEqual(['', ...STATUSES]);
    fixture.destroy();
  });
});
