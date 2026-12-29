import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

import { PluralPipe } from '../shared/i18n/plural';

import { OfflineVitalsQueueService } from './offline-vitals-queue.service';

/**
 * Offline phase 1, on the sign-in page: sets of vital signs wait on this device. Only their number
 * is known here (nobody is signed in, so none can be read): whoever entered them is told to sign
 * in on this device, and anybody else that they are not lost.
 */
@Component({
  selector: 'app-offline-device-notice',
  standalone: true,
  imports: [PluralPipe, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (queue.othersWaiting() > 0) {
      <p class="offline-device-notice" role="status" data-testid="offline-device-notice">
        {{ 'OFFLINE.DEVICE.WAITING' | plural: queue.othersWaiting() }}
      </p>
    }
    @if (queue.vouchedSignedOut() > 0) {
      <!-- QA OFF-01: the session ended during a cut; this page still knows when the sets were taken. -->
      <p class="offline-device-notice" role="status" data-testid="offline-device-keep-page">
        {{ 'OFFLINE.DEVICE.KEEP_PAGE' | translate }}
      </p>
    }
  `,
  styles: [
    `
      .offline-device-notice {
        margin: 12px 0 0;
        padding: 10px 12px;
        border: 1px solid var(--warning-text);
        border-radius: 8px;
        background: var(--surface);
        color: var(--text-primary);
        font-size: 0.875rem;
        line-height: 1.45;
      }
    `,
  ],
})
export class OfflineDeviceNoticeComponent {
  protected readonly queue = inject(OfflineVitalsQueueService);
}
