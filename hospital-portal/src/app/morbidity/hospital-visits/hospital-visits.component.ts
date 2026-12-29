import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
} from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

import { DiagnosisBarsComponent } from '../diagnosis-bars/diagnosis-bars.component';
import {
  DiagnosisSlice,
  HospitalVisitsReport,
  MorbidityPeriodType,
  MorbidityService,
} from '../morbidity.service';

/**
 * Visits per hospital for the period the surveillance page shows: which facility received the most
 * visits. Totals only, never a visit or a patient.
 *
 * <p>Scope comes from the BACKEND, as for the diagnoses beside it: a super-admin in global view
 * receives one row per hospital, anyone else the single row of the hospital acted at. The component
 * renders what it receives and never branches on the reader's role.
 *
 * <p>The bars are the page's own ranked list (`app-diagnosis-bars`): every figure is real text
 * beside a decorative bar. A failed read says so with a Retry and shows no figure at all, so a
 * failure never reads as « 0 visits ».
 */
@Component({
  selector: 'app-hospital-visits',
  standalone: true,
  imports: [TranslatePipe, DiagnosisBarsComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './hospital-visits.component.scss',
  template: `
    <section class="visits" data-testid="visits-chart" aria-labelledby="visits-chart-title">
      <div class="visits__head">
        <h2 id="visits-chart-title">{{ 'VISITS_CHART.TITLE' | translate }}</h2>
        @if (!loading() && !failed() && data(); as report) {
          <span class="visits__total" data-testid="visits-total">
            {{ 'VISITS_CHART.TOTAL' | translate: { total: report.totalVisits } }}
          </span>
        }
      </div>
      <p class="visits__hint">{{ 'VISITS_CHART.DEFINITION' | translate }}</p>

      @if (loading()) {
        <p class="visits__state" role="status" data-testid="visits-loading">
          {{ 'COMMON.LOADING' | translate }}
        </p>
      } @else if (failed()) {
        <p class="visits__state visits__state--error" role="alert" data-testid="visits-failed">
          {{ 'VISITS_CHART.LOAD_FAILED' | translate }}
        </p>
        <button type="button" class="visits__retry" (click)="load()">
          {{ 'COMMON.RETRY' | translate }}
        </button>
      } @else if (data(); as report) {
        @if (report.totalVisits === 0) {
          <p class="visits__state" data-testid="visits-empty">
            {{ 'VISITS_CHART.EMPTY' | translate }}
          </p>
        } @else {
          <app-diagnosis-bars [slices]="slices()" color="var(--dx-bar-alt, #0d9488)" />
        }
      }
    </section>
  `,
})
export class HospitalVisitsComponent {
  private readonly morbidityService = inject(MorbidityService);

  /** The period as the API takes it: yyyy-MM or yyyy-Www. */
  period = input.required<string>();
  periodType = input<MorbidityPeriodType>('MONTH');
  /** The hospital chosen on the page; null = the page's own scope. */
  hospitalId = input<string | null>(null);

  readonly data = signal<HospitalVisitsReport | null>(null);
  readonly loading = signal(false);
  readonly failed = signal(false);

  /** One bar per hospital, most visits first (the server's order). */
  readonly slices = computed<DiagnosisSlice[]>(() =>
    (this.data()?.hospitals ?? []).map((h) => ({
      code: null,
      rowId: h.hospitalId,
      display: h.hospitalCode ? `${h.hospitalName} (${h.hospitalCode})` : h.hospitalName,
      count: h.visits,
    })),
  );

  /** The latest read: an earlier answer arriving after it is dropped. */
  private read = 0;

  constructor() {
    effect(() => {
      // Read on every change of period or hospital, and once at the start.
      this.period();
      this.periodType();
      this.hospitalId();
      untracked(() => this.load());
    });
  }

  load(): void {
    const read = ++this.read;
    this.loading.set(true);
    this.failed.set(false);
    this.morbidityService
      .visitsByHospital(this.period(), {
        periodType: this.periodType(),
        hospitalId: this.hospitalId(),
      })
      .subscribe({
        next: (report) => {
          if (read !== this.read) return;
          this.data.set(report);
          this.loading.set(false);
        },
        error: () => {
          if (read !== this.read) return;
          // The figures of another period are not left under this one, and no zero stands in.
          this.data.set(null);
          this.failed.set(true);
          this.loading.set(false);
        },
      });
  }
}
