import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { LabCorrectionBadgeComponent } from '../../lab/shared/lab-correction-badge.component';
import { LabResultSummary } from '../../services/patient-portal.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { LabValuePipe } from '../../shared/pipes/lab-value.pipe';
import { labRangeBar } from './lab-range-trend';

/**
 * r95-m item 6: where a released numeric result sits against its reference
 * range. The marker takes the colour of the flag the server sent; the flag is
 * also written beside the value, so the colour is never the only signal.
 * Renders nothing when the result has no numeric value or no numeric range.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.OnPush,
  selector: 'app-patient-lab-range-bar',
  imports: [TranslateModule, EnumLabelPipe, LabValuePipe, LabCorrectionBadgeComponent],
  template: `
    @if (bar(); as b) {
      <section class="range-bar" [attr.aria-labelledby]="id() + '-title'" data-testid="range-bar">
        <h2 [id]="id() + '-title'">{{ 'PORTAL.LAB_RESULTS.REFERENCE_RANGE' | translate }}</h2>
        <p class="value-row">
          <span class="sr-only">{{ 'PORTAL.LAB_RESULTS.RESULT' | translate }}</span>
          <strong>{{ lab().result | labValue: lab().unit }}</strong>
          <!-- QA D1016: a corrected result is marked wherever its value is shown -->
          <app-lab-correction-badge [corrected]="lab().corrected" audience="patient" />
          {{ ' ' }}
          <span [class]="'flag ' + b.tone" data-testid="range-flag">{{
            lab().isUngraded
              ? ('PORTAL.LAB_RESULTS.NOT_GRADED_STATUS' | translate)
              : (lab().status | enumLabel: 'status')
          }}</span>
        </p>
        <div class="scale" aria-hidden="true">
          <div class="track">
            <span
              class="band"
              data-testid="range-band"
              [class.open-start]="b.low === null"
              [class.open-end]="b.high === null"
              [style.left.%]="b.bandStart * 100"
              [style.width.%]="(b.bandEnd - b.bandStart) * 100"
            ></span>
            <span
              [class]="'marker ' + b.tone"
              data-testid="range-marker"
              [style.left.%]="b.position * 100"
            ></span>
          </div>
          <div class="bounds">
            @if (b.low !== null) {
              <span [style.left.%]="b.bandStart * 100">{{ b.low | labValue }}</span>
            }
            @if (b.high !== null) {
              <span [style.left.%]="b.bandEnd * 100">{{ b.high | labValue }}</span>
            }
          </div>
        </div>
        @if (b.clipped) {
          <p class="note" data-testid="range-clipped">
            {{ 'PORTAL.LAB_RESULTS.RANGE_OUTSIDE_SCALE' | translate }}
          </p>
        }
      </section>
    }
  `,
  styles: `
    :host {
      display: block;
    }
    .range-bar {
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
    .value-row {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 10px;
      margin: 10px 0 18px;
    }
    .value-row strong {
      font-size: 20px;
      color: #1e293b;
      overflow-wrap: anywhere;
    }
    .flag {
      padding: 3px 10px;
      border-radius: 999px;
      font-size: 12px;
      font-weight: 700;
    }
    .flag.normal {
      color: #065f46;
      background: #d1fae5;
    }
    .flag.low {
      color: #1e4d7c;
      background: #e4effc;
    }
    .flag.high,
    .flag.abnormal {
      color: #92400e;
      background: #fef3c7;
    }
    .flag.critical {
      color: #991b1b;
      background: #fee2e2;
    }
    .flag.none {
      color: #33415c;
      background: #eef2f7;
    }
    .track {
      position: relative;
      height: 12px;
      border-radius: 6px;
      background: #e2e8f0;
    }
    .band {
      position: absolute;
      top: 0;
      bottom: 0;
      background: #86d9b9;
    }
    /* A half-open range: the shaded half fades out where it has no limit. */
    .band.open-start {
      border-radius: 6px 0 0 6px;
      background: linear-gradient(to right, rgba(134, 217, 185, 0.25), #86d9b9 60%);
    }
    .band.open-end {
      border-radius: 0 6px 6px 0;
      background: linear-gradient(to left, rgba(134, 217, 185, 0.25), #86d9b9 60%);
    }
    .marker {
      position: absolute;
      top: -5px;
      width: 14px;
      height: 14px;
      margin-left: -11px;
      border: 4px solid #fff;
      border-radius: 50%;
      box-shadow: 0 0 0 1px #475569;
      box-sizing: content-box;
    }
    .marker.normal {
      background: #059669;
    }
    .marker.low {
      background: #1e6fb8;
    }
    .marker.high,
    .marker.abnormal {
      background: #d97706;
    }
    .marker.critical {
      background: #dc2626;
    }
    .marker.none {
      background: #64748b;
    }
    .bounds {
      position: relative;
      height: 20px;
      margin-top: 10px;
      font-size: 12px;
      color: #475569;
    }
    .bounds span {
      position: absolute;
      transform: translateX(-50%);
      white-space: nowrap;
    }
    .note {
      margin: 6px 0 0;
      font-size: 12px;
      color: #475569;
    }
  `,
})
export class PatientLabRangeBarComponent {
  readonly lab = input.required<LabResultSummary>();
  readonly bar = computed(() => labRangeBar(this.lab()));
  readonly id = computed(() => 'lab-range-' + this.lab().id);
}
