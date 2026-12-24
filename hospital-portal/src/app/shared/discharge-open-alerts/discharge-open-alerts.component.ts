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
import { PluralPipe } from '../i18n/plural';
import { DateTimePipe } from '../pipes/date-time.pipe';
import { ServerTimePipe } from '../pipes/server-time.pipe';

/**
 * QA R117-I-04: the patient's urgent alerts nobody has acknowledged, listed in the dialog that discharges them, with
 * the confirmation the server asks for (`confirmedOpenAlerts`: the keys of the alerts listed when the box was ticked,
 * so one raised later is never confirmed unseen). It warns and never blocks: with the box ticked the discharge goes
 * through. A list that cannot be read is said and nothing can be confirmed; the discharge can still be sent, the
 * server alone decides whether a confirmation was needed, and its refusal reads the list again.
 *
 * `refresh` moves when a discharge was refused: the list is read again (an alert raised or made worse meanwhile) and
 * brought into view.
 *
 * Re-test of R117 (F4, F5): the list was a 224 px box that scrolled on its own, with no count: of six alerts two
 * showed, the oldest, and the box could be ticked without seeing the rest. The title and the confirmation now say how
 * many there are, the whole list is laid out (the dialog scrolls, never a box inside it), the newest come first (the
 * server's order) and the ones raised or made worse since the list was last read come before them, marked. The
 * confirmation's refusal is written under the checkbox row, not between the box and its text.
 */
@Component({
  selector: 'app-discharge-open-alerts',
  standalone: true,
  imports: [
    FormsModule,
    TranslateModule,
    ServerTimePipe,
    DateTimePipe,
    RevealOnShowDirective,
    PluralPipe,
  ],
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
        <p
          id="discharge-open-alerts-title"
          class="open-alerts__title"
          role="alert"
          data-testid="discharge-open-alerts-count"
        >
          @if (failed()) {
            {{ 'DISCHARGE.OPEN_ALERTS_FAILED' | translate }}
          } @else {
            {{ 'DISCHARGE.OPEN_ALERTS_COUNT' | plural: alerts().length }}
          }
        </p>
        @if (alerts().length) {
          <ul data-testid="discharge-open-alert-list">
            @for (alert of alerts(); track alert.key) {
              <li data-testid="discharge-open-alert" [class.open-alerts__new]="isNew(alert)">
                @if (isNew(alert)) {
                  <em class="open-alerts__new-mark" data-testid="discharge-open-alert-new">{{
                    'DISCHARGE.OPEN_ALERTS_NEW' | translate
                  }}</em>
                }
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
        @if (!failed()) {
          <!-- checkbox-label: a refusal of this field is written after the row (shared/forms/invalid-fields). -->
          <label class="open-alerts__confirm checkbox-label" for="discharge-confirm-alerts">
            <input
              type="checkbox"
              name="confirmedOpenAlerts"
              data-server-field="confirmedOpenAlerts"
              data-testid="discharge-confirm-alerts"
              id="discharge-confirm-alerts"
              required
              [ngModel]="confirmed().length > 0"
              (ngModelChange)="confirm($event)"
            />
            <span>{{ 'DISCHARGE.OPEN_ALERTS_CONFIRM' | plural: alerts().length }} *</span>
          </label>
        }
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
      /* The whole list, at every width: never a box that scrolls inside the dialog. */
      ul {
        margin: 0 0 8px;
        padding-left: 1.2rem;
      }
      li {
        margin-bottom: 6px;
        overflow-wrap: anywhere;
      }
      li strong,
      li span,
      li small,
      li em {
        display: block;
      }
      .open-alerts__new-mark {
        font-style: normal;
        font-weight: 700;
        text-transform: uppercase;
        font-size: 0.75rem;
        letter-spacing: 0.02em;
      }
      .open-alerts__confirm {
        display: flex;
        align-items: flex-start;
        gap: 8px;
        min-height: 44px;
        font-weight: 600;
        cursor: pointer;
      }
      .open-alerts__confirm input {
        flex: 0 0 auto;
        margin-top: 3px;
      }
      .open-alerts__confirm span {
        flex: 1 1 auto;
        min-width: 0;
      }
    `,
  ],
})
export class DischargeOpenAlertsComponent {
  private readonly discharges = inject(DischargeService);

  readonly source = input.required<DischargeOpenAlertsSource>();
  readonly sourceId = input.required<string>();
  readonly refresh = input(0);
  /** The keys of the alerts shown and confirmed; none while the box is not ticked. */
  readonly confirmed = model<readonly string[]>([]);

  protected readonly alerts = signal<DischargeOpenAlert[]>([]);
  protected readonly failed = signal(false);
  /** The alerts raised or made worse since the list was last read here; none on the first reading. */
  private readonly fresh = signal<ReadonlySet<string>>(new Set());
  /**
   * The last list read for this discharge, and what it held. Kept apart from the list shown: a reading that found
   * no alert is still a reading, and an alert raised after it is new (review of #1800).
   */
  private lastRead: { of: string; keys: ReadonlySet<string> } | null = null;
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
            const listed = rows ?? [];
            // Raised or made worse since the list shown: first, and marked. Then the server's order, the newest first.
            const of = `${source}:${id}`;
            const before = this.lastRead?.of === of ? this.lastRead.keys : null;
            const fresh = new Set(
              before === null
                ? []
                : listed.filter((alert) => !before.has(alert.key)).map((alert) => alert.key),
            );
            this.lastRead = { of, keys: new Set(listed.map((alert) => alert.key)) };
            const open = [
              ...listed.filter((alert) => fresh.has(alert.key)),
              ...listed.filter((alert) => !fresh.has(alert.key)),
            ];
            this.fresh.set(fresh);
            // What was confirmed is what was read: another alert asks again.
            const confirmed = new Set(this.confirmed());
            if (open.some((alert) => !confirmed.has(alert.key))) this.confirmed.set([]);
            this.failed.set(false);
            this.answer.set(
              refused && open.length > 0 && this.confirmed().length === 0 ? open : null,
            );
            this.alerts.set(open);
          },
          error: () => {
            this.alerts.set([]);
            this.confirmed.set([]);
            this.failed.set(true);
          },
        }),
      );
      onCleanup(() => read.unsubscribe());
    });
  }

  protected isNew(alert: DischargeOpenAlert): boolean {
    return this.fresh().has(alert.key);
  }

  protected confirm(ticked: boolean): void {
    this.confirmed.set(ticked ? this.alerts().map((alert) => alert.key) : []);
  }
}
