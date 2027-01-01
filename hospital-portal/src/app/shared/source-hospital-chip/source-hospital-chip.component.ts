import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

/**
 * QA R116-P5-02: a row recorded at another hospital says which one. At hospital B the chart review
 * listed hospital A's visits, notes, medications and imaging with no hospital, so a TKG visit and a
 * TNM visit read the same and the reader did not know whom to call or whose norms applied.
 *
 * Shown when the row's hospital is not the reader's (`readerHospitalId`). QA r125 (owner report): it
 * is also shown when no reader hospital is known (a platform administrator reading every hospital at
 * once saw no hospital on any row), and on the reader's own rows when the list mixes hospitals
 * (`mixed`). A row of another hospital whose name is not on file says so, as the printed record does.
 * `scripts/chart-row-source.test.mjs` keeps every chart row on it.
 */
@Component({
  selector: 'app-source-hospital-chip',
  standalone: true,
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (shown()) {
      <span
        class="shc"
        data-testid="source-hospital-chip"
        [attr.title]="
          name()
            ? ('CHART_REVIEW.RECORDED_AT' | translate: { hospital: name() })
            : ('CHART_REVIEW.RECORDED_ELSEWHERE' | translate)
        "
      >
        <span class="material-symbols-outlined shc-icon" aria-hidden="true">apartment</span>
        @if (name()) {
          <span class="shc-visually-hidden">{{
            'CHART_REVIEW.RECORDED_AT' | translate: { hospital: name() }
          }}</span>
          <span aria-hidden="true">{{ name() }}</span>
        } @else {
          <span>{{ 'CHART_REVIEW.RECORDED_ELSEWHERE' | translate }}</span>
        }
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
  /** The hospital the chart is read at; absent when the reader acts at no single hospital. */
  readonly readerHospitalId = input<string | null | undefined>(null);
  /** The list holds rows of more than one hospital: the reader's own rows are named too. */
  readonly mixed = input(false);

  protected readonly name = computed(() => (this.hospitalName() ?? '').trim());

  protected readonly shown = computed(() => {
    const id = this.hospitalId();
    const reader = this.readerHospitalId();
    const elsewhere = !!id && !!reader && id !== reader;
    if (!this.name()) return elsewhere;
    return this.mixed() || !reader || !id || id !== reader;
  });
}
