import {
  ChangeDetectionStrategy,
  Component,
  effect,
  inject,
  input,
  model,
  signal,
  untracked,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';

import {
  DischargeOpenAlert,
  DischargeOpenAlertsSource,
  DischargeService,
} from '../../services/discharge.service';
import { RevealOnShowDirective } from '../a11y/reveal-on-show.directive';
import { DateTimePipe } from '../pipes/date-time.pipe';
import { ServerTimePipe } from '../pipes/server-time.pipe';

/**
 * QA R117-I-04: the patient's urgent alerts nobody has acknowledged, listed in the dialog that discharges them, with
 * the confirmation the server asks for (`confirmOpenAlerts`). It warns and never blocks: with the box ticked the
 * discharge goes through. A list that cannot be read is said, and the box stays available: the server alone decides
 * whether the confirmation was needed.
 *
 * `refresh` moves when a discharge was refused: the list is read again (an alert raised meanwhile) and brought into
 * view.
 */
@Component({
  selector: 'app-discharge-open-alerts',
  standalone: true,
  imports: [FormsModule, TranslateModule, ServerTimePipe, DateTimePipe, RevealOnShowDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (alerts().length || failed()) {
      <div
        class="open-alerts"
        role="group"
        aria-labelledby="discharge-open-alerts-title"
        data-testid="discharge-open-alerts"
        [appRevealOnShow]="answer()"
      >
        <p id="discharge-open-alerts-title" class="open-alerts__title" role="alert">
          {{
            (failed() ? 'DISCHARGE.OPEN_ALERTS_FAILED' : 'DISCHARGE.OPEN_ALERTS_TITLE') | translate
          }}
        </p>
        @if (alerts().length) {
          <ul>
            @for (alert of alerts(); track alert.id) {
              <li data-testid="discharge-open-alert">
                @if (alert.label) {
                  <strong>{{ alert.label }}</strong>
                }
                @if (alert.message) {
                  <span>{{ alert.message }}</span>
                }
                @if (alert.raisedAt) {
                  <small>{{ alert.raisedAt | serverTime | dateTime: 'dateTime' }}</small>
                }
              </li>
            }
          </ul>
        }
        <label class="open-alerts__confirm" for="discharge-confirm-alerts">
          <input
            type="checkbox"
            name="confirmOpenAlerts"
            data-server-field="confirmOpenAlerts"
            data-testid="discharge-confirm-alerts"
            id="discharge-confirm-alerts"
            [required]="alerts().length > 0"
            [ngModel]="confirmed()"
            (ngModelChange)="confirmed.set($event)"
          />
          <span
            >{{ 'DISCHARGE.OPEN_ALERTS_CONFIRM' | translate }}
            @if (alerts().length) {
              *
            }
          </span>
        </label>
      </div>
    }
  `,
  styles: [
    `
      .open-alerts {
        margin-bottom: 16px;
        padding: 12px 14px;
        border: 1px solid #fca5a5;
        border-left: 4px solid #dc2626;
        border-radius: 8px;
        background: #fef2f2;
        color: #7f1d1d;
      }
      .open-alerts__title {
        margin: 0 0 8px;
        font-weight: 600;
      }
      ul {
        margin: 0 0 8px;
        padding-left: 1.2rem;
        max-height: 14rem;
        overflow-y: auto;
      }
      li {
        margin-bottom: 6px;
        overflow-wrap: anywhere;
      }
      li strong,
      li span,
      li small {
        display: block;
      }
      .open-alerts__confirm {
        display: flex;
        align-items: flex-start;
        gap: 8px;
        min-height: 44px;
        font-weight: 600;
        cursor: pointer;
      }
    `,
  ],
})
export class DischargeOpenAlertsComponent {
  private readonly discharges = inject(DischargeService);

  readonly source = input.required<DischargeOpenAlertsSource>();
  readonly sourceId = input.required<string>();
  readonly refresh = input(0);
  readonly confirmed = model(false);

  protected readonly alerts = signal<DischargeOpenAlert[]>([]);
  protected readonly failed = signal(false);
  /** Brought into view only as the answer to a refused discharge, never when the dialog opens. */
  protected readonly answer = signal<DischargeOpenAlert[] | null>(null);

  constructor() {
    effect((onCleanup) => {
      const source = this.source();
      const id = this.sourceId();
      const refused = this.refresh() > 0;
      const read = untracked(() =>
        this.discharges.openAlerts(source, id).subscribe({
          next: (rows) => {
            const open = rows ?? [];
            // What was confirmed is what was read: another alert asks again.
            const read = new Set(this.alerts().map((alert) => alert.id));
            if (open.some((alert) => !read.has(alert.id))) this.confirmed.set(false);
            this.failed.set(false);
            this.answer.set(refused && open.length > 0 && !this.confirmed() ? open : null);
            this.alerts.set(open);
          },
          error: () => {
            this.alerts.set([]);
            this.failed.set(true);
          },
        }),
      );
      onCleanup(() => read.unsubscribe());
    });
  }
}
