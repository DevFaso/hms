import {
  Component,
  inject,
  OnInit,
  signal,
  computed,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslateModule } from '@ngx-translate/core';
import {
  DashboardService,
  PlatformAnalytics,
  TrendPoint,
  DepartmentUtilization,
  HospitalMetric,
} from '../services/dashboard.service';
import { KpiCardsComponent } from './kpi-cards/kpi-cards.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { serverInstant } from '../shared/date-utils';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { currentLocale } from '../shared/i18n/app-locale';
import { HospitalTimeZoneService } from '../shared/hospital-time-zone.service';
import { RoleContextService } from '../core/role-context.service';
import { HospitalScopeChipComponent } from '../shared/hospital-scope-chip/hospital-scope-chip.component';
import { statusColor } from './status-colors';

interface StatCard {
  /** i18n key, not text: the cards are rendered with | translate. */
  labelKey: string;
  value: number;
  icon: string;
  color: string;
  bg: string;
}

@Component({
  selector: 'app-analytics',
  standalone: true,
  imports: [
    MeasurePipe,
    CommonModule,
    TranslateModule,
    KpiCardsComponent,
    EnumLabelPipe,
    HospitalScopeChipComponent,
  ],
  templateUrl: './analytics.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './analytics.scss',
})
export class AnalyticsComponent implements OnInit {
  private readonly dashboardService = inject(DashboardService);
  private readonly hospitalTimeZone = inject(HospitalTimeZoneService);
  private readonly roleContext = inject(RoleContextService);

  loading = signal(true);
  analytics = signal<PlatformAnalytics | null>(null);

  statCards = computed<StatCard[]>(() => {
    const a = this.analytics();
    if (!a) return [];
    return [
      {
        labelKey: 'ANALYTICS.CARD.TOTAL_PATIENTS',
        value: a.totalPatients,
        icon: 'people',
        color: '#23b79c',
        bg: '#e6f4f1',
      },
      {
        labelKey: 'ANALYTICS.APPOINTMENTS',
        value: a.totalAppointments,
        icon: 'calendar_month',
        color: '#8b5cf6',
        bg: '#f5f3ff',
      },
      {
        labelKey: 'ANALYTICS.ENCOUNTERS',
        value: a.totalEncounters,
        icon: 'medical_services',
        color: '#10b981',
        bg: '#ecfdf5',
      },
      {
        labelKey: 'ANALYTICS.CARD.INVOICES',
        value: a.totalInvoices,
        icon: 'receipt_long',
        color: '#f59e0b',
        bg: '#fffbeb',
      },
      {
        labelKey: 'ANALYTICS.CARD.LAB_ORDERS',
        value: a.totalLabOrders,
        icon: 'science',
        color: '#ef4444',
        bg: '#fef2f2',
      },
      {
        labelKey: 'COMMON.LABEL.PRESCRIPTIONS',
        value: a.totalPrescriptions,
        icon: 'medication',
        color: '#06b6d4',
        bg: '#ecfeff',
      },
      {
        labelKey: 'COMMON.LABEL.USERS',
        value: a.totalUsers,
        icon: 'group',
        color: '#6366f1',
        bg: '#eef2ff',
      },
      {
        labelKey: 'ANALYTICS.CARD.ACTIVE_HOSPITALS',
        value: a.activeHospitals,
        icon: 'local_hospital',
        color: '#ec4899',
        bg: '#fdf2f8',
      },
    ];
  });

  appointmentTrend = computed<TrendPoint[]>(() => this.analytics()?.appointmentTrend ?? []);

  appointmentsByStatus = computed<{ label: string; value: number; pct: number }[]>(() => {
    const map = this.analytics()?.appointmentsByStatus ?? {};
    const total = Object.values(map).reduce((s, v) => s + v, 0) || 1;
    return Object.entries(map).map(([label, value]) => ({
      label,
      value,
      pct: Math.round((value / total) * 100),
    }));
  });

  encountersByStatus = computed<{ label: string; value: number; pct: number }[]>(() => {
    const map = this.analytics()?.encountersByStatus ?? {};
    const total = Object.values(map).reduce((s, v) => s + v, 0) || 1;
    return Object.entries(map).map(([label, value]) => ({
      label,
      value,
      pct: Math.round((value / total) * 100),
    }));
  });

  invoicesByStatus = computed<{ label: string; value: number; pct: number }[]>(() => {
    const map = this.analytics()?.invoicesByStatus ?? {};
    const total = Object.values(map).reduce((s, v) => s + v, 0) || 1;
    return Object.entries(map).map(([label, value]) => ({
      label,
      value,
      pct: Math.round((value / total) * 100),
    }));
  });

  departmentUtil = computed<DepartmentUtilization[]>(
    () => this.analytics()?.departmentUtilization ?? [],
  );

  hospitalMetrics = computed<HospitalMetric[]>(() => this.analytics()?.hospitalMetrics ?? []);

  maxTrend = computed(() => {
    const pts = this.appointmentTrend();
    return Math.max(1, ...pts.map((p) => p.count));
  });

  ngOnInit(): void {
    this.dashboardService.getAnalytics(14).subscribe({
      next: (data) => {
        this.analytics.set(data);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  /** One colour per status within a legend: see status-colors.ts. */
  readonly statusColor = statusColor;

  /**
   * The hospital the indicators are computed for. The three operational cards exist per hospital
   * only, so they are fetched again when the super-admin picks another one above.
   */
  readonly scopeKey = computed(() => this.roleContext.effectiveHospitalIdForRequest() ?? '');

  barHeight(count: number): string {
    return `${Math.max(4, (count / this.maxTrend()) * 100)}%`;
  }

  shortDate(dateStr: string): string {
    const d = serverInstant(dateStr);
    return new Intl.DateTimeFormat(currentLocale(), {
      day: 'numeric',
      month: 'numeric',
      timeZone: /^\d{4}-\d{2}-\d{2}$/.test(dateStr) ? 'UTC' : this.hospitalTimeZone.timeZone(),
    }).format(d);
  }
}
