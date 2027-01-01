import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

import { TranslatePipe } from '@ngx-translate/core';

import { CdsCard, CdsIndicator } from './cds-card.model';

/**
 * Renders a stack of CDS Hooks cards returned by the HMS backend rule
 * engine. The component is presentation-only: it does not call the API,
 * does not block submission, and never mutates its inputs. Hosts decide
 * what to do with critical advisories (e.g. require a forceOverride
 * checkbox before re-submitting).
 *
 * <p>Indicator → CSS class mapping:
 * <ul>
 *   <li>{@code critical} → red banner, "alert" iconography</li>
 *   <li>{@code warning}  → amber banner</li>
 *   <li>{@code info}     → neutral banner</li>
 * </ul>
 */
@Component({
  selector: 'app-cds-card-list',
  standalone: true,
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (hasCards()) {
      <ul class="cds-card-list" data-testid="cds-card-list">
        @for (card of orderedCards(); track trackByCard($index, card)) {
          <li
            class="cds-card"
            [class.cds-card--critical]="card.indicator === 'critical'"
            [class.cds-card--warning]="card.indicator === 'warning'"
            [class.cds-card--info]="card.indicator === 'info'"
            [attr.data-indicator]="card.indicator"
          >
            <div class="cds-card__header">
              <span class="cds-card__indicator">{{
                indicatorLabel(card.indicator) | translate
              }}</span>
              @if (card.source.label) {
                <span class="cds-card__source">{{ card.source.label }}</span>
              }
            </div>
            <p class="cds-card__summary">{{ card.summary }}</p>
            @if (card.detail) {
              <p class="cds-card__detail">{{ card.detail }}</p>
            }
          </li>
        }
      </ul>
    }
  `,
  styleUrl: './cds-card.component.scss',
})
export class CdsCardListComponent {
  readonly cards = input<CdsCard[]>([]);

  protected readonly orderedCards = computed(() => {
    const rank = (indicator: CdsIndicator) =>
      indicator === 'critical' ? 0 : indicator === 'warning' ? 1 : 2;
    return [...(this.cards() ?? [])].sort((a, b) => rank(a.indicator) - rank(b.indicator));
  });

  protected readonly hasCards = computed(() => (this.cards() ?? []).length > 0);

  protected indicatorLabel(indicator: CdsIndicator): string {
    return `CDS.INDICATOR.${indicator.toUpperCase()}`;
  }

  /**
   * Public so unit tests can assert the keying contract directly.
   * `uuid` wins when present (unique per backend response); summary
   * is the fallback so two cards with the same uuid-less summary
   * still trackBy stably across re-renders.
   */
  trackByCard(_index: number, card: CdsCard): string {
    return card.uuid ?? card.summary;
  }
}
