import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';

import { AnalyticsComponent } from './analytics';
import { DashboardService, PlatformAnalytics } from '../services/dashboard.service';
import { RoleContextService } from '../core/role-context.service';
import { HospitalService } from '../services/hospital.service';
import { resetStoredLangForTests } from '../shared/i18n/app-locale';
import {
  DEFAULT_HOSPITAL_TIME_ZONE,
  HospitalTimeZoneService,
} from '../shared/hospital-time-zone.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The eight stat cards carried their English inline (`label: 'Total
 * Patients'`) and the template rendered it verbatim, so this dashboard was
 * English in every locale while the charts beside it were translated; the
 * by-status breakdowns rendered the backend enum key itself.
 *
 * The fix has two halves — a key on the model AND a pipe in the template — so
 * these cases assert through the rendered DOM. An earlier version of this spec
 * read the signals off the class and stayed green when `| translate` was
 * deleted, which is half a test for a two-part fix.
 */
function analytics(overrides: Partial<PlatformAnalytics> = {}): PlatformAnalytics {
  return {
    totalPatients: 12,
    totalEncounters: 7,
    totalAppointments: 30,
    totalInvoices: 4,
    totalLabOrders: 9,
    totalPrescriptions: 5,
    totalUsers: 21,
    activeHospitals: 3,
    appointmentTrend: [],
    encounterTrend: [],
    patientRegistrationTrend: [],
    appointmentsByStatus: { SCHEDULED: 2, COMPLETED: 1 },
    encountersByStatus: { IN_PROGRESS: 1 },
    invoicesByStatus: { PAID: 1 },
    departmentUtilization: [],
    hospitalMetrics: [],
    ...overrides,
  };
}

describe('AnalyticsComponent', () => {
  let fixture: ComponentFixture<AnalyticsComponent>;
  let component: AnalyticsComponent;
  let dashboard: jasmine.SpyObj<DashboardService>;
  let translate: TranslateService;
  let hospitalTimeZone: ReturnType<typeof signal<string>>;

  const textOf = (selector: string) =>
    fixture.debugElement
      .queryAll(By.css(selector))
      .map((el) => el.nativeElement.textContent.trim());

  beforeEach(() => {
    hospitalTimeZone = signal(DEFAULT_HOSPITAL_TIME_ZONE);
    dashboard = jasmine.createSpyObj<DashboardService>('DashboardService', [
      'getAnalytics',
      'getKpiDashboard',
    ]);
    dashboard.getAnalytics.and.returnValue(of(analytics()));
    // The page embeds <app-kpi-cards>, which fetches on its own.
    dashboard.getKpiDashboard.and.returnValue(throwError(() => new Error('not under test')));

    TestBed.configureTestingModule({
      imports: [AnalyticsComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: DashboardService, useValue: dashboard },
        // The scope chip names the selected hospital; no request leaves the bed.
        { provide: HospitalService, useValue: { getById: () => of({ id: 'h1', name: 'H1' }) } },
        { provide: HospitalTimeZoneService, useValue: { timeZone: hospitalTimeZone } },
      ],
    });
    translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    // Only the values under test; ngx-translate echoes the key for the rest,
    // which is exactly what a missing key does on screen.
    translate.setTranslation('fr', {
      ANALYTICS: {
        APPOINTMENTS: 'Rendez-vous',
        CARD: { TOTAL_PATIENTS: 'Total des patients', ACTIVE_HOSPITALS: 'Hôpitaux actifs' },
      },
      COMMON: { LABEL: { PRESCRIPTIONS: 'Ordonnances', USERS: 'Utilisateurs' } },
      PORTAL: {
        ENUM: {
          APPOINTMENT_STATUS: { SCHEDULED: 'Planifié', COMPLETED: 'Terminé' },
          ENCOUNTER_STATUS: { IN_PROGRESS: 'En cours' },
          INVOICE_STATUS: { PAID: 'Payée' },
        },
      },
    });

    fixture = TestBed.createComponent(AnalyticsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('renders the card labels in French, not the key and not English', () => {
    const labels = textOf('.stat-label');
    expect(labels.length).toBe(8);
    expect(labels).toContain('Total des patients');
    expect(labels).toContain('Hôpitaux actifs');
    expect(labels).toContain('Rendez-vous');
    // The two labels the dashboard and super-admin screens share, keyed once
    // under COMMON.LABEL rather than once per screen.
    expect(labels).toContain('Ordonnances');
    expect(labels).toContain('Utilisateurs');
    // The two halves of the regression: raw English, or an unpiped key path.
    expect(labels).not.toContain('Total Patients');
    expect(labels).not.toContain('ANALYTICS.CARD.TOTAL_PATIENTS');
  });

  it('uses the selected hospital zone for instants but keeps calendar dates unchanged', () => {
    const previous = localStorage.getItem('lang');
    try {
      localStorage.setItem('lang', 'fr');
      resetStoredLangForTests();
      hospitalTimeZone.set('America/New_York');
      expect(component.shortDate('2026-11-25T00:30:00Z')).toBe('24/11');
      expect(component.shortDate('2026-11-25')).toBe('25/11');
      hospitalTimeZone.set('Pacific/Auckland');
      expect(component.shortDate('2026-11-25T23:30:00Z')).toBe('26/11');
    } finally {
      if (previous === null) localStorage.removeItem('lang');
      else localStorage.setItem('lang', previous);
      resetStoredLangForTests();
    }
  });

  it('every stat card carries an i18n key, never prose', () => {
    for (const card of component.statCards()) {
      expect(card.labelKey).toMatch(/^[A-Z][A-Z0-9_]*(\.[A-Z][A-Z0-9_]*)+$/);
    }
  });

  it('the cards show the figures the API sent', () => {
    expect(textOf('.stat-value')).toContain('12');
    expect(textOf('.stat-value')).toContain('3');
  });

  it('runs the by-status rows through the pipe while the colour keeps the raw value', () => {
    expect(textOf('.status-label')).toEqual(['Planifié', 'Terminé', 'En cours', 'Payée']);
    // statusColor() is handed the untranslated token; translating it upstream
    // would break the pill colour and the pipe in one move.
    expect(component.appointmentsByStatus().map((r) => r.label)).toEqual([
      'SCHEDULED',
      'COMPLETED',
    ]);
  });

  it('renders trend dates in the selected language without shifting the day', () => {
    const previous = localStorage.getItem('lang');
    try {
      localStorage.setItem('lang', 'fr');
      resetStoredLangForTests();
      expect(component.shortDate('2026-11-25')).toBe('25/11');
      expect(component.shortDate('2026-11-25T00:30:00Z')).toBe('25/11');
      localStorage.setItem('lang', 'en');
      resetStoredLangForTests();
      expect(component.shortDate('2026-11-25')).toBe('11/25');
    } finally {
      if (previous === null) localStorage.removeItem('lang');
      else localStorage.setItem('lang', previous);
      resetStoredLangForTests();
    }
  });

  it('renders no cards when the analytics call fails', () => {
    dashboard.getAnalytics.and.returnValue(throwError(() => new Error('boom')));
    const failed = TestBed.createComponent(AnalyticsComponent);
    failed.detectChanges();
    expect(failed.componentInstance.statCards()).toEqual([]);
    expect(failed.componentInstance.loading()).toBeFalse();
  });

  it('gives every status of a legend its own colour', () => {
    dashboard.getAnalytics.and.returnValue(
      of(
        analytics({
          // The owner's legend: « Arrivé(e) » and « En attente » were both grey, « Terminé » and
          // « Planifié » both green.
          appointmentsByStatus: {
            CHECKED_IN: 25,
            COMPLETED: 16,
            CANCELLED: 8,
            SCHEDULED: 6,
            PENDING: 1,
          },
        }),
      ),
    );
    const page = TestBed.createComponent(AnalyticsComponent);
    page.detectChanges();
    const card = (page.nativeElement as HTMLElement).querySelector('.breakdown-grid .card');
    const dots = Array.from(card?.querySelectorAll<HTMLElement>('.status-dot') ?? []).map(
      (dot) => dot.style.background,
    );
    expect(dots.length).toBe(5);
    expect(dots.every(Boolean)).toBeTrue();
    expect(new Set(dots).size).toBe(5);
  });

  it('puts the hospital selector above the indicators that need one, and reloads them on a pick', () => {
    const roles = TestBed.inject(RoleContextService);
    roles.setRoles(['ROLE_SUPER_ADMIN']);
    roles.enableGlobalView();
    const page = TestBed.createComponent(AnalyticsComponent);
    page.detectChanges();
    const root = page.nativeElement as HTMLElement;
    const chip = root.querySelector('[data-testid="hospital-scope-chip"]');
    const cards = root.querySelector('app-kpi-cards');
    expect(chip).not.toBeNull();
    expect(cards).not.toBeNull();
    expect(chip!.compareDocumentPosition(cards!) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();

    const before = dashboard.getKpiDashboard.calls.count();
    roles.scopeToHospital('h1');
    page.detectChanges();
    expect(dashboard.getKpiDashboard.calls.count()).toBe(before + 1);
    roles.enableGlobalView();
    roles.setRoles([]);
  });
});
