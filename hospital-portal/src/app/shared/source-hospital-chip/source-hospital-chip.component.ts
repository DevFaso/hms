import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

/**
 * QA R116-P5-02: a row recorded at another hospital says which one. At hospital B the chart review
 * listed hospital A's visits, notes, medications and imaging with no hospital, so a TKG visit and a
 * TNM visit read the same and the reader did not know whom to call or whose norms applied.
 *
 * Shown only when the row's hospital is known and is not the reader's (`readerHospitalId`): the
 * reader's own rows stay as they were. `scripts/chart-row-source.test.mjs` keeps every chart-review
 * row on it.
 */
@Component({
  selector: 'app-source-hospital-chip',
  standalone: true,
  imports: [TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (shown()) {
      <span
        class="shc"
        data-testid="source-hospital-chip"
        [attr.title]="'CHART_REVIEW.RECORDED_AT' | translate: { hospital: hospitalName() }"
      >
        <span class="material-symbols-outlined shc-icon" aria-hidden="true">apartment</span>
        <span class="shc-visually-hidden">{{
          'CHART_REVIEW.RECORDED_AT' | translate: { hospital: hospitalName() }
        }}</span>
        <span aria-hidden="true">{{ hospitalName() }}</span>
      </span>
    }
  `,
  styles: [
    `
      :host {
        display: inline;
      }
      .shc {
        display: inline-flex;
        align-items: center;
        gap: 0.25rem;
        max-width: 100%;
        padding: 0 0.5rem;
        border: 1px solid var(--border);
        border-radius: 999px;
        font-size: 0.75rem;
        color: var(--text-secondary);
        overflow-wrap: anywhere;
      }
      .shc-icon {
        font-size: 0.875rem;
      }
      .shc-visually-hidden {
        position: absolute;
        width: 1px;
        height: 1px;
        overflow: hidden;
        clip: rect(0 0 0 0);
        white-space: nowrap;
      }
    `,
  ],
})
export class SourceHospitalChipComponent {
  readonly hospitalId = input<string | null | undefined>(null);
  readonly hospitalName = input<string | null | undefined>(null);
  /** The hospital the chart is read at: its own rows carry no chip. */
  readonly readerHospitalId = input<string | null | undefined>(null);

  protected readonly shown = computed(
    () =>
      !!this.hospitalName() &&
      !!this.hospitalId() &&
      !!this.readerHospitalId() &&
      this.hospitalId() !== this.readerHospitalId(),
  );
}
