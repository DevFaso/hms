import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

/**
 * QA r117: a list whose read failed. The dispensing queue said « Aucune ordonnance en attente de
 * dispensation » while the server was not answering and orders were waiting; a failure is its own
 * state, with a retry, and is never worded as an empty list.
 *
 * Two wordings: nothing could be read, or (with `stale`) the rows an earlier read left on screen
 * may be out of date. The stale notice is one line above those rows; `compact` gives the same
 * one-line shape to a failure inside a form.
 */
@Component({
  selector: 'app-list-load-failed',
  standalone: true,
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<div class="notice" [class.compact]="stale() || compact()" role="alert">
    <span class="material-symbols-outlined" aria-hidden="true">{{
      stale() ? 'sync_problem' : 'error'
    }}</span>
    <p>{{ (stale() ? 'COMMON.LIST_STALE' : 'COMMON.LIST_LOAD_FAILED') | translate }}</p>
    <button type="button" class="btn-secondary" [disabled]="retrying()" (click)="retry.emit()">
      {{ 'COMMON.RETRY' | translate }}
    </button>
  </div>`,
  styles: `
    :host {
      display: block;
    }
    .notice {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 0.75rem;
      padding: 2rem 1.5rem;
      border: 1px solid currentColor;
      border-radius: 12px;
      color: var(--danger-text);
      text-align: center;
    }
    .notice p {
      margin: 0;
      font-size: 0.9375rem;
    }
    .notice .material-symbols-outlined {
      flex: none;
      font-size: 2rem;
    }
    .notice.compact {
      flex-flow: row wrap;
      gap: 0.5rem 0.75rem;
      margin-bottom: 0.75rem;
      padding: 0.625rem 0.875rem;
      border-radius: 8px;
      color: var(--warning-text);
      text-align: start;
    }
    .notice.compact p {
      flex: 1 1 16rem;
      font-size: 0.875rem;
    }
    .notice.compact .material-symbols-outlined {
      font-size: 1.25rem;
    }
  `,
})
export class ListLoadFailedComponent {
  /** Rows of an earlier, successful read are still on screen under this notice. */
  readonly stale = input(false);
  /** The one-line shape, for a failure inside a form (a picker's options that did not load). */
  readonly compact = input(false);
  /** The retry is already on its way: the button waits for it. */
  readonly retrying = input(false);
  readonly retry = output<void>();
}
