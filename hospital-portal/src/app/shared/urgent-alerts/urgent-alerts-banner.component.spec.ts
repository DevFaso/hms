import { registerLocaleData } from '@angular/common';
import localeFr from '@angular/common/locales/fr';

import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';

import { UrgentAlertsBannerComponent } from './urgent-alerts-banner.component';
import { urgentAlertAge } from './urgent-alert-age';
import { InBasketItem, InBasketService } from '../../services/in-basket.service';
import { UrgentAlertsService } from '../../services/urgent-alerts.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { roleContextStub } from '../../testing/role-context.stub';
import { UrgentAlertsStub, urgentAlertsStub } from '../../testing/urgent-alerts.stub';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function item(id: string): InBasketItem {
  return {
    id,
    itemType: 'MESSAGE',
    priority: 'CRITICAL',
    status: 'UNREAD',
    title: 'Alerte post-partum (hypertension) : TA 160/90 mmHg',
    body: '',
    referenceId: 'alert-' + id,
    referenceType: 'OBSTETRIC_ALERT',
    encounterId: '',
    patientId: 'p-1',
    patientName: 'Rasmata TestTravail',
    orderingProviderName: '',
    createdAt: '2026-11-27T05:42:00',
    readAt: null,
    acknowledgedAt: null,
  };
}

registerLocaleData(localeFr);

describe('UrgentAlertsBannerComponent (QA D4100, D4101)', () => {
  let fixture: ComponentFixture<UrgentAlertsBannerComponent>;
  let alerts: UrgentAlertsStub;
  let inBasket: jasmine.SpyObj<InBasketService>;
  let toast: jasmine.SpyObj<ToastService>;

  function setup(roles: string[], mode: 'summary' | 'list' = 'summary'): void {
    inBasket = jasmine.createSpyObj<InBasketService>('InBasketService', ['acknowledge']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      imports: [UrgentAlertsBannerComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: UrgentAlertsService, useValue: alerts },
        { provide: InBasketService, useValue: inBasket },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: roleContextStub({ superAdmin: false, hospitalId: 'h-1', roles }),
        },
      ],
    });
    fixture = TestBed.createComponent(UrgentAlertsBannerComponent);
    fixture.componentRef.setInput('mode', mode);
    fixture.detectChanges();
  }

  const query = (testId: string): HTMLElement | null =>
    fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);

  it('shows a nurse the count of urgent alerts waiting, not nothing, and links to the in-basket', () => {
    alerts = urgentAlertsStub({
      mine: { toAcknowledge: 21, oldestRaisedAt: '2026-11-27T05:20:00', items: [] },
    });
    setup(['ROLE_NURSE']);

    expect(query('urgent-alerts-banner')).not.toBeNull();
    expect(query('urgent-alerts-count')?.textContent).toContain('URGENT_ALERTS.TO_ACK_MANY');
    expect(query('urgent-alerts-age')).not.toBeNull();
    expect(query('urgent-alerts-open')?.getAttribute('href')).toBe('/in-basket');
    expect(alerts.refreshMine).toHaveBeenCalled();
  });

  it('tells the documenter that the alerts she documented still wait, with nothing of hers to acknowledge', () => {
    alerts = urgentAlertsStub({ mine: { toAcknowledge: 0, documentedWaiting: 1 } });
    setup(['ROLE_MIDWIFE']);

    expect(query('urgent-alerts-count')).toBeNull();
    expect(query('urgent-alerts-documented')?.textContent).toContain(
      'URGENT_ALERTS.DOCUMENTED_ONE',
    );
  });

  it('uses the singular for one alert', () => {
    alerts = urgentAlertsStub({ mine: { toAcknowledge: 1 } });
    setup(['ROLE_DOCTOR']);

    expect(query('urgent-alerts-count')?.textContent).toContain('URGENT_ALERTS.TO_ACK_ONE');
  });

  it('says the alerts could not be read, never nothing, when their read got no answer (QA OFF-04)', () => {
    alerts = urgentAlertsStub();
    setup(['ROLE_NURSE']);
    expect(query('urgent-alerts-unread')).toBeNull();

    alerts.mineUnread.set(true);
    fixture.detectChanges();

    expect(query('urgent-alerts-unread')?.textContent).toContain('URGENT_ALERTS.UNREAD');
  });

  it('renders nothing when nothing waits', () => {
    alerts = urgentAlertsStub();
    setup(['ROLE_DOCTOR']);

    expect(query('urgent-alerts-banner')).toBeNull();
  });

  it('asks nothing and shows nothing for a role no urgent alert is filed to', () => {
    alerts = urgentAlertsStub({ mine: { toAcknowledge: 3 } });
    setup(['ROLE_RECEPTIONIST']);

    expect(query('urgent-alerts-banner')).toBeNull();
    expect(alerts.refreshMine).not.toHaveBeenCalled();
  });

  it('QA R117-I-03: the blood bank reads the emergency request filed to it, opens it and acknowledges it', () => {
    const emergency = { ...item('e'), referenceType: 'TRANSFUSION_EMERGENCY_REQUEST' };
    alerts = urgentAlertsStub({ mine: { toAcknowledge: 1, items: [emergency] } });
    setup(['ROLE_LAB_TECHNICIAN'], 'list');

    expect(query('urgent-alert-open-blood-bank')?.getAttribute('href')).toBe('/transfusions');
    expect(query('urgent-alert-acknowledge')).not.toBeNull();
  });

  it('QA R117-D-03: a critical imaging finding is acknowledged on its report, not from the list', () => {
    const critical = {
      ...item('c'),
      referenceType: 'IMAGING_CRITICAL_RESULT',
      referenceId: 'rep-9',
    };
    alerts = urgentAlertsStub({ mine: { toAcknowledge: 1, items: [critical] } });
    setup(['ROLE_DOCTOR'], 'list');

    expect(query('urgent-alert-open-report')?.getAttribute('href')).toBe('/imaging?report=rep-9');
    expect(query('urgent-alert-acknowledge')).toBeNull();
  });

  it('lists each alert with its own acknowledge button, and reads everything again after one', () => {
    alerts = urgentAlertsStub({ mine: { toAcknowledge: 2, items: [item('a'), item('b')] } });
    setup(['ROLE_DOCTOR'], 'list');
    inBasket.acknowledge.and.returnValue(of({ ...item('a'), status: 'ACKNOWLEDGED' }));
    const done = jasmine.createSpy('acknowledged');
    fixture.componentInstance.acknowledged.subscribe(done);
    alerts.refreshMine.calls.reset();

    const buttons = fixture.nativeElement.querySelectorAll(
      '[data-testid="urgent-alert-acknowledge"]',
    );
    expect(buttons.length).toBe(2);
    expect(fixture.nativeElement.textContent).toContain('TA 160/90 mmHg');
    (buttons[0] as HTMLButtonElement).click();

    expect(inBasket.acknowledge).toHaveBeenCalledOnceWith('a');
    expect(alerts.refreshMine).toHaveBeenCalled();
    expect(alerts.refreshMarks).toHaveBeenCalled();
    expect(done).toHaveBeenCalled();
    expect(toast.success).toHaveBeenCalled();
  });

  it('groups the alerts by patient and folds them when there are many (QA D4907)', () => {
    const baby = (id: string): InBasketItem => ({
      ...item(id),
      patientId: 'p-2',
      patientName: 'Bébé TestTravail',
    });
    alerts = urgentAlertsStub({
      mine: {
        toAcknowledge: 5,
        items: [item('a'), baby('b'), item('c'), baby('d'), item('e')],
      },
    });
    setup(['ROLE_DOCTOR'], 'list');

    const groups = fixture.nativeElement.querySelectorAll(
      '[data-testid="urgent-alerts-group"]',
    ) as NodeListOf<HTMLDetailsElement>;
    expect(groups.length).toBe(2);
    expect(groups[0].textContent).toContain('Rasmata TestTravail');
    expect(groups[1].textContent).toContain('Bébé TestTravail');
    expect(groups[0].querySelectorAll('[data-testid="urgent-alert-acknowledge"]').length).toBe(3);
    // More than three alerts: each group is folded under its patient, one tap away.
    expect(groups[0].open).toBeFalse();
    expect(groups[1].open).toBeFalse();
    const counts = fixture.nativeElement.querySelectorAll(
      '[data-testid="urgent-alerts-group-count"]',
    );
    expect(counts[0].textContent).toContain('URGENT_ALERTS.GROUP_MANY');
  });

  it('fits a 390 px screen: the text wraps and nothing scrolls sideways', () => {
    const long = {
      ...item('a'),
      title:
        'Alerte nouveau-né (oxygénation) pour Bébé TestTravail : Saturation en oxygène inférieure à 90 % à l’air ambiant. Mesuré à 05:31 : SpO₂ 89 %.',
    };
    alerts = urgentAlertsStub({
      mine: { toAcknowledge: 1, oldestRaisedAt: '2026-11-27T05:31:00', items: [long] },
    });
    setup(['ROLE_DOCTOR'], 'list');
    const host: HTMLElement = fixture.nativeElement;
    host.style.display = 'block';
    // 390 px less the page's 16 px gutters.
    host.style.width = '358px';
    fixture.detectChanges();

    const section = query('urgent-alerts-banner') as HTMLElement;
    expect(section.scrollWidth).toBeLessThanOrEqual(section.clientWidth + 1);
    const button = query('urgent-alert-acknowledge') as HTMLElement;
    expect(button.getBoundingClientRect().height).toBeGreaterThanOrEqual(44);
    expect(button.getBoundingClientRect().right).toBeLessThanOrEqual(
      host.getBoundingClientRect().right + 1,
    );
  });

  it('shows why an acknowledgement was refused', () => {
    alerts = urgentAlertsStub({ mine: { toAcknowledge: 1, items: [item('a')] } });
    setup(['ROLE_DOCTOR'], 'list');
    inBasket.acknowledge.and.returnValue(
      throwError(() => ({ status: 400, error: { message: 'Déjà confirmé.' } })),
    );

    fixture.componentInstance.acknowledge(item('a'));

    expect(toast.error).toHaveBeenCalledWith('Déjà confirmé.');
    expect(fixture.componentInstance.acknowledging()).toBeNull();
  });

  it('drops the previous hospital alerts and reads again when the scope moves', () => {
    alerts = urgentAlertsStub({ mine: { toAcknowledge: 1 } });
    setup(['ROLE_DOCTOR']);
    alerts.resetMine.calls.reset();
    alerts.refreshMine.calls.reset();

    (TestBed.inject(RoleContextService) as ReturnType<typeof roleContextStub>).set({
      hospitalId: 'h-2',
    });
    fixture.detectChanges();

    expect(alerts.resetMine).toHaveBeenCalled();
    expect(alerts.refreshMine).toHaveBeenCalled();
  });
});

describe('urgentAlertAge', () => {
  const now = new Date('2026-11-27T06:22:30Z');

  it('reads the server time as UTC and gives minutes under an hour', () => {
    expect(urgentAlertAge('2026-11-27T05:36:40', now)).toEqual({
      key: 'URGENT_ALERTS.AGE_MINUTES',
      params: { minutes: 45, hours: 0 },
    });
  });

  it('gives hours and minutes from an hour on', () => {
    expect(urgentAlertAge('2026-11-27T05:20:52', now)).toEqual({
      key: 'URGENT_ALERTS.AGE_HOURS',
      params: { minutes: 1, hours: 1 },
    });
  });

  it('is never negative, and is null with no time', () => {
    expect(urgentAlertAge('2026-11-27T07:00:00', now)?.params.minutes).toBe(0);
    expect(urgentAlertAge(null, now)).toBeNull();
    expect(urgentAlertAge('not a date', now)).toBeNull();
  });
});

describe('r94 long alert duration', () => {
  it('switches at 48 hours and keeps the actual alert date', () => {
    const raised = '2026-11-27T06:22:30Z';
    const edge = new Date('2026-11-29T06:22:30Z');
    expect(urgentAlertAge(raised, new Date(edge.getTime() - 60000))?.key).toBe(
      'URGENT_ALERTS.AGE_HOURS',
    );
    const age = urgentAlertAge(raised, edge);
    expect(age?.key).toBe('URGENT_ALERTS.AGE_DAYS');
    expect(age?.params.days).toBe(2);
    expect(age?.params.hours).toBe(0);
    expect(age?.params.date).toBeTruthy();
    expect(urgentAlertAge('2026-11-26T06:22:30Z', edge)?.params.date).not.toBe(age?.params.date);
  });
});
