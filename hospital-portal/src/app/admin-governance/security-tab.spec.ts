import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import { SecurityTabComponent } from './security-tab';
import {
  RuleTemplate,
  SuperAdminGovernanceService,
  TemplateImportResponse,
} from '../services/super-admin-governance.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';

describe('SecurityTabComponent: importing a rule-set template (QA D5010)', () => {
  const template = { code: 'RBAC_GLOBAL', defaultRules: [] } as unknown as RuleTemplate;
  let service: jasmine.SpyObj<SuperAdminGovernanceService>;
  let confirm: jasmine.SpyObj<ConfirmService>;
  let component: SecurityTabComponent;

  beforeEach(() => {
    service = jasmine.createSpyObj<SuperAdminGovernanceService>('SuperAdminGovernanceService', [
      'importTemplate',
    ]);
    service.importTemplate.and.returnValue(
      of({ importedRuleCount: 2, ruleSet: { code: 'RS-1' } } as unknown as TemplateImportResponse),
    );
    confirm = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    TestBed.configureTestingModule({
      providers: [
        { provide: SuperAdminGovernanceService, useValue: service },
        { provide: ConfirmService, useValue: confirm },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: TranslateService, useValue: { instant: (key: string) => key } },
      ],
    });
    component = TestBed.runInInjectionContext(() => new SecurityTabComponent());
  });

  it('asks first, and creates nothing when the import is not confirmed', async () => {
    confirm.ask.and.resolveTo(false);
    await component.importTemplate(template);
    expect(confirm.ask).toHaveBeenCalledWith(
      jasmine.objectContaining({ titleKey: 'ADMIN_GOV.IMPORT_CONFIRM_TITLE' }),
    );
    expect(service.importTemplate).not.toHaveBeenCalled();
    expect(component.saving()).toBeFalse();
  });

  it('imports once when confirmed, and a second click while it runs creates nothing more', async () => {
    let release!: (value: boolean) => void;
    confirm.ask.and.returnValue(new Promise<boolean>((resolve) => (release = resolve)));
    const first = component.importTemplate(template);
    const second = component.importTemplate(template);
    release(true);
    await Promise.all([first, second]);
    expect(confirm.ask).toHaveBeenCalledTimes(1);
    expect(service.importTemplate).toHaveBeenCalledOnceWith('RBAC_GLOBAL');
  });
});
