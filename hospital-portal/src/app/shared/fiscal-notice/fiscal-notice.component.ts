import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

/** The hospital's tax office (scorecard M6); the server sends it on every invoice and bordereau. */
export type TaxAttachment = 'DGE' | 'DME' | 'RSI' | 'CME' | 'UNKNOWN';

/**
 * Scorecard M6: e-Keneya is not homologated, so what it shows and prints as an invoice, a receipt or a bordereau
 * says that it is a management document and not the certified invoice (FEC) of a hospital attached to the DGE or a
 * DME. The softer « Document de gestion » when the attachment is unknown (or missing); nothing for the RSI and the
 * CME. The same rule, and the same words, as the server's PDFs ({@code FiscalNotice}).
 */
@Component({
  selector: 'app-fiscal-notice',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TranslatePipe],
  template: `
    @if (level() === 'full') {
      <p class="fiscal-notice" role="note" data-testid="fiscal-notice">
        {{ 'FISCAL_NOTICE.NOT_CERTIFIED' | translate }}
      </p>
    } @else if (level() === 'soft') {
      <p class="fiscal-notice" role="note" data-testid="fiscal-notice">
        {{ 'FISCAL_NOTICE.MANAGEMENT_DOCUMENT' | translate }}
      </p>
    }
  `,
  styles: [
    `
      .fiscal-notice {
        margin: 0 0 0.75rem;
        font-size: 0.8125rem;
        font-weight: 600;
        color: var(--text-secondary, #475467);
      }
      @media print {
        .fiscal-notice {
          color: #000;
        }
      }
    `,
  ],
})
export class FiscalNoticeComponent {
  readonly attachment = input<TaxAttachment | string | null | undefined>(null);

  readonly level = computed<'full' | 'soft' | 'none'>(() => {
    switch (this.attachment()) {
      case 'DGE':
      case 'DME':
        return 'full';
      case 'RSI':
      case 'CME':
        return 'none';
      default:
        return 'soft';
    }
  });
}
