import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import { AdminAssignmentsComponent } from './admin-assignments';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import {
  ActivationDeliveryState,
  AssignmentActivationCode,
  AssignmentAdminService,
  AssignmentResponse,
} from '../services/assignment-admin.service';
import { HospitalService } from '../services/hospital.service';
import { RoleService } from '../services/role.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import fr from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * R112-K3-02 (go-live K3): an administrator sees, on the assignments list, that
 * an invitation's activation message never reached the person, and can list
 * those invitations; « Renvoyer » and « Afficher le code » stay the row's actions.
 */
describe('AdminAssignmentsComponent — failed activation messages (R112-K3-02)', () => {
  const ME = 'user-me';
  let service: jasmine.SpyObj<AssignmentAdminService>;

  const smsRefused: ActivationDeliveryState = {
    channel: 'SMS',
    outcome: 'SKIPPED',
    reasonCode: 'RECIPIENT_NOT_ALLOWED',
    target: '+226*****56',
    attemptCount: 2,
    needsAttention: true,
  };
  const noEmail: ActivationDeliveryState = {
    channel: 'EMAIL',
    outcome: 'SKIPPED',
    reasonCode: 'NO_CONTACT',
    attemptCount: 1,
    needsAttention: false,
  };

  const pending = (over: Partial<AssignmentResponse> = {}): AssignmentResponse => ({
    id: 'a-1',
    assignmentCode: 'ASG-1',
    userName: 'Test Patient 1',
    hospitalName: 'Clinique Test D',
    roleCode: 'ROLE_PATIENT',
    active: false,
    confirmationVerified: false,
    registeredByUserId: ME,
    availableActions: ['RESEND_ACTIVATION', 'REVEAL_CODE', 'REGENERATE_CODE'],
    lastActivationDelivery: [noEmail, smsRefused],
    ...over,
  });

  function render(row: AssignmentResponse, query: Record<string, string> = {}) {
    service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
      'revealActivationCode',
    ]);
    service.list.and.returnValue(
      of({ content: [row], totalElements: 1, totalPages: 1, size: 20, number: 0 }) as never,
    );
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
            isSuperAdmin: () => false,
            hasAnyActiveRole: () => true,
            activeHospitalId: 'h-1',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'warning', 'info']),
        },
        { provide: ConfirmService, useValue: { ask: () => Promise.resolve(true) } },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap(query) } },
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const lines = () =>
      Array.from(root.querySelectorAll<HTMLElement>('[data-testid="assignment-delivery"]'));
    return { fixture, component: fixture.componentInstance, root, lines };
  }

  afterEach(() => TestBed.resetTestingModule());

  it('a pending invitation whose SMS was not sent says so in French, with the reason and the masked number', () => {
    const { lines, root } = render(pending());

    expect(lines().length).withContext('the e-mail-less channel is not news').toBe(1);
    const line = lines()[0];
    expect(line.classList).toContain('delivery-problem');
    expect(line.getAttribute('data-outcome')).toBe('SKIPPED');
    const text = line.textContent!.replace(/\s+/g, ' ');
    expect(text).toContain('SMS non envoyé — numéro non autorisé sur ce serveur');
    expect(text).toContain('+226*****56');
    expect(text).toContain('2 tentatives');
    // The row keeps its existing actions next to the failure.
    expect(root.querySelector('[data-test="assignment-resend"]')).not.toBeNull();
  });

  it('a failed send reads « échec de l’envoi », an unknown reason too', () => {
    const { lines } = render(
      pending({
        lastActivationDelivery: [
          {
            channel: 'SMS',
            outcome: 'FAILED',
            reasonCode: 'SOMETHING_NEW',
            attemptCount: 1,
            needsAttention: true,
          },
        ],
      }),
    );
    expect(lines()[0].textContent!.replace(/\s+/g, ' ')).toContain(
      'SMS non remis — échec de l’envoi',
    );
  });

  it('a sent message is shown without a warning, and an activated account shows nothing', () => {
    const sent: ActivationDeliveryState = {
      channel: 'SMS',
      outcome: 'SENT',
      attemptCount: 1,
      needsAttention: false,
    };
    let view = render(pending({ lastActivationDelivery: [sent] }));
    expect(view.lines().length).toBe(1);
    expect(view.lines()[0].classList).not.toContain('delivery-problem');
    TestBed.resetTestingModule();

    view = render(
      pending({ active: true, confirmationVerified: true, lastActivationDelivery: [smsRefused] }),
    );
    expect(view.lines().length).toBe(0);
  });

  it('« Messages d’activation non remis » asks the server for those invitations only', () => {
    const { root } = render(pending());
    const box = root.querySelector<HTMLInputElement>(
      '[data-testid="assignments-delivery-filter"] input',
    )!;
    box.click();

    expect(service.list.calls.mostRecent().args[2]).toEqual(
      jasmine.objectContaining({ deliveryProblem: true }),
    );
  });

  it('a link with ?deliveryProblem=true opens the list already filtered (R113-K3-02)', () => {
    render(pending(), { deliveryProblem: 'true' });

    expect(service.list.calls.first().args[2]).toEqual(
      jasmine.objectContaining({ deliveryProblem: true }),
    );
  });

  it('« Afficher le code » settles the problem on the row: the code reached the person', () => {
    const { fixture, component, lines } = render(pending());
    service.revealActivationCode.and.returnValue(
      of({ assignmentId: 'a-1', confirmationCode: '482913' } as AssignmentActivationCode),
    );
    component.openDetail(pending());
    component.showActivationCode(pending());
    fixture.detectChanges();

    expect(lines()[0].classList).not.toContain('delivery-problem');
    expect(lines()[0].textContent).toContain('code remis en main propre');
  });
});
