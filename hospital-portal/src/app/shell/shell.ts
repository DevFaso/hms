import { focusFell } from '../shared/a11y/focus-rescue';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { MinorReadOnlyBannerComponent } from '../patient-portal/minor-read-only-banner.component';
import { StaffInvitationsBannerComponent } from '../staff-invitations/staff-invitations-banner';
import { HospitalNetworkWorkspaceComponent } from '../shared/hospital-network-workspace/hospital-network-workspace';
import { EMPI_MATCHER_ROLES, EmpiStatusService } from '../reception/empi-status.service';
import {
  Component,
  computed,
  effect,
  inject,
  signal,
  untracked,
  OnInit,
  OnDestroy,
  ElementRef,
  ViewChild,
  AfterViewInit,
  ChangeDetectionStrategy,
  Injector,
  afterNextRender,
} from '@angular/core';
import { NavigationEnd, RouterOutlet, RouterLink, RouterLinkActive, Router } from '@angular/router';
import { featureKeyTitleKey } from '../shared/feature-key-labels';
import { HospitalPlan, hasPlanOverage } from './hospital-plan';
import { CommonModule } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { Subscription, filter, of } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { PluralPipe, pluralKey } from '../shared/i18n/plural';
import { AuthService, LoginUserProfile } from '../auth/auth.service';
import { PermissionService } from '../core/permission.service';
import { FEATURE_FLAGS_UI } from '../core/feature-flags-ui';
import { PLATFORM_REGISTRY_UI } from '../core/platform-registry-ui';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextService } from '../core/role-context.service';
import { roleSatisfies } from '../core/role-equivalence';
import { UrgentRegisterAccessService } from '../urgent-alerts/urgent-register-access.service';
import { ToastService } from '../core/toast.service';
import { IdleService } from '../core/idle.service';
import { isCriticalNotification, notificationIcon } from '../core/notification-icon';
import { NotificationService, Notification } from '../services/notification.service';
import { LockScreenComponent } from '../lock-screen/lock-screen';
import { OutOfDocumentDirective } from '../shared/a11y/out-of-document.directive';
import { ImpersonationBannerComponent } from '../impersonation/impersonation-banner';
import { ImpersonationService } from '../services/impersonation.service';
import { EmergencyBroadcastBannerComponent } from '../emergency/emergency-broadcast-banner';
import { EmergencyBroadcastService } from '../services/emergency-broadcast.service';
import { DowntimeBannerComponent } from '../downtime/downtime-banner';
import { DowntimeService } from '../services/downtime.service';
import { NavOrderService } from './nav-order.service';
import {
  NAV_GROUP_IDS,
  PROVIDER_NAV,
  navGroupForRoute,
  navGroupTranslationKey,
  providerNavEntries,
  SUPER_ADMIN_HIDDEN_WORKSTATIONS,
} from './nav-groups';
import { NavAccessService } from '../core/nav-access.service';
import { ProviderContextService } from '../core/provider-context.service';
import { SkipLinkComponent } from '../shared/a11y/skip-link.component';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { DrawerDialogDirective } from '../shared/a11y/drawer-dialog.directive';
import { BrandMarkComponent } from '../shared/brand-mark/brand-mark.component';
import { HospitalScopeGateService } from '../core/hospital-scope-gate.service';
import { HospitalSwitchService } from '../core/hospital-switch.service';
import { HospitalScopeChipComponent } from '../shared/hospital-scope-chip/hospital-scope-chip.component';
import { HospitalScopeHintComponent } from '../shared/hospital-scope-chip/hospital-scope-hint.component';
import { clearReportedSilent403s } from '../interceptors/error.interceptor';
import { storedLang, switchLanguage } from '../shared/i18n/app-locale';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { ConnectivityService } from '../core/connectivity.service';
import { OfflineStatusComponent } from '../offline/offline-status.component';
import { OfflineVitalsQueueService } from '../offline/offline-vitals-queue.service';

interface NavItem {
  wrapLabel?: boolean;
  icon: string;
  label: string;
  translationKey?: string;
  route: string;
  permission?: string;
  roles?: string[];
}

/** The breakpoint where the sidebar becomes a drawer (shell.scss "Mobile"). */
export const MOBILE_SIDEBAR_QUERY = '(max-width: 768px)';

function isMobileViewport(): boolean {
  return globalThis.matchMedia?.(MOBILE_SIDEBAR_QUERY).matches ?? false;
}

import { UnbrokenIdsPipe } from '../shared/identifiers/unbroken-ids.pipe';
@Component({
  selector: 'app-shell',
  standalone: true,
  imports: [
    UnbrokenIdsPipe,
    DateTimePipe,
    ServerTimePipe,
    CommonModule,
    RouterOutlet,
    RouterLink,
    RouterLinkActive,
    LockScreenComponent,
    OutOfDocumentDirective,
    ImpersonationBannerComponent,
    EmergencyBroadcastBannerComponent,
    DowntimeBannerComponent,
    HospitalScopeChipComponent,
    HospitalScopeHintComponent,
    HospitalNetworkWorkspaceComponent,
    TranslatePipe,
    PluralPipe,
    SkipLinkComponent,
    BrandMarkComponent,
    RoleLabelPipe,
    ModalDialogDirective,
    DrawerDialogDirective,
    MinorReadOnlyBannerComponent,
    StaffInvitationsBannerComponent,
    OfflineStatusComponent,
  ],
  templateUrl: './shell.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './shell.scss',
})
export class ShellComponent implements OnInit, OnDestroy, AfterViewInit {
  /** QA D423: critical alerts get their own icon and spoken label in the bell panel. */
  protected readonly notificationIcon = notificationIcon;
  protected readonly isCriticalNotification = isCriticalNotification;
  /** QA D6403: the patient portal is on screen (the minors' read-only banner is shown above every page of it). */
  protected readonly patientView = computed(() => this.roleContext.activeRole === 'ROLE_PATIENT');
  /**
   * v1.0 row 11: target for the skip-link and the programmatic focus
   * landing on every route change. Carries tabindex="-1" so it can
   * accept focus without polluting Tab order. See
   * docs/ui/accessibility.md §4.
   */
  @ViewChild('mainContent') protected mainContent?: ElementRef<HTMLElement>;
  private routerSub?: Subscription;
  private readonly auth = inject(AuthService);
  private readonly featureFlagsUi = inject(FEATURE_FLAGS_UI);
  private readonly platformRegistryUi = inject(PLATFORM_REGISTRY_UI);
  private readonly permissions = inject(PermissionService);
  private readonly roleContext = inject(RoleContextService);
  /**
   * r96 (PR1/T3): started with the shell, so the hospital's time zone (and the write groups) of
   * GET /me/hospital are known on every page, not only on the pages that gate an action.
   */
  private readonly actingCapabilities = inject(ActingCapabilitiesService);
  /** Carry the super-admin's explicit facility choice across sidebar navigation. */
  protected readonly sidebarHospitalQuery = computed(() => {
    const id = this.roleContext.isSuperAdmin()
      ? this.roleContext.effectiveHospitalIdForRequest()
      : null;
    return id ? { hospitalId: id } : {};
  });
  /** Route-level hospital scope gate: see HospitalScopeGateService. */
  protected readonly scopeGate = inject(HospitalScopeGateService);
  /**
   * QA r118 (Y-1): somebody holding one role at several hospitals chooses the one they act at:
   * in place of the page until they have (no page of a hospital they did not choose is built),
   * and from the profile menu afterwards.
   */
  private readonly hospitalSwitch = inject(HospitalSwitchService);
  protected readonly hospitalChoices = this.roleContext.hospitalChoices;
  protected readonly hospitalChoicePending = this.roleContext.hospitalChoicePending;
  protected readonly activeHospitalName = this.roleContext.activeHospitalName;
  /** The hospital named in the top bar: only for somebody with several, and only once chosen. */
  protected readonly topbarHospitalName = computed(() =>
    this.hospitalChoices().length > 0 && !this.hospitalChoicePending()
      ? this.activeHospitalName()
      : null,
  );
  protected readonly otherHospitals = computed(() =>
    this.hospitalChoices().filter((h) => h.id !== this.roleContext.activeHospitalIdSignal()),
  );

  protected chooseHospital(hospitalId: string): void {
    this.closeOverlays();
    this.hospitalSwitch.switchTo(hospitalId);
  }
  /** QA r65 D2761: the sidebar's routes, published for the pages that link to other modules. */
  private readonly navAccess = inject(NavAccessService);
  private readonly router = inject(Router);
  protected readonly toast = inject(ToastService);
  private readonly notifService = inject(NotificationService);
  private readonly http = inject(HttpClient);
  protected readonly idle = inject(IdleService);
  private readonly navOrder = inject(NavOrderService);
  private readonly impersonation = inject(ImpersonationService);
  private readonly emergencyBroadcast = inject(EmergencyBroadcastService);
  private readonly downtime = inject(DowntimeService);
  /** Whether this session acts at a provider facility (provider plan AC-12). */
  private readonly providerContext = inject(ProviderContextService);
  private readonly empiStatus = inject(EmpiStatusService);
  private readonly urgentRegister = inject(UrgentRegisterAccessService);
  readonly translate = inject(TranslateService);
  private readonly confirmService = inject(ConfirmService);
  private readonly connectivity = inject(ConnectivityService);
  private readonly offlineQueue = inject(OfflineVitalsQueueService);
  private readonly injector = inject(Injector);
  private readonly shellHost = inject<ElementRef<HTMLElement>>(ElementRef);
  private notifSub?: Subscription;
  private readCountSub?: Subscription;

  currentLang = signal<string>(storedLang());

  /**
   * On a phone the sidebar is a drawer over the page: it starts closed and
   * closes after each navigation. Open by default, it covered the topbar —
   * including the FR/EN/ES switch, whose taps then landed on the drawer and
   * "did nothing" (QA D116).
   */
  sidebarCollapsed = signal(isMobileViewport());
  /** Whether the viewport is a phone's (the sidebar is then a drawer over the page). */
  private readonly phoneViewport = signal(isMobileViewport());
  /**
   * QA D1153 / D1125 (round 21): the drawer open on a phone is a modal over the
   * page (appDrawerDialog: focus in, Tab kept inside, Escape from anywhere,
   * focus back to Menu); the page behind it is inert. On a wide screen the
   * expanded sidebar is a landmark beside the page, never a modal.
   */
  readonly phoneDrawerOpen = computed(() => this.phoneViewport() && !this.sidebarCollapsed());
  private readonly phoneQuery = globalThis.matchMedia?.(MOBILE_SIDEBAR_QUERY);
  private readonly onPhoneQueryChange = (event: MediaQueryListEvent): void => {
    // A desktop sidebar is normally expanded; it must not become an open
    // modal drawer over an in-progress workflow when the viewport shrinks.
    const host = this.shellHost.nativeElement;
    const focused = document.activeElement;
    const wasInSidebar =
      event.matches && !!focused && !!host.querySelector('.sidebar')?.contains(focused);
    if (event.matches) this.sidebarCollapsed.set(true);
    this.phoneViewport.set(event.matches);
    if (wasInSidebar) {
      afterNextRender(
        () => {
          if (this.phoneViewport() && (document.activeElement === focused || focusFell())) {
            host.querySelector<HTMLElement>('.mobile-toggle')?.focus();
          }
        },
        { injector: this.injector },
      );
    }
  };
  readonly sidebarMinWidth = 240;
  readonly sidebarMaxWidth = 420;
  readonly sidebarWidth = signal(this.savedSidebarWidth());
  readonly sidebarResizing = signal(false);
  private sidebarPointerId: number | null = null;
  private sidebarDragStart = { x: 0, width: 260 };

  private savedSidebarWidth(): number {
    try {
      const saved = Number(globalThis.localStorage?.getItem('hms.sidebar.width'));
      return Number.isFinite(saved) && saved >= 240 && saved <= 420 ? saved : 260;
    } catch {
      return 260;
    }
  }

  private saveSidebarWidth(): void {
    try {
      globalThis.localStorage?.setItem('hms.sidebar.width', String(this.sidebarWidth()));
    } catch {
      // Width remains usable when browser storage is unavailable.
    }
  }

  startSidebarResize(event: PointerEvent): void {
    if (event.button !== 0 || this.sidebarCollapsed() || isMobileViewport()) return;
    event.preventDefault();
    this.sidebarPointerId = event.pointerId;
    this.sidebarDragStart = { x: event.clientX, width: this.sidebarWidth() };
    this.sidebarResizing.set(true);
    (event.currentTarget as HTMLElement).setPointerCapture(event.pointerId);
  }

  moveSidebarResize(event: PointerEvent): void {
    if (this.sidebarPointerId !== event.pointerId) return;
    const width = this.sidebarDragStart.width + event.clientX - this.sidebarDragStart.x;
    this.sidebarWidth.set(
      Math.round(Math.min(this.sidebarMaxWidth, Math.max(this.sidebarMinWidth, width))),
    );
  }

  endSidebarResize(event: PointerEvent, cancelled = false): void {
    if (this.sidebarPointerId !== event.pointerId) return;
    if (cancelled) this.sidebarWidth.set(this.sidebarDragStart.width);
    const handle = event.currentTarget as HTMLElement;
    this.sidebarPointerId = null;
    this.sidebarResizing.set(false);
    if (handle.hasPointerCapture(event.pointerId)) handle.releasePointerCapture(event.pointerId);
    if (!cancelled) this.saveSidebarWidth();
  }

  resizeSidebarWithKey(event: KeyboardEvent): void {
    const widths: Record<string, number> = {
      ArrowLeft: this.sidebarWidth() - 16,
      ArrowRight: this.sidebarWidth() + 16,
      Home: this.sidebarMinWidth,
      End: this.sidebarMaxWidth,
    };
    if (!(event.key in widths)) return;
    event.preventDefault();
    this.sidebarWidth.set(
      Math.min(this.sidebarMaxWidth, Math.max(this.sidebarMinWidth, widths[event.key])),
    );
    this.saveSidebarWidth();
  }

  resetSidebarWidth(): void {
    this.sidebarWidth.set(260);
    this.saveSidebarWidth();
  }

  profileMenuOpen = signal(false);
  notifPanelOpen = signal(false);
  unreadCount = signal(0);
  /** Unread chat messages — the topbar Messages badge. */
  chatUnread = signal(0);
  recentNotifications = signal<Notification[]>([]);

  userProfile = signal<LoginUserProfile | null>(null);

  // ── Drag-and-drop state ──────────────────────────────────────
  /** Index of the item being dragged */
  dragIndex = signal<number | null>(null);
  /** Index of the item currently being dragged over */
  dragOverIndex = signal<number | null>(null);

  userName = computed(() => {
    const u = this.auth.currentProfile() ?? this.userProfile();
    return u ? `${u.firstName ?? ''} ${u.lastName ?? ''}`.trim() : '';
  });
  userInitials = computed(() => {
    const u = this.auth.currentProfile() ?? this.userProfile();
    if (!u) return '?';
    return `${u.firstName?.charAt(0) ?? ''}${u.lastName?.charAt(0) ?? ''}`.toUpperCase();
  });
  /**
   * The role the user chose at login (or the only one they hold), as the RAW
   * token. The template pipes it: a `computed()` cannot depend on the active
   * language, so formatting here would freeze the label until some unrelated
   * signal changed.
   */
  userRole = computed(() => {
    const active = this.roleContext.activeRole;
    if (active) return active;
    const u = this.auth.currentProfile() ?? this.userProfile();
    if (!u || u.roles.length === 0) return '';
    return u.roles[0];
  });
  userAvatarUrl = computed(() => {
    const u = this.auth.currentProfile() ?? this.userProfile();
    return u?.profileImageUrl ?? null;
  });

  /** Base permission-filtered list — source of truth before ordering */
  private readonly baseNavItems = computed<NavItem[]>(() => {
    // When the user selected "Patient" at login, show the patient MyChart nav.
    // Previously this used hasAnyRole(['ROLE_PATIENT']) which meant a dual-role
    // user (e.g. Nurse + Patient) would always get patient nav only.
    const activeRole = this.roleContext.activeRole;
    if (activeRole === 'ROLE_PATIENT') {
      return [
        {
          icon: 'dashboard',
          label: 'Dashboard',
          translationKey: 'NAV.DASHBOARD',
          route: '/dashboard',
        },
        {
          icon: 'calendar_month',
          label: 'My Appointments',
          translationKey: 'NAV.MY_APPOINTMENTS',
          route: '/my-appointments',
        },
        {
          icon: 'medication',
          label: 'Medications',
          translationKey: 'NAV.MEDICATIONS',
          route: '/my-medications',
        },
        {
          icon: 'science',
          label: 'Test Results',
          translationKey: 'NAV.TEST_RESULTS',
          route: '/my-lab-results',
        },
        {
          icon: 'radiology',
          label: 'Imaging',
          translationKey: 'NAV.MY_IMAGING',
          route: '/my-imaging',
        },
        {
          icon: 'monitor_heart',
          label: 'Vitals',
          translationKey: 'NAV.VITALS',
          route: '/my-vitals',
        },
        {
          icon: 'psychology',
          label: 'Screenings',
          translationKey: 'NAV.SCREENINGS',
          route: '/my-screenings',
        },
        {
          icon: 'receipt_long',
          label: 'Billing',
          translationKey: 'NAV.BILLING',
          route: '/my-billing',
        },
        {
          icon: 'local_pharmacy',
          label: 'Pharmacy Invoices',
          translationKey: 'NAV.PHARMACY_INVOICES',
          route: '/my-pharmacy-invoices',
        },
        {
          icon: 'history',
          label: 'Visit History',
          translationKey: 'NAV.VISIT_HISTORY',
          route: '/my-visits',
        },
        {
          icon: 'groups',
          label: 'Care Team',
          translationKey: 'NAV.CARE_TEAM',
          route: '/my-care-team',
        },
        {
          icon: 'school',
          label: 'My Education',
          translationKey: 'NAV.MY_EDUCATION',
          route: '/my-education',
        },
        {
          icon: 'folder_shared',
          label: 'My Records',
          translationKey: 'NAV.MY_RECORDS',
          route: '/my-records',
        },
        {
          icon: 'description',
          label: 'My Documents',
          translationKey: 'NAV.MY_DOCUMENTS',
          route: '/my-documents',
        },
        {
          icon: 'medical_information',
          label: 'Medical History',
          translationKey: 'NAV.MEDICAL_HISTORY',
          route: '/my-medical-history',
        },
        {
          icon: 'visibility',
          label: 'Who accessed my record',
          translationKey: 'NAV.RECORD_SHARING',
          route: '/my-sharing',
        },
        {
          icon: 'family_restroom',
          label: 'Family Access',
          translationKey: 'NAV.FAMILY_ACCESS',
          route: '/my-family-access',
        },
        {
          icon: 'summarize',
          label: 'Visit Summaries',
          translationKey: 'NAV.VISIT_SUMMARIES',
          route: '/my-summaries',
        },
      ];
      // Messages and Notifications are NOT nav rows: they are things that
      // ARRIVE, not places you go, and they live in the topbar where the
      // badge is visible from every page. /chat and /my-notifications still
      // route — the topbar links to them.
    }

    // A user acting at a provider facility (a private pharmacy or laboratory)
    // sees the provider shell only: the hospital pages would all answer 404
    // there (the backend confines provider users to their allow-list).
    const provider = this.providerContext.settings();
    if (provider) {
      return providerNavEntries(provider.facilityType, provider.providerAdmin).map((entry) => ({
        icon: entry.icon,
        label: entry.label,
        translationKey: entry.translationKey,
        route: entry.route,
      }));
    }
    // A provider user whose settings are being asked again or failed for now
    // (pending, error): the provider home only, never the hospital nav,
    // every entry of which would 404 under provider confinement.
    const status = this.providerContext.status();
    if (this.roleContext.providerUser() && (status === 'pending' || status === 'error')) {
      return PROVIDER_NAV.filter((entry) => entry.route === '/provider').map((entry) => ({
        icon: entry.icon,
        label: entry.label,
        translationKey: entry.translationKey,
        route: entry.route,
      }));
    }

    // MVP-5: when the active role is super admin, the side-nav drops the
    // generic Dashboard entry — the Control Tower (/super-admin, appended by
    // appendSuperAdminEntry) is their landing page. Other roles still see it.
    const isActiveSuperAdmin = activeRole === 'ROLE_SUPER_ADMIN';

    const items: NavItem[] = [
      ...(isActiveSuperAdmin
        ? []
        : [
            {
              icon: 'dashboard',
              label: 'Dashboard',
              translationKey: 'NAV.DASHBOARD',
              route: '/dashboard',
            },
          ]),
      {
        icon: 'people',
        label: 'Patients',
        translationKey: 'NAV.PATIENTS',
        route: '/patients',
        permission: 'View Patient Records',
        // Mirrors the /patients RoleGuard list — without it, ten roles whose
        // static permission map grants 'View Patient Records' (accountant,
        // billing specialist, …) saw a nav entry that landed on
        // the 403 page because the guard rejects them.
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RECEPTIONIST',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
          'ROLE_LAB_DIRECTOR',
          'ROLE_LAB_MANAGER',
          'ROLE_LAB_SCIENTIST',
          'ROLE_LAB_TECHNICIAN',
          'ROLE_QUALITY_MANAGER',
          // Role audit D7 — mirrors the /patients guard.
          'ROLE_RADIOLOGIST',
          'ROLE_ANESTHESIOLOGIST',
          'ROLE_PHYSIOTHERAPIST',
          'ROLE_PHARMACIST',
        ],
      },
      {
        icon: 'calendar_month',
        label: 'Appointments',
        translationKey: 'NAV.APPOINTMENTS',
        route: '/appointments',
        permission: 'View Appointments',
        // Mirrors the /appointments RoleGuard (2026-08-23 role audit: the
        // permission-only gate showed dead entries to radiologists,
        // anesthesiologists, physiotherapists, physicians and surgeons).
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RECEPTIONIST',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
          'ROLE_STAFF',
        ],
      },
      {
        icon: 'badge',
        label: 'Staff',
        translationKey: 'NAV.STAFF',
        route: '/staff',
        permission: 'View Staff',
        // Mirrors the /staff RoleGuard.
        roles: [
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
          'ROLE_RECEPTIONIST',
          'ROLE_LAB_DIRECTOR',
          'ROLE_LAB_MANAGER',
          'ROLE_QUALITY_MANAGER',
        ],
      },
      {
        icon: 'event_note',
        label: this.permissions.hasAnyPermission('Manage Staff', 'Manage Staff Schedules')
          ? 'Scheduling'
          : 'Availability',
        translationKey: this.permissions.hasAnyPermission('Manage Staff', 'Manage Staff Schedules')
          ? 'NAV.SCHEDULING'
          : 'NAV.AVAILABILITY',
        route: '/scheduling',
        permission: 'View Staff Schedules',
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RECEPTIONIST',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
          'ROLE_LAB_DIRECTOR',
          'ROLE_LAB_MANAGER',
          'ROLE_LAB_SCIENTIST',
          'ROLE_QUALITY_MANAGER',
        ],
      },
      {
        icon: 'phone_in_talk',
        label: 'On-Call',
        translationKey: 'NAV.ON_CALL',
        route: '/on-call',
        // Mirrors OnCallScheduleController.READ_ROLES — the route guard uses
        // the same list. Kept OUT of /scheduling because doctorHiddenRoutes
        // hides that route from doctors, who can read the rota.
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RECEPTIONIST',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'domain',
        label: 'Departments',
        translationKey: 'NAV.DEPARTMENTS',
        route: '/departments',
        permission: 'View Departments',
        roles: [
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
          'ROLE_RECEPTIONIST',
          'ROLE_LAB_DIRECTOR',
          'ROLE_LAB_MANAGER',
          'ROLE_LAB_SCIENTIST',
          'ROLE_QUALITY_MANAGER',
        ],
      },
      {
        icon: 'swap_horiz',
        label: 'Encounters',
        translationKey: 'NAV.ENCOUNTERS',
        route: '/encounters',
        permission: 'Create Encounters',
        // Mirrors the /encounters RoleGuard.
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'hotel',
        label: 'Admissions',
        translationKey: 'NAV.ADMISSIONS',
        route: '/admissions',
        permission: 'Admit Patients',
        // Mirrors the /admissions RoleGuard.
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'grid_view',
        label: 'Bed Board',
        translationKey: 'NAV.BED_BOARD',
        route: '/bed-board',
        // Wider than Bed Management on purpose: the board is a clinical tool
        // for placing patients, and the backend allows the whole ward team.
        roles: [
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RECEPTIONIST',
        ],
      },
      {
        icon: 'bed',
        label: 'Bed Management',
        translationKey: 'NAV.BED_MANAGEMENT',
        route: '/bed-management',
        // Roles only (no permission key): 'Manage Bed Capacity' is in
        // HOSPITAL_ADMIN's defaults but not guaranteed for SUPER_ADMIN's
        // merged permission set, and the route guard uses the same roles.
        // ADMIN removed per role audit C1 — the bed backend rejects it.
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'calendar_view_week',
        label: 'Slot Inventory',
        translationKey: 'NAV.SLOT_ADMIN',
        route: '/slot-admin',
        // Backend writes are HOSPITAL_ADMIN/SUPER_ADMIN only (no ROLE_ADMIN);
        // the route guard uses the same roles.
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'summarize',
        label: 'Scheduled Reports',
        translationKey: 'NAV.REPORTS',
        route: '/reports',
        // Mirrors ReportController's class-level @PreAuthorize (P3 #25a).
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'pending_actions',
        label: 'Unsigned notes',
        translationKey: 'NAV.UNSIGNED_NOTES',
        route: '/unsigned-notes',
        // Mirrors UnsignedNoteController's @PreAuthorize (provisional platform rule).
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'monitoring',
        label: 'Disease Surveillance',
        translationKey: 'NAV.MORBIDITY',
        route: '/morbidity',
        // Mirrors MorbidityDashboardController's @PreAuthorize and the
        // route guard. Scope within the page is the backend's decision.
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'medication_liquid',
        label: 'Medication History',
        translationKey: 'NAV.MEDICATION_HISTORY',
        route: '/medication-history',
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_PHARMACIST', 'ROLE_LAB_SCIENTIST'],
      },
      {
        icon: 'surgical',
        label: 'Procedure Orders',
        translationKey: 'NAV.PROCEDURE_ORDERS',
        route: '/procedure-orders',
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'how_to_reg',
        label: 'Registrations',
        translationKey: 'NAV.REGISTRATIONS',
        route: '/registrations',
        roles: [
          'ROLE_RECEPTIONIST',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'exit_to_app',
        label: 'Discharge',
        translationKey: 'NAV.DISCHARGE',
        route: '/discharge',
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'school',
        label: 'Patient Education',
        translationKey: 'NAV.PATIENT_EDUCATION',
        route: '/patient-education',
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
      },
      {
        // Tier 2 item 35. Mirrors the RoleGuard on /registries, which
        // mirrors the controller @PreAuthorize - the clinical write set.
        icon: 'diversity_3',
        label: 'Disease Registries',
        translationKey: 'NAV.REGISTRIES',
        route: '/registries',
        roles: ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_DOCTOR', 'ROLE_SUPER_ADMIN'],
      },
      {
        // Tier 2 item 37. Same mirroring rule as /registries.
        icon: 'supervisor_account',
        label: 'Patient Panels',
        translationKey: 'NAV.PANELS',
        route: '/panels',
        roles: [
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_DOCTOR',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        // Tier 2 item 39b. Same mirroring rule; RECEPTIONIST included -
        // the desk is where paper requests arrive.
        icon: 'outgoing_mail',
        label: 'Release of Information',
        translationKey: 'NAV.ROI',
        route: '/roi',
        roles: [
          'ROLE_RECEPTIONIST',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_DOCTOR',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'pregnant_woman',
        label: 'Maternity',
        translationKey: 'NAV.MATERNITY',
        route: '/maternity',
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RECEPTIONIST',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'monitor_heart',
        label: 'Labour board',
        translationKey: 'NAV.LABOUR_BOARD',
        route: '/labour-board',
        // The roles of GET /labor/board, the ones that read labour episodes and partographs.
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'medication',
        label: 'Prescriptions',
        translationKey: 'NAV.PRESCRIPTIONS',
        route: '/prescriptions',
        permission: 'View Prescriptions',
        // Mirrors the /prescriptions RoleGuard (midwife added there in the
        // same change — the backend list endpoint always admitted midwives).
        //
        // Gap G9: ROLE_PHARMACY_VERIFIER was withheld because GET
        // /prescriptions and GET /prescriptions/{id} did not admit it, so the
        // entry would have opened a page that toasts "failed to load" — the
        // role held /pharmacist-verify and /request-clarification and could
        // read neither the order it was judging nor the prescriber's answer to
        // its own question. Both reads admit it now
        // (PrescriptionControllerTest pins them), the route guard always did,
        // and the role carries the 'View Prescriptions' permission.
        // ROLE_ADMIN is withheld for the same reason G9 was: neither backend
        // read admits it, so the entry opened a page that could only fail.
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_PHARMACIST',
          'ROLE_PHARMACY_VERIFIER',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'loop',
        label: 'Refill Requests',
        translationKey: 'NAV.REFILLS',
        route: '/refills',
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_PHARMACIST'],
      },
      {
        icon: 'monitor_heart',
        label: 'Nurse Station',
        translationKey: 'NAV.NURSE_STATION',
        route: '/nurse-station',
        permission: 'Access Nurse Station',
        // Mirrors the /nurse-station RoleGuard (E9 #68). HOSPITAL_ADMIN holds
        // 'Access Nurse Station' in the static map but the guard refuses it.
        roles: ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'qr_code_scanner',
        label: 'eMAR',
        translationKey: 'NAV.EMAR',
        route: '/emar',
        // Mirrors the /emar RoleGuard. The bedside five-rights barcode loop
        // shipped with no nav entry anywhere — URL-only until the 2026-08-23
        // role audit surfaced it.
        roles: ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_DOCTOR', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'inventory_2',
        label: 'Ward stock',
        translationKey: 'NAV.WARD_STOCK',
        route: '/ward-stock',
        // QA D2681: mirrors the /ward-stock RoleGuard and the server's nurse-only rule.
        roles: ['ROLE_NURSE'],
      },
      {
        icon: 'view_kanban',
        label: 'Patient Tracker',
        translationKey: 'NAV.PATIENT_TRACKER',
        route: '/patient-tracker',
        permission: 'View Patient Records',
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RECEPTIONIST',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'inbox',
        label: 'In-Basket',
        translationKey: 'NAV.IN_BASKET',
        route: '/in-basket',
        // Roles only (no permission key): billing staff, who do not get
        // 'View Patient Records', read the pre-authorisation follow-up here
        // (provisional rule 1, 2026-11-15). The route guard uses the same roles.
        roles: [
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_RECEPTIONIST',
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_LAB_SCIENTIST',
          'ROLE_LAB_TECHNICIAN',
          'ROLE_LAB_MANAGER',
          'ROLE_LAB_DIRECTOR',
          'ROLE_PHARMACIST',
          'ROLE_PHARMACY_VERIFIER',
          'ROLE_PHYSICIAN',
          'ROLE_SURGEON',
          'ROLE_BILLING_SPECIALIST',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'radiology',
        label: 'Imaging',
        translationKey: 'NAV.IMAGING',
        route: '/imaging',
        permission: 'View Imaging Studies',
        // Mirrors the /imaging RoleGuard (midwife added there in this change).
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RADIOLOGIST',
          // Policy rule 3 (2026-11-20, provisional): the imaging technician's worklist.
          'ROLE_IMAGING_TECHNICIAN',
          // User decision 2026-11-14: read-only Imagerie for the hospital admin and the super-admin.
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'forum',
        label: 'Consultations',
        translationKey: 'NAV.CONSULTATIONS',
        route: '/consultations',
        permission: 'Request Consultations',
        // Mirrors the /consultations RoleGuard.
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'assignment',
        label: 'Treatment Plans',
        translationKey: 'NAV.TREATMENT_PLANS',
        route: '/treatment-plans',
        permission: 'Create Treatment Plans',
        // Mirrors the /treatment-plans RoleGuard (physiotherapists added per
        // role audit decision C4 — writing treatment plans is their core duty).
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_PHYSIOTHERAPIST',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'send',
        label: 'Referrals',
        translationKey: 'NAV.REFERRALS',
        route: '/referrals',
        permission: 'Create Referrals',
        // Mirrors the /referrals RoleGuard (midwife added there in this change).
        roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
      },
      {
        icon: 'receipt_long',
        label: 'Billing',
        translationKey: 'NAV.BILLING',
        route: '/billing',
        permission: 'View Billing',
        // Mirrors the /billing RoleGuard list (claims reviewers hold
        // 'View Billing' for pharmacy claims but the guard rejects them).
        roles: [
          'ROLE_SUPER_ADMIN',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_BILLING_SPECIALIST',
          'ROLE_ACCOUNTANT',
          'ROLE_RECEPTIONIST',
        ],
      },
      {
        icon: 'sell',
        label: 'Price list',
        translationKey: 'NAV.PRICE_LIST',
        route: '/billing/tarifs',
        permission: 'View Billing',
        // Billing-money plan PR 2: mirrors the /billing/tarifs RoleGuard (the
        // claims reviewer reads the tariff, not the invoices).
        roles: [
          'ROLE_SUPER_ADMIN',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_ACCOUNTANT',
          'ROLE_BILLING_SPECIALIST',
          'ROLE_RECEPTIONIST',
          'ROLE_CLAIMS_REVIEWER',
        ],
      },
      {
        icon: 'health_and_safety',
        label: 'Payers',
        translationKey: 'NAV.PAYERS',
        route: '/billing/organismes',
        permission: 'View Billing',
        // Billing-money plan PR 6: mirrors the /billing/organismes RoleGuard.
        roles: [
          'ROLE_SUPER_ADMIN',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_ACCOUNTANT',
          'ROLE_BILLING_SPECIALIST',
          'ROLE_RECEPTIONIST',
          'ROLE_CLAIMS_REVIEWER',
        ],
      },
      {
        icon: 'request_quote',
        label: 'Insurer shares',
        translationKey: 'NAV.PAYER_SHARES',
        route: '/billing/parts-assureurs',
        permission: 'View Billing',
        // QA D2706 (r70): mirrors the /billing/parts-assureurs RoleGuard.
        roles: [
          'ROLE_SUPER_ADMIN',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_ACCOUNTANT',
          'ROLE_BILLING_SPECIALIST',
          'ROLE_CLAIMS_REVIEWER',
        ],
      },
      {
        icon: 'outbox',
        label: 'Claim sheets',
        translationKey: 'NAV.CLAIM_BATCHES',
        route: '/billing/bordereaux',
        permission: 'View Billing',
        // Insurer claims PR 2 (QA D3983): mirrors the /billing/bordereaux RoleGuard; its tabs lead to the
        // insurer payments and the receivables.
        roles: [
          'ROLE_SUPER_ADMIN',
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_ACCOUNTANT',
          'ROLE_BILLING_SPECIALIST',
          'ROLE_CLAIMS_REVIEWER',
        ],
      },
      {
        // Scorecard M6: the hospital's tax attachment; mirrors the /billing/tax-attachment RoleGuard.
        icon: 'account_balance',
        label: 'Tax attachment',
        translationKey: 'NAV.TAX_ATTACHMENT',
        route: '/billing/tax-attachment',
        roles: ['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN'],
      },
      {
        icon: 'science',
        label: 'Laboratory',
        translationKey: 'NAV.LABORATORY',
        route: '/lab',
        permission: 'View Lab',
        // Mirrors the /lab RoleGuard (radiologists hold 'View Lab' in the
        // static map but the guard and lab matchers reject them).
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_LAB_TECHNICIAN',
          'ROLE_LAB_SCIENTIST',
          'ROLE_LAB_MANAGER',
          'ROLE_LAB_DIRECTOR',
          'ROLE_QUALITY_MANAGER',
          'ROLE_SUPER_ADMIN',
        ],
      },
      {
        icon: 'biotech',
        label: 'Lab Results',
        translationKey: 'NAV.LAB_RESULTS',
        route: '/lab-results',
        permission: 'View Lab',
        // Mirrors the /lab-results RoleGuard.
        //
        // ROLE_ADMIN removed (B16): the entry, the guard and the backend
        // disagreed. GET /lab-results is gated twice — the SecurityConfig
        // matcher and the controller's @PreAuthorize — and neither list
        // contains ADMIN, so the row rendered for a role the API answers 403
        // to. The guard lost it in the same change, so all three agree.
        roles: [
          'ROLE_DOCTOR',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_LAB_TECHNICIAN',
          'ROLE_LAB_SCIENTIST',
          'ROLE_LAB_MANAGER',
          'ROLE_LAB_DIRECTOR',
          'ROLE_QUALITY_MANAGER',
          'ROLE_SUPER_ADMIN',
        ],
      },
      // Notifications, Messages and Announcements are NOT nav rows. The
      // side-nav lists places you GO to do work; those three are things
      // that ARRIVE at you, and they now live in the topbar where their
      // badges stay visible from every page. Their routes are unchanged —
      // the topbar links to /notifications, /chat and /announcements.
      //
      // Chat stays ungated wherever it is surfaced: it is open to every
      // authenticated hospital user (role audit decision C3 — the backend
      // matcher and CHAT_ROLES are isAuthenticated(); per-thread participant
      // gating in ChatMessageService is the real protection).
    ];

    // Super-Admin control tower (visible only to ROLE_SUPER_ADMIN)
    this.appendSuperAdminEntry(items);

    // Admin items — gated individually so HOSPITAL_ADMIN sees relevant ones
    if (this.permissions.hasPermission('View Hospitals')) {
      items.push({
        icon: 'local_hospital',
        label: 'Hospitals',
        translationKey: 'NAV.HOSPITALS',
        route: '/hospitals',
        // Mirrors the /hospitals RoleGuard (E9 #68).
        roles: [
          'ROLE_HOSPITAL_ADMIN',
          'ROLE_NURSE',
          'ROLE_MIDWIFE',
          'ROLE_RECEPTIONIST',
          'ROLE_SUPER_ADMIN',
        ],
      });
    }
    // PR #225 review: gate the admin-items group via the active-role-aware
    // helper so a multi-role super admin who picked a non-super activeRole
    // doesn't see entries that the corresponding RoleGuard would 403 on.
    // (`permissions.hasPermission('*')` reads JWT roles, not the active role,
    // and the route gates already require ROLE_ADMIN / ROLE_SUPER_ADMIN.)
    // A hospital admin onboards their own staff (QA D117): POST
    // /users/admin-register admits the role and the page locks the hospital.
    if (
      this.hasAnyRole(['ROLE_HOSPITAL_ADMIN']) &&
      !this.hasAnyRole(['ROLE_ADMIN', 'ROLE_SUPER_ADMIN'])
    ) {
      items.push({
        icon: 'manage_accounts',
        label: 'Users',
        translationKey: 'NAV.USERS',
        route: '/users',
      });
    }
    if (this.hasAnyRole(['ROLE_ADMIN', 'ROLE_SUPER_ADMIN'])) {
      // Role audit decision C1: an ADMIN is a back-office operations role,
      // not platform IT — Organizations / Roles / Platform / Analytics /
      // Feature Flags are super-admin surfaces (their backends reject ADMIN
      // on every call), so only Users + Administration render for ADMIN.
      if (this.hasAnyRole(['ROLE_SUPER_ADMIN'])) {
        items.push(
          {
            icon: 'corporate_fare',
            label: 'Organizations',
            translationKey: 'NAV.ORGANIZATIONS',
            route: '/organizations',
          },
          { icon: 'shield', label: 'Roles', translationKey: 'NAV.ROLES', route: '/roles' },
        );
      }
      items.push({
        icon: 'manage_accounts',
        label: 'Users',
        translationKey: 'NAV.USERS',
        route: '/users',
      });
      if (this.hasAnyRole(['ROLE_SUPER_ADMIN'])) {
        items.push(
          // MVP-5b: super-admin lands on the namespaced /super-admin/platform
          // alias so the active-link highlight matches the address bar after
          // the rewrite guard runs.
          // Hidden for now (core/platform-registry-ui.ts): nothing connects through
          // the services register yet.
          ...(this.platformRegistryUi
            ? [
                {
                  icon: 'hub',
                  label: 'Platform',
                  translationKey: 'NAV.PLATFORM',
                  route: '/super-admin/platform',
                },
              ]
            : []),
          // QA r65 D2777: the super-admin lands on /super-admin/analytics and
          // /super-admin/feature-flags (superAdminPathRewriteGuard), so the
          // entry names that route: one page, one address, and the active
          // link lights up. A multi-role super-admin acting in another role
          // has no such entry at all (the guards would refuse it).
          {
            icon: 'query_stats',
            label: 'Analytics',
            translationKey: 'NAV.ANALYTICS',
            route: isActiveSuperAdmin ? '/super-admin/analytics' : '/analytics',
          },
          // Hidden for now (core/feature-flags-ui.ts): the flags gate no module yet.
          ...(this.featureFlagsUi
            ? [
                {
                  icon: 'toggle_on',
                  label: 'Feature Flags',
                  translationKey: 'NAV.FEATURE_FLAGS',
                  route: isActiveSuperAdmin ? '/super-admin/feature-flags' : '/feature-flags',
                },
              ]
            : []),
          // Key rotation has no legacy path; a super-admin acting in another role has
          // no entry (the route is super-admin only).
          ...(isActiveSuperAdmin
            ? [
                {
                  icon: 'vpn_key',
                  label: 'Key ring',
                  translationKey: 'NAV.KEY_RING',
                  route: '/super-admin/key-ring',
                },
              ]
            : []),
        );
      }
      // QA r65 D2760 (owner's request): no « Administration » entry any more.
      // It repeated « Tableau de bord » (the same three counters, and quick
      // links to pages already in this sidebar), so the dashboard is the one
      // landing page of an administrator; /admin redirects there.
    }
    if (this.hasAnyRole(['ROLE_DOCTOR', 'ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'])) {
      items.push({
        icon: 'draw',
        label: 'Digital Signatures',
        translationKey: 'NAV.DIGITAL_SIGNATURES',
        route: '/digital-signatures',
      });
    }
    // Assignment admin: SecurityConfig gates /assignments/** to these roles
    // (the organisation admin since the platform admin rules of 2026-11-20, rule 1a).
    if (this.hasAnyRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN', 'ROLE_ADMIN'])) {
      items.push({
        icon: 'assignment_ind',
        label: 'Assignments',
        translationKey: 'NAV.ASSIGNMENTS',
        route: '/admin-assignments',
      });
    }
    // API keys + outbound webhooks (Tier 2 item 45) — mirrors the
    // /api-keys and /webhook-endpoints controller gates exactly
    // (ROLE_IT_STAFF dropped in E9 #68: never seeded).
    if (this.hasAnyRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'])) {
      items.push({
        icon: 'webhook',
        label: 'API & Webhooks',
        translationKey: 'NAV.WEBHOOKS',
        route: '/webhooks',
      });
      // QA D876: the DHIS2 export page had a route and no menu entry. Same
      // roles as its RoleGuard; the route's hospital-scope gate still asks a
      // super-admin in global view to pick a hospital first.
      items.push({
        icon: 'ios_share',
        label: 'DHIS2 export',
        translationKey: 'NAV.DHIS2',
        route: '/admin/integrations/dhis2',
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
      });
      // V312 (scorecard K3): failed patient SMS / email sends and their retry.
      // Same roles as the /patient-notifications RoleGuard.
      items.push({
        icon: 'sms_failed',
        label: 'Patient notifications',
        translationKey: 'NAV.PATIENT_NOTIFICATIONS',
        route: '/patient-notifications',
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
      });
    }
    // QA D4102 (r81): the register of unresolved urgent alerts. Mirrors the /urgent-alerts/incidents RoleGuard.
    // QA D6007 (r94): among the doctors the server keeps the médecin-chef only (named by the hospital's
    // escalation ladder, not by a role), so a doctor is offered the entry only once the server says it opens.
    if (
      this.hasAnyRole(['ROLE_HOSPITAL_ADMIN']) ||
      (this.hasAnyRole(['ROLE_DOCTOR', 'ROLE_PHYSICIAN', 'ROLE_SURGEON']) &&
        this.urgentRegister.canRead())
    ) {
      items.push({
        icon: 'emergency',
        label: 'Unresolved urgent alerts',
        translationKey: 'NAV.URGENT_INCIDENTS',
        route: '/urgent-alerts/incidents',
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_DOCTOR', 'ROLE_PHYSICIAN', 'ROLE_SURGEON'],
      });
    }
    // Break-the-glass review (E8 #54) — mirrors the /break-glass-review RoleGuard.
    if (this.hasAnyRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'])) {
      items.push({
        icon: 'policy',
        label: 'Break-glass review',
        translationKey: 'NAV.BREAK_GLASS_REVIEW',
        route: '/break-glass-review',
        roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
      });
    }
    // V356: « Règles cliniques et validation ». Mirrors the /clinical-rules RoleGuard: the admins
    // record the approver's sign-off, the clinicians who see a « provisoire » rule read the list.
    if (
      this.hasAnyRole([
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
        'ROLE_DOCTOR',
        'ROLE_SURGEON',
        'ROLE_NURSE',
        'ROLE_MIDWIFE',
        'ROLE_PHARMACIST',
      ])
    ) {
      items.push({
        icon: 'rule',
        label: 'Clinical rules',
        translationKey: 'NAV.CLINICAL_RULES',
        route: '/clinical-rules',
      });
    }
    // Governance console — SUPER_ADMIN-only backends (/super-admin/**)
    if (this.hasAnyRole(['ROLE_SUPER_ADMIN'])) {
      items.push({
        icon: 'gavel',
        label: 'Governance',
        translationKey: 'NAV.GOVERNANCE',
        route: '/admin-governance',
      });
    }
    if (
      this.permissions.hasPermission('View Audit Logs') &&
      // Mirrors the /audit-logs RoleGuard. Lab leadership included per role
      // audit decision C6 — quality managers and lab directors review audit
      // trails as part of CAP/ISO 15189 quality audits.
      this.hasAnyRole([
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
        'ROLE_LAB_DIRECTOR',
        'ROLE_QUALITY_MANAGER',
      ])
    ) {
      items.push({
        icon: 'policy',
        label: 'Audit Logs',
        translationKey: 'NAV.AUDIT_LOGS',
        // MVP-5b: same rationale as Platform — super admins use the
        // /super-admin/audit-logs alias; HOSPITAL_ADMIN/ADMIN keep the
        // legacy /audit-logs path.
        route: isActiveSuperAdmin ? '/super-admin/audit-logs' : '/audit-logs',
      });
    }
    // Pharmacy Module
    // QA D2927 class (r66): the catalogue entry named the doctor, whom the block's gate below never
    // let in. It has its own gate, the same list as the /medication-catalog RoleGuard (E9 #68: the
    // catalog API admits the store manager on every read but not the clerk).
    if (
      this.hasAnyRole([
        'ROLE_PHARMACIST',
        'ROLE_STORE_MANAGER',
        'ROLE_DOCTOR',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'medication',
        label: 'Medication Catalog',
        translationKey: 'NAV.MEDICATION_CATALOG',
        route: '/medication-catalog',
      });
    }
    if (
      this.hasAnyRole([
        'ROLE_PHARMACIST',
        'ROLE_INVENTORY_CLERK',
        'ROLE_STORE_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push(
        {
          icon: 'local_pharmacy',
          label: 'Pharmacy Registry',
          translationKey: 'NAV.PHARMACY_REGISTRY',
          route: '/pharmacy-registry',
          // Mirrors the /pharmacy-registry RoleGuard (E9 #68, QA D39).
          roles: ['ROLE_PHARMACIST', 'ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        {
          icon: 'inventory_2',
          label: 'Inventory',
          translationKey: 'NAV.PHARMACY_INVENTORY',
          route: '/pharmacy/inventory',
        },
        {
          icon: 'add_box',
          label: 'Goods Receipt',
          translationKey: 'NAV.GOODS_RECEIPT',
          route: '/pharmacy/goods-receipt',
        },
        {
          icon: 'swap_vert',
          label: 'Stock Adjustment',
          translationKey: 'NAV.STOCK_ADJUSTMENT',
          route: '/pharmacy/stock-adjustment',
        },
        {
          // QA D967: mirrors the /pharmacy/controlled-register RoleGuard.
          icon: 'local_police',
          label: 'Controlled-Drug Register',
          translationKey: 'NAV.CONTROLLED_REGISTER',
          route: '/pharmacy/controlled-register',
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_STORE_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        {
          icon: 'medication',
          label: 'Dispensing',
          translationKey: 'NAV.DISPENSING',
          route: '/pharmacy/dispensing',
          // Mirrors the /pharmacy/dispensing RoleGuard (E9 #68): the group gate
          // above admits the clerk and the store manager for the stock pages.
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        {
          icon: 'alt_route',
          label: 'Stock Routing',
          translationKey: 'NAV.STOCK_ROUTING',
          route: '/pharmacy/stock-routing',
          // Mirrors the /pharmacy/stock-routing RoleGuard (E9 #68).
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
      );
    }
    // PHARMACY_VERIFIER's core workflow, previously unreachable: the block
    // above omits the role, and it must — the inventory-page guards reject
    // verifiers. Only Dispensing + Stock Routing admit them (2026-08-23 audit).
    //
    // Gap G9, resolved 2026-09-24: the role's /prescriptions entry is NOT
    // pushed here — it is the clinical "Prescriptions" item above, whose
    // roles list now names ROLE_PHARMACY_VERIFIER. Pushing a second copy
    // would give a user holding PHARMACIST *and* PHARMACY_VERIFIER two
    // identical entries.
    if (this.hasAnyRole(['ROLE_PHARMACY_VERIFIER'])) {
      items.push(
        {
          icon: 'medication',
          label: 'Dispensing',
          translationKey: 'NAV.DISPENSING',
          route: '/pharmacy/dispensing',
        },
        {
          icon: 'alt_route',
          label: 'Stock Routing',
          translationKey: 'NAV.STOCK_ROUTING',
          route: '/pharmacy/stock-routing',
        },
        {
          // QA D3411 (r70): the verifier witnesses controlled movements and reads their register.
          icon: 'local_police',
          label: 'Controlled-Drug Register',
          translationKey: 'NAV.CONTROLLED_REGISTER',
          route: '/pharmacy/controlled-register',
        },
      );
    }
    // QA D4183 (r81): the physical inventory and the consumption report had no entry for anyone. Their
    // gate is their own, the same list as their route guards: the accountant reads both and is not
    // admitted by the stock block above.
    if (
      this.hasAnyRole([
        'ROLE_PHARMACIST',
        'ROLE_INVENTORY_CLERK',
        'ROLE_STORE_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_ACCOUNTANT',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push(
        {
          icon: 'fact_check',
          label: 'Stock count',
          translationKey: 'NAV.STOCK_COUNT',
          route: '/pharmacy/stock-count',
        },
        {
          icon: 'query_stats',
          label: 'Consumption report',
          translationKey: 'NAV.STOCK_CONSUMPTION',
          route: '/pharmacy/consumption',
        },
      );
    }
    // QA D2927 (r66): the pharmacy's two money pages are finance's too. They sat inside the block
    // above, whose gate admits neither the accountant nor the billing specialist, so the roles their
    // entries named never saw them: a credit waited for an approver who could only type the URL.
    // Each has a gate of its own, the same list as its route guard (nav-nested-roles.test.mjs).
    if (this.hasAnyRole(['ROLE_PHARMACIST', 'ROLE_HOSPITAL_ADMIN', 'ROLE_ACCOUNTANT'])) {
      items.push({
        // QA D2673 (r65): mirrors the /pharmacy/reconciliation RoleGuard.
        icon: 'balance',
        label: 'Pharmacy reconciliation',
        translationKey: 'NAV.PHARMACY_RECONCILIATION',
        route: '/pharmacy/reconciliation',
      });
    }
    if (
      this.hasAnyRole([
        'ROLE_PHARMACIST',
        'ROLE_BILLING_SPECIALIST',
        'ROLE_ACCOUNTANT',
        'ROLE_HOSPITAL_ADMIN',
      ])
    ) {
      items.push({
        // Policy rule 6 (V345): mirrors the /pharmacy/billing-deferrals RoleGuard.
        icon: 'receipt_long',
        label: 'Deferred billing',
        translationKey: 'NAV.PHARMACY_BILLING_DEFERRALS',
        route: '/pharmacy/billing-deferrals',
      });
    }
    // Claims / Checkout / MTM shipped with no nav entry anywhere — for
    // CLAIMS_REVIEWER the claims page is the role's entire purpose. Each
    // gate mirrors its route guard.
    if (
      this.hasAnyRole([
        'ROLE_PHARMACIST',
        'ROLE_BILLING_SPECIALIST',
        'ROLE_CLAIMS_REVIEWER',
        // QA D2925 (r66): the accountant records the payer's answer to a claim.
        'ROLE_ACCOUNTANT',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'request_quote',
        label: 'Pharmacy Claims',
        translationKey: 'NAV.PHARMACY_CLAIMS',
        route: '/pharmacy/claims',
      });
    }
    if (
      this.hasAnyRole([
        'ROLE_PHARMACIST',
        'ROLE_BILLING_SPECIALIST',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'point_of_sale',
        label: 'Pharmacy Checkout',
        translationKey: 'NAV.PHARMACY_CHECKOUT',
        route: '/pharmacy/checkout',
      });
    }
    // QA D2309: the counter (OTC) sale; mirrors the /pharmacy/counter-sale RoleGuard (a hospital admin reads the sales).
    if (this.hasAnyRole(['ROLE_PHARMACIST', 'ROLE_HOSPITAL_ADMIN'])) {
      items.push({
        icon: 'storefront',
        label: 'Counter Sale',
        translationKey: 'PHARMACY_SALE.NAV',
        route: '/pharmacy/counter-sale',
      });
    }
    // Billing-money plan PR 10 (QA r65 D2672): the pharmacist's till close; mirrors the /pharmacy/caisse guard.
    if (this.hasAnyRole(['ROLE_PHARMACIST'])) {
      items.push({
        icon: 'savings',
        label: 'Pharmacy Till Close',
        translationKey: 'NAV.PHARMACY_TILL_CLOSE',
        route: '/pharmacy/caisse',
      });
    }
    if (this.hasAnyRole(['ROLE_PHARMACIST', 'ROLE_SUPER_ADMIN'])) {
      items.push({
        icon: 'clinical_notes',
        label: 'MTM Review',
        translationKey: 'NAV.MTM_REVIEW',
        route: '/pharmacy/mtm',
      });
    }
    // Drug-interaction KB (P2 #14). Its own gate, not the pharmacy block above:
    // the backend read set adds DOCTOR/NURSE/MIDWIFE, while the pharmacy block
    // admits INVENTORY_CLERK/STORE_MANAGER, whom the API refuses — either
    // reuse would show three roles a dead entry or hide it from three readers.
    // The route guard uses these same roles.
    if (
      this.hasAnyRole([
        'ROLE_PHARMACIST',
        'ROLE_DOCTOR',
        'ROLE_NURSE',
        'ROLE_MIDWIFE',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'medication_liquid',
        label: 'Drug Interactions',
        translationKey: 'NAV.DRUG_INTERACTIONS',
        route: '/pharmacy/drug-interactions',
      });
    }

    if (
      this.hasAnyRole([
        'ROLE_LAB_SCIENTIST',
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_DIRECTOR',
        'ROLE_QUALITY_MANAGER',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'approval',
        label: 'Lab Approval Queue',
        translationKey: 'NAV.LAB_APPROVAL_QUEUE',
        route: '/lab-approval-queue',
      });
    }
    // Release worklist (B14). The @PreAuthorize on
    // GET /lab-results/pending-release, which the route guard mirrors: the
    // five laboratory roles, plus SUPER_ADMIN — the annotation does not name
    // it but RoleExpansion.SUPER_ADMIN_INHERITS grants it ROLE_LAB_SCIENTIST,
    // so the endpoint serves it, and it is the one role that may always
    // release.
    if (
      this.hasAnyRole([
        'ROLE_LAB_TECHNICIAN',
        'ROLE_LAB_SCIENTIST',
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_DIRECTOR',
        'ROLE_QUALITY_MANAGER',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'published_with_changes',
        label: 'Release Worklist',
        translationKey: 'NAV.LAB_RELEASE_WORKLIST',
        route: '/lab-release-worklist',
      });
    }
    // r65 D2183: the hospital admin is paged from escalation round 2; this is
    // where the paged results are, read-only (read-back stays clinical).
    if (this.hasAnyRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_LAB_DIRECTOR'])) {
      items.push({
        icon: 'notification_important',
        label: 'Critical results awaiting read-back',
        translationKey: 'NAV.LAB_CRITICAL_PENDING',
        route: '/lab-critical-pending',
      });
    }
    // r63 D2304: the bench records the daily QC, so the technician and the
    // scientist reach the QC dashboard (not the ops dashboard).
    if (
      this.hasAnyRole(['ROLE_LAB_TECHNICIAN', 'ROLE_LAB_SCIENTIST']) &&
      !this.hasAnyRole([
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_DIRECTOR',
        'ROLE_QUALITY_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'monitoring',
        label: 'QC Dashboard',
        translationKey: 'NAV.QC_DASHBOARD',
        route: '/lab-qc-dashboard',
      });
    }
    if (
      // ADMIN removed per role audit C1 — the lab dashboards' backends
      // reject the role on every call.
      this.hasAnyRole([
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_DIRECTOR',
        'ROLE_QUALITY_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push(
        {
          icon: 'monitoring',
          label: 'QC Dashboard',
          translationKey: 'NAV.QC_DASHBOARD',
          route: '/lab-qc-dashboard',
        },
        {
          icon: 'insert_chart',
          label: 'Ops Dashboard',
          translationKey: 'NAV.OPS_DASHBOARD',
          route: '/lab-ops-dashboard',
        },
      );
    }
    if (
      this.hasAnyRole([
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_SCIENTIST',
        'ROLE_LAB_DIRECTOR',
        'ROLE_QUALITY_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'tune',
        label: 'Lab Test Config',
        translationKey: 'NAV.LAB_TEST_CONFIG',
        route: '/lab-test-config',
      });
    }
    if (
      // ADMIN removed per role audit C1 — the lab-staff backend rejects it.
      this.hasAnyRole([
        'ROLE_LAB_DIRECTOR',
        'ROLE_LAB_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'badge',
        label: 'Lab Staff',
        translationKey: 'NAV.LAB_STAFF',
        route: '/lab-staff',
      });
    }
    if (
      this.hasAnyRole([
        'ROLE_LAB_DIRECTOR',
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_TECHNICIAN',
        'ROLE_LAB_SCIENTIST',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push(
        {
          icon: 'precision_manufacturing',
          label: 'Lab Instruments',
          translationKey: 'NAV.LAB_INSTRUMENTS',
          route: '/lab-instruments',
        },
        {
          icon: 'inventory_2',
          label: 'Lab Inventory',
          translationKey: 'NAV.LAB_INVENTORY',
          route: '/lab-inventory',
        },
      );
    }
    // Blood bank workbench (Tier 2 item 28). Gate mirrors the /transfusions
    // route guard, which mirrors TransfusionController's reader set.
    if (
      this.hasAnyRole([
        'ROLE_DOCTOR',
        'ROLE_SURGEON',
        'ROLE_MIDWIFE',
        'ROLE_NURSE',
        'ROLE_LAB_SCIENTIST',
        'ROLE_LAB_TECHNICIAN',
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_DIRECTOR',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'bloodtype',
        label: 'Blood Bank',
        translationKey: 'NAV.TRANSFUSIONS',
        route: '/transfusions',
      });
    }
    // Mortality register. Gate mirrors the /mortality route guard, which mirrors
    // MortalityController's reader set.
    if (
      this.hasAnyRole([
        'ROLE_DOCTOR',
        'ROLE_SURGEON',
        'ROLE_MIDWIFE',
        'ROLE_NURSE',
        'ROLE_QUALITY_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'history_edu',
        label: 'Mortality register',
        translationKey: 'NAV.MORTALITY',
        route: '/mortality',
      });
    }
    // Microbiology workbench (P3 #19). Gate mirrors the /microbiology route
    // guard, which mirrors MicroCultureController.READ_ROLES.
    if (
      this.hasAnyRole([
        'ROLE_LAB_SCIENTIST',
        'ROLE_LAB_TECHNICIAN',
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_DIRECTOR',
        'ROLE_QUALITY_MANAGER',
        'ROLE_DOCTOR',
        'ROLE_NURSE',
        'ROLE_MIDWIFE',
        'ROLE_PHARMACIST',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'microbiology',
        label: 'Microbiology',
        translationKey: 'NAV.MICROBIOLOGY',
        route: '/microbiology',
      });
    }
    // Instrument outbox (P2 #17). Separate gate: the backend read set also
    // admits LAB_SCIENTIST and QUALITY_MANAGER, who are not in the
    // instruments/inventory block above — the route guard uses these roles.
    if (
      this.hasAnyRole([
        'ROLE_LAB_TECHNICIAN',
        'ROLE_LAB_SCIENTIST',
        'ROLE_LAB_MANAGER',
        'ROLE_LAB_DIRECTOR',
        'ROLE_QUALITY_MANAGER',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_SUPER_ADMIN',
      ])
    ) {
      items.push({
        icon: 'outbox',
        label: 'Instrument Outbox',
        translationKey: 'NAV.LAB_OUTBOX',
        route: '/lab-outbox',
      });
    }
    if (this.hasAnyRole(['ROLE_RECEPTIONIST', 'ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'])) {
      items.push({
        icon: 'space_dashboard',
        label: 'Front Desk',
        translationKey: 'NAV.FRONT_DESK',
        route: '/reception',
      });
    }
    // Duplicate-patient review. OUTSIDE the Front Desk gate above on purpose:
    // this entry's audience includes NURSE and DOCTOR, and nesting it inside a
    // receptionist/admin-only block meant its own roles list was never even
    // consulted for them — the 2026-08-21 reassessment found nurses and
    // doctors could not reach the panel at all, the second reachability
    // defect on this same surface. Roles mirror the RoleGuard on
    // 'reception/empi-candidates'.
    // QA D987: and only while the matcher is switched on; it answers 404 off.
    if (
      (this.empiStatus.enabled() === true || this.empiStatus.failed()) &&
      this.hasAnyRole([...EMPI_MATCHER_ROLES])
    ) {
      items.push({
        icon: 'join_inner',
        label: 'Duplicate Patients',
        translationKey: 'NAV.EMPI_CANDIDATES',
        route: '/reception/empi-candidates',
      });
    }

    // Doctor role: hide admin/nurse-specific entries for a cleaner sidebar
    const isDoctor = this.hasAnyRole(['ROLE_DOCTOR', 'ROLE_PHYSICIAN', 'ROLE_SURGEON']);
    const doctorHiddenRoutes = isDoctor
      ? new Set(['/nurse-station', '/scheduling', '/departments', '/staff'])
      : new Set<string>();

    return items.filter(
      (item) =>
        (!item.permission || this.permissions.hasPermission(item.permission)) &&
        (!item.roles || this.hasAnyRole(item.roles)) &&
        !doctorHiddenRoutes.has(item.route),
    );
  });

  /**
   * QA r65 D2777: a clinical workstation a super-admin cannot work in is not
   * listed in their sidebar (SUPER_ADMIN_HIDDEN_WORKSTATIONS says which, and
   * why). It stays in the nav model: the sidebar's search still finds it by
   * name, its page keeps its title, and a saved order still replays.
   */
  private leftOutOfSidebar(item: NavItem): boolean {
    return (
      this.roleContext.activeRole === 'ROLE_SUPER_ADMIN' &&
      SUPER_ADMIN_HIDDEN_WORKSTATIONS.has(item.route)
    );
  }

  private hasAnyRole(roles: string[]): boolean {
    const activeRole = this.roleContext.activeRole;
    if (activeRole) {
      // roleSatisfies applies doctor equivalence (role audit C2):
      // PHYSICIAN/SURGEON pass any gate that names ROLE_DOCTOR.
      return roleSatisfies(roles, activeRole);
    }
    return this.auth.hasAnyRole(roles);
  }

  private appendSuperAdminEntry(items: NavItem[]): void {
    // Use the same hasAnyRole helper the rest of baseNavItems relies on so the
    // sidebar respects the role the user picked at login. Using the raw role
    // list (isSuperAdmin) would surface this entry for a multi-role user who
    // selected a non-super active role and route them straight to /error/403.
    if (!this.hasAnyRole(['ROLE_SUPER_ADMIN'])) return;
    items.push({
      icon: 'admin_panel_settings',
      label: 'Super Admin',
      translationKey: 'NAV.SUPER_ADMIN',
      route: '/super-admin',
    });
    items.push({
      icon: 'cable',
      label: 'Integrations Health',
      translationKey: 'NAV.INTEGRATIONS_HEALTH',
      route: '/super-admin/integrations',
    });
    // Shipped with routes but no nav entry anywhere (2026-08-23 role audit):
    // the DLQ/replay console and the per-tenant cost panel were URL-only.
    items.push({
      icon: 'move_to_inbox',
      label: 'Integration Messages',
      translationKey: 'NAV.INTEGRATION_MESSAGES',
      route: '/super-admin/integration-messages',
    });
    // Says so on the page where the agents are off (every environment but dev).
    items.push({
      icon: 'monitoring',
      label: 'Live watch',
      translationKey: 'NAV.LIVE_WATCH',
      route: '/super-admin/watch',
    });
    // QA D876: the ADT auto-create defaults had a route and no menu entry
    // (SUPER_ADMIN only, as AdtIntakeProviderConfigController).
    items.push({
      icon: 'input',
      label: 'ADT intake',
      translationKey: 'NAV.ADT_INTAKE',
      wrapLabel: true,
      route: '/admin/adt-intake-configs',
    });
    items.push({
      icon: 'payments',
      label: 'Cost / Chargeback',
      translationKey: 'NAV.COST_CHARGEBACK',
      route: '/super-admin/cost',
    });
    // QA r65 D2777: « Recherche d'audit » is no longer a second sidebar entry
    // beside « Journaux d'audit »: the two audit screens are two tabs of one
    // entry (AuditTabsComponent on both pages).
    items.push({
      icon: 'emergency',
      label: 'Emergency Controls',
      translationKey: 'NAV.EMERGENCY_CONTROLS',
      route: '/super-admin/emergency',
    });
    items.push({
      icon: 'subscriptions',
      label: 'Subscriptions',
      translationKey: 'NAV.SUBSCRIPTIONS',
      route: '/super-admin/subscriptions',
    });
    items.push({
      icon: 'public',
      label: 'Data Residency',
      translationKey: 'NAV.DATA_RESIDENCY',
      route: '/super-admin/data-residency',
    });
    // Private pharmacies and laboratories: onboarding and verification (D5).
    items.push({
      icon: 'storefront',
      label: 'Provider Facilities',
      translationKey: 'NAV.PROVIDERS',
      route: '/super-admin/providers',
    });
  }

  /**
   * User-reordered nav items.
   * Rebuilt whenever the permission-filtered base list changes (e.g. when the
   * backend permission set arrives), with any saved order re-applied on top.
   */
  readonly hasPlanOverage = hasPlanOverage;
  readonly hospitalPlan = signal<HospitalPlan | null>(null);

  moduleNames(keys: string[]): string {
    return keys.map((key) => this.translate.instant(featureKeyTitleKey(key) ?? key)).join(', ');
  }

  navItems = signal<NavItem[]>([]);
  protected readonly networkModuleTitleKey = computed(() => {
    const explicit = this.scopeGate.moduleTitleKey();
    if (explicit) return explicit;
    const path = this.scopeGate.routePath();
    return (
      [...this.navItems()]
        .filter((item) => path === item.route || path.startsWith(item.route + '/'))
        .sort((a, b) => b.route.length - a.route.length)[0]?.translationKey ??
      'HOSPITAL_NETWORK.TITLE'
    );
  });

  /** The emergency-broadcast socket was opened by this shell (once). */
  private broadcastOpened = false;

  constructor() {
    // A support session does not sit behind a lock screen: when the screen
    // locks while one is open, it is ended and the super-admin signs in again.
    effect(() => {
      if (this.idle.locked() && this.impersonation.active()?.impersonating) {
        untracked(() => this.endSupportSessionAtLock());
      }
    });
    // Ask whether this session acts at a provider facility, again whenever
    // the scope changes or the session bootstrap resolves: the server answers
    // for the facility the request acts at. The nav switches to the provider
    // shell when it says so.
    effect(() => {
      this.roleContext.effectiveHospitalIdForRequest();
      this.roleContext.sessionResolved();
      this.roleContext.providerUser();
      untracked(() => this.providerContext.load().subscribe({ error: () => undefined }));
    });

    // QA D6007 (r94): whether the urgent-alert register opens for this doctor at the acting hospital.
    // Only a doctor's role asks: an administrator always reads it, every other role never does.
    effect(() => {
      const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
      this.roleContext.sessionResolved();
      const asks =
        !this.hasAnyRole(['ROLE_HOSPITAL_ADMIN']) &&
        this.hasAnyRole(['ROLE_DOCTOR', 'ROLE_PHYSICIAN', 'ROLE_SURGEON']);
      if (asks) {
        untracked(() => this.urgentRegister.load(hospitalId ?? null));
      }
    });

    effect((cleanup) => {
      const hospital = this.roleContext.effectiveHospitalIdForRequest();
      const admin = this.hasAnyRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']);
      this.hospitalPlan.set(null);
      if (!admin || !hospital || !this.roleContext.sessionResolved()) return;
      const details = this.http.get<HospitalPlan>('/me/hospital-plan').subscribe({
        next: (plan) => this.hospitalPlan.set(plan?.name ? plan : null),
        error: () => this.hospitalPlan.set(null),
      });
      cleanup(() => details.unsubscribe());
    });
    effect(() => {
      const base = this.baseNavItems();
      const saved = this.navOrder.load();
      this.navItems.set(saved ? this.navOrder.applyOrder(base, saved) : base);
      // QA r65 D2761: what this role can open, for every page that links to
      // another module (the dashboard's tiles and quick links).
      this.navAccess.publish(base.map((item) => item.route));
    });

    // MVP-7b: subscribe to /topic/emergency-broadcast so a super-admin
    // broadcast surfaces in the banner across every authenticated route. A
    // provider user may not subscribe to it (the server refuses), so the
    // socket is not opened for one, and not before the session bootstrap
    // has said which one the user is (after a hard refresh the flag is only
    // its initial false until then).
    effect(() => {
      if (
        this.broadcastOpened ||
        !this.roleContext.sessionResolved() ||
        this.roleContext.providerUser()
      ) {
        return;
      }
      this.broadcastOpened = true;
      untracked(() => this.emergencyBroadcast.connect());
    });
  }

  // ── Grouping and search ────────────────────────────────────────────────

  /** What the user has typed into the module search box. */
  navSearch = signal('');

  /**
   * The nav as rendered: ordered groups, each holding its items.
   *
   * <p>Every entry carries `flatIndex`, its position in `navItems()`. Reorder
   * — drag and Alt+Arrow alike — still operates on that flat array, because it
   * is what {@link NavOrderService} persists and what `applyOrder` replays.
   * Handing the template's group-relative `$index` to those handlers would
   * scramble the saved order the first time anyone dragged anything.
   *
   * <p>A group with no visible items is not rendered, so a heading never
   * stands over an empty space for a role that holds none of its modules.
   */
  navGroups = computed(() => {
    const query = this.navSearch().trim().toLowerCase();
    // Read so the list re-translates when the language changes; without it the
    // matched labels go stale against the rendered ones.
    this.currentLang();

    const entries = this.navItems()
      .map((item, flatIndex) => ({ item, flatIndex }))
      // QA r65 D2777: without a search, the workstations a super-admin cannot
      // work in are not listed; a search finds any module by its name.
      .filter(({ item }) =>
        query ? this.navItemMatches(item, query) : !this.leftOutOfSidebar(item),
      );

    return NAV_GROUP_IDS.map((id) => ({
      id,
      translationKey: navGroupTranslationKey(id),
      entries: entries.filter(({ item }) => navGroupForRoute(item.route) === id),
    })).filter((group) => group.entries.length > 0);
  });

  /** True when a search is active but nothing matched. */
  navSearchEmpty = computed(
    () => this.navSearch().trim().length > 0 && this.navGroups().length === 0,
  );

  /**
   * Matches on the translated label, and on the untranslated one too.
   *
   * <p>The second half is not redundant. These are English route names that
   * staff use verbally regardless of interface language — someone running the
   * portal in French still says "eMAR" and "MTM" — and the route itself is
   * matched for the same reason.
   */
  private navItemMatches(item: NavItem, query: string): boolean {
    const translated = item.translationKey
      ? this.translate.instant(item.translationKey)
      : item.label;
    return (
      String(translated).toLowerCase().includes(query) ||
      item.label.toLowerCase().includes(query) ||
      item.route.toLowerCase().includes(query)
    );
  }

  clearNavSearch(): void {
    this.navSearch.set('');
  }

  onNavSearchInput(event: Event): void {
    this.navSearch.set((event.target as HTMLInputElement).value);
  }

  /**
   * The flat index of the neighbouring item inside the same group, or null at
   * the group's edge.
   *
   * <p>Reorder is deliberately confined to a group. A move across the boundary
   * could not do what it appears to — the group comes from the route, not from
   * position, so the item would land visually where it started and the user
   * would be left pressing a key that does nothing.
   */
  private neighbourInGroup(flatIndex: number, direction: -1 | 1): number | null {
    const items = this.navItems();
    const current = items[flatIndex];
    if (!current) return null;
    const group = navGroupForRoute(current.route);

    for (let i = flatIndex + direction; i >= 0 && i < items.length; i += direction) {
      // An entry that is not listed is not a neighbour: swapping with it would move nothing on screen.
      if (navGroupForRoute(items[i].route) === group && !this.leftOutOfSidebar(items[i])) return i;
    }
    return null;
  }

  /** Whether two flat positions sit in the same group — the drop guard. */
  private sameGroup(a: number, b: number): boolean {
    const items = this.navItems();
    if (!items[a] || !items[b]) return false;
    return navGroupForRoute(items[a].route) === navGroupForRoute(items[b].route);
  }

  ngOnInit(): void {
    // A test double of matchMedia may carry no listener API.
    this.phoneQuery?.addEventListener?.('change', this.onPhoneQueryChange);
    this.userProfile.set(this.auth.getUserProfile());
    this.permissions.loadFromBackend();
    // QA D987: the duplicate-patient entry depends on the matcher being on.
    this.empiStatus.load();

    this.loadNotifications();
    this.loadUnreadMessages();
    this.idle.start();

    // MVP-4: hydrate the impersonation banner state on every shell mount so a
    // page refresh while impersonating re-paints the banner instead of
    // silently dropping it.
    this.impersonation.refreshActive().subscribe({ error: () => undefined });

    // P3 #23a: poll the persisted downtime state — unlike the broadcast,
    // this survives login/refresh, so late arrivals still see the banner.
    this.downtime.startPolling();

    const username = this.auth.getSubject();
    if (username) {
      this.notifService.connectWebSocket();
      this.notifSub = this.notifService.getNotificationStream().subscribe((n) => {
        this.recentNotifications.update((list) => [n, ...list].slice(0, 10));
        this.unreadCount.update((c) => c + 1);
      });
      this.readCountSub = this.notifService.getReadStream().subscribe(() => {
        this.unreadCount.update((c) => Math.max(0, c - 1));
      });
      this.notifService.getAllReadStream().subscribe(() => {
        this.unreadCount.set(0);
      });
    }
  }

  /**
   * v1.0 row 11: on every successful navigation, move focus to the
   * `<main id="main-content">` element. Without this, keyboard and
   * screen-reader users stay on whatever they clicked (a sidebar nav
   * link, a button in a list) and lose context. Angular does NOT do
   * this by default. See docs/ui/accessibility.md §4.
   */
  ngAfterViewInit(): void {
    this.routerSub = this.router.events
      .pipe(filter((e): e is NavigationEnd => e instanceof NavigationEnd))
      .subscribe(() => {
        const focusMain = () => this.mainContent?.nativeElement.focus({ preventScroll: true });
        // QA D1153: the open phone drawer keeps the page inert until this
        // render; <main> takes focus once it is reachable again (the drawer
        // then leaves focus where it is instead of sending it back to Menu).
        if (this.phoneDrawerOpen()) {
          this.sidebarCollapsed.set(true);
          afterNextRender(focusMain, { injector: this.injector });
          return;
        }
        if (isMobileViewport()) this.sidebarCollapsed.set(true);
        // queueMicrotask defers until after the new component has
        // rendered into the outlet so focus actually lands on the
        // freshly painted <main>, not the previous one.
        queueMicrotask(focusMain);
      });
  }

  ngOnDestroy(): void {
    this.phoneQuery?.removeEventListener?.('change', this.onPhoneQueryChange);
    this.notifSub?.unsubscribe();
    this.readCountSub?.unsubscribe();
    this.routerSub?.unsubscribe();
    this.notifService.disconnectWebSocket();
    // MVP-7b — release the emergency-broadcast STOMP socket on shell teardown.
    this.emergencyBroadcast.disconnect();
    this.downtime.stopPolling();
    this.idle.stop();
    // The next shell (another user after sign-out) publishes its own sidebar.
    this.navAccess.clear();
  }

  private loadNotifications(): void {
    // The bell previews the 10 newest (a preview: "see all" opens the list).
    this.notifService.getNotifications({ page: 0, size: 10 }).subscribe({
      next: (page) => this.recentNotifications.set(page.content),
    });
    // QA D1347: the badge is the server's count of unread notifications, not
    // the unread among the 10 newest (an 11th unread was never counted).
    this.notifService.getNotifications({ read: false, page: 0, size: 1 }).subscribe({
      next: (page) => this.unreadCount.set(page.totalElements ?? 0),
    });
  }

  /**
   * Unread messages for the topbar badge.
   *
   * <p>A failure resolves to zero rather than surfacing an error: this
   * runs on every shell mount for a decoration, and a toast about a
   * badge would be noise on top of whatever actually broke.
   */
  private loadUnreadMessages(): void {
    this.chatUnread.set(0);
    this.http
      .get<{ unreadCount: number }>('/chat/unread-count')
      .pipe(catchError(() => of({ unreadCount: 0 })))
      .subscribe((res) => this.chatUnread.set(res.unreadCount ?? 0));
  }

  // ── Drag-and-drop handlers ───────────────────────────────────

  onDragStart(event: DragEvent, index: number): void {
    this.dragIndex.set(index);
    // Required for Firefox
    event.dataTransfer?.setData('text/plain', String(index));
    if (event.dataTransfer) {
      event.dataTransfer.effectAllowed = 'move';
    }
  }

  onDragOver(event: DragEvent, index: number): void {
    event.preventDefault();
    if (event.dataTransfer) {
      event.dataTransfer.dropEffect = 'move';
    }
    this.dragOverIndex.set(index);
  }

  onDragLeave(): void {
    this.dragOverIndex.set(null);
  }

  onDrop(event: DragEvent, dropIndex: number): void {
    event.preventDefault();
    const fromIndex = this.dragIndex();
    if (fromIndex === null || fromIndex === dropIndex) {
      this.resetDrag();
      return;
    }
    // Refused across groups, for the same reason Alt+Arrow stops at the
    // boundary: the group is decided by the route, so the item would return to
    // where it was and the drag would read as a bug rather than a rule.
    if (!this.sameGroup(fromIndex, dropIndex)) {
      this.resetDrag();
      return;
    }
    this.moveNavItem(fromIndex, dropIndex);
    this.resetDrag();
  }

  onDragEnd(): void {
    this.resetDrag();
  }

  private resetDrag(): void {
    this.dragIndex.set(null);
    this.dragOverIndex.set(null);
  }

  /**
   * Shared reorder primitive used by both the mouse drag-drop and the
   * Alt+ArrowUp/Down keyboard alternative. Mutates the navItems signal
   * and persists the new order to localStorage via NavOrderService.
   * Caller is responsible for any focus restoration.
   */
  private moveNavItem(fromIndex: number, toIndex: number): void {
    this.navItems.update((items) => {
      const reordered = [...items];
      const [moved] = reordered.splice(fromIndex, 1);
      reordered.splice(toIndex, 0, moved);
      this.navOrder.save(reordered.map((i) => i.route));
      return reordered;
    });
  }

  /**
   * v1.0 row 11 finish — keyboard alternative to sidebar drag-reorder.
   *
   * `Alt+ArrowUp` swaps the focused nav item with the one above;
   * `Alt+ArrowDown` swaps it with the one below. The shortcut carries
   * a modifier so it doesn't collide with AZERTY key positions
   * (docs/ui/accessibility.md §5). After the swap, focus is restored
   * to the moved item at its new position so a clinician can keep
   * pressing the shortcut to walk the item across multiple slots.
   *
   * No-op (returns without preventDefault) when:
   * - Alt is not held — let the browser handle the keystroke normally.
   * - The arrow direction would push the item past either end —
   *   silently clamped so the user doesn't get a jarring blocked
   *   keystroke. Screen readers re-announce on the next focus change.
   */
  onNavKeydown(event: KeyboardEvent, index: number): void {
    if (!event.altKey) return;
    let direction: -1 | 1 | null = null;
    if (event.key === 'ArrowUp') direction = -1;
    else if (event.key === 'ArrowDown') direction = 1;
    if (direction === null) return;

    // Confined to the item's own group. Crossing the boundary would move the
    // item in the flat array without moving it on screen — the group comes
    // from the route, not from position — so the key would look broken.
    const toIndex = this.neighbourInGroup(index, direction);
    if (toIndex === null) {
      // Clamp at the group's edge. preventDefault still — we don't want the
      // browser scrolling the viewport while the user holds Alt+Arrow.
      event.preventDefault();
      return;
    }

    event.preventDefault();
    event.stopPropagation();

    // Capture the moved item's route BEFORE the swap. After the
    // signal mutation Angular re-renders the @for, but the
    // ViewChildren QueryList is keyed by encounter order, not DOM
    // order — reading it post-swap and indexing into `toIndex` lands
    // on a stale ElementRef whose underlying DOM node is no longer
    // at that position. Querying by `routerLink` after the next
    // animation frame is robust to whichever way Angular chooses to
    // reuse / recreate nodes.
    const movingItem = this.navItems()[index];

    this.moveNavItem(index, toIndex);

    // requestAnimationFrame defers past Angular's CD pass. queueMicrotask
    // is too early — the new DOM hasn't been painted yet, and
    // focus() against a detached node falls back to <body>. The first
    // attempt of this handler used queueMicrotask + a ViewChildren
    // index lookup; both were fragile under Angular signals where
    // change detection isn't synchronous with the signal write.
    requestAnimationFrame(() => {
      const escapedRoute = CSS.escape(movingItem.route);
      const moved = document.querySelector<HTMLAnchorElement>(
        `.sidebar-nav .nav-item[href$="${escapedRoute}"]`,
      );
      moved?.focus({ preventScroll: false });
    });
  }

  // ── Other handlers ───────────────────────────────────────────

  toggleSidebar(): void {
    this.sidebarPointerId = null;
    this.sidebarResizing.set(false);
    this.sidebarCollapsed.update((v) => !v);
  }

  /** The mobile drawer's backdrop: a tap outside the drawer closes it. */
  closeSidebar(): void {
    this.sidebarCollapsed.set(true);
  }

  /**
   * QA D1125: Escape inside the phone drawer closes it and gives focus back to
   * the menu button (the drawer is hidden, so focus would fall to the page).
   * On a wide screen the expanded sidebar is not an overlay: Escape leaves it.
   */
  closeSidebarFromKeyboard(): void {
    if (this.sidebarCollapsed() || !isMobileViewport()) return;
    // appDrawerDialog gives focus back to the Menu button that opened the drawer.
    this.sidebarCollapsed.set(true);
  }

  toggleProfileMenu(): void {
    this.profileMenuOpen.update((v) => !v);
    if (this.profileMenuOpen()) {
      this.notifPanelOpen.set(false);
    }
  }

  toggleNotifications(): void {
    this.notifPanelOpen.update((v) => !v);
    if (this.notifPanelOpen()) {
      this.profileMenuOpen.set(false);
    }
  }

  onNotifItemClick(n: Notification): void {
    if (!n.read) {
      n.read = true;
      this.recentNotifications.update((list) => [...list]);
      this.notifService.markAsReadAndNotify(n.id);
    }
    this.closeOverlays();
    this.router.navigate(['/notifications']);
  }

  markAllNotificationsRead(): void {
    this.notifService.markAllReadAndNotify().subscribe({
      next: () => {
        this.recentNotifications.update((list) => list.map((n) => ({ ...n, read: true })));
      },
    });
  }

  closeOverlays(): void {
    this.profileMenuOpen.set(false);
    this.notifPanelOpen.set(false);
  }

  logout(): void {
    // Offline phase 1: sets of vital signs still on this device are the reader's to decide on.
    if (this.offlineQueue.items().length > 0) {
      void this.signOutWithWaitingCaptures();
      return;
    }
    this.signOut();
  }

  private signOut(): void {
    this.permissions.clear();
    clearReportedSilent403s();
    this.auth.logout();
    this.router.navigateByUrl('/login');
  }

  /**
   * Offline phase 1: the reader signs out while sets of vital signs wait on this device. They are
   * sent first when the connection allows; for any that remain the reader is asked, since a
   * sign-out deletes them from the device. « Rester connecté » keeps the session and the sets.
   */
  private async signOutWithWaitingCaptures(): Promise<void> {
    if (this.offlineQueue.pendingCount() > 0 && this.connectivity.state() === 'online') {
      // A pass that fails changes nothing here: what is left is counted below.
      await this.offlineQueue.sync().catch(() => undefined);
    }
    // Only the sets the reader was shown, and agreed to lose, are deleted. One that reached the
    // device since (a save that was still being stored, another tab) is asked about again.
    let shown: string[] = [];
    for (;;) {
      const waiting = this.offlineQueue.items().map((item) => item.id);
      if (waiting.some((id) => !shown.includes(id))) {
        shown = waiting;
        const confirmed = await this.confirmService.ask({
          titleKey: 'OFFLINE.SIGN_OUT.TITLE',
          messageKey: pluralKey('OFFLINE.SIGN_OUT.MESSAGE', shown.length),
          params: { count: shown.length },
          confirmKey: 'OFFLINE.SIGN_OUT.CONFIRM',
          dismissKey: 'OFFLINE.SIGN_OUT.STAY',
        });
        if (!confirmed) return;
      }
      // From here no new set is kept on this device; the ones being stored are waited for, and
      // the device is read again.
      const release = this.offlineQueue.holdCaptures();
      await this.offlineQueue.settled();
      await this.offlineQueue.refresh();
      if (this.offlineQueue.items().some((item) => !shown.includes(item.id))) {
        release();
        continue;
      }
      // The session ends whatever the device's storage answers: on a shared computer a sign-out
      // that was confirmed always signs out. A cleanup that failed is said, not hidden.
      try {
        await this.offlineQueue.wipeOwn(shown);
      } catch {
        this.toast.error(this.translate.instant('OFFLINE.SIGN_OUT.CLEANUP_FAILED'));
      } finally {
        release();
        this.signOut();
      }
      return;
    }
  }

  /** Called when user clicks "Sign out instead" on the lock screen */
  onLockScreenSignOut(): void {
    // Offline phase 1: whoever stands at a locked screen may not be the author of what waits on
    // this device. Nothing is asked and nothing is deleted: the session ends, and the sets stay,
    // unreadable, for their author's next sign-in (as with « switch user »).
    this.tearDownAndRedirect();
  }

  /** Called when a different person wants to sign in from the lock screen */
  onSwitchUser(): void {
    this.tearDownAndRedirect();
  }

  /**
   * D2001: the lock screen hit the account lockout (423). The server already
   * revoked the session; sign out here too and say why on the sign-in page.
   */
  onLockScreenLockedOut(): void {
    this.tearDownAndRedirect({ reason: 'locked' });
  }

  /**
   * Another account signed in from this browser while the screen was locked:
   * this tab's session ends locally; the server session is the other tab's.
   */
  onLockScreenAccountChanged(): void {
    this.tearDownAndRedirect(undefined, true);
  }

  /** Review of #1742: the support session being ended at the lock, so a later one is still ended at its lock. */
  private endingSupportSession: number | null = null;

  private endSupportSessionAtLock(): void {
    const session = this.impersonation.currentSupportSession();
    if (session === null || this.endingSupportSession === session) return;
    this.endingSupportSession = session;
    this.impersonation.stop().subscribe({
      next: () => this.tearDownAndRedirect(),
      error: () => {
        this.impersonation.forceStop(session);
        this.tearDownAndRedirect();
      },
      // No answer: a sign-out ended it (the sign-out already tore down; it can fire inside logout() itself), or a
      // newer support session started. Nothing more runs here.
    });
  }

  /** Shared tear-down: stop idle, log out, redirect to login */
  private tearDownAndRedirect(queryParams?: { reason: string }, localOnly = false): void {
    // The lock is forgotten; the page behind it stays out of the document.
    this.idle.release();
    this.idle.stop();
    this.permissions.clear();
    clearReportedSilent403s();
    if (localOnly) this.auth.endLocalSession();
    else this.auth.logout();
    if (queryParams) {
      void this.router.navigate(['/login'], { queryParams });
    } else {
      this.router.navigateByUrl('/login');
    }
  }

  dismissToast(id: number): void {
    this.toast.dismiss(id);
  }

  onLangSelect(event: Event): void {
    void this.switchLang((event.target as HTMLSelectElement).value);
  }

  async switchLang(lang: string): Promise<void> {
    if (await switchLanguage(lang, this.translate, this.confirmService)) {
      this.currentLang.set(storedLang());
    }
  }
}
