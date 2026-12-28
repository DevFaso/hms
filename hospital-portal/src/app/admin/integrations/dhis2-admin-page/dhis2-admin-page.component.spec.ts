import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';

import { Dhis2AdminPageComponent } from './dhis2-admin-page.component';
import { Dhis2Service } from '../../../services/integrations/dhis2.service';
import { Dhis2FacilityConfig } from '../../../services/integrations/dhis2.model';
import { RoleContextService } from '../../../core/role-context.service';
import { ToastService } from '../../../core/toast.service';
import { TranslateTestingModule } from '../../../testing/translate-testing.module';

describe('Dhis2AdminPageComponent', () => {
  let fixture: ComponentFixture<Dhis2AdminPageComponent>;
  let dhis2: jasmine.SpyObj<Dhis2Service>;
  let toast: jasmine.SpyObj<ToastService>;

  const savedConfig = {
    hospitalId: 'h1',
    baseUrl: 'https://dhis2.example.org',
    authMode: 'PAT',
    authSecretEnvVar: 'DHIS2_PAT',
    defaultPeriodType: 'MONTHLY',
    defaultDatasetUid: null,
    active: true,
    lastExportAt: null,
    authSecretConfigured: false,
  } as unknown as Dhis2FacilityConfig;

  interface Exposed {
    configForm: { baseUrl: string; authSecretEnvVar: string };
    onSaveConfig: () => void;
    saveError: () => string | null;
  }

  beforeEach(() => {
    dhis2 = jasmine.createSpyObj('Dhis2Service', ['getFacilityConfig', 'upsertFacilityConfig']);
    dhis2.getFacilityConfig.and.returnValue(of(null));
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      imports: [Dhis2AdminPageComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: Dhis2Service, useValue: dhis2 },
        {
          provide: RoleContextService,
          useValue: jasmine.createSpyObj('RoleContextService', [], {
            activeHospitalId: 'h1',
            activeHospitalIdSignal: () => 'h1',
          }),
        },
        { provide: ToastService, useValue: toast },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      DHIS2: { PERIOD: { MONTHLY: 'Mensuel', WEEKLY: 'Hebdomadaire', YEARLY: 'Annuel' } },
    });
    translate.use('fr');
    fixture = TestBed.createComponent(Dhis2AdminPageComponent);
    fixture.detectChanges();
  });

  it('QA D875: the default period is offered in words, not as MONTHLY/WEEKLY/YEARLY', () => {
    const options = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll(
        '[data-testid="dhis2-config-period-type"] option',
      ),
    ).map((o) => (o.textContent ?? '').trim());

    expect(options).toEqual(['Mensuel', 'Hebdomadaire', 'Annuel']);
  });

  it('QA D875: a refused save shows the server field reason, not the generic text', () => {
    const reason = "L'URL de base doit commencer par http:// ou https://";
    dhis2.upsertFacilityConfig.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: 'Validation Failed', fieldErrors: { baseUrl: reason } },
          }),
      ),
    );
    const c = fixture.componentInstance as unknown as Exposed;
    c.configForm.baseUrl = 'ftp://pas-une-url';
    c.configForm.authSecretEnvVar = 'DHIS2_PAT';
    c.onSaveConfig();

    expect(c.saveError()).toBe(reason);
  });

  it('QA D875: the error from a refused save is gone after the next save succeeds', () => {
    dhis2.upsertFacilityConfig.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 400, error: { message: 'refusée' } })),
    );
    const c = fixture.componentInstance as unknown as Exposed;
    c.configForm.baseUrl = 'ftp://pas-une-url';
    c.configForm.authSecretEnvVar = 'DHIS2_PAT';
    c.onSaveConfig();
    expect(c.saveError()).toBe('refusée');

    dhis2.upsertFacilityConfig.and.returnValue(of(savedConfig));
    c.configForm.baseUrl = 'https://dhis2.example.org';
    c.onSaveConfig();

    expect(c.saveError()).toBeNull();
    expect(toast.error).not.toHaveBeenCalled();
    expect(toast.success).toHaveBeenCalledTimes(1);
  });

  describe('when the stored settings cannot be read', () => {
    const el = () => fixture.nativeElement as HTMLElement;
    const find = (id: string) => el().querySelector<HTMLElement>(`[data-testid="${id}"]`);

    beforeEach(() => {
      dhis2.getFacilityConfig.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 500 })),
      );
      fixture = TestBed.createComponent(Dhis2AdminPageComponent);
      fixture.detectChanges();
    });

    it('says so and withholds the form, instead of showing a blank one as if nothing were configured', () => {
      expect(find('dhis2-config-load-error')?.getAttribute('role')).toBe('alert');
      expect(find('dhis2-config-form')?.hidden).toBeTrue();
    });

    it('does not save over settings it could not read', () => {
      const c = fixture.componentInstance as unknown as Exposed;
      c.configForm.baseUrl = 'https://dhis2.example.org';
      c.configForm.authSecretEnvVar = 'DHIS2_PAT';
      c.onSaveConfig();

      expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();
    });

    it('retry reads again and gives the form back with the stored values', () => {
      dhis2.getFacilityConfig.and.returnValue(of(savedConfig));
      find('dhis2-config-retry')?.click();
      fixture.detectChanges();

      expect(find('dhis2-config-load-error')).toBeNull();
      expect(find('dhis2-config-form')?.hidden).toBeFalse();
      const c = fixture.componentInstance as unknown as Exposed;
      expect(c.configForm.baseUrl).toBe('https://dhis2.example.org');
    });
  });

  it('a hospital with nothing configured yet gets the empty form, not an error', () => {
    const el = fixture.nativeElement as HTMLElement;

    expect(el.querySelector('[data-testid="dhis2-config-load-error"]')).toBeNull();
    expect(el.querySelector<HTMLElement>('[data-testid="dhis2-config-form"]')?.hidden).toBeFalse();
  });

  it('explains what the page does under its title', () => {
    const intro = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="dhis2-admin-intro"]',
    );

    expect((intro?.textContent ?? '').trim()).toBe('DHIS2.ADMIN.INTRO');
  });
});
