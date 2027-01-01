import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { TranslateService } from '@ngx-translate/core';
import { Subject, of, throwError } from 'rxjs';

import { Dhis2AdminPageComponent } from './dhis2-admin-page.component';
import { Dhis2ExportPanelComponent } from '../dhis2-export-panel/dhis2-export-panel.component';
import { By } from '@angular/platform-browser';
import { Dhis2Service } from '../../../services/integrations/dhis2.service';
import { Dhis2ExportRun, Dhis2FacilityConfig } from '../../../services/integrations/dhis2.model';
import { RoleContextService } from '../../../core/role-context.service';
import { ToastService } from '../../../core/toast.service';
import { ConfirmService } from '../../../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../../../testing/translate-testing.module';

describe('Dhis2AdminPageComponent', () => {
  let fixture: ComponentFixture<Dhis2AdminPageComponent>;
  let dhis2: jasmine.SpyObj<Dhis2Service>;
  let toast: jasmine.SpyObj<ToastService>;
  const activeHospital = signal<string | null>('h1');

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
    activeHospital.set('h1');
    dhis2 = jasmine.createSpyObj('Dhis2Service', ['getFacilityConfig', 'upsertFacilityConfig']);
    dhis2.getFacilityConfig.and.returnValue(of(null));
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      imports: [Dhis2AdminPageComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: Dhis2Service, useValue: dhis2 },
        {
          provide: RoleContextService,
          useValue: {
            effectiveHospitalIdForRequest: activeHospital,
          },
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

  describe('the organisation unit of the hospital', () => {
    const form = () =>
      fixture.componentInstance as unknown as {
        configForm: { baseUrl: string; authSecretEnvVar: string; dhis2OrgUnitUid: string | null };
        onSaveConfig: () => void | Promise<void>;
      };
    const fill = (orgUnit: string | null) => {
      form().configForm.baseUrl = 'https://dhis2.example.org';
      form().configForm.authSecretEnvVar = 'DHIS2_PAT';
      form().configForm.dhis2OrgUnitUid = orgUnit;
    };

    beforeEach(() => dhis2.upsertFacilityConfig.and.returnValue(of(savedConfig)));

    it('can be entered on the configuration form', () => {
      expect(
        (fixture.nativeElement as HTMLElement).querySelector(
          '[data-testid="dhis2-config-org-unit"]',
        ),
      ).not.toBeNull();
    });

    it('is saved with the rest of the form', () => {
      fill(' OU000000001 ');
      form().onSaveConfig();

      expect(dhis2.upsertFacilityConfig.calls.mostRecent().args[1].dhis2OrgUnitUid).toBe(
        'OU000000001',
      );
    });

    it('left empty with none shown, the save removes nothing (the server keeps the hospital’s)', () => {
      const ask = spyOn(TestBed.inject(ConfirmService), 'ask');
      fill('   ');
      form().onSaveConfig();

      const body = dhis2.upsertFacilityConfig.calls.mostRecent().args[1];
      expect(body.dhis2OrgUnitUid).toBeNull();
      expect(body.clearDhis2OrgUnit).toBeUndefined();
      expect(ask).not.toHaveBeenCalled();
    });

    it('a unit the server kept although the form was empty is shown after the save', () => {
      dhis2.upsertFacilityConfig.and.returnValue(
        of({ ...savedConfig, dhis2OrgUnitUid: 'OU0000KEPT1' } as Dhis2FacilityConfig),
      );
      fill(null);
      form().onSaveConfig();

      expect(form().configForm.dhis2OrgUnitUid).toBe('OU0000KEPT1');
    });

    describe('emptying a unit that was shown', () => {
      beforeEach(() => {
        dhis2.getFacilityConfig.and.returnValue(
          of({ ...savedConfig, dhis2OrgUnitUid: 'OU000000001' } as Dhis2FacilityConfig),
        );
        fixture = TestBed.createComponent(Dhis2AdminPageComponent);
        fixture.detectChanges();
        fill('');
      });

      it('asks first, and a yes sends the explicit removal', async () => {
        const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
        await form().onSaveConfig();

        expect(ask).toHaveBeenCalledTimes(1);
        const body = dhis2.upsertFacilityConfig.calls.mostRecent().args[1];
        expect(body.clearDhis2OrgUnit).toBeTrue();
        expect(body.dhis2OrgUnitUid).toBeNull();
      });

      it('a no sends nothing at all', async () => {
        spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
        await form().onSaveConfig();

        expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();
      });
    });

    it('anything that is not a DHIS2 identifier is not sent', () => {
      fill('not-a-uid');
      form().onSaveConfig();

      expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();
    });

    it('the stored one is shown when the settings are read', () => {
      dhis2.getFacilityConfig.and.returnValue(
        of({ ...savedConfig, dhis2OrgUnitUid: 'OU000000001' } as Dhis2FacilityConfig),
      );
      fixture = TestBed.createComponent(Dhis2AdminPageComponent);
      fixture.detectChanges();

      expect(form().configForm.dhis2OrgUnitUid).toBe('OU000000001');
    });
  });

  const el = () => fixture.nativeElement as HTMLElement;
  const find = (id: string) => el().querySelector<HTMLElement>(`[data-testid="${id}"]`);
  const exposed = () => fixture.componentInstance as unknown as Exposed;
  /** Fills a valid form and submits it. */
  const trySave = () => {
    const c = exposed();
    c.configForm.baseUrl = 'https://dhis2.example.org';
    c.configForm.authSecretEnvVar = 'DHIS2_PAT';
    c.onSaveConfig();
  };

  describe('when the stored settings cannot be read', () => {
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
      trySave();

      expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();
    });

    it('retry reads again and gives the form back with the stored values', () => {
      dhis2.getFacilityConfig.and.returnValue(of(savedConfig));
      find('dhis2-config-retry')?.click();
      fixture.detectChanges();

      expect(find('dhis2-config-load-error')).toBeNull();
      expect(find('dhis2-config-form')?.hidden).toBeFalse();
      expect(exposed().configForm.baseUrl).toBe('https://dhis2.example.org');
    });

    it('a slow retry keeps the form withheld and unsaveable until it answers', () => {
      const slow = new Subject<Dhis2FacilityConfig | null>();
      dhis2.getFacilityConfig.and.returnValue(slow);
      find('dhis2-config-retry')?.click();
      fixture.detectChanges();

      // In flight: no error any more, but nothing is known yet either.
      expect(find('dhis2-config-load-error')).toBeNull();
      expect(find('dhis2-config-loading')?.getAttribute('role')).toBe('status');
      expect(find('dhis2-config-form')?.hidden).toBeTrue();
      trySave();
      expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();

      slow.next(savedConfig);
      fixture.detectChanges();

      expect(find('dhis2-config-loading')).toBeNull();
      expect(find('dhis2-config-form')?.hidden).toBeFalse();
      expect(exposed().configForm.baseUrl).toBe('https://dhis2.example.org');
    });

    it('a retry that fails again says so again', () => {
      const slow = new Subject<Dhis2FacilityConfig | null>();
      dhis2.getFacilityConfig.and.returnValue(slow);
      find('dhis2-config-retry')?.click();
      slow.error(new HttpErrorResponse({ status: 503 }));
      fixture.detectChanges();

      expect(find('dhis2-config-load-error')).not.toBeNull();
      expect(find('dhis2-config-form')?.hidden).toBeTrue();
    });
  });

  describe('while the first read is in flight', () => {
    let slow: Subject<Dhis2FacilityConfig | null>;

    beforeEach(() => {
      slow = new Subject<Dhis2FacilityConfig | null>();
      dhis2.getFacilityConfig.and.returnValue(slow);
      fixture = TestBed.createComponent(Dhis2AdminPageComponent);
      fixture.detectChanges();
    });

    it('withholds the form and refuses a save', () => {
      expect(find('dhis2-config-loading')).not.toBeNull();
      expect(find('dhis2-config-form')?.hidden).toBeTrue();
      trySave();

      expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();
    });

    it('the "nothing stored yet" answer gives the empty form and allows the first save', () => {
      slow.next(null);
      fixture.detectChanges();

      expect(find('dhis2-config-form')?.hidden).toBeFalse();
      dhis2.upsertFacilityConfig.and.returnValue(of(savedConfig));
      trySave();

      expect(dhis2.upsertFacilityConfig).toHaveBeenCalledTimes(1);
      expect(dhis2.upsertFacilityConfig.calls.mostRecent().args[0]).toBe('h1');
    });
  });

  describe('when the active hospital changes', () => {
    const otherConfig = {
      ...savedConfig,
      hospitalId: 'h2',
      baseUrl: 'https://dhis2.other.example.org',
    } as Dhis2FacilityConfig;
    let second: Subject<Dhis2FacilityConfig | null>;

    beforeEach(() => {
      dhis2.getFacilityConfig.and.returnValue(of(savedConfig));
      fixture = TestBed.createComponent(Dhis2AdminPageComponent);
      fixture.detectChanges();
      expect(exposed().configForm.baseUrl).toBe('https://dhis2.example.org');

      second = new Subject<Dhis2FacilityConfig | null>();
      dhis2.getFacilityConfig.and.returnValue(second);
      activeHospital.set('h2');
      fixture.detectChanges();
    });

    it("reads the new hospital's settings and drops the previous hospital's from the form", () => {
      expect(dhis2.getFacilityConfig.calls.mostRecent().args[0]).toBe('h2');
      expect(exposed().configForm.baseUrl).toBe('');
      expect(find('dhis2-config-form')?.hidden).toBeTrue();
    });

    it("cannot save the previous hospital's settings onto the new one while its read is slow", () => {
      trySave();

      expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();
    });

    it('once the read answers, the form holds and saves the new hospital only', () => {
      second.next(otherConfig);
      fixture.detectChanges();

      expect(find('dhis2-config-form')?.hidden).toBeFalse();
      expect(exposed().configForm.baseUrl).toBe('https://dhis2.other.example.org');
      dhis2.upsertFacilityConfig.and.returnValue(of(otherConfig));
      exposed().onSaveConfig();

      expect(dhis2.upsertFacilityConfig.calls.mostRecent().args[0]).toBe('h2');
    });

    it('a failed read for the new hospital leaves nothing of the previous one to save', () => {
      second.error(new HttpErrorResponse({ status: 500 }));
      fixture.detectChanges();

      expect(find('dhis2-config-load-error')).not.toBeNull();
      trySave();
      expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();
    });
  });

  it('a late answer of the previous hospital never lands in the form of the new one', () => {
    const first = new Subject<Dhis2FacilityConfig | null>();
    dhis2.getFacilityConfig.and.returnValue(first);
    fixture = TestBed.createComponent(Dhis2AdminPageComponent);
    fixture.detectChanges();

    dhis2.getFacilityConfig.and.returnValue(new Subject<Dhis2FacilityConfig | null>());
    activeHospital.set('h2');
    fixture.detectChanges();
    first.next(savedConfig);
    fixture.detectChanges();

    expect(exposed().configForm.baseUrl).toBe('');
    expect(find('dhis2-config-form')?.hidden).toBeTrue();
  });

  it('a hospital with nothing configured yet gets the empty form, not an error', () => {
    expect(find('dhis2-config-load-error')).toBeNull();
    expect(find('dhis2-config-loading')).toBeNull();
    expect(find('dhis2-config-form')?.hidden).toBeFalse();
  });

  it('with no hospital in scope it asks for one, instead of loading without end', () => {
    activeHospital.set(null);
    dhis2.getFacilityConfig.calls.reset();
    fixture = TestBed.createComponent(Dhis2AdminPageComponent);
    fixture.detectChanges();

    expect(find('dhis2-no-hospital')?.textContent?.trim()).toBe('DHIS2.ADMIN.NO_HOSPITAL');
    expect(find('dhis2-admin-body')?.hidden).toBeTrue();
    expect(dhis2.getFacilityConfig).not.toHaveBeenCalled();
    trySave();
    expect(dhis2.upsertFacilityConfig).not.toHaveBeenCalled();

    // Choosing one brings the page back, for that hospital.
    activeHospital.set('h2');
    fixture.detectChanges();

    expect(find('dhis2-no-hospital')).toBeNull();
    expect(find('dhis2-admin-body')?.hidden).toBeFalse();
    expect(dhis2.getFacilityConfig.calls.mostRecent().args[0]).toBe('h2');
  });

  it('explains what the page does under its title', () => {
    const intro = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="dhis2-admin-intro"]',
    );

    expect((intro?.textContent ?? '').trim()).toBe('DHIS2.ADMIN.INTRO');
  });
});

/**
 * The real RoleContextService: a super-administrator whose own hospital is A
 * and who picked B in the scope chip. Everything on the page concerns B.
 */
describe('Dhis2AdminPageComponent, super-admin scoped to another hospital than their own', () => {
  let fixture: ComponentFixture<Dhis2AdminPageComponent>;
  let dhis2: jasmine.SpyObj<Dhis2Service>;
  let roleContext: RoleContextService;
  const page = <T>(items: T[]) => ({
    content: items,
    totalElements: items.length,
    totalPages: 1,
    number: 0,
    size: 200,
  });
  const configOf = (hospitalId: string) =>
    ({
      id: 'cfg-' + hospitalId,
      hospitalId,
      baseUrl: `https://dhis2.${hospitalId}.example.org`,
      authMode: 'PAT',
      authSecretEnvVar: 'DHIS2_PAT',
      defaultPeriodType: 'MONTHLY',
      defaultDatasetUid: 'DS00000DEFK',
      // QA DF-10: an export is only started for a hospital that has its organisation unit.
      dhis2OrgUnitUid: 'OU000000001',
      active: true,
      lastExportAt: null,
      authSecretConfigured: true,
    }) as unknown as Dhis2FacilityConfig;
  const el = () => fixture.nativeElement as HTMLElement;
  const click = (id: string) => {
    el().querySelector<HTMLElement>(`[data-testid="${id}"]`)?.click();
    fixture.detectChanges();
  };

  beforeEach(() => {
    dhis2 = jasmine.createSpyObj('Dhis2Service', [
      'getFacilityConfig',
      'upsertFacilityConfig',
      'listRuns',
      'triggerExport',
      'listMappings',
    ]);
    dhis2.getFacilityConfig.and.callFake((id: string) => of(configOf(id)));
    dhis2.upsertFacilityConfig.and.callFake((id: string) => of(configOf(id)));
    dhis2.listRuns.and.returnValue(of(page([])));
    dhis2.listMappings.and.returnValue(of(page([])));
    TestBed.configureTestingModule({
      imports: [Dhis2AdminPageComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: Dhis2Service, useValue: dhis2 },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
      ],
    });
    roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(['ROLE_SUPER_ADMIN']);
    roleContext.activeHospitalId = 'hospital-a';
    roleContext.scopeToHospital('hospital-b');
    expect(roleContext.activeHospitalId).toBe('hospital-a');
    expect(roleContext.effectiveHospitalIdForRequest()).toBe('hospital-b');
    fixture = TestBed.createComponent(Dhis2AdminPageComponent);
    fixture.detectChanges();
  });

  afterEach(() => {
    roleContext.resetSuperAdminScope();
    roleContext.activeHospitalId = null;
    roleContext.setRoles([]);
  });

  it('reads and saves the settings of the chosen hospital, not of their own', () => {
    expect(dhis2.getFacilityConfig.calls.allArgs()).toEqual([['hospital-b']]);

    (fixture.componentInstance as unknown as { onSaveConfig: () => void }).onSaveConfig();

    expect(dhis2.upsertFacilityConfig.calls.mostRecent().args[0]).toBe('hospital-b');
  });

  it('lists and starts exports for the chosen hospital', () => {
    click('dhis2-tab-exports');

    expect(dhis2.listRuns.calls.mostRecent().args[0]).toBe('hospital-b');

    dhis2.triggerExport.and.returnValue(of({ status: 'SUCCESS' } as Dhis2ExportRun));
    const panel = fixture.debugElement.query(By.directive(Dhis2ExportPanelComponent))
      .componentInstance as unknown as {
      datasetUid: string;
      periodIso: string;
      onTrigger: () => void;
    };
    panel.datasetUid = 'DS00000DEFK';
    panel.periodIso = '202604';
    panel.onTrigger();

    expect(dhis2.triggerExport).toHaveBeenCalledTimes(1);
    expect(dhis2.triggerExport.calls.mostRecent().args[0].hospitalId).toBe('hospital-b');
  });

  it('lists the mappings of the chosen hospital', () => {
    click('dhis2-tab-mappings');
    const filter = el().querySelector<HTMLInputElement>(
      '[data-testid="dhis2-mapping-filter-dataset"]',
    );
    if (filter) {
      filter.value = 'DS00000DEFK';
      filter.dispatchEvent(new Event('input'));
      filter.dispatchEvent(new Event('change'));
    }
    fixture.detectChanges();

    expect(dhis2.listMappings.calls.mostRecent()?.args[0]).toBe('hospital-b');
  });

  it('back in the all-hospitals view, it asks for a hospital and reads nothing more', () => {
    dhis2.getFacilityConfig.calls.reset();
    roleContext.enableGlobalView();
    fixture.detectChanges();

    expect(el().querySelector('[data-testid="dhis2-no-hospital"]')).not.toBeNull();
    expect(dhis2.getFacilityConfig).not.toHaveBeenCalled();
  });
});
