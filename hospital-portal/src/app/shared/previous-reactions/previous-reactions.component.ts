import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

import { PreviousReaction } from '../../services/transfusion.service';
import { DateTimePipe } from '../pipes/date-time.pipe';
import { ServerTimePipe } from '../pipes/server-time.pipe';

/**
 * QA R117-I-02: the patient's earlier transfusion reactions, said where blood is asked for, issued and checked at
 * the bedside. It warns and never blocks: the decision stays with the clinician. A reaction recorded at another
 * hospital names that hospital.
 */
@Component({
  selector: 'app-previous-reactions',
  standalone: true,
  imports: [TranslateModule, ServerTimePipe, DateTimePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (reactions()?.length) {
      <div class="previous-reactions" role="alert" data-testid="previous-reactions">
        <strong>{{ 'TRANSFUSION.PREVIOUS_REACTIONS' | translate }}</strong>
        <ul>
          @for (reaction of reactions(); track $index) {
            <li>
              {{
                (reaction.hospitalName
                  ? 'TRANSFUSION.PREVIOUS_REACTION_ELSEWHERE'
                  : 'TRANSFUSION.PREVIOUS_REACTION'
                )
                  | translate
                    : {
                        type: typeKey(reaction) | translate,
                        severity: severityKey(reaction) | translate,
                        date: (reaction.onsetAt | serverTime | dateTime: 'date') ?? '',
                        hospital: reaction.hospitalName ?? '',
                      }
              }}
            </li>
          }
        </ul>
      </div>
    }
  `,
  styles: [
    `
      .previous-reactions {
        margin-bottom: 14px;
        padding: 12px 14px;
        border-radius: 10px;
        background: #fdf0dc;
        color: #8a5a00;
        font-weight: 600;
      }
      ul {
        margin: 6px 0 0;
        padding-left: 1.2rem;
        font-weight: 500;
      }
    `,
  ],
})
export class PreviousReactionsComponent {
  readonly reactions = input<PreviousReaction[] | null | undefined>([]);

  protected typeKey(reaction: PreviousReaction): string {
    return `TRANSFUSION.REACTION_${reaction.type}`;
  }

  protected severityKey(reaction: PreviousReaction): string {
    return `TRANSFUSION.SEVERITY_${reaction.severity}`;
  }
}
