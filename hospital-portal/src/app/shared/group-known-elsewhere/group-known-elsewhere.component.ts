import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

import { GroupKnownElsewhere } from '../../services/transfusion.service';
import { DateTimePipe } from '../pipes/date-time.pipe';
import { ServerTimePipe } from '../pipes/server-time.pipe';

/**
 * QA r125 I-01: a patient typed at another hospital read « not typed » on every blood bank screen, although the
 * chart said the group. This says what the other hospital typed, where and when, and that it is NOT a grouping of
 * this hospital: it informs the reader and changes nothing the server asks for. When the patient is known RhD
 * negative it says so, and names an RhD positive bag about to go out or be hung (`unitRh`). It only ever adds a
 * warning. Shown under the same sharing rules as the chart header (the server decides, never this component).
 */
@Component({
  selector: 'app-group-known-elsewhere',
  standalone: true,
  imports: [TranslatePipe, ServerTimePipe, DateTimePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (known(); as k) {
      <div
        class="group-known-elsewhere"
        [class.rhd-negative]="k.rhdNegative"
        role="alert"
        data-testid="group-known-elsewhere"
      >
        <strong>{{ 'BLOOD_GROUP.KNOWN_ELSEWHERE_TITLE' | translate }}</strong>
        <p data-testid="group-known-elsewhere-group">
          @if (k.typedAt) {
            {{
              'BLOOD_GROUP.KNOWN_ELSEWHERE'
                | translate
                  : {
                      group: k.group,
                      hospital: k.hospitalName || ('BLOOD_GROUP.THE_LAB' | translate),
                      date: (k.typedAt | serverTime | dateTime: 'tableDate') ?? '',
                    }
            }}
          } @else {
            {{
              'BLOOD_GROUP.KNOWN_ELSEWHERE_UNDATED'
                | translate
                  : {
                      group: k.group,
                      hospital: k.hospitalName || ('BLOOD_GROUP.THE_LAB' | translate),
                    }
            }}
          }
        </p>
        @if (k.rhdNegative) {
          <p class="rhd-line" data-testid="group-known-elsewhere-rhd-negative">
            {{ 'BLOOD_GROUP.KNOWN_ELSEWHERE_RHD_NEGATIVE' | translate }}
            @if (unitRh() === 'POSITIVE') {
              <span data-testid="group-known-elsewhere-unit-positive">{{
                'BLOOD_GROUP.KNOWN_ELSEWHERE_UNIT_RHD_POSITIVE' | translate
              }}</span>
            }
          </p>
        }
      </div>
    }
  `,
  styles: [
    `
      .group-known-elsewhere {
        margin-bottom: 14px;
        padding: 12px 14px;
        border-radius: 10px;
        background: #fdf0dc;
        color: #8a5a00;
        font-weight: 600;
        overflow-wrap: anywhere;
      }
      .group-known-elsewhere.rhd-negative {
        background: #fde8e8;
        color: #9b1c1c;
      }
      p {
        margin: 6px 0 0;
        font-weight: 500;
      }
      .rhd-line {
        font-weight: 700;
      }
    `,
  ],
})
export class GroupKnownElsewhereComponent {
  readonly known = input<GroupKnownElsewhere | null | undefined>(null);
  /** The RhD of the bag about to be released or hung, when the screen is about one bag. */
  readonly unitRh = input<string | null | undefined>(null);
}
