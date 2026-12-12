import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { LJ_PLOT_HEIGHT_PX, LjGroup } from './levey-jennings';

/**
 * r96 (QC3): the one Levey-Jennings chart of the portal (QC dashboard, approval queue).
 *
 * The plot is an SVG with no viewBox: its marks are placed in percentages, so it takes the full
 * width of its card at any screen size and nothing is scaled (text and points keep their size).
 * Axis labels and the legend are HTML around the plot, never drawn over it.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.OnPush,
  selector: 'app-levey-jennings-chart',
  imports: [TranslateModule],
  template: `
    <figure class="lj">
      <div class="lj-grid">
        <div class="lj-y" [style.height.px]="plotHeight">
          @for (lbl of group().yAxisLabels; track lbl.label) {
            <span [style.top.%]="lbl.y">{{ lbl.label }}</span>
          }
        </div>
        <svg
          class="lj-chart"
          xmlns="http://www.w3.org/2000/svg"
          role="img"
          [attr.aria-label]="'LAB_QC.CHART.ARIA_LABEL' | translate"
          [style.height.px]="plotHeight"
        >
          @for (band of group().bands; track $index) {
            <rect
              x="0"
              width="100%"
              [attr.y]="offset(band.y)"
              [attr.height]="offset(band.height)"
              [class]="'lj-band lj-band-' + band.zone"
            />
          }
          @for (line of group().lines; track $index) {
            <line
              x1="0"
              x2="100%"
              [attr.y1]="offset(line.y)"
              [attr.y2]="offset(line.y)"
              [class]="'lj-line lj-line-' + line.kind"
            />
          }
          @for (seg of group().segments; track $index) {
            <line
              class="lj-trace"
              [attr.x1]="offset(seg.x1)"
              [attr.y1]="offset(seg.y1)"
              [attr.x2]="offset(seg.x2)"
              [attr.y2]="offset(seg.y2)"
            />
          }
          @for (pt of group().points; track $index) {
            <circle
              [attr.cx]="offset(pt.x)"
              [attr.cy]="offset(pt.y)"
              r="4"
              [class]="'lj-point lj-point-' + pt.zone"
            >
              <title>{{ pt.title }}</title>
            </circle>
          }
        </svg>
        <div class="lj-x">
          @for (lbl of group().xAxisLabels; track lbl.label) {
            <span
              [class]="'lj-x-' + lbl.anchor"
              [style.left.%]="lbl.anchor === 'middle' ? lbl.x : null"
            >
              {{ lbl.label }}
            </span>
          }
        </div>
      </div>
      <figcaption class="lj-legend">
        <span
          ><span class="lj-dot lj-dot-ok" aria-hidden="true"></span
          >{{ 'LAB_QC.CHART.LEGEND_OK' | translate }}</span
        >
        <span
          ><span class="lj-dot lj-dot-warn" aria-hidden="true"></span
          >{{ 'LAB_QC.CHART.LEGEND_WARN' | translate }}</span
        >
        <span
          ><span class="lj-dot lj-dot-fail" aria-hidden="true"></span
          >{{ 'LAB_QC.CHART.LEGEND_FAIL' | translate }}</span
        >
      </figcaption>
    </figure>
  `,
  styles: `
    :host {
      display: block;
      width: 100%;
    }
    .lj {
      margin: 0;
      font-size: 0.6875rem;
      color: #4b5563;
    }
    /* Y labels | plot, then the X labels under the plot. */
    .lj-grid {
      display: grid;
      grid-template-columns: max-content minmax(0, 1fr);
      column-gap: 0.5rem;
      row-gap: 0.25rem;
    }
    .lj-y {
      display: grid;
      grid-template-rows: 100%;
      justify-items: end;
    }
    /* Every label shares one cell, so the column is as wide as the widest label. */
    .lj-y span {
      grid-area: 1 / 1;
      position: relative;
      align-self: start;
      line-height: 1;
      white-space: nowrap;
      transform: translateY(-50%);
      font-variant-numeric: tabular-nums;
    }
    .lj-chart {
      display: block;
      width: 100%;
      border: 1px solid #d1d5db;
      border-radius: 4px;
      overflow: hidden;
    }
    .lj-band-ok {
      fill: #f0fdf4;
    }
    .lj-band-near {
      fill: #fffbeb;
    }
    .lj-band-warn {
      fill: #fef3c7;
    }
    .lj-band-reject {
      fill: #fee2e2;
    }
    .lj-line {
      stroke-width: 0.8;
      stroke-dasharray: 4 3;
    }
    .lj-line-mean {
      stroke: #374151;
      stroke-width: 1.5;
      stroke-dasharray: 6 3;
    }
    .lj-line-sd1 {
      stroke: #6b7280;
    }
    .lj-line-sd2 {
      stroke: #d97706;
    }
    .lj-line-sd3 {
      stroke: #dc2626;
    }
    .lj-trace {
      stroke: #9ca3af;
      stroke-width: 1;
    }
    .lj-point {
      stroke-width: 1.5;
      cursor: crosshair;
    }
    .lj-point-ok,
    .lj-dot-ok {
      fill: #22c55e;
      stroke: #166534;
      background: #22c55e;
      border-color: #166534;
    }
    .lj-point-warn,
    .lj-dot-warn {
      fill: #f59e0b;
      stroke: #92400e;
      background: #f59e0b;
      border-color: #92400e;
    }
    .lj-point-fail,
    .lj-dot-fail {
      fill: #ef4444;
      stroke: #991b1b;
      background: #ef4444;
      border-color: #991b1b;
    }
    .lj-x {
      grid-column: 2;
      position: relative;
      height: 1rem;
    }
    .lj-x span {
      position: absolute;
      top: 0;
      white-space: nowrap;
    }
    .lj-x-start {
      left: 0;
    }
    .lj-x-end {
      right: 0;
    }
    .lj-x-middle {
      transform: translateX(-50%);
    }
    /* The legend sits under the chart and wraps: it never covers a point. */
    .lj-legend {
      display: flex;
      flex-wrap: wrap;
      gap: 0.25rem 1rem;
      margin-top: 0.5rem;
      font-size: 0.75rem;
      color: #374151;
    }
    .lj-legend > span {
      display: inline-flex;
      align-items: center;
      gap: 0.375rem;
    }
    .lj-dot {
      width: 0.625rem;
      height: 0.625rem;
      border: 1.5px solid;
      border-radius: 50%;
      flex: none;
    }
  `,
})
export class LeveyJenningsChartComponent {
  readonly group = input.required<LjGroup>();
  protected readonly plotHeight = LJ_PLOT_HEIGHT_PX;

  /** A position or a size inside the plot, as the SVG attribute takes it. */
  protected offset(share: number): string {
    return `${share}%`;
  }
}
