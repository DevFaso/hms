import {
  Component,
  OnInit,
  inject,
  signal,
  computed,
  effect,
  input,
  untracked,
  ChangeDetectionStrategy,
} from '@angular/core';

import { TranslatePipe } from '@ngx-translate/core';

import { DashboardService, KpiDashboard } from '../../services/dashboard.service';
import { KpiSparklineComponent } from './kpi-sparkline.component';
import { currentLocale, frenchFirst } from '../../shared/i18n/app-locale';
import { localDateString, serverDateOrInstant } from '../../shared/date-utils';
import { displayTimeZone } from '../../shared/hospital-clock';

interface KpiSub {
  key: string;
  params?: Record<string, number>;
}

interface KpiCard {
  /** Translation key prefix; the template appends ".label" and ".help". */
  i18nKey: string;
  /** Formatted main value (or em-dash if no sample). */
  display: string;
  /**
   * Secondary line, as a translation key and its parameters (QA D866: it was
   * English text built here, "no data in window", in every language).
   */
  sub: KpiSub;
  /** Material-icons name. */
  icon: string;
  /** Card accent color. */
  color: string;
  /** Card pale background. */
  bg: string;
  /** Optional median line shown under the main value (door-to-doctor only today). */
  median?: string;
  /** Sparkline series (one number per day in the window, or undefined for no data). */
  series: (number | null | undefined)[];
}

/**
 * Three-card KPI rollup component for the row-32 dashboard (with
 * follow-on additions).
 *
 * <p>Foundation pass rendered avg/percent only; the row-32 follow-on
 * adds (a) a P50 median sub-line under door-to-doctor and (b) an
 * inline-SVG sparkline per card driven by the new `withTrends=true`
 * service flag. No chart library is introduced — the sparkline lives
 * in {@code KpiSparklineComponent} as plain SVG.
 *
 * <p>Keyboard contract (per docs/ui/accessibility.md): cards are
 * focusable in source order; the screen-reader name comes from the
 * translation key, the value is announced as the secondary text, and
 * the sparkline announces "<label> trend, N points" via its own
 * aria-label.
 */
@Component({
  selector: 'app-kpi-cards',
  standalone: true,
  imports: [TranslatePipe, KpiSparklineComponent],
  templateUrl: './kpi-cards.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './kpi-cards.component.scss',
})
export class KpiCardsComponent implements OnInit {
  private readonly dashboardService = inject(DashboardService);

  /** Default lookback window: 30 days ending today (inclusive). */
  private static readonly DEFAULT_WINDOW_DAYS = 30;

  loading = signal(true);
  dashboard = signal<KpiDashboard | null>(null);

  cards = computed<KpiCard[]>(() => {
    const d = this.dashboard();
    if (!d) return [];
    const trend = d.trend ?? [];
    // QA D6307 (r94): with no hospital in scope the server computes none of the three (an empty rollup), while
    // the page's totals beside them are the platform's: « Aucun rendez-vous sur la période » sat under « 56
    // rendez-vous ». The card says why it is empty instead.
    const unscoped = !d.hospitalId;
    const pick: KpiSub = { key: 'ANALYTICS.KPI.PICK_HOSPITAL' };

    return [
      {
        i18nKey: 'ANALYTICS.KPI.DOOR_TO_DOCTOR',
        display: this.formatMinutes(d.doorToDoctor?.averageMinutes),
        sub: unscoped ? pick : this.formatSampleSize(d.doorToDoctor?.sampleSize),
        icon: 'timer',
        color: '#23b79c',
        bg: '#e6f4f1',
        median: this.formatMedian(d.doorToDoctor?.medianMinutesEstimate),
        series: trend.map((p) => p.doorToDoctorAverageMinutes),
      },
      {
        i18nKey: 'ANALYTICS.KPI.DISPENSE_LEAD_TIME',
        display: this.formatMinutes(d.dispenseLeadTime?.averageMinutes),
        sub: unscoped ? pick : this.formatSampleSize(d.dispenseLeadTime?.sampleSize),
        icon: 'local_pharmacy',
        color: '#8b5cf6',
        bg: '#f5f3ff',
        series: trend.map((p) => p.dispenseLeadTimeAverageMinutes),
      },
      {
        i18nKey: 'ANALYTICS.KPI.NO_SHOW_RATE',
        display: this.formatPercent(d.noShowRate?.rate),
        sub: unscoped ? pick : this.formatNoShowSub(d.noShowRate),
        icon: 'event_busy',
        color: '#ef4444',
        bg: '#fef2f2',
        // No-show rate sparkline is plotted as a percent (rate × 100)
        // so its visual range matches the card's main metric.
        series: trend.map((p) => (p.noShowRate != null ? p.noShowRate * 100 : p.noShowRate)),
      },
    ];
  });

  /**
   * The hospital the page is scoped to ('' on the platform view). The request itself is scoped by
   * the session; this input only tells the cards that the scope changed, so they fetch again.
   */
  readonly scope = input('');
  private loadedScope: string | null = null;
  private request = 0;

  constructor() {
    effect(() => {
      const scope = this.scope();
      if (this.loadedScope === null || this.loadedScope === scope) return;
      untracked(() => this.load());
    });
  }

  ngOnInit(): void {
    this.load();
  }

  private load(): void {
    this.loadedScope = this.scope();
    this.loading.set(true);
    const today = new Date();
    const start = new Date(today);
    start.setDate(start.getDate() - (KpiCardsComponent.DEFAULT_WINDOW_DAYS - 1));

    const from = this.toIsoDate(start);
    const to = this.toIsoDate(today);

    // An answer for a hospital the reader has since left is dropped.
    const request = ++this.request;
    this.dashboardService.getKpiDashboard(from, to, true).subscribe({
      next: (d) => {
        if (request !== this.request) return;
        this.dashboard.set(d ?? null);
        this.loading.set(false);
      },
      error: () => {
        if (request !== this.request) return;
        this.dashboard.set(null);
        this.loading.set(false);
      },
    });
  }

  formatWindowDate(value: string): string {
    return frenchFirst(
      new Intl.DateTimeFormat(currentLocale(), {
        day: 'numeric',
        month: 'short',
        year: 'numeric',
        // r100: an instant reads in the hospital's zone; a bare calendar day keeps its day.
        timeZone: value.includes('T') ? displayTimeZone() : undefined,
      }).format(serverDateOrInstant(value)),
      currentLocale(),
    );
  }

  private toIsoDate(d: Date): string {
    return localDateString(d);
  }

  private formatMinutes(value: number | undefined): string {
    if (value == null || !Number.isFinite(value)) return '—';
    return `${Math.round(value)} min`;
  }

  private formatMedian(value: number | undefined): string | undefined {
    if (value == null || !Number.isFinite(value)) return undefined;
    return `${Math.round(value)} min`;
  }

  private formatPercent(value: number | undefined): string {
    if (value == null || !Number.isFinite(value)) return '—';
    return new Intl.NumberFormat(currentLocale(), {
      style: 'percent',
      minimumFractionDigits: 1,
      maximumFractionDigits: 1,
    }).format(value);
  }

  private formatSampleSize(n: number | undefined): KpiSub {
    const v = n ?? 0;
    return v === 0
      ? { key: 'ANALYTICS.KPI.NO_DATA_IN_WINDOW' }
      : { key: 'ANALYTICS.KPI.SAMPLE_SIZE', params: { count: v } };
  }

  private formatNoShowSub(no: KpiDashboard['noShowRate'] | undefined): KpiSub {
    if (!no || no.totalAppointments === 0)
      return { key: 'ANALYTICS.KPI.NO_APPOINTMENTS_IN_WINDOW' };
    return {
      key: 'ANALYTICS.KPI.NO_SHOW_RATIO',
      params: { noShow: no.noShowCount, total: no.totalAppointments },
    };
  }
}
