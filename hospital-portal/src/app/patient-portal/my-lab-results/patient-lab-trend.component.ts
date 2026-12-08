import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { LabCorrectionBadgeComponent } from '../../lab/shared/lab-correction-badge.component';
import { niceAxis } from '../../lab/shared/result-evolution';
import { formatDecimal } from '../../shared/i18n/app-locale';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { LabValuePipe } from '../../shared/pipes/lab-value.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { LabTrend } from './lab-range-trend';

/** The plot area inside the 360 × 190 drawing. */
const LEFT = 48;
const RIGHT = 342;
const TOP = 24;
const BOTTOM = 136;

/**
 * r95-m item 6: the patient's earlier results of the same test, in the same
 * unit, up to the selected one (the series comes from `labTrend`). Points are
 * spaced evenly, oldest on the left, each with its value and its date; the
 * selected result's reference range is shaded behind them. The same values
 * are listed as text under the chart, for a screen reader and a small screen.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.OnPush,
  selector: 'app-patient-lab-trend',
  imports: [
    TranslateModule,
    DateTimePipe,
    ServerTimePipe,
    LabValuePipe,
    EnumLabelPipe,
    LabCorrectionBadgeComponent,
  ],
  template: `
    <section class="trend" [attr.aria-labelledby]="id() + '-title'" data-testid="lab-trend">
      <h2 [id]="id() + '-title'">{{ 'PORTAL.LAB_RESULTS.TREND_TITLE' | translate }}</h2>
      <p class="caption">
        {{ 'PORTAL.LAB_RESULTS.TREND_CAPTION' | translate }}
        @if (trend().unit) {
          · {{ trend().unit }}
        }
      </p>
      <svg
        viewBox="0 0 360 190"
        role="img"
        [attr.aria-label]="'PORTAL.LAB_RESULTS.TREND_CHART_LABEL' | translate"
      >
        @if (bandBox(); as box) {
          <rect
            class="band"
            data-testid="trend-band"
            [attr.x]="left"
            [attr.width]="right - left"
            [attr.y]="box.y"
            [attr.height]="box.height"
          />
        }
        @for (tick of axis().ticks; track tick) {
          <line
            class="grid"
            [attr.x1]="left"
            [attr.x2]="right"
            [attr.y1]="y(tick)"
            [attr.y2]="y(tick)"
          />
          <text class="tick" [attr.x]="left - 8" [attr.y]="y(tick) + 3" text-anchor="end">
            {{ formatAxis(tick) }}
          </text>
        }
        <polyline [attr.points]="line()" />
        @for (p of trend().points; track p.id; let i = $index) {
          <circle
            [class]="p.tone"
            data-testid="trend-point"
            [attr.cx]="x(i)"
            [attr.cy]="y(p.value)"
            r="4.5"
          />
          <text class="value" [attr.x]="x(i)" [attr.y]="y(p.value) - 9" text-anchor="middle">
            {{ p.result | labValue }}
          </text>
          <text class="date" [attr.x]="x(i)" [attr.y]="dateY(i)" text-anchor="middle">
            {{ p.date | serverTime | dateTime: 'tableDate' }}
          </text>
        }
      </svg>
      @if (bandBox()) {
        <p class="caption">{{ 'PORTAL.LAB_RESULTS.TREND_BAND_NOTE' | translate }}</p>
      }
      <details>
        <summary>{{ 'PORTAL.LAB_RESULTS.TREND_VALUES' | translate }}</summary>
        <ol data-testid="trend-list">
          @for (p of trend().points; track p.id) {
            <li>
              <span>{{ p.date | serverTime | dateTime }}</span>
              <strong>{{ p.result | labValue: trend().unit }}</strong>
              <!-- QA D1016: a corrected result is marked wherever its value is shown -->
              <app-lab-correction-badge [corrected]="p.corrected" audience="patient" />
              <span>{{
                p.ungraded
                  ? ('PORTAL.LAB_RESULTS.NOT_GRADED_STATUS' | translate)
                  : (p.status | enumLabel: 'status')
              }}</span>
            </li>
          }
        </ol>
      </details>
    </section>
  `,
  styles: `
    :host {
      display: block;
    }
    .trend {
      margin-top: 16px;
      padding: 16px;
      border: 1px solid #e2e8f0;
      border-radius: 12px;
      background: #fff;
    }
    h2 {
      margin: 0;
      font-size: 13px;
      font-weight: 700;
      color: #1e293b;
    }
    .caption {
      margin: 6px 0 0;
      font-size: 12px;
      line-height: 1.5;
      color: #475569;
    }
    svg {
      display: block;
      width: 100%;
      max-width: 560px;
      margin: 10px 0 0;
      overflow: visible;
    }
    .band {
      fill: #86d9b9;
      fill-opacity: 0.35;
    }
    line.grid {
      stroke: #e2e8f0;
    }
    polyline {
      fill: none;
      stroke: #64748b;
      stroke-width: 1.5;
    }
    circle {
      stroke: #fff;
      stroke-width: 1.5;
    }
    circle.normal {
      fill: #059669;
    }
    circle.low {
      fill: #1e6fb8;
    }
    circle.high,
    circle.abnormal {
      fill: #d97706;
    }
    circle.critical {
      fill: #dc2626;
    }
    circle.none {
      fill: #64748b;
    }
    text {
      fill: #475569;
      font-size: 9px;
    }
    text.value {
      fill: #1e293b;
      font-size: 10px;
      font-weight: 700;
    }
    summary {
      cursor: pointer;
      padding: 8px 0 4px;
      font-size: 12px;
      font-weight: 600;
      color: #1e293b;
    }
    ol {
      margin: 0;
      padding: 0;
      list-style: none;
      font-size: 13px;
      color: #1e293b;
    }
    li {
      display: flex;
      flex-wrap: wrap;
      gap: 4px 12px;
      padding: 6px 0;
      border-bottom: 1px solid #e2e8f0;
    }
  `,
})
export class PatientLabTrendComponent {
  readonly trend = input.required<LabTrend>();
  readonly labId = input('');
  readonly id = computed(() => 'lab-trend-' + this.labId());
  readonly left = LEFT;
  readonly right = RIGHT;

  /** Round ticks covering the points and the limits of the shaded range. */
  readonly axis = computed(() => {
    const { points, band } = this.trend();
    const values = points.map((p) => p.value);
    if (band?.low != null) values.push(band.low);
    if (band?.high != null) values.push(band.high);
    return (
      niceAxis(Math.min(...values), Math.max(...values)) ?? {
        min: 0,
        max: 1,
        step: 1,
        decimals: 0,
        ticks: [0, 1],
      }
    );
  });

  /** The shaded range; a half-open one runs to the edge of the plot. */
  readonly bandBox = computed(() => {
    const band = this.trend().band;
    if (!band) return null;
    const top = band.high === null ? TOP : this.y(band.high);
    const bottom = band.low === null ? BOTTOM : this.y(band.low);
    return bottom > top ? { y: top, height: bottom - top } : null;
  });

  readonly line = computed(() =>
    this.trend()
      .points.map((p, i) => `${this.x(i)},${this.y(p.value)}`)
      .join(' '),
  );

  formatAxis(value: number): string {
    return formatDecimal(value, this.axis().decimals);
  }

  /** Evenly spaced: the order is the message, and every date label keeps its room. */
  x(index: number): number {
    const last = this.trend().points.length - 1;
    return last > 0 ? LEFT + (index / last) * (RIGHT - LEFT) : (LEFT + RIGHT) / 2;
  }

  y(value: number): number {
    const { min, max } = this.axis();
    return BOTTOM - ((value - min) / (max - min)) * (BOTTOM - TOP);
  }

  /** Past five points the dates alternate between two rows so they never overlap. */
  dateY(index: number): number {
    return this.trend().points.length > 5 && index % 2 === 1 ? 172 : 158;
  }
}
