import { ChangeDetectionStrategy, Component } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

/** QA D6403: why a write action is not offered on a read-only minor's account. */
@Component({
  selector: 'app-minor-action-note',
  standalone: true,
  imports: [TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<p class="minor-action-note" role="note" data-testid="minor-action-note">
    {{ 'MINOR_RIGHTS.ACTION_NEEDS_PARENT' | translate }}
  </p>`,
  styles: `
    .minor-action-note {
      margin: 0;
      padding: 0.5rem 0.75rem;
      border-radius: 6px;
      background: var(--color-info-bg, #eef4fb);
      color: var(--color-text, #1f2937);
      font-size: 0.875rem;
      line-height: 1.4;
      max-width: 40rem;
    }
  `,
})
export class MinorActionNoteComponent {}
