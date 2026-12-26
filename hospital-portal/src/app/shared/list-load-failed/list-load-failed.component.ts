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
    <p>{{ (stale() ? staleKey() : 'COMMON.LIST_LOAD_FAILED') | translate }}</p>
    <!-- The button stays while the retry is on its way (aria-disabled, never removed or
         disabled): the keyboard focus that pressed it is still on it when the answer lands. -->
    <button
      type="button"
      class="btn-secondary"
      [attr.aria-disabled]="retrying() ? 'true' : null"
      [attr.aria-busy]="retrying() ? 'true' : null"
      (click)="onRetry()"
    >
      @if (retrying()) {
        <span class="material-symbols-outlined spin" aria-hidden="true">progress_activity</span>
      }
      {{ (retrying() ? 'COMMON.LOADING' : 'COMMON.RETRY') | translate }}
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
    .notice button {
      display: inline-flex;
      align-items: center;
      gap: 0.375rem;
    }
    .notice button[aria-disabled='true'] {
      cursor: progress;
      opacity: 0.7;
    }
    .notice button .spin {
      font-size: 1.125rem;
      animation: list-load-failed-spin 1s linear infinite;
    }
    @keyframes list-load-failed-spin {
      to {
        transform: rotate(360deg);
      }
    }
    @media (prefers-reduced-motion: reduce) {
      .notice button .spin {
        animation: none;
      }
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
  /**
   * What the stale notice says. The default vouches for the rows as an earlier answer to the same
   * question; a list that shows rows of another question (the list from before a search that
   * could not be read) says that instead.
   */
  readonly staleKey = input('COMMON.LIST_STALE');
  /** The one-line shape, for a failure inside a form (a picker's options that did not load). */
  readonly compact = input(false);
  /** The retry is on its way: the button says so and ignores a second press. */
  readonly retrying = input(false);
  readonly retry = output<void>();

  protected onRetry(): void {
    if (!this.retrying()) this.retry.emit();
  }
}
