import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { PartographEntryResponse } from '../services/labor.service';

/** Hours between two labels of the time axis, the first that keeps at most twelve intervals. */
const HOUR_STEPS = [1, 2, 3, 4, 6, 12, 24, 48];

interface ChartPoint {
  x: number;
  y: number;
  hours: number;
  value: number;
}

/**
 * WHO partograph: the fetal heart rate strip (normal band 110–160 /min) above
 * the cervicogram — cervical dilation (● solid line) and head descent in
 * fifths (○ dashed line) with the WHO alert line (1 cm/h from 4 cm) and the
 * action line (4 h to its right) — and the contractions per 10 minutes
 * below, all against hours since the active-phase anchor. Inline SVG, zero
 * dependencies — same approach as the analytics KPI sparkline.
 *
 * QA D6101: the frame is drawn even with nothing to plot, with a sentence
 * saying when the curves appear, so a new labour record shows its partograph.
 */
@Component({
  selector: 'app-partograph-chart',
  standalone: true,
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="partograph-figure">
      <svg
        [attr.viewBox]="'0 0 ' + width + ' ' + height"
        preserveAspectRatio="xMidYMid meet"
        role="img"
        focusable="false"
        [attr.aria-label]="ariaLabel()"
      >
        <!-- grid -->
        @for (line of hourGrid(); track line.hour) {
          <line
            [attr.x1]="line.x"
            [attr.y1]="fhrTop"
            [attr.x2]="line.x"
            [attr.y2]="fhrTop + fhrHeight"
            stroke="#e5e7eb"
            stroke-width="1"
          />
          <line
            [attr.x1]="line.x"
            [attr.y1]="padTop"
            [attr.x2]="line.x"
            [attr.y2]="cervixBottom"
            stroke="#e5e7eb"
            stroke-width="1"
          />
          <line
            [attr.x1]="line.x"
            [attr.y1]="contractionTop"
            [attr.x2]="line.x"
            [attr.y2]="contractionTop + contractionHeight"
            stroke="#e5e7eb"
            stroke-width="1"
          />
          <text
            [attr.x]="line.x"
            [attr.y]="contractionTop + contractionHeight + 14"
            text-anchor="middle"
            class="axis-text"
          >
            {{ line.hour }}
          </text>
        }
        @for (line of cmGrid; track line.cm) {
          <line
            [attr.x1]="padLeft"
            [attr.y1]="line.y"
            [attr.x2]="width - padRight"
            [attr.y2]="line.y"
            stroke="#e5e7eb"
            stroke-width="1"
          />
          <text [attr.x]="padLeft - 6" [attr.y]="line.y + 3" text-anchor="end" class="axis-text">
            {{ line.cm }}
          </text>
        }

        <!-- fetal heart rate strip: normal band 110–160 /min -->
        <rect
          class="fhr-band"
          [attr.x]="padLeft"
          [attr.y]="fhrYFor(fhrNormalHigh)"
          [attr.width]="width - padLeft - padRight"
          [attr.height]="fhrYFor(fhrNormalLow) - fhrYFor(fhrNormalHigh)"
          fill="#ecfdf5"
        />
        @for (tick of fhrTicks; track tick.bpm) {
          <line
            [attr.x1]="padLeft"
            [attr.y1]="tick.y"
            [attr.x2]="width - padRight"
            [attr.y2]="tick.y"
            stroke="#e5e7eb"
            stroke-width="1"
          />
          <text [attr.x]="padLeft - 6" [attr.y]="tick.y + 3" text-anchor="end" class="axis-text">
            {{ tick.bpm }}
          </text>
        }
        <text [attr.x]="padLeft + 4" [attr.y]="fhrTop + 9" class="panel-title">
          {{ 'LABOR.FHR' | translate }}
        </text>
        @if (fhrPointsAttr().length > 0) {
          <polyline
            [attr.points]="fhrPolyline()"
            fill="none"
            stroke="#be185d"
            stroke-width="1.5"
            stroke-linejoin="round"
          />
          @for (p of fhrPointsAttr(); track $index) {
            <circle class="fhr-point" [attr.cx]="p.x" [attr.cy]="p.y" r="3" fill="#be185d" />
          }
        }

        <!-- contractions per 10 minutes: one bar per observation -->
        @for (tick of contractionTicks; track tick.count) {
          <line
            [attr.x1]="padLeft"
            [attr.y1]="tick.y"
            [attr.x2]="width - padRight"
            [attr.y2]="tick.y"
            stroke="#e5e7eb"
            stroke-width="1"
          />
          <text [attr.x]="padLeft - 6" [attr.y]="tick.y + 3" text-anchor="end" class="axis-text">
            {{ tick.count }}
          </text>
        }
        <text [attr.x]="padLeft + 4" [attr.y]="contractionTop + 9" class="panel-title">
          {{ 'LABOR.CONTRACTIONS_TEN' | translate }}
        </text>
        @for (p of contractionPointsAttr(); track $index) {
          <rect
            class="contraction-bar"
            [attr.x]="p.x - 3"
            [attr.y]="p.y"
            width="6"
            [attr.height]="contractionTop + contractionHeight - p.y"
            fill="#0369a1"
          />
          @if (contractionTop + contractionHeight - p.y < 1) {
            <!-- A recorded zero is an observation: mark it on the baseline, never leave it blank. -->
            <line
              class="contraction-zero"
              [attr.x1]="p.x - 4"
              [attr.x2]="p.x + 4"
              [attr.y1]="contractionTop + contractionHeight - 1"
              [attr.y2]="contractionTop + contractionHeight - 1"
              stroke="#0369a1"
              stroke-width="2"
            />
          }
        }

        <!-- QA DV-05: on a stretched axis the alert and action lines, and the action line's label,
             ran over this title in the frame's top-left corner. It then sits above the frame, at
             its right end, where no line and no label goes. -->
        <text
          [attr.x]="dilationTitle().x"
          [attr.y]="dilationTitle().y"
          [attr.text-anchor]="dilationTitle().anchor"
          class="panel-title dilation-title"
        >
          {{ 'LABOR.DILATION' | translate }}
        </text>

        <!-- WHO alert + action lines -->
        <line
          [attr.x1]="alertLine().x1"
          [attr.y1]="alertLine().y1"
          [attr.x2]="alertLine().x2"
          [attr.y2]="alertLine().y2"
          stroke="#d97706"
          stroke-width="1.5"
          stroke-dasharray="6 3"
        />
        <line
          [attr.x1]="actionLine().x1"
          [attr.y1]="actionLine().y1"
          [attr.x2]="actionLine().x2"
          [attr.y2]="actionLine().y2"
          stroke="#dc2626"
          stroke-width="1.5"
          stroke-dasharray="6 3"
        />
        <!-- On a stretched axis the line is short: its label moves to the right of its top end, above
             the frame, so it never runs back over the scale on the left. -->
        <text
          [attr.x]="alertLabel().x"
          [attr.y]="alertLine().y2 - 4"
          [attr.text-anchor]="alertLabel().anchor"
          class="line-label alert-label"
        >
          {{ 'LABOR.ALERT_LINE' | translate }}
        </text>
        <!-- QA D811: drawn to the RIGHT of the action line's top end. Anchored
             at its end and below it, the label ran back across the line it
             names (the line climbs 1 cm/h to the left of that point). -->
        <text
          [attr.x]="actionLabel().x"
          [attr.y]="actionLabel().y"
          text-anchor="start"
          class="line-label action-label"
        >
          {{ 'LABOR.ACTION_LINE' | translate }}
        </text>

        <!-- descent (dashed, open circles) -->
        @if (descentPointsAttr().length > 0) {
          <polyline
            [attr.points]="descentPolyline()"
            fill="none"
            stroke="#6366f1"
            stroke-width="1.5"
            stroke-dasharray="3 3"
            stroke-linejoin="round"
          />
          @for (p of descentPointsAttr(); track $index) {
            <circle
              [attr.cx]="p.x"
              [attr.cy]="p.y"
              r="3.5"
              fill="#fff"
              stroke="#6366f1"
              stroke-width="1.5"
            />
          }
        }

        <!-- dilation (solid, filled circles) -->
        @if (dilationPointsAttr().length > 0) {
          <polyline
            [attr.points]="dilationPolyline()"
            fill="none"
            stroke="#0f766e"
            stroke-width="2"
            stroke-linejoin="round"
            stroke-linecap="round"
          />
          @for (p of dilationPointsAttr(); track $index) {
            <circle [attr.cx]="p.x" [attr.cy]="p.y" r="3.5" fill="#0f766e" />
          }
        }

        <!-- axis titles -->
        <text [attr.x]="width / 2" [attr.y]="height - 4" text-anchor="middle" class="axis-title">
          {{ 'LABOR.CHART_X_AXIS' | translate }}
        </text>
      </svg>
      <figcaption class="partograph-legend">
        <span class="legend-item"
          ><span class="swatch swatch-dilation"></span>{{ 'LABOR.DILATION' | translate }}</span
        >
        <span class="legend-item"
          ><span class="swatch swatch-descent"></span>{{ 'LABOR.DESCENT' | translate }}</span
        >
        <span class="legend-item"
          ><span class="swatch swatch-fhr"></span>{{ 'LABOR.FHR' | translate }}</span
        >
        <span class="legend-item"
          ><span class="swatch swatch-contractions"></span
          >{{ 'LABOR.CONTRACTIONS_TEN' | translate }}</span
        >
        <span class="legend-item"
          ><span class="swatch swatch-alert"></span>{{ 'LABOR.ALERT_LINE' | translate }}</span
        >
        <span class="legend-item"
          ><span class="swatch swatch-action"></span>{{ 'LABOR.ACTION_LINE' | translate }}</span
        >
      </figcaption>
      @if (axisExtended()) {
        <!-- QA DV-01: a long labour stretches the time axis; said, so the squeezed lines are not misread. -->
        <p class="partograph-extended" role="note" data-testid="partograph-axis-extended">
          {{
            'LABOR.PARTOGRAPH_AXIS_EXTENDED'
              | translate: { hours: maxHours(), standard: standardHours }
          }}
        </p>
      }
      @if (isEmpty()) {
        <p class="partograph-empty" data-testid="partograph-empty">
          {{ 'LABOR.PARTOGRAPH_EMPTY' | translate }}
        </p>
      }
    </figure>
  `,
  styles: [
    `
      .partograph-figure {
        margin: 0;
      }
      svg {
        width: 100%;
        height: auto;
        display: block;
        background: #fff;
        border: 1px solid #e5e7eb;
        border-radius: 8px;
      }
      .axis-text {
        font-size: 9px;
        fill: #6b7280;
      }
      .axis-title {
        font-size: 9px;
        fill: #6b7280;
        text-transform: uppercase;
        letter-spacing: 0.05em;
      }
      .panel-title {
        font-size: 8px;
        fill: #374151;
        font-weight: 600;
      }
      .partograph-extended,
      .partograph-empty {
        margin: 0.4rem 0 0;
        font-size: 0.8rem;
        color: var(--text-secondary);
      }
      .line-label {
        font-size: 8px;
      }
      .alert-label {
        fill: #d97706;
      }
      .action-label {
        fill: #dc2626;
      }
      .partograph-legend {
        display: flex;
        flex-wrap: wrap;
        gap: 0.5rem 1rem;
        margin-top: 0.4rem;
        font-size: 0.75rem;
        color: var(--text-secondary);
      }
      .legend-item {
        display: inline-flex;
        align-items: center;
        gap: 0.3rem;
      }
      .swatch {
        display: inline-block;
        width: 14px;
        height: 3px;
        border-radius: 2px;
      }
      .swatch-dilation {
        background: #0f766e;
      }
      .swatch-descent {
        background: #6366f1;
      }
      .swatch-fhr {
        background: #be185d;
      }
      .swatch-contractions {
        background: #0369a1;
      }
      .swatch-alert {
        background: #d97706;
      }
      .swatch-action {
        background: #dc2626;
      }
    `,
  ],
})
export class PartographChartComponent {
  private readonly translate = inject(TranslateService);

  /** Entries of the episode; only those with an active-phase offset are plotted. */
  entries = input.required<PartographEntryResponse[]>();

  readonly width = 480;
  readonly padLeft = 28;
  readonly padRight = 12;

  /** Fetal heart rate strip (top). */
  readonly fhrTop = 12;
  readonly fhrHeight = 56;
  readonly fhrMin = 80;
  readonly fhrMax = 200;
  readonly fhrNormalLow = 110;
  readonly fhrNormalHigh = 160;

  /** Cervicogram (middle): padTop is its top edge, cervixBottom its bottom edge. */
  readonly padTop = this.fhrTop + this.fhrHeight + 14;
  readonly cervixHeight = 180;
  readonly cervixBottom = this.padTop + this.cervixHeight;

  /** Contractions strip (bottom): 0–5 per 10 minutes. */
  readonly contractionTop = this.cervixBottom + 14;
  readonly contractionHeight = 40;
  readonly maxContractions = 5;

  readonly height = this.contractionTop + this.contractionHeight + 32;

  /** The WHO sheet's span: 12 h of active phase. Y axis 0–10 cm (descent shares 0–5). */
  readonly standardHours = 12;
  readonly maxCm = 10;

  /**
   * QA DV-01: the time axis covers the latest entry. It was fixed at 12 h and every later entry was
   * left off the chart without a word (a 172 /min at 54 h was only in the table). The axis starts at
   * the active phase as before and only its end moves, so the alert and action lines keep their
   * hours: they are squeezed with the scale, never shifted.
   */
  readonly hourStep = computed(() => {
    const latest = Math.max(this.standardHours, ...this.plottableHours());
    return HOUR_STEPS.find((step) => latest / step <= this.standardHours) ?? Math.ceil(latest / 12);
  });
  readonly maxHours = computed(() => {
    const latest = Math.max(this.standardHours, ...this.plottableHours());
    return Math.ceil(latest / this.hourStep()) * this.hourStep();
  });
  readonly axisExtended = computed(() => this.maxHours() > this.standardHours);

  /** One line and one label per step: every hour on the standard sheet, fewer on a long labour. */
  readonly hourGrid = computed(() =>
    Array.from({ length: this.maxHours() / this.hourStep() + 1 }, (_, index) => {
      const hour = index * this.hourStep();
      return { hour, x: this.xFor(hour) };
    }),
  );
  readonly cmGrid = Array.from({ length: this.maxCm + 1 }, (_, cm) => ({
    cm,
    y: this.yFor(cm),
  }));

  readonly fhrTicks = [this.fhrMin, this.fhrNormalLow, this.fhrNormalHigh, this.fhrMax].map(
    (bpm) => ({ bpm, y: this.fhrYFor(bpm) }),
  );
  readonly contractionTicks = [0, this.maxContractions].map((count) => ({
    count,
    y: this.contractionYFor(count),
  }));

  /** Alert line: (0 h, 4 cm) → (6 h, 10 cm). */
  readonly alertLine = computed(() => ({
    x1: this.xFor(0),
    y1: this.yFor(4),
    x2: this.xFor(6),
    y2: this.yFor(10),
  }));
  /** Action line: 4 h to the right of the alert line. */
  readonly actionLine = computed(() => ({
    x1: this.xFor(4),
    y1: this.yFor(4),
    x2: this.xFor(10),
    y2: this.yFor(10),
  }));

  /**
   * The cervicogram's title: inside the frame's top-left corner on the standard sheet, where the
   * lines never come; above the frame at its right end once the axis is stretched (the lines and
   * their labels then crowd the left).
   */
  readonly dilationTitle = computed(() =>
    this.axisExtended()
      ? { x: this.width - this.padRight, y: this.padTop - 5, anchor: 'end' }
      : { x: this.padLeft + 4, y: this.padTop + 9, anchor: 'start' },
  );

  /** Left of the line's top end on the standard sheet; right of it once the axis is stretched. */
  readonly alertLabel = computed(() =>
    this.axisExtended()
      ? { x: this.alertLine().x2 + 4, anchor: 'start' }
      : { x: this.alertLine().x2 - 4, anchor: 'end' },
  );

  /**
   * QA D811: the action line's label sits right of its top end, clear of the line. On a stretched
   * axis it drops a line, under the alert label that now starts beside it.
   */
  readonly actionLabel = computed(() => ({
    x: this.actionLine().x2 + 4,
    y: this.actionLine().y2 + (this.axisExtended() ? 10 : 3),
  }));

  readonly dilationPointsAttr = computed<ChartPoint[]>(() =>
    this.pointsFor((entry) => entry.cervicalDilationCm),
  );
  readonly descentPointsAttr = computed<ChartPoint[]>(() =>
    this.pointsFor((entry) => entry.descentFifths),
  );

  readonly fhrPointsAttr = computed<ChartPoint[]>(() =>
    this.pointsFor(
      (entry) => entry.fetalHeartRateBpm,
      (bpm) => this.fhrYFor(bpm),
    ),
  );
  readonly contractionPointsAttr = computed<ChartPoint[]>(() =>
    this.pointsFor(
      (entry) => entry.contractionsPerTenMinutes,
      (count) => this.contractionYFor(count),
    ),
  );

  /** QA D6101: nothing plotted yet — the frame stays, with a sentence saying when curves appear. */
  readonly isEmpty = computed(
    () =>
      this.dilationPointsAttr().length === 0 &&
      this.descentPointsAttr().length === 0 &&
      this.fhrPointsAttr().length === 0 &&
      this.contractionPointsAttr().length === 0,
  );

  readonly fhrPolyline = computed(() => this.toPolyline(this.fhrPointsAttr()));
  readonly dilationPolyline = computed(() => this.toPolyline(this.dilationPointsAttr()));
  readonly descentPolyline = computed(() => this.toPolyline(this.descentPointsAttr()));

  // The whole sentence lives in the translation file so FR/ES own the word
  // order (house rule from the KPI sparkline — see its doc-comment).
  readonly ariaLabel = computed(() =>
    this.translate.instant('LABOR.PARTOGRAPH_ARIA', {
      count: this.dilationPointsAttr().length,
    }),
  );

  /**
   * The hours of every entry the chart draws: timed from the active phase and holding at least one
   * plotted value. An entry with a pulse, a blood pressure or a note only is in the table, not on
   * the chart, and does not stretch the axis over hours where nothing is drawn.
   */
  private plottableHours(): number[] {
    return this.entries()
      .filter(
        (entry) =>
          entry.cervicalDilationCm != null ||
          entry.descentFifths != null ||
          entry.fetalHeartRateBpm != null ||
          entry.contractionsPerTenMinutes != null,
      )
      .map((entry) => entry.hoursSinceActivePhaseStart)
      .filter((hours): hours is number => typeof hours === 'number' && Number.isFinite(hours));
  }

  /** Every entry timed from the active phase that holds the value: none is left out for its hour. */
  private pointsFor(
    value: (entry: PartographEntryResponse) => number | null,
    yOf: (value: number) => number = (cm) => this.yFor(cm),
  ): ChartPoint[] {
    return this.entries()
      .filter(
        (entry) =>
          typeof entry.hoursSinceActivePhaseStart === 'number' &&
          Number.isFinite(entry.hoursSinceActivePhaseStart) &&
          value(entry) != null,
      )
      .map((entry) => ({
        hours: entry.hoursSinceActivePhaseStart as number,
        value: value(entry) as number,
        x: this.xFor(entry.hoursSinceActivePhaseStart as number),
        y: yOf(value(entry) as number),
      }))
      .sort((a, b) => a.hours - b.hours);
  }

  private toPolyline(points: ChartPoint[]): string {
    return points.map((p) => `${p.x},${p.y}`).join(' ');
  }

  private xFor(hours: number): number {
    const plotWidth = this.width - this.padLeft - this.padRight;
    return this.padLeft + (hours / this.maxHours()) * plotWidth;
  }

  /** Clamped to the cervicogram so an out-of-range value stays visible at its edge. */
  private yFor(cm: number): number {
    const clamped = Math.min(this.maxCm, Math.max(0, cm));
    return this.padTop + (1 - clamped / this.maxCm) * this.cervixHeight;
  }

  /** Clamped to the strip so an out-of-range reading stays visible at its edge. */
  fhrYFor(bpm: number): number {
    const clamped = Math.min(this.fhrMax, Math.max(this.fhrMin, bpm));
    return (
      this.fhrTop + (1 - (clamped - this.fhrMin) / (this.fhrMax - this.fhrMin)) * this.fhrHeight
    );
  }

  private contractionYFor(count: number): number {
    const clamped = Math.min(this.maxContractions, Math.max(0, count));
    return this.contractionTop + (1 - clamped / this.maxContractions) * this.contractionHeight;
  }
}
