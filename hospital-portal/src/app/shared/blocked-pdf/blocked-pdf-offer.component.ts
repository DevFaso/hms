import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

import { BlockedPdfService } from './blocked-pdf.service';

/**
 * The browser blocked the tab a PDF was opened in: the reader is told, and the
 * PDF is saved only if they press "Télécharger le PDF" (blocked-pdf.service.ts).
 */
@Component({
  selector: 'app-blocked-pdf-offer',
  standalone: true,
  imports: [TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (pdf.blocked(); as blocked) {
      <section class="blocked-pdf" role="alert" data-testid="blocked-pdf-offer">
        <p>{{ 'BLOCKED_PDF.MESSAGE' | translate }}</p>
        <!-- Which document the button saves: two labels of one order are told apart. -->
        <p data-testid="blocked-pdf-name">
          {{ 'BLOCKED_PDF.DOCUMENT' | translate: { name: blocked.filename } }}
        </p>
        <button type="button" data-testid="blocked-pdf-download" (click)="pdf.download(blocked)">
          {{ 'BLOCKED_PDF.DOWNLOAD' | translate }}
        </button>
        <button type="button" data-testid="blocked-pdf-dismiss" (click)="pdf.dismiss(blocked)">
          {{ 'COMMON.CLOSE' | translate }}
        </button>
      </section>
    }
  `,
  styles: [
    `
      .blocked-pdf {
        position: fixed;
        z-index: 1050;
        bottom: 1rem;
        left: 1rem;
        right: 1rem;
        max-width: 36rem;
        margin: 0 auto;
        padding: 1rem;
        border: 1px solid var(--border, #cbd5e1);
        border-radius: 0.5rem;
        background: var(--surface, #fff);
        color: var(--text-primary, #0f172a);
        overflow-wrap: anywhere;
      }
      p {
        margin: 0 0 0.5rem;
      }
      button {
        min-height: 44px;
        margin: 0.25rem 0.5rem 0.25rem 0;
        padding: 0.5rem 1rem;
        border: 1px solid var(--border, #cbd5e1);
        border-radius: 0.5rem;
        background: var(--surface, #fff);
        color: var(--text-primary, #0f172a);
        font: inherit;
        cursor: pointer;
      }
      button:first-of-type {
        background: var(--primary, #0e7c6b);
        border-color: var(--primary, #0e7c6b);
        color: white;
      }
      @media print {
        :host {
          display: none;
        }
      }
    `,
  ],
})
export class BlockedPdfOfferComponent {
  readonly pdf = inject(BlockedPdfService);
}
