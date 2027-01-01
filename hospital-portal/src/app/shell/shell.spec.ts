import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { ConnectivityService } from '../core/connectivity.service';
import { OfflineVitalsQueueService } from '../offline/offline-vitals-queue.service';
import { EmpiStatusService } from '../reception/empi-status.service';
import { UrgentRegisterAccessService } from '../urgent-alerts/urgent-register-access.service';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter, Route, Router } from '@angular/router';
import { of, Subject } from 'rxjs';

import { MOBILE_SIDEBAR_QUERY, ShellComponent } from './shell';
import { AuthService } from '../auth/auth.service';
import { PermissionService } from '../core/permission.service';
import { HOSPITAL_SWITCH_PAGE } from '../core/hospital-switch.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { NotificationService } from '../services/notification.service';
import { expectKeyboardModal } from '../testing/modal-dialog-keyboard';
import { ImpersonationService } from '../services/impersonation.service';
import { IdleService } from '../core/idle.service';
import { EmergencyBroadcastService } from '../services/emergency-broadcast.service';
import { DowntimeService } from '../services/downtime.service';
import { NavOrderService } from './nav-order.service';
import { navGroupForRoute, providerNavEntries } from './nav-groups';
import { SHELL_GUARD_ROLES } from './shell-startup-endpoints';
import { ProviderContextService } from '../core/provider-context.service';
import { FacilityTypeGuard } from '../auth/facility-type.guard';
import { settingsFixture } from '../testing/provider-fixtures';
import { ProviderSettings } from '../services/provider.model';
import { WritableSignal } from '@angular/core';
import { routes } from '../app.routes';
import { roleSatisfies } from '../core/role-equivalence';
import { HospitalScopeGateService } from '../core/hospital-scope-gate.service';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

interface NavItem {
  route: string;
  label: string;
  translationKey?: string;
}

/**
 * MVP-5: super-admin surface consolidation. The shell side-nav must drop
 * the Dashboard and Administration entries when the active role is
 * ROLE_SUPER_ADMIN — the Control Tower at /super-admin is the landing
 * page. Other roles still see Dashboard, and ADMIN / HOSPITAL_ADMIN
 * still see Administration.
 */
describe('ShellComponent — MVP-5 nav role filter', () => {
  function createComponent(opts: {
    activeRole: string | null;
    roles: string[];
    wildcardPermission: boolean;
    /** When set, hasPermission answers from this list instead of the wildcard. */
    permissions?: string[];
    /** QA D987: whether the EMPI matcher is on (default on). */
    empiEnabled?: boolean | null;
    /** Review round 16: the status read failed. */
    empiFailed?: boolean;
    /** QA D6007 (r94): the server's answer on the urgent-alert register (default closed). */
    urgentRegister?: boolean;
  }): { items: NavItem[]; component: ShellComponent } {
    const authStub = jasmine.createSpyObj<AuthService>('AuthService', [
      'getUserProfile',
      'hasAnyRole',
      'getSubject',
      'logout',
    ]);
    authStub.getUserProfile.and.returnValue(null);
    authStub.hasAnyRole.and.callFake((rs: string[]) => rs.some((r) => opts.roles.includes(r)));
    authStub.getSubject.and.returnValue(null);
    Object.defineProperty(authStub, 'currentProfile', { value: () => null });

    // Wildcard owners (super admin / admin) get every permission; other
    // roles get none — keeps the test focused on the nav role-filter logic.
    // Tests that need a realistic per-role set pass `permissions` instead.
    const permStub: Partial<PermissionService> = {
      hasPermission: (p: string) =>
        opts.permissions ? opts.permissions.includes(p) : opts.wildcardPermission,
      hasAnyPermission: (...ps: string[]) =>
        opts.permissions ? ps.some((p) => opts.permissions!.includes(p)) : opts.wildcardPermission,
    };

    const notifStub = jasmine.createSpyObj<NotificationService>('NotificationService', [
      'connectWebSocket',
      'disconnectWebSocket',
      'getNotifications',
      'getNotificationStream',
      'getReadStream',
      'getAllReadStream',
      'markAsReadAndNotify',
      'markAllReadAndNotify',
    ]);
    notifStub.getNotifications.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, size: 10, number: 0 }),
    );
    notifStub.getNotificationStream.and.returnValue(of() as never);
    notifStub.getReadStream.and.returnValue(of() as never);
    notifStub.getAllReadStream.and.returnValue(of() as never);

    const impersonationStub = jasmine.createSpyObj<ImpersonationService>('ImpersonationService', [
      'refreshActive',
    ]);
    impersonationStub.refreshActive.and.returnValue(of(null) as never);

    const idleStub = jasmine.createSpyObj<IdleService>('IdleService', ['start', 'stop', 'release']);

    TestBed.configureTestingModule({
      imports: [ShellComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: permStub },
        { provide: NotificationService, useValue: notifStub },
        { provide: ImpersonationService, useValue: impersonationStub },
        { provide: IdleService, useValue: idleStub },
        {
          provide: EmpiStatusService,
          useValue: {
            enabled: signal<boolean | null>(
              opts.empiEnabled === undefined ? true : opts.empiEnabled,
            ),
            failed: signal(opts.empiFailed ?? false),
            load: () => of(true),
          },
        },
        {
          provide: UrgentRegisterAccessService,
          useValue: { canRead: signal(opts.urgentRegister ?? false), load: () => undefined },
        },
      ],
    });

    const roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(opts.roles);
    roleContext.activeRole = opts.activeRole;

    const fixture = TestBed.createComponent(ShellComponent);
    // Read the private baseNavItems computed without running ngOnInit (which
    // pulls in notification websockets and idle timers).
    const items = (
      fixture.componentInstance as unknown as { baseNavItems: () => NavItem[] }
    ).baseNavItems();
    // The component comes back too so the grouping and search tests below can
    // drive the real computeds without rendering the whole shell.
    return { items, component: fixture.componentInstance };
  }

  afterEach(() => TestBed.resetTestingModule());

  it('allows laboratory scientists to open the scoped inventory and instrument views', () => {
    const shell = routes.find((route) =>
      route.children?.some((child) => child.path === 'lab-inventory'),
    );
    expect(shell).toBeDefined();
    for (const path of ['lab-inventory', 'lab-instruments']) {
      const route = shell!.children!.find((child) => child.path === path);
      expect(route?.data?.['requiresHospitalScope']).toBeTrue();
      expect(route?.data?.['roles']).toContain('ROLE_LAB_SCIENTIST');
    }
  });

  it('lists Instruments and Inventaire in the nav of a laboratory scientist (r81 D4171)', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_LAB_SCIENTIST',
      roles: ['ROLE_LAB_SCIENTIST'],
      wildcardPermission: false,
    });
    const routes = items.map((item) => item.route);
    expect(routes).toContain('/lab-instruments');
    expect(routes).toContain('/lab-inventory');
  });

  it('names every facility-only network workspace, including routes absent from navigation', () => {
    const { items, component } = createComponent({
      activeRole: 'ROLE_SUPER_ADMIN',
      roles: ['ROLE_SUPER_ADMIN'],
      wildcardPermission: true,
    });
    component.navItems.set(items as never);
    const gate = TestBed.inject(HospitalScopeGateService);
    const title = () =>
      (component as unknown as { networkModuleTitleKey: () => string }).networkModuleTitleKey();
    function visit(entries: Route[], prefix = ''): void {
      for (const route of entries) {
        const path = `${prefix}/${route.path ?? ''}`.replace(/\/+/g, '/');
        if (route.data?.['requiresHospitalScope'] && !route.data?.['supportsGlobalHospitalView']) {
          gate.routePath.set(path);
          gate.moduleTitleKey.set(route.data?.['hospitalNetworkTitleKey'] ?? null);
          expect(title()).withContext(path).not.toBe('HOSPITAL_NETWORK.TITLE');
        }
        if (route.children) visit(route.children, path);
      }
    }
    visit(routes);
  });

  describe('offline phase 1: signing out while vital signs wait on this device', () => {
    function signedIn() {
      const { component } = createComponent({
        activeRole: 'ROLE_NURSE',
        roles: ['ROLE_NURSE'],
        wildcardPermission: false,
      });
      const router = TestBed.inject(Router);
      spyOn(router, 'navigateByUrl').and.resolveTo(true);
      Object.assign(TestBed.inject(PermissionService), { clear: jasmine.createSpy('clear') });
      const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
      const queue = TestBed.inject(OfflineVitalsQueueService);
      const connectivity = TestBed.inject(ConnectivityService);
      const confirm = TestBed.inject(ConfirmService);
      const sync = spyOn(queue, 'sync').and.resolveTo({ sent: 0, rejected: 0, waiting: 0 });
      const wipe = spyOn(queue, 'wipeOwn').and.resolveTo();
      // The device holds what the screen shows, unless a test says a set reached it since.
      const refresh = spyOn(queue, 'refresh').and.resolveTo();
      const ask = spyOn(confirm, 'ask');
      const waiting = (count: number): void =>
        queue.items.set(
          Array.from({ length: count }, (_, i) => ({
            id: `c${i}`,
            capturedAt: i,
            status: 'pending' as const,
            attempts: 0,
            patientId: 'p',
            patientName: 'Awa',
            hospitalId: 'h1',
            request: {},
          })),
        );
      return { component, auth, queue, connectivity, sync, wipe, ask, waiting, refresh };
    }
    const settled = async (): Promise<void> => {
      for (let i = 0; i < 20; i++) await Promise.resolve();
    };

    afterEach(() => {
      TestBed.inject(OfflineVitalsQueueService).items.set([]);
      TestBed.inject(ConnectivityService).state.set('online');
    });

    it('signs out at once, with no question, when nothing waits', () => {
      const { component, auth, ask, wipe } = signedIn();

      component.logout();

      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(ask).not.toHaveBeenCalled();
      expect(wipe).not.toHaveBeenCalled();
    });

    it('asks before deleting what was not sent, and stays signed in on « Rester connecté »', async () => {
      const { component, auth, connectivity, ask, wipe, sync, waiting } = signedIn();
      connectivity.state.set('offline');
      waiting(2);
      ask.and.resolveTo(false);

      component.logout();
      await settled();

      // No connection: nothing could be sent first.
      expect(sync).not.toHaveBeenCalled();
      expect(ask).toHaveBeenCalledOnceWith(
        jasmine.objectContaining({
          titleKey: 'OFFLINE.SIGN_OUT.TITLE',
          messageKey: 'OFFLINE.SIGN_OUT.MESSAGE_OTHER',
          params: { count: 2 },
          dismissKey: 'OFFLINE.SIGN_OUT.STAY',
        }),
      );
      expect(wipe).not.toHaveBeenCalled();
      expect(auth.logout).not.toHaveBeenCalled();
    });

    it('deletes the reader’s own sets from the device, then signs out, once confirmed', async () => {
      const { component, auth, connectivity, ask, wipe, waiting } = signedIn();
      connectivity.state.set('offline');
      waiting(1);
      ask.and.resolveTo(true);
      const order: string[] = [];
      wipe.and.callFake(async () => void order.push('wipe'));
      auth.logout.and.callFake(() => void order.push('logout'));

      component.logout();
      await settled();

      expect(ask.calls.mostRecent().args[0].messageKey).toBe('OFFLINE.SIGN_OUT.MESSAGE_ONE');
      // The wipe needs the session's key: it comes first.
      expect(order).toEqual(['wipe', 'logout']);
      // Only what the question counted.
      expect(wipe).toHaveBeenCalledOnceWith(['c0']);
    });

    it('asks again when a set reached the device after the question, and deletes only what was shown', async () => {
      const { component, auth, connectivity, ask, wipe, waiting, refresh } = signedIn();
      connectivity.state.set('offline');
      waiting(1);
      // A save that was still being stored lands while the question is open.
      let reads = 0;
      refresh.and.callFake(async () => {
        if (++reads === 1) waiting(2);
      });
      ask.and.returnValues(Promise.resolve(true), Promise.resolve(false));

      component.logout();
      await settled();

      expect(ask).toHaveBeenCalledTimes(2);
      expect(ask.calls.argsFor(0)[0].params).toEqual({ count: 1 });
      expect(ask.calls.argsFor(1)[0].params).toEqual({ count: 2 });
      // « Rester connecté » on the second question: nothing is deleted, the session stays.
      expect(wipe).not.toHaveBeenCalled();
      expect(auth.logout).not.toHaveBeenCalled();

      ask.and.resolveTo(true);
      component.logout();
      await settled();
      expect(wipe).toHaveBeenCalledOnceWith(['c0', 'c1']);
      expect(auth.logout).toHaveBeenCalledTimes(1);
    });

    it('keeps no new set while a confirmed sign-out deletes, and waits for one being stored', async () => {
      const { component, auth, queue, connectivity, ask, wipe, waiting } = signedIn();
      connectivity.state.set('offline');
      waiting(1);
      ask.and.resolveTo(true);
      const order: string[] = [];
      let stored!: () => void;
      spyOn(queue, 'settled').and.callFake(
        () => new Promise<void>((resolve) => (stored = () => (order.push('stored'), resolve()))),
      );
      const hold = spyOn(queue, 'holdCaptures').and.callThrough();
      wipe.and.callFake(async () => void order.push('wipe'));
      auth.logout.and.callFake(() => void order.push('logout'));

      component.logout();
      await settled();

      expect(hold).toHaveBeenCalledTimes(1);
      expect(order).toEqual([]);
      stored();
      await settled();
      expect(order).toEqual(['stored', 'wipe', 'logout']);
    });

    it('signs out even when the device refuses to delete what waited, and says so', async () => {
      const { component, auth, connectivity, ask, wipe, waiting } = signedIn();
      connectivity.state.set('offline');
      waiting(1);
      ask.and.resolveTo(true);
      wipe.and.rejectWith(new Error('storage refused'));
      const toast = TestBed.inject(ToastService);
      const said = spyOn(toast, 'error');

      component.logout();
      await settled();

      // A shared computer: a confirmed sign-out always ends the session.
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(said).toHaveBeenCalledOnceWith('OFFLINE.SIGN_OUT.CLEANUP_FAILED');
    });

    it('signs out even when the last attempt to send fails outright', async () => {
      const { component, auth, ask, sync, wipe, waiting } = signedIn();
      waiting(1);
      sync.and.rejectWith(new Error('lock refused'));
      ask.and.resolveTo(true);

      component.logout();
      await settled();

      expect(wipe).toHaveBeenCalledTimes(1);
      expect(auth.logout).toHaveBeenCalledTimes(1);
    });

    it('sends what waits first when the connection is there, and then asks nothing', async () => {
      const { component, auth, queue, ask, sync, wipe, waiting } = signedIn();
      waiting(1);
      sync.and.callFake(async () => {
        queue.items.set([]);
        return { sent: 1, rejected: 0, waiting: 0 };
      });

      component.logout();
      await settled();

      expect(sync).toHaveBeenCalledTimes(1);
      expect(ask).not.toHaveBeenCalled();
      expect(wipe).toHaveBeenCalled();
      expect(auth.logout).toHaveBeenCalledTimes(1);
    });

    it('signs out from the lock screen without a question and keeps the sets for their author', async () => {
      const { component, auth, ask, sync, wipe, waiting } = signedIn();
      waiting(2);

      component.onLockScreenSignOut();
      await settled();

      expect(ask).not.toHaveBeenCalled();
      expect(sync).not.toHaveBeenCalled();
      expect(wipe).not.toHaveBeenCalled();
      expect(auth.logout).toHaveBeenCalledTimes(1);
    });

    it('leaves the sets alone when somebody else ends the session from the lock screen', () => {
      const { component, auth, ask, wipe, waiting } = signedIn();
      waiting(1);

      component.onSwitchUser();

      // Another person at a shared workstation never deletes the first one's readings.
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(ask).not.toHaveBeenCalled();
      expect(wipe).not.toHaveBeenCalled();
    });
  });

  it('D2001: the lock-screen lockout signs out and opens the sign-in page with the reason', () => {
    const { component } = createComponent({
      activeRole: 'ROLE_NURSE',
      roles: ['ROLE_NURSE'],
      wildcardPermission: false,
    });
    const router = TestBed.inject(Router);
    const navigate = spyOn(router, 'navigate').and.resolveTo(true);
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    const idle = TestBed.inject(IdleService) as jasmine.SpyObj<IdleService>;
    const clearPermissions = jasmine.createSpy('clear');
    Object.assign(TestBed.inject(PermissionService), { clear: clearPermissions });

    component.onLockScreenLockedOut();

    expect(clearPermissions).toHaveBeenCalled();

    expect(idle.stop).toHaveBeenCalled();
    expect(auth.logout).toHaveBeenCalled();
    expect(navigate).toHaveBeenCalledWith(['/login'], { queryParams: { reason: 'locked' } });
  });

  describe('review of #1742: ending a support session at the lock', () => {
    let component: ShellComponent;
    let auth: jasmine.SpyObj<AuthService>;
    let stopAnswer: Subject<unknown>;
    let forceStop: jasmine.Spy;
    let session: number | null;
    const lock = () =>
      (component as unknown as { endSupportSessionAtLock: () => void }).endSupportSessionAtLock();

    beforeEach(() => {
      ({ component } = createComponent({
        activeRole: 'ROLE_SUPER_ADMIN',
        roles: ['ROLE_SUPER_ADMIN'],
        wildcardPermission: true,
      }));
      spyOn(TestBed.inject(Router), 'navigateByUrl').and.resolveTo(true);
      auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
      Object.assign(TestBed.inject(PermissionService), { clear: jasmine.createSpy('clear') });
      stopAnswer = new Subject<unknown>();
      forceStop = jasmine.createSpy('forceStop');
      session = 1;
      Object.assign(TestBed.inject(ImpersonationService), {
        stop: () => stopAnswer.asObservable(),
        forceStop,
        currentSupportSession: () => session,
      });
    });

    it('an expiry during the pending stop, then success: the locked session is signed out once', () => {
      lock();
      session = null; // the countdown expired and restored the super-admin
      stopAnswer.next({ impersonating: false });
      stopAnswer.complete();
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(forceStop).not.toHaveBeenCalled();
    });

    it('an expiry during the pending stop, then an error: the forced stop names the old session, and the sign-out runs once', () => {
      lock();
      session = null;
      stopAnswer.error(new Error('offline'));
      expect(forceStop).toHaveBeenCalledOnceWith(1);
      expect(auth.logout).toHaveBeenCalledTimes(1);
    });

    it('a stop that ends with no answer (a sign-out ended it) tears nothing down again', () => {
      lock();
      stopAnswer.complete();
      expect(auth.logout).not.toHaveBeenCalled();
      expect(forceStop).not.toHaveBeenCalled();
    });

    it('a sign-out raised inside the tear-down does not run the tear-down twice', () => {
      auth.logout.and.callFake(() => stopAnswer.complete());
      lock();
      stopAnswer.next({ impersonating: false });
      expect(auth.logout).toHaveBeenCalledTimes(1);
    });

    it('the same session is ended once; a newer session is still ended at its own lock', () => {
      lock();
      lock();
      let calls = 0;
      const second = new Subject<unknown>();
      Object.assign(TestBed.inject(ImpersonationService), {
        stop: () => {
          calls++;
          return second.asObservable();
        },
      });
      lock();
      expect(calls).toBe(0);
      session = 2;
      lock();
      expect(calls).toBe(1);
    });
  });

  describe('sidebar width controls', () => {
    let previousWidth: string | null;
    const make = () =>
      createComponent({
        activeRole: 'ROLE_PATIENT',
        roles: ['ROLE_PATIENT'],
        wildcardPermission: false,
      }).component;

    beforeEach(() => {
      previousWidth = localStorage.getItem('hms.sidebar.width');
      localStorage.removeItem('hms.sidebar.width');
      spyOn(globalThis, 'matchMedia').and.returnValue({ matches: false } as MediaQueryList);
    });
    afterEach(() => {
      if (previousWidth === null) localStorage.removeItem('hms.sidebar.width');
      else localStorage.setItem('hms.sidebar.width', previousWidth);
    });

    it('restores valid width preferences and rejects invalid browser storage', () => {
      localStorage.setItem('hms.sidebar.width', '360');
      expect(make().sidebarWidth()).toBe(360);
      TestBed.resetTestingModule();
      localStorage.setItem('hms.sidebar.width', 'NaN');
      expect(make().sidebarWidth()).toBe(260);
    });

    it('resizes by keyboard within bounds and keeps the width after collapse and expansion', () => {
      const component = make();
      const key = (name: string) =>
        component.resizeSidebarWithKey(
          new KeyboardEvent('keydown', { key: name, cancelable: true }),
        );
      key('ArrowRight');
      expect(component.sidebarWidth()).toBe(276);
      key('End');
      key('ArrowRight');
      expect(component.sidebarWidth()).toBe(420);
      component.toggleSidebar();
      component.toggleSidebar();
      expect(component.sidebarCollapsed()).toBeFalse();
      expect(component.sidebarWidth()).toBe(420);
      key('Home');
      key('ArrowLeft');
      expect(component.sidebarWidth()).toBe(240);
      expect(localStorage.getItem('hms.sidebar.width')).toBe('240');
      component.resetSidebarWidth();
      expect(component.sidebarWidth()).toBe(260);
    });

    it('captures a drag, clamps its width, ignores other pointers, and restores cancelled drags', () => {
      const component = make();
      const target = {
        setPointerCapture: jasmine.createSpy(),
        hasPointerCapture: () => true,
        releasePointerCapture: jasmine.createSpy(),
      };
      const event = (x: number, pointerId = 7) =>
        ({
          button: 0,
          pointerId,
          clientX: x,
          preventDefault: () => undefined,
          currentTarget: target,
        }) as unknown as PointerEvent;
      component.startSidebarResize(event(260));
      component.moveSidebarResize(event(350, 8));
      expect(component.sidebarWidth()).toBe(260);
      component.moveSidebarResize(event(900));
      expect(component.sidebarWidth()).toBe(420);
      component.endSidebarResize(event(900), true);
      expect(component.sidebarWidth()).toBe(260);
      expect(component.sidebarResizing()).toBeFalse();
      component.startSidebarResize(event(260));
      component.moveSidebarResize(event(350));
      component.endSidebarResize(event(350));
      expect(component.sidebarWidth()).toBe(350);
      expect(localStorage.getItem('hms.sidebar.width')).toBe('350');
      component.toggleSidebar();
      component.startSidebarResize(event(350));
      expect(component.sidebarResizing()).toBeFalse();
    });
  });

  it('QA r118 (Y-1): a doctor at two hospitals owes a choice, then is offered the other one in the profile menu', () => {
    const a = { id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', name: 'Hospital A' };
    const b = { id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', name: 'Hospital B' };
    sessionStorage.removeItem('hms.chosenHospital');
    const { component } = createComponent({
      activeRole: 'ROLE_DOCTOR',
      roles: ['ROLE_DOCTOR'],
      wildcardPermission: false,
    });
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.forgetChosenHospital();
    roleContext.setWorkHospitals([a, b]);
    roleContext.activeHospitalId = a.id;
    const shell = component as unknown as {
      hospitalChoicePending: () => boolean;
      otherHospitals: () => { id: string; name: string }[];
      activeHospitalName: () => string | null;
      chooseHospital: (id: string) => void;
    };

    expect(shell.hospitalChoicePending()).toBeTrue();

    shell.chooseHospital(a.id);

    expect(shell.hospitalChoicePending()).toBeFalse();
    expect(shell.activeHospitalName()).toBe('Hospital A');
    expect(shell.otherHospitals()).toEqual([b]);
    sessionStorage.removeItem('hms.chosenHospital');
  });

  it('starts with the drawer closed on a phone, so it does not cover the topbar (D116)', () => {
    spyOn(globalThis, 'matchMedia').and.callFake(
      (q: string) => ({ matches: q === '(max-width: 768px)' }) as MediaQueryList,
    );
    const { component } = createComponent({
      activeRole: 'ROLE_PATIENT',
      roles: ['ROLE_PATIENT'],
      wildcardPermission: false,
    });
    expect(component.sidebarCollapsed()).toBeTrue();
    component.toggleSidebar();
    expect(component.sidebarCollapsed()).toBeFalse();
    component.closeSidebar();
    expect(component.sidebarCollapsed()).toBeTrue();
  });

  it('keeps the sidebar open on a desktop', () => {
    spyOn(globalThis, 'matchMedia').and.callFake(() => ({ matches: false }) as MediaQueryList);
    const { component } = createComponent({
      activeRole: 'ROLE_PATIENT',
      roles: ['ROLE_PATIENT'],
      wildcardPermission: false,
    });
    expect(component.sidebarCollapsed()).toBeFalse();
  });

  it('closes an expanded sidebar when entering phone mode but still allows opening it', () => {
    spyOn(globalThis, 'matchMedia').and.callFake(() => ({ matches: false }) as MediaQueryList);
    const { component } = createComponent({
      activeRole: 'ROLE_PATIENT',
      roles: ['ROLE_PATIENT'],
      wildcardPermission: false,
    });
    expect(component.sidebarCollapsed()).toBeFalse();
    const onChange = (
      component as unknown as {
        onPhoneQueryChange: (event: MediaQueryListEvent) => void;
      }
    ).onPhoneQueryChange;
    onChange({ matches: true } as MediaQueryListEvent);
    expect(component.sidebarCollapsed()).toBeTrue();
    expect(component.phoneDrawerOpen()).toBeFalse();
    component.toggleSidebar();
    expect(component.phoneDrawerOpen()).toBeTrue();
    component.closeSidebar();
    expect(component.phoneDrawerOpen()).toBeFalse();
  });

  it('gives every patient nav entry a distinct label in EN, FR and ES (D257)', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_PATIENT',
      roles: ['ROLE_PATIENT'],
      wildcardPermission: false,
    });
    const locales: Record<string, { NAV: Record<string, unknown> }> = { en, fr, es };
    for (const [lang, bundle] of Object.entries(locales)) {
      const labels = items.map((i) => {
        const key = (i.translationKey ?? '').replace(/^NAV\./, '');
        const raw = bundle.NAV[key];
        const label = typeof raw === 'string' ? raw : undefined;
        expect(label).withContext(`${lang} ${i.translationKey}`).toBeTruthy();
        return (label ?? '').trim().toLocaleLowerCase(lang);
      });
      const dupes = labels.filter((l, idx) => labels.indexOf(l) !== idx);
      expect(dupes).withContext(lang).toEqual([]);
    }
  });

  it('omits Dashboard and Administration when activeRole is ROLE_SUPER_ADMIN', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_SUPER_ADMIN',
      roles: ['ROLE_SUPER_ADMIN'],
      wildcardPermission: true,
    });

    const routes = items.map((i) => i.route);
    expect(routes).not.toContain('/dashboard');
    expect(routes).not.toContain('/admin');
    // Super-admin Control Tower should still be in the nav.
    expect(routes).toContain('/super-admin');
  });

  it('QA r65 D2760: ROLE_ADMIN has one landing entry, the dashboard, and no Administration', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_ADMIN',
      roles: ['ROLE_ADMIN'],
      wildcardPermission: true,
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/dashboard');
    // « Administration » repeated « Tableau de bord »: it is merged into it.
    expect(routes).not.toContain('/admin');
    expect(routes).not.toContain('/super-admin');
  });

  it('QA r65 D2760: no role at all has an Administration entry, and /admin redirects to the dashboard', () => {
    for (const role of SHELL_GUARD_ROLES) {
      const { items } = createComponent({
        activeRole: role,
        roles: [role],
        wildcardPermission: true,
      });
      expect(items.map((i) => i.route))
        .withContext(role)
        .not.toContain('/admin');
      TestBed.resetTestingModule();
    }
    const shell = routes.find((route) => route.children?.some((child) => child.path === 'admin'));
    const admin = shell?.children?.find((child) => child.path === 'admin');
    expect(admin?.redirectTo).toBe('dashboard');
    expect(admin?.loadComponent).toBeUndefined();
  });

  it('keeps Dashboard for non-wildcard roles (e.g. ROLE_DOCTOR)', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_DOCTOR',
      roles: ['ROLE_DOCTOR'],
      wildcardPermission: false,
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/dashboard');
    expect(routes).not.toContain('/admin');
    expect(routes).not.toContain('/super-admin');
  });

  // PR #225 review (Copilot): a multi-role super admin who picked a non-super
  // active role at login must NOT see admin-tier sidebar entries — clicking
  // them would trigger a 403 from RoleGuard's active-role check. Before the
  // fix, the gate used `permissions.hasPermission('*')` which reads JWT roles
  // (always true while ROLE_SUPER_ADMIN is in the token) and bypassed the
  // active-role choice.
  it('hides admin-tier entries for multi-role SUPER_ADMIN+DOCTOR who picked DOCTOR active', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_DOCTOR',
      roles: ['ROLE_SUPER_ADMIN', 'ROLE_DOCTOR'],
      wildcardPermission: true,
    });

    const routes = items.map((i) => i.route);
    expect(routes).not.toContain('/admin');
    expect(routes).not.toContain('/organizations');
    expect(routes).not.toContain('/users');
    expect(routes).not.toContain('/roles');
    expect(routes).not.toContain('/platform');
    expect(routes).not.toContain('/super-admin');
    expect(routes).toContain('/dashboard');
  });

  // The /refills queue and its backend were complete, but nothing in the
  // portal linked to them — a prescriber notified about a refill had no way
  // to reach the approval screen. These pin the sidebar entry in place.

  // QA D6007 (r94): among the doctors the register opens for the médecin-chef only, whom the
  // server names; the entry follows its answer. The administrator always has it.
  it('offers the urgent-alert register to a doctor only when the server says it opens', () => {
    const closed = createComponent({
      activeRole: 'ROLE_DOCTOR',
      roles: ['ROLE_DOCTOR'],
      wildcardPermission: false,
    });
    expect(closed.items.map((i) => i.route)).not.toContain('/urgent-alerts/incidents');
    TestBed.resetTestingModule();

    const lead = createComponent({
      activeRole: 'ROLE_DOCTOR',
      roles: ['ROLE_DOCTOR'],
      wildcardPermission: false,
      urgentRegister: true,
    });
    expect(lead.items.map((i) => i.route)).toContain('/urgent-alerts/incidents');
    TestBed.resetTestingModule();

    const admin = createComponent({
      activeRole: 'ROLE_HOSPITAL_ADMIN',
      roles: ['ROLE_HOSPITAL_ADMIN'],
      wildcardPermission: false,
    });
    expect(admin.items.map((i) => i.route)).toContain('/urgent-alerts/incidents');
  });

  it('shows the refill queue to a prescriber', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_DOCTOR',
      roles: ['ROLE_DOCTOR'],
      wildcardPermission: false,
    });

    expect(items.map((i) => i.route)).toContain('/refills');
  });

  it('shows the refill queue to a pharmacist', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_PHARMACIST',
      roles: ['ROLE_PHARMACIST'],
      wildcardPermission: false,
    });

    expect(items.map((i) => i.route)).toContain('/refills');
  });

  it('reaches the duplicate-patient panel from the sidebar', () => {
    // The EMPI panel and its whole backend shipped with no click anywhere
    // reaching them — an admin had to hand-type the URL. Same defect class as
    // the refill queue, which is why both are pinned here.
    const { items } = createComponent({
      activeRole: 'ROLE_RECEPTIONIST',
      roles: ['ROLE_RECEPTIONIST'],
      wildcardPermission: false,
    });

    expect(items.map((i) => i.route)).toContain('/reception/empi-candidates');
  });

  it('a hospital admin reaches Users to onboard staff, exactly once (D117)', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_HOSPITAL_ADMIN',
      roles: ['ROLE_HOSPITAL_ADMIN'],
      wildcardPermission: false,
    });

    expect(items.filter((i) => i.route === '/users').length).toBe(1);
  });

  it('QA D876: DHIS2 export and ADT intake are reachable from the menu, by their guards', () => {
    const superAdmin = createComponent({
      activeRole: 'ROLE_SUPER_ADMIN',
      roles: ['ROLE_SUPER_ADMIN'],
      wildcardPermission: true,
    }).items.map((i) => i.route);
    expect(superAdmin).toContain('/admin/integrations/dhis2');
    expect(superAdmin).toContain('/admin/adt-intake-configs');
    TestBed.resetTestingModule();

    const hospitalAdmin = createComponent({
      activeRole: 'ROLE_HOSPITAL_ADMIN',
      roles: ['ROLE_HOSPITAL_ADMIN'],
      wildcardPermission: false,
    }).items.map((i) => i.route);
    expect(hospitalAdmin).toContain('/admin/integrations/dhis2');
    // ADT intake is SUPER_ADMIN only, on the route and on the controller.
    expect(hospitalAdmin).not.toContain('/admin/adt-intake-configs');
  });

  it('QA D987: hides the duplicate-patient panel while the matcher is switched off', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_RECEPTIONIST',
      roles: ['ROLE_RECEPTIONIST'],
      wildcardPermission: false,
      empiEnabled: false,
    });

    expect(items.map((i) => i.route)).not.toContain('/reception/empi-candidates');
  });

  it('review round 16: a failed status read still offers the panel (the guard decides)', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_RECEPTIONIST',
      roles: ['ROLE_RECEPTIONIST'],
      wildcardPermission: false,
      empiEnabled: null,
      empiFailed: true,
    });

    expect(items.map((i) => i.route)).toContain('/reception/empi-candidates');
  });

  it('hides the duplicate-patient panel from roles outside its route guard', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_PHARMACIST',
      roles: ['ROLE_PHARMACIST'],
      wildcardPermission: false,
    });

    expect(items.map((i) => i.route)).not.toContain('/reception/empi-candidates');
  });

  // The accountant screenshot bug (2026-08-23): the sidebar offered Patients
  // and the click landed on the 403 page — the nav item was permission-gated
  // while the route guard is role-gated, and the two vocabularies disagreed
  // for ten roles. The item now carries the guard's role list too.
  // Billing-money plan PR 2: the claims reviewer holds 'View Billing' (PermissionService) and is on the
  // /billing/tarifs guard, so the price list is in their navigation, while /billing (not on its guard) is not.
  it('claims reviewer sees the price list but not the billing page', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_CLAIMS_REVIEWER',
      roles: ['ROLE_CLAIMS_REVIEWER'],
      wildcardPermission: false,
      permissions: [
        'View Dashboard',
        'View Pharmacy Claims',
        'Manage Pharmacy Claims',
        'View Billing',
        'View Billing Summary',
        'View Notifications',
      ],
    });
    const routes = items.map((i) => i.route);
    expect(routes).toContain('/billing/tarifs');
    expect(routes).not.toContain('/billing');
  });

  it('a doctor does not see the price list', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_DOCTOR',
      roles: ['ROLE_DOCTOR'],
      wildcardPermission: false,
      permissions: ['View Dashboard', 'View Billing'],
    });
    expect(items.map((i) => i.route)).not.toContain('/billing/tarifs');
  });

  it('accountant sees Billing but not Patients — nav mirrors the route guard', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_ACCOUNTANT',
      roles: ['ROLE_ACCOUNTANT'],
      wildcardPermission: false,
      permissions: [
        'View Dashboard',
        'View Billing',
        'View Billing Summary',
        'Record Payment',
        'View Billing Reports',
        'View Notifications',
      ],
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/billing');
    expect(routes).not.toContain('/patients');
    // Chat and Announcements are still reachable for this role — they moved
    // to the topbar, so they are no longer nav rows. Covered below.
    expect(routes).not.toContain('/chat');
    expect(routes).not.toContain('/announcements');
  });

  // QA D2927 (r66): a credit waited for an approver who had no menu entry for the page.
  it('QA D2927: the accountant reaches the deferrals page, the reconciliation and the claims from the menu', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_ACCOUNTANT',
      roles: ['ROLE_ACCOUNTANT'],
      wildcardPermission: false,
      permissions: ['View Dashboard', 'View Billing'],
    });
    const routes = items.map((i) => i.route);
    expect(routes).toContain('/pharmacy/billing-deferrals');
    expect(routes).toContain('/pharmacy/reconciliation');
    // QA D2925: the accountant records the payer's answer to a claim.
    expect(routes).toContain('/pharmacy/claims');
    // The stock pages of the pharmacy block stay closed to finance.
    expect(routes).not.toContain('/pharmacy/inventory');
  });

  it('QA D2927: the billing specialist reaches the deferrals page from the menu', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_BILLING_SPECIALIST',
      roles: ['ROLE_BILLING_SPECIALIST'],
      wildcardPermission: false,
      permissions: ['View Dashboard', 'View Billing'],
    });
    const routes = items.map((i) => i.route);
    expect(routes).toContain('/pharmacy/billing-deferrals');
    // The reconciliation's own guard does not admit billing.
    expect(routes).not.toContain('/pharmacy/reconciliation');
  });

  it('QA D2927: the front desk sees neither the deferrals page nor the reconciliation', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_RECEPTIONIST',
      roles: ['ROLE_RECEPTIONIST'],
      wildcardPermission: false,
      permissions: ['View Dashboard'],
    });
    const routes = items.map((i) => i.route);
    expect(routes).not.toContain('/pharmacy/billing-deferrals');
    expect(routes).not.toContain('/pharmacy/reconciliation');
  });

  it('keeps Patients for a role inside the /patients route guard', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_NURSE',
      roles: ['ROLE_NURSE'],
      wildcardPermission: false,
      permissions: ['View Patient Records'],
    });

    expect(items.map((i) => i.route)).toContain('/patients');
  });

  // 2026-08-23 role audit: the same dead-nav defect class existed for ten
  // more roles. These pin the guard-mirroring role lists added in response.

  it('midwife sees the clinical entries whose guards now admit her', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_MIDWIFE',
      roles: ['ROLE_MIDWIFE'],
      wildcardPermission: false,
      permissions: [
        'View Prescriptions',
        'View Imaging Studies',
        'Create Treatment Plans',
        'Create Referrals',
      ],
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/prescriptions');
    expect(routes).toContain('/imaging');
    expect(routes).toContain('/treatment-plans');
    expect(routes).toContain('/referrals');
  });

  it('radiologist no longer sees dead Appointments/Lab entries', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_RADIOLOGIST',
      roles: ['ROLE_RADIOLOGIST'],
      wildcardPermission: false,
      permissions: ['View Appointments', 'View Lab', 'View Imaging Studies', 'View Notifications'],
    });

    const routes = items.map((i) => i.route);
    expect(routes).not.toContain('/appointments');
    expect(routes).not.toContain('/lab');
    expect(routes).not.toContain('/lab-results');
    expect(routes).toContain('/imaging');
    // Chat remains open to every authenticated user (decision C3); it is
    // reached from the topbar now rather than the side-nav.
    expect(routes).not.toContain('/chat');
  });

  it('lab technician reaches the release worklist (B14)', () => {
    // The queue exists for the laboratory bench: a technician reads it (and
    // releases nothing — that gate is in the component, not the nav).
    const { items } = createComponent({
      activeRole: 'ROLE_LAB_TECHNICIAN',
      roles: ['ROLE_LAB_TECHNICIAN'],
      wildcardPermission: false,
      permissions: ['View Lab'],
    });

    expect(items.map((i) => i.route)).toContain('/lab-release-worklist');
  });

  it('super-admin reaches the release worklist, being expanded into the laboratory', () => {
    // RoleExpansion.SUPER_ADMIN_INHERITS grants ROLE_LAB_SCIENTIST, so the
    // worklist endpoint serves a super-admin although its @PreAuthorize does
    // not name the role — and SUPER_ADMIN is the one role that may always
    // release. A nav that hid the queue hid it from them alone.
    const { items } = createComponent({
      activeRole: 'ROLE_SUPER_ADMIN',
      roles: ['ROLE_SUPER_ADMIN'],
      wildcardPermission: true,
    });

    expect(items.map((i) => i.route)).toContain('/lab-release-worklist');
  });

  it('admin sees neither Lab Results nor the release worklist (B16)', () => {
    // ROLE_ADMIN is on no lab-result gate the backend runs — not the
    // SecurityConfig matcher, not the @PreAuthorize. The entry was a link to
    // a 403 page, and the route guard admitted it just as wrongly.
    const { items } = createComponent({
      activeRole: 'ROLE_ADMIN',
      roles: ['ROLE_ADMIN'],
      wildcardPermission: true,
    });

    const routes = items.map((i) => i.route);
    expect(routes).not.toContain('/lab-results');
    expect(routes).not.toContain('/lab-release-worklist');
  });

  it('admin does not see Prescriptions: no backend read admits ROLE_ADMIN', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_ADMIN',
      roles: ['ROLE_ADMIN'],
      wildcardPermission: true,
    });

    expect(items.map((i) => i.route)).not.toContain('/prescriptions');
  });

  it('pharmacy verifier reaches Dispensing, Stock Routing and Prescriptions', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_PHARMACY_VERIFIER',
      roles: ['ROLE_PHARMACY_VERIFIER'],
      wildcardPermission: false,
      permissions: ['View Prescriptions'],
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/pharmacy/dispensing');
    expect(routes).toContain('/pharmacy/stock-routing');
    // Gap G9, resolved: /prescriptions used to be withheld because GET
    // /prescriptions and GET /prescriptions/{id} did not admit the role, so
    // the entry opened on a "failed to load" toast. Both reads admit
    // ROLE_PHARMACY_VERIFIER now (PrescriptionControllerTest pins them) and
    // the route guard always did, so the page the pharmacist-verify and
    // request-clarification ceremonies live on is finally reachable from the
    // navigation. What this expectation now guards is the pairing: if the
    // backend ever drops the role from those reads, this must come out with it.
    expect(routes).toContain('/prescriptions');
  });

  it('pharmacy verifier gets exactly one Prescriptions entry when also a pharmacist', () => {
    // The verifier's own nav block pushes Dispensing and Stock Routing. Its
    // Prescriptions entry is deliberately NOT pushed there but added to the
    // clinical item's roles list, so holding both roles cannot produce two.
    const { items } = createComponent({
      activeRole: null,
      roles: ['ROLE_PHARMACIST', 'ROLE_PHARMACY_VERIFIER'],
      wildcardPermission: false,
      permissions: ['View Prescriptions'],
    });

    expect(items.filter((i) => i.route === '/prescriptions').length).toBe(1);
  });

  it('claims reviewer reaches Pharmacy Claims — its entire purpose', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_CLAIMS_REVIEWER',
      roles: ['ROLE_CLAIMS_REVIEWER'],
      wildcardPermission: false,
      permissions: ['View Billing'],
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/pharmacy/claims');
    expect(routes).not.toContain('/billing');
  });

  // Role audit decision C2: physicians/surgeons are doctor-equivalent —
  // every nav gate naming ROLE_DOCTOR admits them.
  it('physician sees the doctor nav entries via role equivalence', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_PHYSICIAN',
      roles: ['ROLE_PHYSICIAN'],
      wildcardPermission: false,
      permissions: ['View Appointments', 'Create Encounters', 'View Prescriptions'],
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/appointments');
    expect(routes).toContain('/encounters');
    expect(routes).toContain('/prescriptions');
  });

  // Role audit decision C1: ADMIN is back-office operations, not platform IT.
  it('the organisation admin sees Users and Assignments: no patient page, no audit trail, no platform-IT entry', () => {
    // Even with the permissions the role used to hold: the role lists decide too
    // (platform admin rules 2026-11-20, rule 1b).
    const { items } = createComponent({
      activeRole: 'ROLE_ADMIN',
      roles: ['ROLE_ADMIN'],
      wildcardPermission: false,
      permissions: [
        'View Dashboard',
        'View Patient Records',
        'View Audit Logs',
        'View Imaging Studies',
        'View Notifications',
      ],
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/users');
    expect(routes).toContain('/admin-assignments');
    expect(routes).not.toContain('/admin');
    expect(routes).not.toContain('/patients');
    expect(routes).not.toContain('/audit-logs');
    expect(routes).not.toContain('/imaging');
    expect(routes).not.toContain('/organizations');
    expect(routes).not.toContain('/roles');
    expect(routes).not.toContain('/platform');
    expect(routes).not.toContain('/analytics');
    expect(routes).not.toContain('/feature-flags');
    expect(routes).not.toContain('/bed-management');
  });

  // Role audit decision C6: lab leadership reads the audit trail.
  it('quality manager reaches Audit Logs', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_QUALITY_MANAGER',
      roles: ['ROLE_QUALITY_MANAGER'],
      wildcardPermission: false,
      permissions: ['View Audit Logs'],
    });

    expect(items.map((i) => i.route)).toContain('/audit-logs');
  });

  it('nurse reaches the eMAR from the sidebar', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_NURSE',
      roles: ['ROLE_NURSE'],
      wildcardPermission: false,
      permissions: [],
    });

    expect(items.map((i) => i.route)).toContain('/emar');
  });

  it('reaches the duplicate-patient panel as a NURSE with no reception role', () => {
    // The regression the receptionist test above could never catch: the entry
    // used to be pushed inside a receptionist/admin-only block, so its own
    // roles list was never consulted for a nurse or doctor — they were in the
    // route guard and locked out of the sidebar (found 2026-08-21).
    const { items } = createComponent({
      activeRole: 'ROLE_NURSE',
      roles: ['ROLE_NURSE'],
      wildcardPermission: false,
    });

    expect(items.map((i) => i.route)).toContain('/reception/empi-candidates');
  });

  it('reaches the duplicate-patient panel as a DOCTOR with no reception role', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_DOCTOR',
      roles: ['ROLE_DOCTOR'],
      wildcardPermission: false,
    });

    expect(items.map((i) => i.route)).toContain('/reception/empi-candidates');
  });

  it('hides the refill queue from roles that cannot decide a refill', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_RECEPTIONIST',
      roles: ['ROLE_RECEPTIONIST'],
      wildcardPermission: false,
    });

    expect(items.map((i) => i.route)).not.toContain('/refills');
  });

  it('shows patient parity nav entries on patient active role', () => {
    const { items } = createComponent({
      activeRole: 'ROLE_PATIENT',
      roles: ['ROLE_PATIENT'],
      wildcardPermission: false,
    });

    const routes = items.map((i) => i.route);
    expect(routes).toContain('/my-pharmacy-invoices');
    expect(routes).toContain('/my-care-team');
    expect(routes).toContain('/my-family-access');
    expect(routes).toContain('/my-documents');
    // Notifications is no longer a patient nav row — it moved to the topbar
    // bell, which serves patients the same rows /my-notifications did (both
    // endpoints call notificationService.getNotificationsForUser). Neither
    // spelling should appear in the side-nav.
    expect(routes).not.toContain('/my-notifications');
    expect(routes).not.toContain('/notifications');
  });

  // ── Grouping and module search ───────────────────────────────────────

  it('files every nav entry a role can reach under a real group', () => {
    // The enforcement. A route missing from NAV_GROUP_BY_ROUTE still renders
    // — under "More" — rather than vanishing, because a nav entry that
    // disappears for want of one line in a lookup table is the
    // built-but-unreachable failure this codebase keeps producing. That
    // fallback is a safety net, not a place for things to live, so anything
    // landing in it fails here.
    //
    // Super-admin with wildcard permissions plus the patient nav together
    // reach every entry the shell can build.
    // TestBed allows one configuration per instantiation, so each pass resets
    // before the next builds its own component.
    const staff = createComponent({
      activeRole: 'ROLE_SUPER_ADMIN',
      roles: ['ROLE_SUPER_ADMIN'],
      wildcardPermission: true,
    }).items;
    TestBed.resetTestingModule();
    const admin = createComponent({
      activeRole: 'ROLE_ADMIN',
      roles: ['ROLE_ADMIN'],
      wildcardPermission: true,
    }).items;
    TestBed.resetTestingModule();
    const patient = createComponent({
      activeRole: 'ROLE_PATIENT',
      roles: ['ROLE_PATIENT'],
      wildcardPermission: false,
    }).items;

    const ungrouped = [...staff, ...admin, ...patient]
      .map((i) => i.route)
      .filter((route) => navGroupForRoute(route) === 'OTHER');

    expect(ungrouped)
      .withContext(
        `these routes have no entry in NAV_GROUP_BY_ROUTE and fell back to "More": ${[
          ...new Set(ungrouped),
        ].join(', ')}`,
      )
      .toEqual([]);
  });

  it('switches to the provider shell when the server says the session acts at a provider facility', () => {
    // A pharmacy's PROVIDER_ADMIN: the hospital pages would all answer 404.
    const { component } = createComponent({
      activeRole: 'ROLE_PROVIDER_ADMIN',
      roles: ['ROLE_PROVIDER_ADMIN'],
      wildcardPermission: false,
    });
    // The context's state is read-only to consumers; the test drives it as the server would.
    const context = TestBed.inject(ProviderContextService) as unknown as {
      settingsSignal: WritableSignal<ProviderSettings | null>;
    };
    const set = (settings: ProviderSettings | null) => context.settingsSignal.set(settings);
    const read = () =>
      (component as unknown as { baseNavItems: () => NavItem[] })
        .baseNavItems()
        .map((i) => i.route);

    set(settingsFixture());
    expect(read()).toEqual([
      '/provider',
      '/provider/profile',
      '/provider/staff',
      '/provider/audit',
    ]);
    for (const route of read()) {
      expect(navGroupForRoute(route)).withContext(route).toBe('FACILITY');
    }

    // A pharmacist there: no admin pages.
    set(settingsFixture({ providerAdmin: false }));
    expect(read()).toEqual(['/provider', '/provider/profile']);

    // Every provider nav entry is a real route, guarded by the facility guard.
    const children = routes.find((r) => r.children)?.children ?? [];
    for (const route of read()) {
      const match = children.find((r) => '/' + r.path === route);
      expect(match).withContext(route).toBeDefined();
      expect(match?.canActivate).withContext(route).toContain(FacilityTypeGuard);
    }

    // No provider settings: the hospital nav as before.
    set(null);
    expect(read()).toContain('/dashboard');
  });

  it('providerNavEntries filters by facility type and admin seat', () => {
    expect(providerNavEntries('HOSPITAL', true)).toEqual([]);
    expect(providerNavEntries(null, true)).toEqual([]);
    expect(providerNavEntries('LABORATORY', true).map((e) => e.route)).toContain('/provider/audit');
    expect(providerNavEntries('LABORATORY', false).map((e) => e.route)).toEqual([
      '/provider',
      '/provider/profile',
    ]);
  });

  it('groups the nav and drops groups the role holds nothing in', () => {
    const { items, component } = createComponent({
      activeRole: 'ROLE_PATIENT',
      roles: ['ROLE_PATIENT'],
      wildcardPermission: false,
    });
    // navItems is filled by a constructor effect, and these tests skip
    // detectChanges on purpose (ngOnInit opens websockets and idle timers).
    // Seeding it drives the grouping computed directly.
    component.navItems.set(items as never);

    const ids = component.navGroups().map((g) => g.id);
    expect(ids).toContain('MY_HEALTH');
    // A patient holds no staff modules, so those headings must not render as
    // titles over empty space.
    expect(ids).not.toContain('PHARMACY');
    expect(ids).not.toContain('PLATFORM');
    expect(component.navGroups().every((g) => g.entries.length > 0)).toBeTrue();
  });

  it('keeps flatIndex pointing at the real position in navItems', () => {
    // Reorder persists a flat route order, so the handlers must be given the
    // flat index. Handing them the template's group-relative $index would
    // scramble the saved order the first time anyone dragged anything —
    // silently, and only for users who had reordered.
    const { items, component } = createComponent({
      activeRole: 'ROLE_ADMIN',
      roles: ['ROLE_ADMIN'],
      wildcardPermission: true,
    });
    component.navItems.set(items as never);

    const flat = component.navItems();
    for (const group of component.navGroups()) {
      for (const entry of group.entries) {
        expect(flat[entry.flatIndex]?.route).toBe(entry.item.route);
      }
    }
  });

  it('narrows the nav to the modules that match', () => {
    const { items, component } = createComponent({
      activeRole: 'ROLE_ADMIN',
      roles: ['ROLE_ADMIN'],
      wildcardPermission: true,
    });
    component.navItems.set(items as never);

    // "users" rather than a clinical term: this role's nav is the one the
    // harness can build with wildcard permissions, and a search that matched
    // nothing would pass a weaker assertion by accident.
    component.navSearch.set('users');
    const routes = component.navGroups().flatMap((g) => g.entries.map((e) => e.item.route));

    expect(routes.length).toBeGreaterThan(0);
    expect(routes).toContain('/users');
    // Narrowing, not merely reordering — the point of the box. Both of these
    // are in this role's nav and neither matches, so their absence is the
    // filter working rather than a permission hiding them.
    expect(routes).not.toContain('/dashboard');
    expect(routes).not.toContain('/patients');
  });

  it('reports no match rather than rendering an empty sidebar', () => {
    // An empty nav with no explanation reads as a broken app, and the state is
    // easy to reach by typo.
    const { items, component } = createComponent({
      activeRole: 'ROLE_ADMIN',
      roles: ['ROLE_ADMIN'],
      wildcardPermission: true,
    });
    component.navItems.set(items as never);

    component.navSearch.set('zzzzz-no-such-module');
    expect(component.navGroups()).toEqual([]);
    expect(component.navSearchEmpty()).toBeTrue();

    component.clearNavSearch();
    expect(component.navSearchEmpty()).toBeFalse();
    expect(component.navGroups().length).toBeGreaterThan(0);
  });
  // ---------------------------------------------------------------------------
  // E9 #68: sidebar visibility is decided on the same role lists as the route
  // guards. For every role the routes name, render the sidebar with every
  // permission granted (the widest the static map can ever give) and assert
  // that no visible entry leads to a route whose RoleGuard would send that
  // role to /error/403. The check is behavioural — it runs the real
  // baseNavItems, so the conditional `if (this.hasAnyRole(...))` gates are
  // covered as well as the `roles:` mirrors.
  // ---------------------------------------------------------------------------
  describe('nav/route role parity (E9 #68)', () => {
    /**
     * Full route path → the roles the nearest RoleGuard (own or ancestor)
     * requires, or null when nothing on the path names a role list. First
     * definition wins, as in the router.
     */
    function guardedRoutes(): Map<string, string[] | null> {
      const map = new Map<string, string[] | null>();
      const walk = (nodes: Route[], prefix: string, inherited: string[] | null): void => {
        for (const node of nodes) {
          const path = [prefix, node.path ?? ''].filter((p) => p !== '').join('/');
          const own = (node.data?.['roles'] as string[] | undefined) ?? null;
          const effective = own ?? inherited;
          if (!map.has(path)) map.set(path, effective);
          if (node.children) walk(node.children, path, effective);
        }
      };
      walk(routes, '', null);
      return map;
    }

    const guards = guardedRoutes();
    const portalRoles = [...new Set([...guards.values()].flatMap((r) => r ?? []))].sort();

    it('a hospital admin can reach the pharmacy registry it administers (QA D39)', () => {
      expect(guards.get('pharmacy-registry')).toContain('ROLE_HOSPITAL_ADMIN');
      const { items } = createComponent({
        activeRole: 'ROLE_HOSPITAL_ADMIN',
        roles: ['ROLE_HOSPITAL_ADMIN'],
        wildcardPermission: true,
      });
      expect(items.map((i) => i.route)).toContain('/pharmacy-registry');
    });

    it('derives the role set from the route guards', () => {
      expect(portalRoles).toContain('ROLE_DOCTOR');
      expect(portalRoles).toContain('ROLE_PATIENT');
      expect(portalRoles).toContain('ROLE_SUPER_ADMIN');
    });

    for (const role of portalRoles) {
      it(`${role}: no sidebar entry leads to a route whose guard refuses it`, () => {
        const { items } = createComponent({
          activeRole: role,
          roles: [role],
          wildcardPermission: true,
        });
        const unknown: string[] = [];
        const refused: string[] = [];
        for (const route of items.map((i) => i.route)) {
          const key = route.replace(/^\//, '').split('?')[0];
          if (!guards.has(key)) {
            unknown.push(route);
            continue;
          }
          const required = guards.get(key);
          if (required && !roleSatisfies(required, role)) refused.push(route);
        }
        // Joined so a failure names the routes, not just a length.
        expect(unknown.join(' '))
          .withContext(`${role}: sidebar routes that are not routes`)
          .toBe('');
        expect(refused.join(' ')).withContext(`${role}: sidebar routes the guard 403s`).toBe('');
      });
    }
  });
});

/**
 * v1.0 row 11 finish — sidebar Alt+ArrowUp/Down keyboard reorder.
 *
 * Tests target the pure-data path on `onNavKeydown`: pressing the
 * shortcut while focused on a nav item swaps that item with its
 * neighbor and persists the new order. The DOM focus restoration
 * (queueMicrotask + ViewChildren refocus) is covered end-to-end by
 * e2e/keyboard-nav.spec.ts; covering it here would require booting
 * the full ngOnInit (websockets, idle timers) which the existing
 * baseNavItems tests intentionally avoid.
 */
describe('ShellComponent — onNavKeydown (row 11 keyboard reorder)', () => {
  interface ShellHandle {
    onNavKeydown: (event: KeyboardEvent, index: number) => void;
    navItems: { (): { route: string }[]; set: (v: { route: string }[]) => void };
  }

  function createShell(): { shell: ShellHandle; persistedOrders: string[][] } {
    const persistedOrders: string[][] = [];
    const navOrderStub = {
      load: () => null,
      save: (routes: string[]) => persistedOrders.push([...routes]),
      applyOrder: <T>(items: T[], _saved: string[]) => items,
    };

    // Minimal wiring — only what the ShellComponent constructor pulls in
    // before we drive the public method directly. A focused test would
    // ideally not stand up the full component, but ShellComponent injects
    // through inject() in field initializers so we need TestBed.
    const authStub = jasmine.createSpyObj<AuthService>('AuthService', [
      'getUserProfile',
      'hasAnyRole',
      'getSubject',
      'logout',
    ]);
    authStub.getUserProfile.and.returnValue(null);
    authStub.hasAnyRole.and.returnValue(false);
    authStub.getSubject.and.returnValue(null);
    Object.defineProperty(authStub, 'currentProfile', { value: () => null });

    const permStub: Partial<PermissionService> = {
      hasPermission: () => false,
      hasAnyPermission: () => false,
    };
    const notifStub = jasmine.createSpyObj<NotificationService>('NotificationService', [
      'connectWebSocket',
      'disconnectWebSocket',
      'getNotifications',
      'getNotificationStream',
      'getReadStream',
      'getAllReadStream',
      'markAsReadAndNotify',
      'markAllReadAndNotify',
    ]);
    notifStub.getNotifications.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, size: 10, number: 0 }),
    );
    notifStub.getNotificationStream.and.returnValue(of() as never);
    notifStub.getReadStream.and.returnValue(of() as never);
    notifStub.getAllReadStream.and.returnValue(of() as never);
    const impersonationStub = jasmine.createSpyObj<ImpersonationService>('ImpersonationService', [
      'refreshActive',
    ]);
    impersonationStub.refreshActive.and.returnValue(of(null) as never);
    const idleStub = jasmine.createSpyObj<IdleService>('IdleService', ['start', 'stop', 'release']);

    TestBed.configureTestingModule({
      imports: [ShellComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: permStub },
        { provide: NotificationService, useValue: notifStub },
        { provide: ImpersonationService, useValue: impersonationStub },
        { provide: IdleService, useValue: idleStub },
        // Replace NavOrderService with the in-memory stub so we can
        // assert on what the shell tries to persist.
        { provide: NavOrderService, useValue: navOrderStub },
      ],
    });

    const fixture = TestBed.createComponent(ShellComponent);
    const shell = fixture.componentInstance as unknown as ShellHandle;
    // Seed three nav items directly — bypasses the permission filtering
    // we don't care about here.
    shell.navItems.set([
      { route: '/a' } as never,
      { route: '/b' } as never,
      { route: '/c' } as never,
    ]);

    return { shell, persistedOrders };
  }

  afterEach(() => TestBed.resetTestingModule());

  it('Alt+ArrowDown swaps the focused item with the one below and persists the new order', () => {
    const { shell, persistedOrders } = createShell();
    const event = new KeyboardEvent('keydown', { key: 'ArrowDown', altKey: true });

    shell.onNavKeydown(event, 0);

    expect(shell.navItems().map((i) => i.route)).toEqual(['/b', '/a', '/c']);
    expect(persistedOrders.length).toBe(1);
    expect(persistedOrders[0]).toEqual(['/b', '/a', '/c']);
  });

  it('Alt+ArrowUp at index 0 is a clamped no-op (no swap, no persistence)', () => {
    const { shell, persistedOrders } = createShell();
    const event = new KeyboardEvent('keydown', { key: 'ArrowUp', altKey: true });

    shell.onNavKeydown(event, 0);

    expect(shell.navItems().map((i) => i.route)).toEqual(['/a', '/b', '/c']);
    expect(persistedOrders).toEqual([]);
  });

  it('plain ArrowDown without Alt is ignored (no swap)', () => {
    const { shell, persistedOrders } = createShell();
    const event = new KeyboardEvent('keydown', { key: 'ArrowDown' });

    shell.onNavKeydown(event, 0);

    expect(shell.navItems().map((i) => i.route)).toEqual(['/a', '/b', '/c']);
    expect(persistedOrders).toEqual([]);
  });

  it('Alt+ArrowDown at the last index is a clamped no-op', () => {
    const { shell, persistedOrders } = createShell();
    const event = new KeyboardEvent('keydown', { key: 'ArrowDown', altKey: true });

    shell.onNavKeydown(event, 2);

    expect(shell.navItems().map((i) => i.route)).toEqual(['/a', '/b', '/c']);
    expect(persistedOrders).toEqual([]);
  });

  // ── Now that the nav renders in groups ───────────────────────────────
  //
  // The tests above use /a /b /c, which are in no group and therefore share
  // the fallback one — so they never exercise a boundary. These use real
  // routes from different groups.

  it('stops at the group boundary instead of moving an item nothing can see move', () => {
    // A group is decided by the route, not by position, so crossing the
    // boundary in the flat array would reorder the data and change nothing on
    // screen. The keystroke would read as broken.
    const { shell, persistedOrders } = createShell();
    shell.navItems.set([
      { route: '/dashboard' } as never, // MY_DAY
      { route: '/appointments' } as never, // MY_DAY
      { route: '/patients' } as never, // PATIENTS_FLOW
    ]);

    // Last item of MY_DAY, pressed downward.
    shell.onNavKeydown(new KeyboardEvent('keydown', { key: 'ArrowDown', altKey: true }), 1);

    expect(shell.navItems().map((i) => i.route)).toEqual([
      '/dashboard',
      '/appointments',
      '/patients',
    ]);
    expect(persistedOrders).toEqual([]);
  });

  it('moves to the next item of the same group, stepping over another group', () => {
    const { shell, persistedOrders } = createShell();
    shell.navItems.set([
      { route: '/dashboard' } as never, // MY_DAY
      { route: '/patients' } as never, // PATIENTS_FLOW
      { route: '/appointments' } as never, // MY_DAY
    ]);

    shell.onNavKeydown(new KeyboardEvent('keydown', { key: 'ArrowDown', altKey: true }), 0);

    expect(shell.navItems().map((i) => i.route)).toEqual([
      '/patients',
      '/appointments',
      '/dashboard',
    ]);
    expect(persistedOrders.length).toBe(1);
  });

  it('still persists a flat route order, which is what NavOrderService replays', () => {
    const { shell, persistedOrders } = createShell();
    shell.navItems.set([
      { route: '/dashboard' } as never,
      { route: '/appointments' } as never,
      { route: '/patients' } as never,
    ]);

    shell.onNavKeydown(new KeyboardEvent('keydown', { key: 'ArrowDown', altKey: true }), 0);

    // Grouping is applied at render time, so persistence stays a flat list —
    // no migration of anything already in localStorage.
    expect(persistedOrders[0]).toEqual(['/appointments', '/dashboard', '/patients']);
  });
});

/**
 * Inbox surfaces moved out of the side-nav (Notifications, Messages,
 * Announcements). The side-nav lists places you GO; these three are
 * things that ARRIVE, and Notifications was duplicated — a topbar bell
 * with a live badge AND a redundant nav row that carried no count.
 */
describe('ShellComponent — inbox surfaces live in the topbar', () => {
  function build(
    roles: string[],
    activeRole: string,
    providerUser = false,
    profile: { firstName: string; lastName: string; roles: string[] } | null = null,
  ) {
    // Same shape as the harness above: ngOnInit calls getUserProfile, so a
    // partial stub blows up on the first detectChanges.
    const authStub = jasmine.createSpyObj<AuthService>('AuthService', [
      'getUserProfile',
      'hasAnyRole',
      'getSubject',
      'logout',
    ]);
    authStub.getUserProfile.and.returnValue(null);
    authStub.hasAnyRole.and.callFake((rs: string[]) => rs.some((r) => roles.includes(r)));
    // null subject skips the websocket branch in ngOnInit.
    authStub.getSubject.and.returnValue(null);
    Object.defineProperty(authStub, 'currentProfile', { value: () => profile });

    // Unlike the harness above, these tests DO run ngOnInit (they assert on
    // rendered DOM), so the stub also needs what ngOnInit calls.
    const permStub: Partial<PermissionService> = {
      hasPermission: () => true,
      hasAnyPermission: () => true,
      loadFromBackend: () => undefined,
      clear: () => undefined,
    };
    const notifStub = jasmine.createSpyObj<NotificationService>('NotificationService', [
      'connectWebSocket',
      'disconnectWebSocket',
      'getNotifications',
      'getNotificationStream',
      'getReadStream',
      'getAllReadStream',
      'markAsReadAndNotify',
      'markAllReadAndNotify',
    ]);
    notifStub.getNotifications.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, size: 10, number: 0 }),
    );
    notifStub.getNotificationStream.and.returnValue(of() as never);
    notifStub.getReadStream.and.returnValue(of() as never);
    notifStub.getAllReadStream.and.returnValue(of() as never);

    // These tests render the WHOLE shell, so the three banner children mount
    // too and read signals off their own services. Each stub therefore needs
    // its signals callable, not just the methods ngOnInit calls.
    const impersonationStub = jasmine.createSpyObj<ImpersonationService>('ImpersonationService', [
      'refreshActive',
      'stop',
      'forceStop',
    ]);
    impersonationStub.refreshActive.and.returnValue(of(null) as never);
    Object.defineProperty(impersonationStub, 'active', { value: () => null });
    Object.defineProperty(impersonationStub, 'nearingExpiry', { value: () => false });
    Object.defineProperty(impersonationStub, 'remainingMs', { value: () => 0 });

    const idleStub = jasmine.createSpyObj<IdleService>('IdleService', [
      'start',
      'stop',
      'release',
      'ensureServerLock',
    ]);
    // idle.locked() decides whether the lock screen paints over the shell.
    Object.defineProperty(idleStub, 'locked', { value: () => screenLocked() });
    Object.defineProperty(idleStub, 'contentHidden', { value: () => screenLocked() });

    const broadcastStub = jasmine.createSpyObj<EmergencyBroadcastService>(
      'EmergencyBroadcastService',
      ['connect', 'disconnect', 'dismiss'],
    );
    Object.defineProperty(broadcastStub, 'latest', { value: () => null });

    const downtimeStub = jasmine.createSpyObj<DowntimeService>('DowntimeService', [
      'startPolling',
      'stopPolling',
    ]);
    Object.defineProperty(downtimeStub, 'status', { value: () => null });

    TestBed.configureTestingModule({
      imports: [ShellComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: permStub },
        { provide: NotificationService, useValue: notifStub },
        { provide: ImpersonationService, useValue: impersonationStub },
        { provide: IdleService, useValue: idleStub },
        { provide: EmergencyBroadcastService, useValue: broadcastStub },
        { provide: DowntimeService, useValue: downtimeStub },
      ],
    });

    const roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(roles);
    roleContext.activeRole = activeRole;
    roleContext.setProviderUser(providerUser);
    return TestBed.createComponent(ShellComponent);
  }

  /** What the idle stub reports: the screen is locked and the page behind it hidden. */
  const screenLocked = signal(false);
  afterEach(() => screenLocked.set(false));

  function broadcastSpy(): jasmine.SpyObj<EmergencyBroadcastService> {
    return TestBed.inject(EmergencyBroadcastService) as jasmine.SpyObj<EmergencyBroadcastService>;
  }

  it('opens the emergency-broadcast socket for staff once the session is resolved', () => {
    const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    TestBed.inject(RoleContextService).markSessionResolved();
    fixture.detectChanges();
    expect(broadcastSpy().connect).toHaveBeenCalledTimes(1);
  });

  // Review of #1837: the chooser was only tested through the component's signals.
  it('QA r118 (Y-1): rendered, the hospital choice stands in place of the page until one is picked', () => {
    const a = { id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', name: 'Hospital A' };
    const b = { id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', name: 'Hospital B' };
    sessionStorage.removeItem('hms.chosenHospital');
    const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.forgetChosenHospital();
    roleContext.setWorkHospitals([a, b]);
    roleContext.setPermittedHospitalIds([a.id, b.id]);
    roleContext.activeHospitalId = a.id;
    const reload = spyOn(HOSPITAL_SWITCH_PAGE, 'open');
    const host = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();

    const chooser = host.querySelector('[data-testid="hospital-choice"]');
    expect(chooser).withContext('the chooser is shown').not.toBeNull();
    expect(host.querySelector('router-outlet')).withContext('and no page behind it').toBeNull();
    const options = Array.from(
      host.querySelectorAll<HTMLButtonElement>('[data-testid="hospital-choice-option"]'),
    );
    expect(options.map((o) => o.textContent?.trim())).toEqual(['Hospital A', 'Hospital B']);
    expect(host.querySelector('[data-testid="shell-switch-hospital"]'))
      .withContext('no switch entry before a first choice')
      .toBeNull();

    expect(host.querySelector('[data-testid="shell-topbar-hospital"]'))
      .withContext('no hospital is named before one is chosen')
      .toBeNull();

    options[1].click();
    fixture.detectChanges();

    const inUse = host.querySelector<HTMLElement>('[data-testid="shell-topbar-hospital"]');
    expect(inUse?.querySelector('.topbar-hospital__name')?.textContent?.trim())
      .withContext('the top bar names the hospital in use')
      .toBe('Hospital B');
    expect(inUse?.title).toBe('Hospital B');

    expect(roleContext.effectiveHospitalIdForRequest()).toBe(b.id);
    expect(reload)
      .withContext('the page is loaded afresh at the chosen hospital')
      .toHaveBeenCalled();
    expect(host.querySelector('[data-testid="hospital-choice"]')).toBeNull();
    expect(host.querySelector('router-outlet')).withContext('the page is back').not.toBeNull();
    sessionStorage.removeItem('hms.chosenHospital');
  });

  it('QA r119 (L-3): names no hospital in the top bar for somebody with one', () => {
    const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    const roleContext = TestBed.inject(RoleContextService);
    const only = { id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', name: 'Hospital A' };
    roleContext.setWorkHospitals([only]);
    roleContext.activeHospitalId = only.id;
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="shell-topbar-hospital"]')).toBeNull();
  });

  // r81 D4262: while the screen is locked, the shell's page is not in the document.
  it('takes the whole page out of the document while the screen is locked, and puts it back', () => {
    const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    fixture.detectChanges();
    const main = host.querySelector('#main-content');
    expect(main).not.toBeNull();
    expect(host.querySelector('app-lock-screen')).toBeNull();

    screenLocked.set(true);
    fixture.detectChanges();

    expect(host.querySelector('#main-content')).toBeNull();
    expect(host.querySelector('.sidebar')).toBeNull();
    expect(host.querySelector('.toast-container')).toBeNull();
    expect(host.querySelector('app-lock-screen')).not.toBeNull();
    // Nothing but the lock screen is left to read.
    const lockText = host.querySelector<HTMLElement>('app-lock-screen')!.innerText.trim();
    expect(host.innerText.trim()).toBe(lockText);

    screenLocked.set(false);
    fixture.detectChanges();
    expect(host.querySelector('#main-content')).toBe(main);
    fixture.destroy();
  });

  // QA D1125 (D1004 class, round 20): the bell panel and the profile menu
  // moved no focus, and their Escape was bound on an aria-hidden backdrop that
  // never receives a key, so Escape left them open.
  for (const [what, testid] of [
    ['notification panel', 'shell-bell'],
    ['profile menu', 'shell-profile-btn'],
  ]) {
    it(`the ${what} is a keyboard modal: focus in, Escape closes, focus back to its button`, () => {
      const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
      document.body.appendChild(fixture.nativeElement);
      fixture.detectChanges();
      const opener = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
        `[data-testid="${testid}"]`,
      )!;
      expectKeyboardModal(fixture, opener);
      fixture.destroy();
    });
  }

  // QA D1153 / D1125 / D1004 (round 21): at 375 px the drawer never took
  // focus, Escape from the Menu button did nothing and Tab walked to the
  // language select behind the backdrop.
  describe('the phone drawer is a keyboard modal', () => {
    function phoneShell(): { fixture: ComponentFixture<ShellComponent>; menu: HTMLElement } {
      spyOn(globalThis, 'matchMedia').and.callFake(
        (q: string) => ({ matches: q === MOBILE_SIDEBAR_QUERY }) as MediaQueryList,
      );
      const fixture = build(['ROLE_PATIENT'], 'ROLE_PATIENT');
      document.body.appendChild(fixture.nativeElement);
      attached.push(fixture.nativeElement);
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      // The test browser is wider than a phone, so the CSS hides the Menu button.
      const menu = host.querySelector<HTMLElement>('.mobile-toggle')!;
      menu.style.display = 'inline-flex';
      return { fixture, menu };
    }

    function openFromMenu(
      fixture: ComponentFixture<ShellComponent>,
      menu: HTMLElement,
    ): HTMLElement {
      menu.focus();
      menu.click();
      fixture.detectChanges();
      TestBed.tick();
      const aside = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
        'aside.sidebar',
      )!;
      expect(aside.getAttribute('role')).toBe('dialog');
      expect(aside.getAttribute('aria-modal')).toBe('true');
      expect((aside.getAttribute('aria-label') ?? '').trim()).not.toBe('');
      expect(aside.contains(document.activeElement))
        .withContext('focus moved into the drawer')
        .toBeTrue();
      return aside;
    }

    function press(target: EventTarget, key: string, shiftKey = false): void {
      target.dispatchEvent(
        new KeyboardEvent('keydown', { key, shiftKey, bubbles: true, cancelable: true }),
      );
    }

    const attached: HTMLElement[] = [];
    afterEach(() => attached.splice(0).forEach((el) => el.remove()));

    it('returns focus to mobile Menu only when resize hides the focused sidebar', () => {
      spyOn(globalThis, 'matchMedia').and.returnValue({ matches: false } as MediaQueryList);
      const fixture = build(['ROLE_PATIENT'], 'ROLE_PATIENT');
      document.body.appendChild(fixture.nativeElement);
      attached.push(fixture.nativeElement);
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      const menu = host.querySelector<HTMLElement>('.mobile-toggle')!;
      menu.style.display = 'inline-flex';
      const link = host.querySelector<HTMLElement>('.sidebar a')!;
      link.focus();
      expect(document.activeElement).toBe(link);
      const resize = (
        fixture.componentInstance as unknown as {
          onPhoneQueryChange: (event: MediaQueryListEvent) => void;
        }
      ).onPhoneQueryChange;
      resize({ matches: true } as MediaQueryListEvent);
      fixture.detectChanges();
      TestBed.tick();
      expect(document.activeElement).toBe(menu);
      resize({ matches: false } as MediaQueryListEvent);
      fixture.componentInstance.sidebarCollapsed.set(false);
      fixture.detectChanges();
      const outside = host.querySelector<HTMLElement>('main')!;
      outside.focus();
      expect(document.activeElement).toBe(outside);
      resize({ matches: true } as MediaQueryListEvent);
      fixture.detectChanges();
      TestBed.tick();
      expect(document.activeElement).toBe(outside);
      fixture.destroy();
    });

    it('focus moves in, Escape closes it and focus is back on Menu', () => {
      const { fixture, menu } = phoneShell();
      openFromMenu(fixture, menu);
      const mainArea = (fixture.nativeElement as HTMLElement).querySelector('.main-area')!;
      expect(mainArea.hasAttribute('inert')).withContext('the page behind is inert').toBeTrue();
      press(document.activeElement!, 'Escape');
      fixture.detectChanges();
      TestBed.tick();
      expect(fixture.componentInstance.sidebarCollapsed()).toBeTrue();
      expect(document.activeElement).withContext('focus back on Menu').toBe(menu);
      expect(mainArea.hasAttribute('inert')).toBeFalse();
      fixture.destroy();
    });

    it('Escape pressed with focus outside the drawer (on Menu, or fallen to the page) still closes it', () => {
      const { fixture, menu } = phoneShell();
      openFromMenu(fixture, menu);
      (document.activeElement as HTMLElement).blur();
      press(document.body, 'Escape');
      fixture.detectChanges();
      TestBed.tick();
      expect(fixture.componentInstance.sidebarCollapsed()).toBeTrue();
      expect(document.activeElement).toBe(menu);
      fixture.destroy();
    });

    it('Tab and Shift+Tab stay inside the drawer', () => {
      const { fixture, menu } = phoneShell();
      const aside = openFromMenu(fixture, menu);
      const focusable = Array.from(
        aside.querySelectorAll<HTMLElement>(
          'a[href], button:not([disabled]), input:not([disabled])',
        ),
      ).filter((el) => el.getClientRects().length > 0);
      const last = focusable[focusable.length - 1];
      last.focus();
      press(last, 'Tab');
      expect(document.activeElement)
        .withContext('Tab from the last control wraps')
        .toBe(focusable[0]);
      press(focusable[0], 'Tab', true);
      expect(document.activeElement).withContext('Shift+Tab from the first wraps').toBe(last);
      // Focus that left the drawer is brought back in by Tab.
      (document.activeElement as HTMLElement).blur();
      press(document.body, 'Tab');
      expect(aside.contains(document.activeElement)).toBeTrue();
      fixture.destroy();
    });

    it('a navigation from the open drawer closes it and puts focus on the new page, not on Menu', async () => {
      const { fixture, menu } = phoneShell();
      openFromMenu(fixture, menu);
      await TestBed.inject(Router).navigateByUrl('/');
      fixture.detectChanges();
      TestBed.tick();
      expect(fixture.componentInstance.sidebarCollapsed()).toBeTrue();
      const main = (fixture.nativeElement as HTMLElement).querySelector('#main-content');
      expect(document.activeElement).withContext('focus on <main>').toBe(main);
      fixture.destroy();
    });

    it('on a wide screen the expanded sidebar is a landmark, not a modal', () => {
      spyOn(globalThis, 'matchMedia').and.callFake(() => ({ matches: false }) as MediaQueryList);
      const fixture = build(['ROLE_PATIENT'], 'ROLE_PATIENT');
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      expect(fixture.componentInstance.sidebarCollapsed()).toBeFalse();
      expect(host.querySelector('aside.sidebar')!.hasAttribute('role')).toBeFalse();
      expect(host.querySelector('aside.sidebar')!.hasAttribute('aria-modal')).toBeFalse();
      expect(host.querySelector('.main-area')!.hasAttribute('inert')).toBeFalse();
    });
  });

  it('a provider user whose settings are being asked again keeps the provider home, never the hospital nav', () => {
    const fixture = build(['ROLE_PHARMACIST'], 'ROLE_PHARMACIST', true);
    const context = TestBed.inject(ProviderContextService) as unknown as {
      settingsSignal: WritableSignal<ProviderSettings | null>;
      statusSignal: WritableSignal<string>;
    };
    context.settingsSignal.set(null);
    context.statusSignal.set('error');
    const routes = (fixture.componentInstance as unknown as { baseNavItems: () => NavItem[] })
      .baseNavItems()
      .map((i) => i.route);

    // Every hospital entry would 404 under provider confinement.
    expect(routes).toEqual(['/provider']);
  });

  it('never opens it for a provider user (the server refuses them the topic)', () => {
    const fixture = build(['ROLE_PHARMACIST'], 'ROLE_PHARMACIST', true);
    TestBed.inject(RoleContextService).markSessionResolved();
    fixture.detectChanges();
    expect(broadcastSpy().connect).not.toHaveBeenCalled();
  });

  it('after a hard refresh: no socket before the bootstrap answers, then one for staff, none for a provider', () => {
    // Staff: the flag is only its initial false until the bootstrap lands.
    const staff = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    staff.detectChanges();
    expect(broadcastSpy().connect).not.toHaveBeenCalled();
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.setProviderUser(false);
    roleContext.markSessionResolved();
    staff.detectChanges();
    roleContext.markSessionResolved();
    staff.detectChanges();
    expect(broadcastSpy().connect).toHaveBeenCalledTimes(1);
  });

  it('after a hard refresh, a provider user never gets the socket, before or after the bootstrap', () => {
    const provider = build(['ROLE_PHARMACIST'], 'ROLE_PHARMACIST');
    provider.detectChanges();
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.setProviderUser(true);
    roleContext.markSessionResolved();
    provider.detectChanges();
    expect(broadcastSpy().connect).not.toHaveBeenCalled();
  });

  it('drops all three from the side-nav for staff', () => {
    const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    const routes = (fixture.componentInstance as unknown as { baseNavItems: () => NavItem[] })
      .baseNavItems()
      .map((i) => i.route);

    expect(routes).not.toContain('/notifications');
    expect(routes).not.toContain('/chat');
    expect(routes).not.toContain('/announcements');
  });

  it('drops both from the patient side-nav — the topbar bell serves patients too', () => {
    // /notifications and the patient portal's own endpoint both call
    // notificationService.getNotificationsForUser(username), so the bell
    // shows a patient the same rows /my-notifications did.
    const fixture = build(['ROLE_PATIENT'], 'ROLE_PATIENT');
    const routes = (fixture.componentInstance as unknown as { baseNavItems: () => NavItem[] })
      .baseNavItems()
      .map((i) => i.route);

    expect(routes).not.toContain('/my-notifications');
    expect(routes).not.toContain('/chat');
  });

  it('renders Messages and Announcements links in the topbar', () => {
    const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const hrefs = Array.from(host.querySelectorAll('.topbar-right a.icon-btn')).map((a) =>
      a.getAttribute('href'),
    );
    expect(hrefs).toContain('/chat');
    expect(hrefs).toContain('/announcements');
  });

  it('shows the unread-message badge and clamps past 99', () => {
    const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    // detectChanges FIRST: it runs ngOnInit, whose loadUnreadMessages()
    // resets the count to 0 before its request resolves. Setting the value
    // beforehand would be overwritten.
    fixture.detectChanges();
    fixture.componentInstance.chatUnread.set(120);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const badges = Array.from(host.querySelectorAll('.topbar-right .badge')).map((b) =>
      b.textContent?.trim(),
    );
    expect(badges).toContain('99+');
  });

  /**
   * D812: at 375px the topbar was 736px wide, so the profile button (and
   * with it the only sign-out) sat off-screen while the PAGE did not
   * overflow, which is why a page-width check missed it. These measure the
   * topbar itself. The topbar compacts by its own width (container queries),
   * so constraining the shell to a phone's width here exercises the same CSS
   * a phone does; the phone's drawer is fixed and out of flow (a viewport
   * media query a desktop test browser does not match), so it is taken out
   * of flow the same way.
   */
  // The test browser has no Material Symbols font, so every icon would
  // render as its ligature text ("notifications" is ~90px wide). The real
  // font draws each one as a 1em square; mimic that so widths are real.
  let iconFont: HTMLStyleElement | null = null;
  beforeEach(() => {
    iconFont = document.createElement('style');
    iconFont.textContent =
      '.material-symbols-outlined{display:inline-block;width:1em;overflow:hidden;' +
      'white-space:nowrap;font-size:24px;line-height:1}';
    document.head.appendChild(iconFont);
  });
  afterEach(() => iconFont?.remove());

  function renderAtWidth(width: number, roles: string[], activeRole: string): HTMLElement {
    const fixture = build(roles, activeRole, false, {
      firstName: 'Habibou',
      lastName: 'Nana-Ouedraogo',
      roles,
    });
    fixture.detectChanges();
    // The drawer open, as when a phone user taps the hamburger.
    fixture.componentInstance.sidebarCollapsed.set(false);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    host.style.display = 'block';
    host.style.width = `${width}px`;
    (host.querySelector('.sidebar') as HTMLElement).style.position = 'fixed';
    return host;
  }

  function expectTopbarFits(host: HTMLElement, width: number): void {
    const topbar = host.querySelector('header.topbar') as HTMLElement;
    const bar = topbar.getBoundingClientRect();
    expect(Math.round(bar.width)).withContext('topbar width').toBe(width);
    expect(topbar.scrollWidth)
      .withContext('topbar scrollWidth')
      .toBeLessThanOrEqual(topbar.clientWidth);
    for (const selector of ['.mobile-toggle', '.icon-btn', '.profile-btn']) {
      for (const el of Array.from(topbar.querySelectorAll(selector))) {
        const box = el.getBoundingClientRect();
        if (box.width === 0) continue; // display:none at this width
        expect(box.left).withContext(`${selector} left`).toBeGreaterThanOrEqual(bar.left);
        expect(box.right).withContext(`${selector} right`).toBeLessThanOrEqual(bar.right);
      }
    }
    const profile = topbar.querySelector('.profile-btn')!.getBoundingClientRect();
    expect(profile.width).withContext('profile button rendered').toBeGreaterThan(0);
  }

  for (const [role, label] of [
    ['ROLE_PATIENT', 'a patient'],
    ['ROLE_DOCTOR', 'a doctor'],
  ] as const) {
    it(`keeps the profile menu on screen at 375px for ${label}, with a language picker (D812)`, () => {
      const host = renderAtWidth(375, [role], role);
      expectTopbarFits(host, 375);
      const select = host.querySelector('.lang-select') as HTMLSelectElement;
      expect(getComputedStyle(select).display).not.toBe('none');
      expect(getComputedStyle(host.querySelector('.lang-switcher')!).display).toBe('none');
    });
  }

  it('fits at 320px too, the narrowest phone still in use (D812)', () => {
    expectTopbarFits(renderAtWidth(320, ['ROLE_PATIENT'], 'ROLE_PATIENT'), 320);
  });

  it('keeps the wide topbar (button group, name) on a desktop (D812)', () => {
    const host = renderAtWidth(1280, ['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    expectTopbarFits(host, 1280);
    expect(getComputedStyle(host.querySelector('.lang-select')!).display).toBe('none');
    expect(getComputedStyle(host.querySelector('.lang-switcher')!).display).not.toBe('none');
    expect(getComputedStyle(host.querySelector('.profile-name')!).display).not.toBe('none');
  });

  it('switches the language from the narrow picker (D812)', () => {
    const fixture = build(['ROLE_PATIENT'], 'ROLE_PATIENT');
    fixture.detectChanges();
    const switchLang = spyOn(fixture.componentInstance, 'switchLang');
    const select = (fixture.nativeElement as HTMLElement).querySelector(
      '.lang-select',
    ) as HTMLSelectElement;
    select.value = 'es';
    select.dispatchEvent(new Event('change'));
    expect(switchLang).toHaveBeenCalledOnceWith('es');
  });

  it('offers sign-out in the drawer, the only menu on a phone (D812)', () => {
    const host = renderAtWidth(375, ['ROLE_PATIENT'], 'ROLE_PATIENT');
    const logout = host.querySelector(
      '.sidebar [data-testid="sidebar-logout"]',
    ) as HTMLButtonElement;
    expect(logout).withContext('drawer sign-out').not.toBeNull();
    logout.click();
    expect((TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>).logout).toHaveBeenCalled();
  });

  it('hides the badge at zero rather than rendering a 0', () => {
    const fixture = build(['ROLE_DOCTOR'], 'ROLE_DOCTOR');
    fixture.detectChanges();
    fixture.componentInstance.chatUnread.set(0);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const messagesLink = host.querySelector('.topbar-right a.icon-btn[href="/chat"]');
    expect(messagesLink?.querySelector('.badge')).toBeNull();
  });
});

describe('ShellComponent — route-level hospital scope gate', () => {
  /** Every route path carrying `data.requiresHospitalScope`, parent path joined in. */
  function flaggedRoutes(rs: Route[], prefix = ''): string[] {
    return rs.flatMap((r) => {
      const path = [prefix, r.path].filter(Boolean).join('/');
      const own = r.data?.['requiresHospitalScope'] === true ? [path] : [];
      return [...own, ...(r.children ? flaggedRoutes(r.children, path) : [])];
    });
  }

  function globalRoutes(rs: Route[], prefix = ''): string[] {
    return rs.flatMap((r) => {
      const path = [prefix, r.path].filter(Boolean).join('/');
      const own = r.data?.['supportsGlobalHospitalView'] === true ? [path] : [];
      return [...own, ...(r.children ? globalRoutes(r.children, path) : [])];
    });
  }

  it('allows the appointment, scheduling and signature overviews in global view', () => {
    expect(globalRoutes(routes)).toEqual(
      jasmine.arrayContaining(['appointments', 'scheduling', 'digital-signatures']),
    );
  });

  it('flags the pages managed by the hospital scope gate', () => {
    // The mapping behind this list is the "Hospital scope is applied page by
    // page" entry of tasklist.md: pages that read the hospital from the
    // session and send it as a param, path variable or body, or whose backend
    // resolves the raw context hospital, i.e. the ones that used to fail or
    // silently show the primary hospital in global view.
    expect(flaggedRoutes(routes).sort()).toEqual(
      [
        'admin/integrations/dhis2',
        'admin/order-sets',
        'appointments',
        'appointments/calendar',
        'digital-signatures',
        'scheduling',
        'discharge',
        'emar',
        'lab-instruments',
        'lab-inventory',
        'lab-ops-dashboard',
        // The ten that used to gate themselves (own chip + scopeReady +
        // hint): moved onto the flag, their per-page block and chip deleted.
        'bed-board',
        'microbiology',
        'on-call',
        'panels',
        'pharmacy/mtm',
        'registries',
        'roi',
        'slot-admin',
        'transfusions',
        'unsigned-notes',
        'webhooks',
        'patient-notifications',
        // The release worklist is one laboratory's queue: getPendingRelease
        // refuses a scopeless read outright rather than guessing a hospital,
        // so the page must not render until one is pinned.
        'lab-release-worklist',
        // r65 D2183: one hospital's critical results awaiting read-back.
        'lab-critical-pending',
        'lab-staff',
        // One hospital's labour ward: GET /labor/board refuses a read with no hospital.
        'labour-board',
        'maternity',
        'mortality',
        'nurse-station',
        'patient-tracker',
        'procedure-orders',
        'reception',
        'registrations',
        'reports',
        // QA D853: one hospital's wards; in global view it mixed every
        // hospital's wards and 'Nouvelle unité' could only fail.
        'bed-management',
        // QA r65 D2767: the break-glass register is one hospital's.
        'break-glass-review',
        // QA D5001 (r82): the insurer claims, the day's tills and the pharmacy
        // stock count, consumption and checkout read one pinned hospital.
        'billing/bordereaux',
        'billing/bordereaux/:id',
        'billing/reglements-assureurs',
        'billing/creances-assureurs',
        'billing/parts-assureurs',
        'billing/caisses',
        'pharmacy/stock-count',
        'pharmacy/consumption',
        'pharmacy/checkout',
        // QA D6300 (r94): the acting hospital's tax attachment (GET /billing/policy).
        'billing/tax-attachment',
        // Money and staff lists follow the hospital the super-admin selected: the chip sits above
        // them and `?hospitalId=` is honoured; their all-hospitals view stays (supportsGlobalHospitalView).
        'billing',
        'billing/tarifs',
        'billing/organismes',
        'staff',
        'pharmacy/claims',
      ].sort(),
    );
  });
});
