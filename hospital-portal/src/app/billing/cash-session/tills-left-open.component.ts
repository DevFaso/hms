import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

import { CashSession } from '../../services/cash-session.service';
import { CfaPipe } from '../../shared/pipes/cfa.pipe';
import { DayMonthPipe } from '../../shared/pipes/day-month.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';

/**
 * QA D6207 (r94): the tills still open from a business day already over, shown whatever day the
 * page is on (a till left open eight days with cash in it was invisible on today's view). Each one
 * opens its day, where it is counted and closed; nothing is closed automatically.
 */
@Component({
  selector: 'app-tills-left-open',
  standalone: true,
  imports: [TranslatePipe, CfaPipe, DayMonthPipe, KeyLabelPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (sessions().length > 0) {
      <div class="cash-left-open" role="alert" data-testid="cash-left-open">
        <p class="cash-left-open__title">
          <span class="material-symbols-outlined" aria-hidden="true">warning</span>
          {{ 'BILLING.CASH_SESSION.LEFT_OPEN_TITLE' | translate }}
        </p>
        <p class="field-hint">{{ 'BILLING.CASH_SESSION.LEFT_OPEN_HINT' | translate }}</p>
        <ul class="cash-left-open__list">
          @for (s of sessions(); track s.id) {
            <li [attr.data-testid]="'cash-left-open-' + s.id">
              <strong>{{ s.till | keyLabel: 'BILLING.CASH_SESSION.TILLS.' }}</strong>
              @if (showCashier() && s.cashierName) {
                · {{ s.cashierName }}
              }
              · {{ s.businessDate | dayMonth: undefined : true }} ·
              {{ 'BILLING.CASH_SESSION.CASH_TO_COUNT' | translate }}{{ 'COMMON.COLON' | translate }}
              {{ s.cashToCount | cfa }}
              <button
                type="button"
                class="btn-secondary btn-sm"
                [attr.data-testid]="'cash-left-open-show-' + s.id"
                (click)="show.emit(s.businessDate)"
              >
                {{ 'BILLING.CASH_SESSION.LEFT_OPEN_SHOW' | translate }}
              </button>
            </li>
          }
        </ul>
      </div>
    }
  `,
  styles: [
    `
      .cash-left-open {
        margin: 0 0 1rem;
        padding: 0.75rem 1rem;
        border: 1px solid var(--warning-border, #f5c26b);
        border-radius: 8px;
        background: var(--warning-bg, #fffaeb);
      }
      .cash-left-open__title {
        display: flex;
        align-items: center;
        gap: 0.375rem;
        margin: 0 0 0.25rem;
        font-weight: 600;
        color: var(--warning-text, #93370d);
      }
      .cash-left-open__list {
        margin: 0.5rem 0 0;
        padding-left: 1.25rem;
      }
      .cash-left-open__list li {
        margin-bottom: 0.375rem;
        overflow-wrap: anywhere;
      }
      .cash-left-open__list button {
        margin-left: 0.5rem;
      }
      /* QA r127 B-08: on a phone the button takes the row's width (_page-common.scss); with its
         left margin it ran past the list. It sits under its line there, flush with it. */
      @media (max-width: 640px) {
        .cash-left-open__list button {
          margin: 0.25rem 0 0;
        }
      }
    `,
  ],
})
export class TillsLeftOpenComponent {
  /** The open sessions of days already over (GET /cash-sessions/left-open). */
  readonly sessions = input<CashSession[]>([]);
  /** The supervisor's view names the cashier; the cashier's own view does not need to. */
  readonly showCashier = input(false);
  /** The business day (yyyy-MM-dd) to open. */
  readonly show = output<string>();
}
