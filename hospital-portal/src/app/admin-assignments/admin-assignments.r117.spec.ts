import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import { AdminAssignmentsComponent } from './admin-assignments';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { AssignmentAdminService, AssignmentResponse } from '../services/assignment-admin.service';
import { HospitalService } from '../services/hospital.service';
import { RoleService } from '../services/role.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { NotificationDeliveryStatus } from '../shared/delivery-warnings';
import fr from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA r117 (RT-J): what the page says after « Nouvelle affectation » and « Régénérer » follows the
 * real outcome of the invitation; and a row whose holder the server keeps hidden says why.
 */
describe('AdminAssignmentsComponent — QA r117: the invitation outcome shown is the real one', () => {
  const ME = 'user-me';
  let service: jasmine.SpyObj<AssignmentAdminService>;
  let toast: jasmine.SpyObj<ToastService>;

  const row = (over: Partial<AssignmentResponse> = {}): AssignmentResponse => ({
    id: 'a-1',
    assignmentCode: 'ASG-1',
    userName: 'Essai FICTIF',
    hospitalName: 'Clinique B FICTIF',
    roleCode: 'ROLE_DOCTOR',
    active: false,
    confirmationVerified: false,
    registeredByUserId: ME,
    availableActions: ['RESEND_ACTIVATION', 'REVEAL_CODE', 'REGENERATE_CODE'],
    ...over,
  });

  const smsRefused: NotificationDeliveryStatus = {
    channel: 'SMS',
    purpose: 'ACTIVATION',
    outcome: 'RECIPIENT_NOT_ALLOWED',
    target: '+226*****02',
  };
  const smsSent: NotificationDeliveryStatus = {
    channel: 'SMS',
    purpose: 'ACTIVATION',
    outcome: 'SENT',
    target: '+226*****02',
  };
  const smsUnknown: NotificationDeliveryStatus = {
    channel: 'SMS',
    purpose: 'ACTIVATION',
    outcome: 'UNKNOWN',
    target: '+226*****02',
  };
  const noEmail: NotificationDeliveryStatus = {
    channel: 'EMAIL',
    purpose: 'ACTIVATION',
    outcome: 'NO_CONTACT',
  };

  function render(listed: AssignmentResponse[] = []) {
    service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
      'create',
      'regenerateCode',
      'getById',
    ]);
    service.list.and.returnValue(
      of({
        content: listed,
        totalElements: listed.length,
        totalPages: 1,
        size: 20,
        number: 0,
      }) as never,
    );
    service.getById.and.callFake((id: string) => of(row({ id })));
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'warning',
      'info',
    ]);
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: AuthService,
          useValue: { getUserProfile: () => ({ id: ME }), getUserId: () => ME },
        },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: { list: () => of([]) } },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => true,
            hasAnyActiveRole: () => true,
            activeHospitalId: 'h-1',
          },
        },
        { provide: ToastService, useValue: toast },
        { provide: ConfirmService, useValue: { ask: () => Promise.resolve(true) } },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    return { fixture, component: fixture.componentInstance };
  }

  function create(component: AdminAssignmentsComponent, report?: NotificationDeliveryStatus[]) {
    service.create.and.returnValue(of(row({ activationDelivery: report })));
    component.formUserIdentifier.set('essai.fictif');
    component.formRoleId.set('r-1');
    component.formHospitalId.set('h-2');
    component.submitCreate();
  }

  const said = (kind: 'success' | 'warning' | 'info') =>
    toast[kind].calls.allArgs().map((args) => String(args[0]));

  afterEach(() => TestBed.resetTestingModule());

  it('a refused SMS and no e-mail: no « sent », the reason, and where to read the code to hand over', () => {
    const { component } = render();

    create(component, [noEmail, smsRefused]);

    expect(said('success')).toEqual(['Affectation créée']);
    expect(said('warning').join(' ')).toContain('Le SMS d’activation n’a pas été envoyé');
    expect(said('info').join(' ')).toContain('Remettez le code en main propre');
    expect(said('info').join(' ')).toContain('Afficher le code d’activation');
    // The row is re-read so its delivery line is the one of this send.
    expect(service.getById).toHaveBeenCalledWith('a-1');
  });

  it('an accepted SMS: « Notification envoyée », no warning, no hand-over hint', () => {
    const { component } = render();

    create(component, [noEmail, smsSent]);

    expect(said('success')).toEqual(['Affectation créée', 'Notification envoyée']);
    expect(toast.warning).not.toHaveBeenCalled();
    expect(toast.info).not.toHaveBeenCalled();
  });

  it('a provider that never answered: neither « sent » nor « failed », the send is not confirmed', () => {
    const { component } = render();

    create(component, [noEmail, smsUnknown]);

    expect(said('success')).toEqual(['Affectation créée']);
    expect(said('warning').join(' ')).toContain('n’est pas confirmé');
    // The SMS may have left: « aucun message n’est parti » would be false.
    expect(toast.info).not.toHaveBeenCalled();
  });

  it('a colleague’s invitation: the hint names who can show the code, never « Afficher le code »', () => {
    const { component } = render([row()]);
    service.regenerateCode.and.returnValue(
      of(
        row({
          registeredByUserId: 'someone-else',
          registeredByUserName: 'Admin FICTIF',
          activationDelivery: [noEmail, smsRefused],
        }),
      ),
    );
    component.selected.set(row());

    component.submitRegen();

    const info = said('info').join(' ');
    expect(info).toContain('Seule la personne qui a créé cette affectation (Admin FICTIF)');
    expect(info).not.toContain('icône œil');
  });

  it('no report (nothing was attempted): the creation alone is announced', () => {
    const { component } = render();

    create(component, undefined);

    expect(said('success')).toEqual(['Affectation créée']);
    expect(toast.warning).not.toHaveBeenCalled();
    expect(toast.info).not.toHaveBeenCalled();
  });

  it('« Régénérer » with a refused send says the same, never a bare success', () => {
    const { component } = render([row()]);
    service.regenerateCode.and.returnValue(of(row({ activationDelivery: [noEmail, smsRefused] })));
    component.selected.set(row());

    component.submitRegen();

    expect(said('success')).toEqual(['Code régénéré']);
    expect(said('warning').join(' ')).toContain('Le SMS d’activation n’a pas été envoyé');
    expect(said('info').join(' ')).toContain('Remettez le code en main propre');
  });

  it('« Régénérer » without sending says where the code is read, to be handed over', () => {
    const { component } = render([row()]);
    service.regenerateCode.and.returnValue(
      of(row({ activationDelivery: undefined, availableActions: ['REVEAL_CODE'] })),
    );
    component.selected.set(row());
    component.regenResend.set(false);

    component.submitRegen();

    expect(service.regenerateCode).toHaveBeenCalledWith(row().id, false);
    expect(said('info').join(' ')).toContain('Remettez le code en main propre');
  });

  it('« Régénérer » without sending promises no code the server will not show', () => {
    const { component } = render([row()]);
    service.regenerateCode.and.returnValue(
      of(row({ activationDelivery: undefined, availableActions: ['REGENERATE_CODE'] })),
    );
    component.selected.set(row());
    component.regenResend.set(false);

    component.submitRegen();

    expect(toast.info).not.toHaveBeenCalled();
  });

  it('L3: a row whose holder the server keeps hidden says so, not a bare dash', () => {
    const { fixture } = render([row({ userName: undefined, userEmail: undefined })]);
    const root = fixture.nativeElement as HTMLElement;

    const cell = root.querySelector<HTMLElement>('[data-test="assignment-holder-hidden"]')!;
    expect(cell.textContent).toContain('Invitation en attente');
    expect(cell.parentElement!.textContent).toContain('Nom affiché une fois l’invitation acceptée');
  });
});
