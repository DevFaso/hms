import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { MinorReadOnlyService } from './minor-read-only.service';

/**
 * QA D6403: the read-only banner of a minor's account (13-14, or under 13), on every page of the patient portal,
 * not only on family access and sharing. The shell shows it above the page while the active role is PATIENT.
 */
@Component({
  selector: 'app-minor-read-only-banner',
  standalone: true,
  imports: [TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `@if (minor.bannerKey(); as key) {
    <div class="minor-read-only-banner" role="note" data-testid="minor-read-only-banner">
      <span class="material-symbols-outlined" aria-hidden="true">lock</span>
      <p>{{ key | translate }}</p>
    </div>
  }`,
  styles: `
    .minor-read-only-banner {
      display: flex;
      gap: 0.5rem;
      align-items: flex-start;
      margin: 0 0 1rem;
      padding: 0.75rem 1rem;
      border-radius: 8px;
      border: 1px solid var(--color-info-border, #b6d0ee);
      background: var(--color-info-bg, #eef4fb);
      color: var(--color-text, #1f2937);
      font-size: 0.9375rem;
      line-height: 1.45;
    }
    .minor-read-only-banner p {
      margin: 0;
      min-width: 0;
      overflow-wrap: anywhere;
    }
  `,
})
export class MinorReadOnlyBannerComponent {
  protected readonly minor = inject(MinorReadOnlyService);

  constructor() {
    this.minor.ensureLoaded();
  }
}
