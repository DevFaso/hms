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
import { toSignal } from '@angular/core/rxjs-interop';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import { DiagnosisBarsComponent } from '../morbidity/diagnosis-bars/diagnosis-bars.component';
import { DiagnosisSlice } from '../morbidity/morbidity.service';
import { MonthlyDeaths, MortalityService } from '../services/mortality.service';
import { frenchFirst } from '../shared/i18n/app-locale';

/**
 * Deaths per month at this hospital, beside the register: totals only, no death record and no
 * patient.
 *
 * <p>Each month carries the register's own two figures for that month, computed by the server
 * with the register's code (the deaths after a live birth, and the stillbirths counted once), so a
 * bar never disagrees with the register read for the same month: a record entered in error is in
 * neither, a disputed death stays counted until its outcome.
 *
 * <p>The bars are the ranked list of the surveillance page (`app-diagnosis-bars`): each figure is
 * real text beside a decorative bar. Loaded on its own: a failed read says so with a Retry and
 * shows no figure, never a row of zeros; its failure is not the register's.
 */
@Component({
  selector: 'app-monthly-deaths',
  standalone: true,
  imports: [TranslatePipe, DiagnosisBarsComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './monthly-deaths.component.scss',
  template: `
    <section class="monthly" data-testid="monthly-deaths" aria-labelledby="monthly-deaths-title">
      <div class="monthly__head">
        <h2 id="monthly-deaths-title">{{ 'DEATHS_CHART.TITLE' | translate }}</h2>
        <div
          class="monthly__range"
          role="group"
          [attr.aria-label]="'DEATHS_CHART.RANGE' | translate"
        >
          @for (option of ranges; track option) {
            <button
              type="button"
              class="monthly__range-btn"
              [class.monthly__range-btn--active]="months() === option"
              [attr.aria-pressed]="months() === option"
              [disabled]="loading()"
              (click)="setMonths(option)"
              [attr.data-testid]="'monthly-deaths-range-' + option"
            >
              {{ 'DEATHS_CHART.MONTHS' | translate: { months: option } }}
            </button>
          }
        </div>
      </div>
      <p class="monthly__hint">{{ 'DEATHS_CHART.HINT' | translate }}</p>

      @if (loading()) {
        <p class="monthly__state" role="status" data-testid="monthly-deaths-loading">
          {{ 'COMMON.LOADING' | translate }}
        </p>
      } @else if (failed()) {
        <p
          class="monthly__state monthly__state--error"
          role="alert"
          data-testid="monthly-deaths-failed"
        >
          {{ 'DEATHS_CHART.LOAD_FAILED' | translate }}
        </p>
        <button type="button" class="monthly__retry" (click)="load()">
          {{ 'COMMON.RETRY' | translate }}
        </button>
      } @else if (rows(); as list) {
        @if (isEmpty()) {
          <p class="monthly__state" data-testid="monthly-deaths-empty">
            {{ 'DEATHS_CHART.EMPTY' | translate: { months: list.length } }}
          </p>
        } @else {
          <div class="monthly__grid">
            <div data-testid="monthly-deaths-after-live-birth">
              <h3>
                {{ 'DEATHS_CHART.AFTER_LIVE_BIRTH' | translate }}
                <span class="monthly__total">{{
                  'DEATHS_CHART.TOTAL' | translate: { total: totalAfterLiveBirth() }
                }}</span>
              </h3>
              <app-diagnosis-bars [slices]="afterLiveBirth()" [compact]="true" />
            </div>
            <div data-testid="monthly-deaths-stillbirths">
              <h3>
                {{ 'DEATHS_CHART.STILLBIRTHS' | translate }}
                <span class="monthly__total">{{
                  'DEATHS_CHART.TOTAL' | translate: { total: totalStillbirths() }
                }}</span>
              </h3>
              <app-diagnosis-bars
                [slices]="stillbirths()"
                [compact]="true"
                color="var(--dx-bar-alt, #0d9488)"
              />
            </div>
          </div>
        }
      }
    </section>
  `,
})
export class MonthlyDeathsComponent {
  private readonly mortality = inject(MortalityService);
  private readonly translate = inject(TranslateService);

  /** Bumped by the register page after a death is recorded, amended or marked entered in error. */
  version = input(0);

  readonly ranges = [6, 12] as const;
  readonly months = signal<number>(12);
  readonly rows = signal<MonthlyDeaths[] | null>(null);
  readonly loading = signal(false);
  readonly failed = signal(false);

  /** The month names follow a language switch. */
  private readonly language = toSignal(this.translate.onLangChange, { initialValue: null });

  readonly afterLiveBirth = computed<DiagnosisSlice[]>(() => {
    this.language();
    return (this.rows() ?? []).map((m) => this.slice(m.month, m.deathsAfterLiveBirth));
  });
  readonly stillbirths = computed<DiagnosisSlice[]>(() => {
    this.language();
    return (this.rows() ?? []).map((m) => this.slice(m.month, m.stillbirths));
  });
  readonly totalAfterLiveBirth = computed(() =>
    (this.rows() ?? []).reduce((sum, m) => sum + m.deathsAfterLiveBirth, 0),
  );
  readonly totalStillbirths = computed(() =>
    (this.rows() ?? []).reduce((sum, m) => sum + m.stillbirths, 0),
  );
  /** A period that was read and holds nothing: said in words, apart from a failed read. */
  readonly isEmpty = computed(() => this.totalAfterLiveBirth() + this.totalStillbirths() === 0);

  /** The latest read: an earlier answer arriving after it is dropped. */
  private read = 0;

  constructor() {
    effect(() => {
      this.version();
      untracked(() => this.load());
    });
  }

  setMonths(months: number): void {
    if (this.months() === months) return;
    this.months.set(months);
    this.load();
  }

  load(): void {
    const read = ++this.read;
    this.loading.set(true);
    this.failed.set(false);
    this.mortality.monthlyDeaths(this.months()).subscribe({
      next: (answer) => {
        if (read !== this.read) return;
        this.rows.set(answer.months ?? []);
        this.loading.set(false);
      },
      error: () => {
        if (read !== this.read) return;
        // No figure is left on screen, and no zero stands in for the read that failed.
        this.rows.set(null);
        this.failed.set(true);
        this.loading.set(false);
      },
    });
  }

  /** « novembre 2026 » for 2026-11, in the reader's language. */
  monthLabel(month: string): string {
    const locale = this.translate.getCurrentLang() || 'fr';
    return frenchFirst(
      new Intl.DateTimeFormat(locale, {
        month: 'long',
        year: 'numeric',
        timeZone: 'UTC',
      }).format(new Date(`${month}-01T00:00:00Z`)),
      locale,
    );
  }

  private slice(month: string, count: number): DiagnosisSlice {
    return { code: null, display: this.monthLabel(month), count };
  }
}
