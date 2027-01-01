import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

/**
 * Offline phase 1, at the nurse station: the connection is down, so the lists a set of vital
 * signs is recorded from are shown as they were at the last answer, and only vital signs can be
 * entered. `time` is that last answer's time of day, already formatted.
 */
@Component({
  selector: 'app-offline-lists-note',
  standalone: true,
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <p class="offline-lists-note" role="status" data-testid="nurse-offline-lists">
      <strong>{{ 'OFFLINE.NURSE.LISTS_TITLE' | translate }}</strong>
      {{ 'OFFLINE.NURSE.LISTS_AS_OF' | translate: { time: time() } }}
      {{ 'OFFLINE.NURSE.LISTS_HELP' | translate }}
    </p>
  `,
  styles: [
    `
      .offline-lists-note {
        margin: 0 0 16px;
        padding: 12px 14px;
        border: 1px solid var(--warning-text);
        border-radius: 8px;
        background: var(--surface);
        color: var(--text-primary);
        line-height: 1.45;
      }
      .offline-lists-note strong {
        display: block;
        color: var(--warning-text);
      }
    `,
  ],
})
export class OfflineListsNoteComponent {
  readonly time = input.required<string>();
}
