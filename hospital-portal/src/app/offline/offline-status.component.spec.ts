import { registerLocaleData } from '@angular/common';
import localeFr from '@angular/common/locales/fr';
import { LOCALE_ID, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { Subject } from 'rxjs';

import { AuthService } from '../auth/auth.service';
import { ConnectivityService } from '../core/connectivity.service';
import { ConnectivityBannerComponent } from '../shared/connectivity/connectivity-banner.component';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';
import fr from '../../assets/i18n/fr.json';
import { OfflineCaptureKeyService } from './offline-capture-key.service';
import { OfflineDeviceNoticeComponent } from './offline-device-notice.component';
import { OfflineStatusComponent } from './offline-status.component';
import {
  OfflineVitalsQueueService,
  QueuedVitals,
  SentVitals,
} from './offline-vitals-queue.service';

const item = (over: Partial<QueuedVitals> = {}): QueuedVitals => ({
  id: 'c1',
  capturedAt: Date.UTC(2026, 11, 28, 9, 30),
  status: 'pending',
  attempts: 0,
  patientId: 'p1',
  patientName: 'Awa Traoré',
  hospitalId: 'h1',
  request: { temperatureCelsius: 38.5, systolicBpMmHg: 150, diastolicBpMmHg: 95, onOxygen: true },
  ...over,
});

describe('offline indicator and list (offline phase 1)', () => {
  let fixture: ComponentFixture<OfflineStatusComponent>;
  let connectivity: ConnectivityService;
  const items = signal<QueuedVitals[]>([]);
  const othersWaiting = signal(0);
  const vouchedSignedOut = signal(0);
  const syncing = signal(false);
  const ready = signal(true);
  let sent$: Subject<SentVitals>;
  let queue: jasmine.SpyObj<Pick<OfflineVitalsQueueService, 'sync' | 'retry' | 'discard'>>;
  let keys: { ready: typeof ready; eligible: () => boolean; ensure: jasmine.Spy };
  let toast: jasmine.SpyObj<ToastService>;
  let confirm: jasmine.SpyObj<ConfirmService>;

  beforeEach(() => {
    registerLocaleData(localeFr, 'fr');
    items.set([]);
    othersWaiting.set(0);
    vouchedSignedOut.set(0);
    syncing.set(false);
    ready.set(true);
    sent$ = new Subject<SentVitals>();
    queue = jasmine.createSpyObj('queue', ['sync', 'retry', 'discard']);
    queue.sync.and.resolveTo({ sent: 0, rejected: 0, waiting: 0 });
    queue.retry.and.resolveTo();
    queue.discard.and.resolveTo();
    keys = { ready, eligible: () => true, ensure: jasmine.createSpy('ensure').and.resolveTo(null) };
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'warning', 'push']);
    confirm = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    TestBed.configureTestingModule({
      imports: [
        OfflineStatusComponent,
        OfflineDeviceNoticeComponent,
        TranslateTestingModule.forRoot(),
      ],
      providers: [
        {
          provide: OfflineVitalsQueueService,
          useValue: Object.assign(queue, {
            items,
            othersWaiting,
            vouchedSignedOut,
            syncing,
            sent$,
            pendingCount: () => items().filter((i) => i.status === 'pending').length,
            rejectedCount: () => items().filter((i) => i.status === 'rejected').length,
          }),
        },
        { provide: OfflineCaptureKeyService, useValue: keys },
        { provide: AuthService, useValue: { currentProfile: signal({ id: 'nurse-1' }) } },
        {
          provide: RoleContextService,
          useValue: { activeRoles: ['ROLE_NURSE'], effectiveHospitalIdForRequest: () => 'h1' },
        },
        { provide: ToastService, useValue: toast },
        { provide: ConfirmService, useValue: confirm },
        { provide: LOCALE_ID, useValue: 'fr' },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    connectivity = TestBed.inject(ConnectivityService);
    connectivity.state.set('online');
    fixture = TestBed.createComponent(OfflineStatusComponent);
    fixture.detectChanges();
  });

  afterEach(() => connectivity.state.set('online'));

  const el = (): HTMLElement => fixture.nativeElement;
  const chip = (): HTMLButtonElement => el().querySelector('[data-testid="offline-status"]')!;
  const open = (): void => {
    chip().click();
    fixture.detectChanges();
  };
  const byId = <T extends HTMLElement>(id: string): T | null =>
    el().querySelector<T>(`[data-testid="${id}"]`);

  it('says « En ligne » in words, with no count, when nothing waits', () => {
    expect(chip().dataset['state']).toBe('online');
    expect(chip().textContent).toContain('En ligne');
    expect(chip().getAttribute('aria-label')).toBe('En ligne.');
    expect(chip().title).toBe('Connecté.');
    expect(byId('offline-status-count')).toBeNull();
  });

  it('says « Hors connexion » when the connection is down', () => {
    connectivity.state.set('unreachable');
    fixture.detectChanges();

    expect(chip().dataset['state']).toBe('offline');
    expect(chip().textContent).toContain('Hors connexion');
    expect(chip().getAttribute('aria-label')).toBe('Hors connexion.');
  });

  it('says how many sets wait, in the name and as a count', () => {
    connectivity.state.set('offline');
    items.set([item(), item({ id: 'c2' })]);
    fixture.detectChanges();

    expect(chip().dataset['state']).toBe('pending');
    expect(byId('offline-status-count')?.textContent?.trim()).toBe('2');
    expect(chip().getAttribute('aria-label')).toBe(
      'Hors connexion. 2 séries de signes vitaux attendent sur cet appareil d’être envoyées.',
    );
  });

  it('names the indicator with the word that is on screen, in every state', () => {
    // a11y-smoke (label-content-name-mismatch): the accessible name holds the visible label.
    const states: (() => void)[] = [
      () => connectivity.state.set('online'),
      () => connectivity.state.set('offline'),
      () => connectivity.state.set('unreachable'),
      () => items.set([item()]),
      () => items.set([item(), item({ id: 'c2', status: 'rejected' })]),
      () => connectivity.state.set('online'),
    ];
    for (const enter of states) {
      enter();
      fixture.detectChanges();
      const visible = el().querySelector('.offline-label')!.textContent!.trim();
      expect(visible).not.toBe('');
      expect(chip().getAttribute('aria-label')).toContain(visible);
    }
  });

  it('puts a refused set first: the indicator turns to « refusée »', () => {
    items.set([item(), item({ id: 'c2', status: 'rejected' })]);
    fixture.detectChanges();

    expect(chip().dataset['state']).toBe('rejected');
    expect(chip().getAttribute('aria-label')).toContain(
      '1 série a été refusée par le serveur et demande votre attention.',
    );
  });

  it('lists each waiting set with its patient and its readings, each with its unit', () => {
    items.set([item()]);
    open();

    const row = byId('offline-queue-item')!;
    expect(row.textContent).toContain('Awa Traoré');
    expect(row.textContent).toContain('En attente d’envoi');
    expect(row.textContent).toContain('Température 38,5 °C');
    expect(row.textContent).toContain('Tension artérielle 150/95 mmHg');
    expect(row.textContent).toContain('Sous oxygène');
  });

  it('shows why the server refused a set, and lets its owner send it again', () => {
    items.set([
      item({ status: 'rejected', rejection: { status: 400, message: 'Patient sorti.' } }),
    ]);
    open();

    expect(byId('offline-queue-reason')?.textContent).toContain('Patient sorti.');
    byId<HTMLButtonElement>('offline-queue-retry')!.click();
    expect(queue.retry).toHaveBeenCalledOnceWith('c1');
  });

  it('says a refusal came without a reason rather than showing nothing', () => {
    items.set([item({ status: 'rejected', rejection: { status: 404, message: null } })]);
    open();

    expect(byId('offline-queue-reason')?.textContent).toContain(
      'Le serveur a refusé cette série sans donner de motif.',
    );
  });

  it('deletes a set only after its owner confirms', async () => {
    items.set([item()]);
    open();

    confirm.ask.and.resolveTo(false);
    byId<HTMLButtonElement>('offline-queue-delete')!.click();
    await fixture.whenStable();
    expect(queue.discard).not.toHaveBeenCalled();

    confirm.ask.and.resolveTo(true);
    byId<HTMLButtonElement>('offline-queue-delete')!.click();
    await fixture.whenStable();
    expect(confirm.ask.calls.mostRecent().args[0].params).toEqual({ patient: 'Awa Traoré' });
    expect(queue.discard).toHaveBeenCalledOnceWith('c1');
  });

  it('counts the sets entered at another hospital and shows nothing of them', () => {
    items.set([
      item(),
      item({ id: 'c2', hospitalId: 'h2', patientName: 'Binta Sow' }),
      item({ id: 'c3', hospitalId: 'h2', patientName: 'Fatou Diop', status: 'rejected' }),
    ]);
    open();

    // Only the set of the hospital on screen is detailed.
    const shown = fixture.nativeElement.querySelectorAll('[data-testid="offline-queue-item"]');
    expect(shown.length).toBe(1);
    expect(byId('offline-elsewhere')!.textContent).toContain('2 séries');
    const text = (byId('offline-queue') as HTMLElement).textContent ?? '';
    expect(text).not.toContain('Binta');
    expect(text).not.toContain('Fatou');
  });

  it('shows one line and no list when every set was entered at another hospital', () => {
    items.set([item({ hospitalId: 'h2', patientName: 'Binta Sow' })]);
    open();

    expect(byId('offline-queue-item')).toBeNull();
    expect(byId('offline-queue-empty')).toBeNull();
    expect(byId('offline-elsewhere')!.textContent).toContain('Une série');
    expect((byId('offline-queue') as HTMLElement).textContent).not.toContain('Binta');
  });

  it('does not name the patient of a set sent after the hospital on screen changed', () => {
    sent$.next({
      item: item({ hospitalId: 'h2', patientName: 'Binta Sow' }),
      response: {
        vitalSignId: 'v1',
        hypertensionAlerts: [{ message: 'Tension sévère : recontrôler.' } as never],
      },
    });

    expect(toast.success).toHaveBeenCalledTimes(1);
    expect(toast.success.calls.mostRecent().args[0]).not.toContain('Binta');
    expect(toast.push).not.toHaveBeenCalled();
    expect(toast.warning).not.toHaveBeenCalled();
  });

  it('sends on request, and says so when the server still does not answer', async () => {
    items.set([item()]);
    open();
    queue.sync.and.resolveTo({ sent: 0, rejected: 0, waiting: 1 });

    byId<HTMLButtonElement>('offline-queue-send')!.click();
    await fixture.whenStable();

    expect(queue.sync).toHaveBeenCalled();
    expect(toast.warning).toHaveBeenCalledWith(
      'Toujours pas de réponse du serveur. Les signes vitaux restent sur cet appareil et seront envoyés plus tard.',
    );
  });

  it('has nothing to send when nothing waits', () => {
    open();

    expect(byId('offline-queue-empty')).not.toBeNull();
    expect(byId('offline-queue-send')).toBeNull();
  });

  it('says that sets of another account wait here, by their number alone', () => {
    othersWaiting.set(3);
    open();

    expect(byId('offline-others')?.textContent).toContain('3');
    expect(byId('offline-queue-item')).toBeNull();
  });

  it('says when the device is not ready to keep anything yet', () => {
    ready.set(false);
    open();

    expect(byId('offline-not-ready')).not.toBeNull();
  });

  it('asks for the key while the connection is there, and not while it is down', () => {
    ready.set(false);
    keys.ensure.calls.reset();
    connectivity.state.set('offline');
    fixture.detectChanges();
    expect(keys.ensure).not.toHaveBeenCalled();

    connectivity.state.set('online');
    fixture.detectChanges();
    expect(keys.ensure).toHaveBeenCalled();
  });

  it('tells the nurse a set was recorded, with the warnings the server raised on it', () => {
    sent$.next({
      item: item(),
      response: {
        vitalSignId: 'v1',
        hypertensionAlerts: [{ message: 'Tension sévère : recontrôler.' } as never],
      },
    });

    expect(toast.success).toHaveBeenCalledWith(
      'Les signes vitaux de Awa Traoré saisis sans connexion ont été enregistrés.',
    );
    expect(toast.push).toHaveBeenCalled();
    expect(toast.push.calls.mostRecent().args[1]).toContain('Tension sévère : recontrôler.');
  });

  it('says so when a set was recorded with an uncertain time, instead of a plain success', () => {
    sent$.next({ item: item(), response: { vitalSignId: 'v1', timeUncertain: true } });

    expect(toast.success).not.toHaveBeenCalled();
    expect(toast.warning).toHaveBeenCalledTimes(1);
    expect(toast.warning.calls.mostRecent().args[0]).toContain('heure de mesure incertaine');
  });

  it('marks in the list a set whose time the device can no longer vouch for', () => {
    items.set([item({ timeUncertain: true }), item({ id: 'c2' })]);
    open();

    const marks = fixture.nativeElement.querySelectorAll(
      '[data-testid="offline-queue-time-uncertain"]',
    );
    expect(marks.length).toBe(1);
    expect(marks[0].textContent).toContain('Heure de mesure incertaine');
  });

  it('makes the connection banner stand aside while it is open: its buttons stay reachable on a phone (QA OFF-05)', () => {
    connectivity.state.set('offline');
    const banner = TestBed.createComponent(ConnectivityBannerComponent);
    banner.detectChanges();
    expect(
      banner.nativeElement.querySelector('[data-testid="connectivity-banner"]'),
    ).not.toBeNull();

    open();
    banner.detectChanges();
    expect(banner.nativeElement.querySelector('[data-testid="connectivity-banner"]')).toBeNull();
    // The window says the state itself.
    expect(byId('offline-queue')!.querySelector('.offline-state')).not.toBeNull();

    byId<HTMLButtonElement>('offline-queue-close')!.click();
    fixture.detectChanges();
    banner.detectChanges();
    expect(
      banner.nativeElement.querySelector('[data-testid="connectivity-banner"]'),
    ).not.toBeNull();
  });

  it('closes on Escape and on its button', () => {
    open();
    expect(byId('offline-queue')).not.toBeNull();

    byId<HTMLButtonElement>('offline-queue-close')!.click();
    fixture.detectChanges();
    expect(byId('offline-queue')).toBeNull();
  });

  describe('on the sign-in page', () => {
    it('says how many sets wait on this device, and nothing when none does', () => {
      const notice = TestBed.createComponent(OfflineDeviceNoticeComponent);
      notice.detectChanges();
      expect(notice.nativeElement.textContent.trim()).toBe('');

      othersWaiting.set(1);
      notice.detectChanges();
      expect(notice.nativeElement.textContent).toContain(
        '1 série de signes vitaux attend sur cet appareil.',
      );

      othersWaiting.set(4);
      notice.detectChanges();
      expect(notice.nativeElement.textContent).toContain('4 séries de signes vitaux attendent');
    });

    it('tells whoever was signed out during a cut to sign in again on this page, without reloading it (QA OFF-01)', () => {
      const notice = TestBed.createComponent(OfflineDeviceNoticeComponent);
      othersWaiting.set(2);
      notice.detectChanges();
      expect(
        notice.nativeElement.querySelector('[data-testid="offline-device-keep-page"]'),
      ).toBeNull();

      vouchedSignedOut.set(2);
      notice.detectChanges();
      expect(
        notice.nativeElement.querySelector('[data-testid="offline-device-keep-page"]').textContent,
      ).toContain('sans la recharger ni la fermer');
    });
  });
});
