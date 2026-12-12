import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { RoleContextService } from '../../core/role-context.service';
import { displayTimeZone } from '../hospital-clock';

/**
 * The offset of a zone from UTC right now, as "UTC+0", "UTC+1" or "UTC-5:30". Empty when the
 * browser cannot name it: the note then shows the zone alone.
 */
export function utcOffsetLabel(timeZone: string, at: Date = new Date()): string {
  try {
    const name = new Intl.DateTimeFormat('en-US', { timeZone, timeZoneName: 'shortOffset' })
      .formatToParts(at)
      .find((part) => part.type === 'timeZoneName')?.value;
    const match = /^(?:GMT|UTC)([+-]\d{1,2}(?::\d{2})?)?$/.exec(name ?? '');
    return match ? `UTC${match[1] ?? '+0'}` : '';
  } catch {
    return '';
  }
}

/**
 * Names the zone the times of a page are shown in. Times on screen follow the hospital the session
 * acts at (`displayTimeZone`), not the reader's browser; on the platform view, where no hospital is
 * selected, they follow the platform default. A reader in another zone needs to be told which.
 */
@Component({
  selector: 'app-time-zone-note',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TranslatePipe],
  template: `
    <span class="time-zone-note" role="note" data-testid="time-zone-note">
      {{
        (hospitalSelected() ? 'TIME_ZONE_NOTE.HOSPITAL' : 'TIME_ZONE_NOTE.PLATFORM')
          | translate: { zone: zoneLabel() }
      }}
    </span>
  `,
  styles: [
    `
      .time-zone-note {
        color: var(--text-secondary, #52667b);
        font-size: 0.75rem;
      }
    `,
  ],
})
export class TimeZoneNoteComponent {
  private readonly context = inject(RoleContextService);

  readonly hospitalSelected = computed(() => this.context.effectiveHospitalIdForRequest() != null);

  /** "Africa/Ouagadougou, UTC+0": the zone's name, then its offset when the browser knows it. */
  readonly zoneLabel = computed(() => {
    const zone = displayTimeZone();
    const offset = utcOffsetLabel(zone);
    return offset ? `${zone}, ${offset}` : zone;
  });
}
