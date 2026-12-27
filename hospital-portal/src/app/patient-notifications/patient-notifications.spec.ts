import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { firstValueFrom, of, throwError } from 'rxjs';
import es from '../../assets/i18n/es.json';
import fr from '../../assets/i18n/fr.json';

import { PatientNotificationsComponent } from './patient-notifications';
import {
  PatientActivationProblem,
  PatientNotificationDelivery,
  PatientNotificationDeliveryPage,
  PatientNotificationDeliveryService,
} from '../services/patient-notification-delivery.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { RoleContextService } from '../core/role-context.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Patient notification sends (V312, scorecard K3): the hospital administrator
 * sees failed patient SMS / emails with a fixed reason, never the number or the
 * text, and can put a FAILED one back in the queue, once.
 */
describe('PatientNotificationsComponent', () => {
  let fixture: ComponentFixture<PatientNotificationsComponent>;
  let component: PatientNotificationsComponent;
  let service: jasmine.SpyObj<PatientNotificationDeliveryService>;
  let toast: jasmine.SpyObj<ToastService>;
  let confirm: jasmine.SpyObj<ConfirmService>;

  function delivery(overrides: Partial<PatientNotificationDelivery>): PatientNotificationDelivery {
    return {
      id: 'd-1',
      patientId: 'p-1',
      patientName: 'Awa Traoré',
      eventType: 'LAB_RESULT_AVAILABLE',
      channel: 'SMS',
      status: 'FAILED',
      attempts: 5,
      errorCode: 'PROVIDER_UNREACHABLE',
      retryable: true,
      manualRetries: 0,
      createdAt: '2026-11-17T08:00:00',
      lastAttemptAt: '2026-11-17T09:00:00',
      ...overrides,
    };
  }

  function pageOf(content: PatientNotificationDelivery[]): PatientNotificationDeliveryPage {
    return {
      content,
      page: 0,
      size: 25,
      totalElements: content.length,
      countsByStatus: { PENDING: 0, RETRYING: 1, SENT: 12, FAILED: content.length, SKIPPED: 2 },
    };
  }

  function activationProblem(
    overrides: Partial<PatientActivationProblem> = {},
  ): PatientActivationProblem {
    return {
      id: 'a-1',
      patientId: 'p-9',
      patientName: 'Patient FICTIF',
      channel: 'SMS',
      outcome: 'SKIPPED',
      reasonCode: 'RECIPIENT_NOT_ALLOWED',
      attemptedAt: '2026-12-21T18:50:00',
      attemptCount: 1,
      ...overrides,
    };
  }

  function setup(
    page: PatientNotificationDeliveryPage,
    canVerifyContact = true,
    activation: PatientActivationProblem[] = [],
    activationTotal = activation.length,
  ) {
    service = jasmine.createSpyObj<PatientNotificationDeliveryService>(
      'PatientNotificationDeliveryService',
      ['search', 'retry', 'activationProblems'],
    );
    service.search.and.returnValue(of(page));
    service.activationProblems.and.returnValue(
      of({ content: activation, totalElements: activationTotal }),
    );
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    confirm = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    confirm.ask.and.resolveTo(true);

    TestBed.configureTestingModule({
      imports: [PatientNotificationsComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: PatientNotificationDeliveryService, useValue: service },
        { provide: ToastService, useValue: toast },
        { provide: ConfirmService, useValue: confirm },
        {
          provide: RoleContextService,
          useValue: {
            hasAnyActiveRole: (roles: readonly string[]) =>
              canVerifyContact && roles.includes('ROLE_HOSPITAL_ADMIN'),
          },
        },
      ],
    });
    fixture = TestBed.createComponent(PatientNotificationsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  it('renders the delivery heading, event, failure and reason in Spanish', async () => {
    setup(pageOf([delivery({})]));
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('es', es);
    await firstValueFrom(translate.use('es'));
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('h1')?.textContent).toContain('Notificaciones a pacientes');
    const row = host.querySelector('[data-testid="pn-row-d-1"]')?.textContent ?? '';
    expect(row).toContain('Resultado de laboratorio disponible');
    expect(row).toContain('Fallido');
    expect(row).toContain('No se puede contactar con el proveedor de SMS');
    expect(host.querySelector('[data-testid="pn-count-SENT"]')?.textContent).toContain('12');
  });

  it('allows keyboard users to focus the named table scroller when there are no row actions', () => {
    setup(pageOf([delivery({ status: 'SKIPPED', retryable: false })]));
    const region = fixture.nativeElement.querySelector('.table-wrap') as HTMLElement;
    expect(region.getAttribute('role')).toBe('region');
    expect(region.getAttribute('aria-label')).toBeTruthy();
    expect(region.tabIndex).toBe(0);
    region.focus();
    expect(document.activeElement).toBe(region);
  });

  it('lists all sends by default, with every status counted', () => {
    setup(pageOf([delivery({})]));

    expect(service.search).toHaveBeenCalledWith('ALL', 0, 25);
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="pn-row-d-1"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="pn-count-SENT"]')?.textContent).toContain('12');
    expect(host.querySelector('[data-testid="pn-count-FAILED"]')?.textContent).toContain('1');
  });

  it('shows the reason as a translated code, never a raw transport message', () => {
    setup(pageOf([delivery({})]));

    expect(component.errorKey('PROVIDER_UNREACHABLE')).toBe(
      'PATIENT_NOTIFICATIONS.ERROR.PROVIDER_UNREACHABLE',
    );
    expect(component.errorKey('SOMETHING_NEW')).toBe('PATIENT_NOTIFICATIONS.ERROR.SEND_FAILED');
    expect(component.errorKey(null)).toBeNull();
  });

  it('changing the filter reloads from the first page', () => {
    setup(pageOf([delivery({})]));

    component.setStatusFilter('ALL');

    expect(service.search).toHaveBeenCalledWith('ALL', 0, 25);
  });

  it('retries a FAILED send once and reloads, without asking when nothing went out', async () => {
    setup(pageOf([delivery({})]));
    service.retry.and.returnValue(of(delivery({ status: 'PENDING', retryable: false })));

    await component.retry(delivery({}));

    expect(confirm.ask).not.toHaveBeenCalled();
    expect(service.retry).toHaveBeenCalledOnceWith('d-1', 0);
    expect(toast.success).toHaveBeenCalled();
    expect(service.search).toHaveBeenCalledTimes(2);
  });

  it('never retries an outcome that may already have been delivered, even if a stale client says retryable', async () => {
    setup(pageOf([delivery({ errorCode: 'OUTCOME_UNKNOWN' })]));
    await component.retry(delivery({ errorCode: 'OUTCOME_UNKNOWN' }));
    await component.retry(delivery({ errorCode: 'ATTEMPTS_EXHAUSTED' }));
    expect(service.retry).not.toHaveBeenCalled();
    expect(confirm.ask).not.toHaveBeenCalled();
  });

  it('offers no retry on a send that is not FAILED', () => {
    setup(pageOf([delivery({ status: 'SENT', retryable: false, errorCode: null })]));

    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="pn-retry-d-1"]'),
    ).toBeNull();
    void component.retry(delivery({ status: 'SENT', retryable: false }));
    expect(service.retry).not.toHaveBeenCalled();
  });

  it('a refused retry shows the server reason and frees the button', async () => {
    setup(pageOf([delivery({})]));
    service.retry.and.returnValue(
      throwError(() => ({ error: { message: 'Seul un envoi en échec peut être relancé.' } })),
    );

    await component.retry(delivery({}));

    expect(toast.error).toHaveBeenCalled();
    expect(component.retryingId()).toBeNull();
  });

  it('a failed load shows an error state', () => {
    setup(pageOf([]));
    service.search.and.returnValue(throwError(() => ({ status: 500 })));

    component.load();
    fixture.detectChanges();

    expect(component.error()).not.toBeNull();
  });
  // ── QA D2402: an opt-out row is dated and says what it was about ──

  it('QA D2402: an opt-out row (no attempt) shows the day it was recorded, and its appointment', () => {
    setup(
      pageOf([
        delivery({
          id: 'd-9',
          eventType: 'APPOINTMENT_CONFIRMATION',
          channel: 'EMAIL',
          status: 'SKIPPED',
          attempts: 0,
          errorCode: 'OPTED_OUT',
          retryable: false,
          lastAttemptAt: null,
          createdAt: '2026-11-19T09:15:00',
          subjectDate: '2026-11-20',
          subjectTime: '10:30:00',
          consentRecordedByKind: 'STAFF',
          consentRecordedByName: 'cdx Desk Recorder',
          consentRecordedAt: '2026-11-18T08:00:00',
        }),
      ]),
    );
    const host = fixture.nativeElement as HTMLElement;

    expect(host.querySelector('[data-testid="pn-date-d-9"]')?.textContent).not.toContain('—');
    expect(host.querySelector('[data-testid="pn-date-d-9"]')?.textContent).toContain(
      'PATIENT_NOTIFICATIONS.RECORDED',
    );
    expect(component.subject(component.rows()[0])).toEqual({
      key: 'PATIENT_NOTIFICATIONS.SUBJECT_APPOINTMENT',
      params: { date: '20/11/2026', time: '10:30' },
    });
    expect(host.querySelector('[data-testid="pn-subject-d-9"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="pn-consent-recorder-d-9"]')?.textContent).toContain(
      'cdx Desk Recorder',
    );
  });

  it('QA r73 D3700: a refusal recorded at another facility is labelled, with no name or id', () => {
    setup(
      pageOf([
        delivery({
          id: 'd-10',
          status: 'SKIPPED',
          errorCode: 'OPTED_OUT',
          retryable: false,
          lastAttemptAt: null,
          consentRecordedByKind: 'OTHER_FACILITY',
          consentRecordedByName: null,
          consentRecordedAt: '2026-11-24T01:29:00',
        }),
      ]),
    );
    const cell = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="pn-consent-recorder-d-10"]',
    )?.textContent;
    expect(cell).toContain('PATIENT_CHANNELS.RECORDER_OTHER_FACILITY');
    expect(cell).not.toContain('COMMON.UNKNOWN');
  });

  it('QA D2402: an invoice row names its invoice', () => {
    setup(pageOf([delivery({ eventType: 'INVOICE', subjectReference: 'CHA-2026-000057' })]));
    expect(component.subject(component.rows()[0])).toEqual({
      key: 'PATIENT_NOTIFICATIONS.SUBJECT_INVOICE',
      params: { number: 'CHA-2026-000057' },
    });
  });

  it('QA D2402: a status filter says how many rows it leaves out, and shows them in one click', () => {
    setup(pageOf([delivery({})]));
    component.setStatusFilter('FAILED');
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const hint = host.querySelector('[data-testid="pn-hidden-by-filter"]');

    // RETRYING 1 + SENT 12 + SKIPPED 2 are not « En échec ».
    expect(component.hiddenByFilter()).toBe(15);
    expect(hint).not.toBeNull();
    (hint?.querySelector('button') as HTMLButtonElement).click();
    expect(service.search).toHaveBeenCalledWith('ALL', 0, 25);
  });

  it('defaults to all deliveries so skipped unverified recipients are visible', () => {
    setup(pageOf([delivery({ status: 'SKIPPED', errorCode: 'RECIPIENT_UNVERIFIED' })]));
    expect(service.search).toHaveBeenCalledOnceWith('ALL', 0, 25);
    expect(component.errorKey(component.rows()[0].errorCode ?? null)).toBe(
      'PATIENT_NOTIFICATIONS.ERROR.RECIPIENT_UNVERIFIED',
    );
    expect(
      (fixture.nativeElement as HTMLElement)
        .querySelector('[data-testid="pn-verify-contact"]')
        ?.getAttribute('href'),
    ).toContain('/patients/');
  });

  it('« Vérifier les coordonnées » opens the verification card for the row channel', () => {
    setup(
      pageOf([
        delivery({ status: 'SKIPPED', errorCode: 'RECIPIENT_UNVERIFIED', channel: 'EMAIL' }),
      ]),
    );
    const href = (fixture.nativeElement as HTMLElement)
      .querySelector('[data-testid="pn-verify-contact"]')
      ?.getAttribute('href');
    expect(href).toContain('/patients/p-1?');
    expect(href).toContain('tab=administration');
    expect(href).toContain('focus=verify');
    expect(href).toContain('channel=EMAIL');
    expect(component.verifyContactQuery(delivery({ channel: 'SMS' }))).toEqual({
      tab: 'administration',
      focus: 'verify',
      channel: 'SMS',
    });
    expect(component.verifyContactQuery(delivery({ channel: 'PUSH' as unknown as 'SMS' }))).toEqual(
      { tab: 'administration', focus: 'verify' },
    );
  });

  it('a viewer who cannot verify (scoped super-admin) is told who verifies, with no dead link', () => {
    setup(
      pageOf([delivery({ status: 'SKIPPED', errorCode: 'RECIPIENT_UNVERIFIED', channel: 'SMS' })]),
      false,
    );
    const host = fixture.nativeElement as HTMLElement;
    expect(component.canVerifyContact).toBeFalse();
    expect(host.querySelector('[data-testid="pn-verify-contact"]')).toBeNull();
    expect(host.querySelector('[data-testid="pn-verify-handoff"]')?.textContent).toContain(
      'PATIENT_NOTIFICATIONS.VERIFY_CONTACT_HANDOFF',
    );
  });

  it('shows hospital-wide skipped-reason counts supplied by the server and filters to skipped', () => {
    const page = pageOf([delivery({})]);
    page.skippedCountsByReason = { RECIPIENT_UNVERIFIED: 440 };
    setup(page);
    const summary = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="pn-skipped-reasons"]',
    );
    expect(summary?.textContent).toContain('440');
    expect(summary?.textContent).toContain('PATIENT_NOTIFICATIONS.ERROR.RECIPIENT_UNVERIFIED');
    (summary?.querySelector('button') as HTMLButtonElement).click();
    expect(service.search).toHaveBeenCalledWith('SKIPPED', 0, 25);
  });

  it('QA r111 P3-10: the heading and each reason read apart, and a never-tried row says so', () => {
    const page = pageOf([
      delivery({ id: 'd-20', status: 'SKIPPED', attempts: 0, lastAttemptAt: null }),
    ]);
    page.skippedCountsByReason = { RECIPIENT_UNVERIFIED: 4, OPTED_OUT: 2 };
    setup(page);
    const host = fixture.nativeElement as HTMLElement;
    const text = (host.querySelector('[data-testid="pn-skipped-reasons"]')?.textContent ?? '')
      .replace(/\s+/g, ' ')
      .trim();
    // The heading ends with its colon, then a space: never glued to the first reason.
    expect(text).toMatch(/SKIPPED_REASONS\S*COLON\s+PATIENT_NOTIFICATIONS\.ERROR\./);
    expect(text).toContain(' · ');
    expect(host.querySelectorAll('[data-testid="pn-skipped-reason"]').length).toBe(2);
    expect(host.querySelector('[data-testid="pn-row-d-20"]')?.textContent).toContain('0');
    expect(host.querySelector('[data-testid="pn-date-d-20"]')?.textContent).toContain(
      'PATIENT_NOTIFICATIONS.RECORDED',
    );
  });
  describe('R115-P3-02: undelivered patient activation messages', () => {
    async function inFrench(): Promise<HTMLElement> {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', fr);
      await firstValueFrom(translate.use('fr'));
      fixture.detectChanges();
      return fixture.nativeElement as HTMLElement;
    }

    it('lists the patient, the channel, the reason and the time, with a link to the record', async () => {
      setup(pageOf([]), true, [activationProblem()]);
      const host = await inFrench();

      const section = host.querySelector('[data-testid="pn-activation-problems"]') as HTMLElement;
      expect(section.querySelector('h2')?.textContent).toContain('Messages d’activation non remis');
      expect(host.querySelector('[data-testid="pn-activation-count"]')?.textContent?.trim()).toBe(
        '1',
      );
      const row = host.querySelector('[data-testid="pn-activation-row-a-1"]')?.textContent ?? '';
      expect(row).toContain('Patient FICTIF');
      expect(row).toContain('SMS');
      expect(row).toContain('non envoyé');
      expect(row).toContain('numéro non autorisé sur ce serveur');
      expect(row).toContain('2026');
      const link = host.querySelector(
        '[data-testid="pn-activation-open-a-1"]',
      ) as HTMLAnchorElement;
      expect(link.textContent).toContain('Ouvrir le dossier');
      expect(link.getAttribute('href')).toContain('/patients/p-9');
      // Shown above the sends, read once with the page.
      expect(service.activationProblems).toHaveBeenCalledTimes(1);
    });

    it('never shows an activation code, a number or an address, whatever the server sends', async () => {
      const leaky = {
        ...activationProblem(),
        confirmationCode: '482913',
        target: '+226*****12',
      } as PatientActivationProblem;
      setup(pageOf([]), true, [leaky]);
      const host = await inFrench();

      const text = host.querySelector('[data-testid="pn-activation-problems"]')?.textContent ?? '';
      expect(text).not.toContain('482913');
      expect(text).not.toContain('+226');
    });

    it('an unknown reason or outcome reads as a failed send, never as a raw code', async () => {
      setup(pageOf([]), true, [
        activationProblem({ reasonCode: 'SOMETHING_NEW', outcome: 'FAILED' }),
        activationProblem({ id: 'a-2', reasonCode: null, outcome: 'UNKNOWN' }),
      ]);
      const host = await inFrench();

      const first = host.querySelector('[data-testid="pn-activation-reason-a-1"]')?.textContent;
      expect(first).toContain('non remis');
      expect(first).toContain('échec de l’envoi');
      expect(first).not.toContain('SOMETHING_NEW');
      const second = host.querySelector('[data-testid="pn-activation-reason-a-2"]')?.textContent;
      expect(second?.trim()).toBe('remise non confirmée');
    });

    it('says so when no activation message is waiting', async () => {
      setup(pageOf([delivery({})]));
      const host = await inFrench();

      expect(host.querySelector('[data-testid="pn-activation-empty"]')?.textContent).toContain(
        'Aucun message d’activation',
      );
      expect(host.querySelector('[data-testid^="pn-activation-row-"]')).toBeNull();
      // The sends below are unaffected.
      expect(host.querySelector('[data-testid="pn-row-d-1"]')).not.toBeNull();
    });

    it('a viewer without the activation card (scoped super-admin) gets no dead link, and is told who acts', async () => {
      setup(pageOf([]), false, [activationProblem()]);
      const host = await inFrench();

      expect(host.querySelector('[data-testid="pn-activation-open-a-1"]')).toBeNull();
      expect(host.querySelector('[data-testid="pn-activation-problems"]')?.textContent).toContain(
        'L’accueil ou l’administration de l’hôpital',
      );
    });

    it('says how many rows the list leaves out', async () => {
      setup(pageOf([]), true, [activationProblem()], 140);
      const host = await inFrench();

      expect(host.querySelector('[data-testid="pn-activation-count"]')?.textContent?.trim()).toBe(
        '140',
      );
      expect(host.querySelector('[data-testid="pn-activation-more"]')?.textContent).toContain(
        '1 lignes affichées sur 140',
      );
    });

    it('a failed read says so and leaves the sends in place; refresh reads it again', async () => {
      setup(pageOf([delivery({})]));
      service.activationProblems.and.returnValue(throwError(() => ({ status: 500 })));
      component.load();
      const host = await inFrench();

      expect(host.querySelector('[data-testid="pn-activation-error"]')?.textContent).toContain(
        'Impossible de charger les messages d’activation non remis',
      );
      expect(host.querySelector('[data-testid="pn-activation-problems"]')).toBeNull();
      expect(host.querySelector('[data-testid="pn-row-d-1"]')).not.toBeNull();

      service.activationProblems.and.returnValue(
        of({ content: [activationProblem()], totalElements: 1 }),
      );
      component.load();
      fixture.detectChanges();
      expect(host.querySelector('[data-testid="pn-activation-error"]')).toBeNull();
      expect(host.querySelector('[data-testid="pn-activation-row-a-1"]')).not.toBeNull();
    });
  });
});
