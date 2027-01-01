import {
  Component,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  DiagnosisSlice,
  HospitalOption,
  MorbidityDashboard,
  MorbidityPeriodType,
  MorbidityService,
} from './morbidity.service';
import { DiagnosisBarsComponent, diseaseLabel } from './diagnosis-bars/diagnosis-bars.component';
import { HospitalVisitsComponent } from './hospital-visits/hospital-visits.component';
import { ToastService } from '../core/toast.service';
import { csvCell } from '../pharmacy/stock-consumption';
import { saveBlob } from '../shared/download-file';
import { frenchFirst } from '../shared/i18n/app-locale';
import { PluralPipe } from '../shared/i18n/plural';
import { localDateString } from '../shared/date-utils';
import { LocalDayService } from '../shared/local-day.service';

/**
 * Disease surveillance: the diagnoses recorded most in a given month.
 *
 * <p>Scope comes from the BACKEND. QA D4087 (r82): the hospital selector
 * only lists what the server offers (`hospitalOptions`: none for a
 * scoped caller, who reads the hospital acted at), and the server refuses any other; a week view (ISO week)
 * sits beside the month; listed diseases are grouped and the ones reported
 * immediately are flagged; « Exporter » downloads the counts shown (CSV,
 * aggregate only, never a patient row). A hospital admin gets their own facility;
 * an unscoped super-admin additionally gets `byHospital`, which is what
 * answers "malaria is highest at A, cholera at B".
 *
 * <p>The page renders whichever it receives rather than branching on the
 * user's role locally: the server is the authority on scope, and mirroring
 * that decision in the client would be a second place for it to drift.
 */
@Component({
  selector: 'app-morbidity',
  standalone: true,
  imports: [
    FormsModule,
    TranslatePipe,
    DiagnosisBarsComponent,
    HospitalVisitsComponent,
    PluralPipe,
  ],
  templateUrl: './morbidity.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './morbidity.scss',
})
export class MorbidityComponent implements OnInit {
  private readonly morbidityService = inject(MorbidityService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly localDay = inject(LocalDayService);

  /** Oldest month the backend will serve (it rejects beyond 36 months). */
  private static readonly MAX_MONTHS_BACK = 36;

  data = signal<MorbidityDashboard | null>(null);
  loading = signal(false);
  failed = signal(false);
  /** Selected month as yyyy-MM — the same shape the API takes. */
  month = signal<string>(MorbidityComponent.currentMonth());
  /** QA D4087: month or ISO week. */
  periodType = signal<MorbidityPeriodType>('MONTH');
  /** QA D4087: the Monday (yyyy-MM-dd, local calendar) of the selected ISO week. */
  weekStart = signal<string>(MorbidityComponent.mondayOf(new Date()));
  /** QA D4087: the hospital chosen in the selector; null = the page's own scope. */
  hospitalId = signal<string | null>(null);
  /**
   * The hospitals offered. Kept from the last answer that offered any: a super-admin's choices come
   * from the network view, which a narrowed answer no longer carries.
   */
  hospitalOptions = signal<HospitalOption[]>([]);

  /** Rows flagged « déclaration immédiate » with at least one case, network or hospital. */
  readonly notifiableRows = computed<DiagnosisSlice[]>(() =>
    (this.data()?.overall ?? []).filter((s) => s.immediatelyNotifiable && s.count > 0),
  );

  readonly isNetwork = computed(() => this.data()?.scope === 'NETWORK');
  readonly hasBreakdown = computed(() => (this.data()?.byHospital?.length ?? 0) > 0);

  /** Disable "next" once the selected month (or week) reaches the current one. */
  readonly atLatestMonth = computed(() => {
    // The reader's today, live: open past midnight on the 1st, « next » opens the new month.
    this.localDay.today();
    return this.periodType() === 'WEEK'
      ? this.weekStart() >= MorbidityComponent.mondayOf(new Date())
      : this.month() >= MorbidityComponent.currentMonth();
  });
  readonly atEarliestMonth = computed(() =>
    this.periodType() === 'WEEK'
      ? this.weekStart() <= MorbidityComponent.earliestWeek()
      : this.month() <= MorbidityComponent.earliestMonth(),
  );

  /** The period as the API takes it: yyyy-MM or yyyy-Www. */
  readonly periodParam = computed(() =>
    this.periodType() === 'WEEK' ? MorbidityComponent.isoWeek(this.weekStart()) : this.month(),
  );

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.failed.set(false);
    this.morbidityService
      .topDiagnoses(this.periodParam(), {
        periodType: this.periodType(),
        hospitalId: this.hospitalId(),
      })
      .subscribe({
        next: (dashboard) => {
          this.data.set(dashboard);
          if ((dashboard.hospitalOptions?.length ?? 0) > 0) {
            this.hospitalOptions.set(dashboard.hospitalOptions ?? []);
          }
          this.loading.set(false);
        },
        error: () => {
          // Explicit error state rather than an empty chart: "no diagnoses
          // this month" and "the request failed" must not look alike.
          this.data.set(null);
          this.failed.set(true);
          this.loading.set(false);
          this.toast.error(this.translate.instant('MORBIDITY.LOAD_FAILED'));
        },
      });
  }

  previousMonth(): void {
    if (this.atEarliestMonth()) return;
    if (this.periodType() === 'WEEK') {
      this.weekStart.set(MorbidityComponent.addDays(this.weekStart(), -7));
    } else {
      this.month.set(MorbidityComponent.shift(this.month(), -1));
    }
    this.load();
  }

  nextMonth(): void {
    if (this.atLatestMonth()) return;
    if (this.periodType() === 'WEEK') {
      this.weekStart.set(MorbidityComponent.addDays(this.weekStart(), 7));
    } else {
      this.month.set(MorbidityComponent.shift(this.month(), 1));
    }
    this.load();
  }

  /** QA D4087: switch between the month and the ISO week; the week shown is the current one. */
  setPeriodType(type: MorbidityPeriodType): void {
    if (this.periodType() === type) return;
    this.periodType.set(type);
    this.load();
  }

  /** QA D4087: narrow to one of the hospitals offered, or back to the page's own scope (''). */
  setHospital(hospitalId: string): void {
    this.hospitalId.set(hospitalId || null);
    this.load();
  }

  /**
   * QA D4087: the counts shown, as CSV: one line per diagnosis (and per hospital in the network
   * view). Counts only: no patient appears in the file.
   */
  exportCsv(): void {
    const data = this.data();
    if (!data) return;
    const t = (key: string): string => this.translate.instant(`MORBIDITY.CSV.${key}`);
    const yes = t('YES');
    const scopeName = data.scope === 'NETWORK' ? t('ALL_HOSPITALS') : (data.hospitalName ?? '');
    const line = (hospital: string, s: DiagnosisSlice): (string | number)[] => [
      this.periodParam(),
      hospital,
      diseaseLabel(this.translate, s),
      (s.codes?.length ? s.codes : s.code ? [s.code] : []).join(' '),
      s.immediatelyNotifiable ? yes : '',
      s.count,
    ];
    const header = [
      t('PERIOD'),
      t('HOSPITAL'),
      t('DIAGNOSIS'),
      t('CODES'),
      t('IMMEDIATE'),
      t('COUNT'),
    ];
    const rows = [
      ...data.overall.map((s) => line(scopeName, s)),
      ...(data.byHospital ?? []).flatMap((h) => h.top.map((s) => line(h.hospitalName, s))),
    ];
    const csv = [header, ...rows].map((row) => row.map(csvCell).join(';')).join('\r\n');
    saveBlob(
      new Blob(['\ufeff', csv, '\r\n'], { type: 'text/csv;charset=utf-8' }),
      `${t('FILE_NAME')}-${this.periodParam()}.csv`,
    );
  }

  /** The disease name a row shows (its translated name when it is a listed disease). */
  label(slice: DiagnosisSlice): string {
    return diseaseLabel(this.translate, slice);
  }

  /** Localize the display while retaining yyyy-MM for the API and navigation. */
  monthLabel(): string {
    const locale = this.translate.getCurrentLang() || 'fr';
    if (this.periodType() === 'WEEK') {
      const [, week] = MorbidityComponent.isoWeek(this.weekStart()).split('-W');
      // QA r129 B-02: "1er févr." when the week starts on the first.
      const format = (day: Date) =>
        frenchFirst(
          new Intl.DateTimeFormat(locale, {
            day: 'numeric',
            month: 'short',
            timeZone: 'UTC',
          }).format(day),
          locale,
        );
      const from = new Date(`${this.weekStart()}T00:00:00Z`);
      const to = new Date(`${MorbidityComponent.addDays(this.weekStart(), 6)}T00:00:00Z`);
      return this.translate.instant('MORBIDITY.WEEK_LABEL', {
        week: Number(week),
        from: format(from),
        to: format(to),
      });
    }
    return frenchFirst(
      new Intl.DateTimeFormat(locale, {
        month: 'long',
        year: 'numeric',
        timeZone: 'UTC',
      }).format(new Date(`${this.month()}-01T00:00:00Z`)),
      locale,
    );
  }

  /** Grand total across the ranked rows, for the summary line. */
  totalShown(): number {
    return (this.data()?.overall ?? []).reduce((sum, slice) => sum + slice.count, 0);
  }

  /** The single diagnosis leading a hospital, for the card subtitle. */
  leadDiagnosis(index: number): string {
    const top = this.data()?.byHospital?.[index]?.top ?? [];
    return top.length > 0 ? this.label(top[0]) : '';
  }

  /* ── week arithmetic (yyyy-MM-dd strings, on the reader's calendar) ─ */

  /** The Monday of the week holding `day`, in the reader's calendar, as yyyy-MM-dd. */
  static mondayOf(day: Date): string {
    const d = new Date(day.getFullYear(), day.getMonth(), day.getDate());
    d.setDate(d.getDate() - ((d.getDay() + 6) % 7)); // Monday = 0
    return localDateString(d);
  }

  static addDays(isoDate: string, days: number): string {
    const d = new Date(`${isoDate}T00:00:00`);
    d.setDate(d.getDate() + days);
    return localDateString(d);
  }

  /** The ISO week (yyyy-Www) whose Monday is `monday`: the year is the one of its Thursday. */
  static isoWeek(monday: string): string {
    const thursday = new Date(`${MorbidityComponent.addDays(monday, 3)}T00:00:00`);
    const year = thursday.getFullYear();
    const firstMonday = new Date(`${MorbidityComponent.mondayOf(new Date(year, 0, 4))}T00:00:00`);
    // Rounded: a daylight-saving change between the two Mondays moves the gap by an hour.
    const week = Math.round((thursday.getTime() - firstMonday.getTime()) / (7 * 86_400_000)) + 1;
    return `${year}-W${String(week).padStart(2, '0')}`;
  }

  /** The oldest Monday the backend serves: within 36 months of today. */
  private static earliestWeek(): string {
    const now = new Date();
    const limit = new Date(
      now.getFullYear(),
      now.getMonth() - MorbidityComponent.MAX_MONTHS_BACK,
      now.getDate(),
    );
    return MorbidityComponent.addDays(MorbidityComponent.mondayOf(limit), 7);
  }

  /* ── month arithmetic (yyyy-MM strings, no Date parsing) ────────── */

  private static currentMonth(): string {
    const now = new Date();
    return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`;
  }

  private static earliestMonth(): string {
    return MorbidityComponent.shift(
      MorbidityComponent.currentMonth(),
      -MorbidityComponent.MAX_MONTHS_BACK,
    );
  }

  /** Shift a yyyy-MM string by N months, rolling the year correctly. */
  private static shift(month: string, delta: number): string {
    const [year, mon] = month.split('-').map(Number);
    // Work in absolute months so negative deltas roll the year back
    // without the modulo going negative.
    const absolute = year * 12 + (mon - 1) + delta;
    const newYear = Math.floor(absolute / 12);
    const newMonth = absolute - newYear * 12 + 1;
    return `${newYear}-${String(newMonth).padStart(2, '0')}`;
  }
}
