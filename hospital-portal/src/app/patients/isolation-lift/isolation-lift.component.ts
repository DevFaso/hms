import {
  ChangeDetectionStrategy,
  Component,
  OnChanges,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { ToastService } from '../../core/toast.service';
import { IsolationPrecautionResponse, IsolationService } from '../../services/isolation.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { ReasonDialogComponent } from '../../shared/reason-dialog/reason-dialog.component';
import { refusalReason } from '../../shared/refusal-reason';

/**
 * QA r126 A-04: a precaution could be lifted from the bed board only, so for an occupied bed only. A patient who
 * had left the ward (or was never given a bed: the emergency desk) stayed « En isolement » on the chart with no
 * screen to end it. This is the chart's own action, beside the banner's isolation line.
 *
 * <p>It lists what is in force and can be lifted HERE (the server marks the rows raised at the acting hospital;
 * another hospital's precaution is theirs to lift) and asks why through the shared reason dialog, as the bed
 * board does. Offered to the clinical writers; the server checks the role again.
 */
@Component({
  selector: 'app-isolation-lift',
  standalone: true,
  imports: [TranslatePipe, EnumLabelPipe, ReasonDialogComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (capabilities.canWrite('clinicalWrite')) {
      <button
        type="button"
        class="btn-link"
        [disabled]="loading()"
        (click)="open()"
        data-testid="isolation-lift-open"
      >
        {{ 'STORYBOARD.LIFT_ISOLATION' | translate }}
      </button>
      @if (rows(); as list) {
        @if (list.length === 0) {
          <span class="isolation-lift__none" role="status" data-testid="isolation-lift-none">{{
            'STORYBOARD.LIFT_ISOLATION_NONE_HERE' | translate
          }}</span>
        } @else {
          <ul class="isolation-lift__list" data-testid="isolation-lift-list">
            @for (p of list; track p.id) {
              <li>
                <strong>{{ p.precautionType | enumLabel: 'isolationPrecautionType' }}</strong>
                <span>{{ p.reason }}</span>
                <button
                  type="button"
                  class="btn-link danger"
                  (click)="lifting.set(p)"
                  [attr.data-testid]="'isolation-lift-' + p.id"
                >
                  {{ 'BED_BOARD.DISCONTINUE' | translate }}
                </button>
              </li>
            }
          </ul>
        }
      }
      @if (lifting(); as p) {
        <app-reason-dialog
          titleKey="BED_BOARD.DISCONTINUE_PROMPT"
          confirmKey="BED_BOARD.DISCONTINUE"
          [busy]="busy()"
          (confirmed)="confirm(p, $event)"
          (cancelled)="lifting.set(null)"
        />
      }
    }
  `,
  styles: `
    :host {
      display: contents;
    }
    .isolation-lift__list {
      flex-basis: 100%;
      margin: 0.25rem 0 0;
      padding: 0;
      list-style: none;
    }
    .isolation-lift__list li {
      display: flex;
      flex-wrap: wrap;
      align-items: baseline;
      gap: 0.25rem 0.5rem;
      overflow-wrap: anywhere;
    }
    .isolation-lift__none {
      flex-basis: 100%;
      color: var(--text-muted);
    }
  `,
})
export class IsolationLiftComponent implements OnChanges {
  readonly patientId = input<string | null | undefined>(null);
  /** A precaution was lifted: the host re-reads what is in force. */
  readonly lifted = output<void>();

  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly isolation = inject(IsolationService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  /** Null until asked for: the list is read when the action is used, not with every chart. */
  protected readonly rows = signal<IsolationPrecautionResponse[] | null>(null);
  protected readonly loading = signal(false);
  protected readonly lifting = signal<IsolationPrecautionResponse | null>(null);
  protected readonly busy = signal(false);

  ngOnChanges(): void {
    // Another patient: nothing of the previous one stays open.
    this.rows.set(null);
    this.lifting.set(null);
  }

  protected open(): void {
    const id = this.patientId();
    if (!id || this.loading()) return;
    if (this.rows()) {
      this.rows.set(null);
      return;
    }
    this.loading.set(true);
    this.isolation.getActiveForPatient(id).subscribe({
      next: (list) => {
        this.loading.set(false);
        if (id !== this.patientId()) return;
        const here = (list ?? []).filter((p) => p.active && p.endableHere);
        this.rows.set(here);
        // One precaution: straight to the question, as the single button promised.
        if (here.length === 1) this.lifting.set(here[0]);
      },
      error: () => {
        this.loading.set(false);
        this.toast.error(this.translate.instant('BED_BOARD.PRECAUTIONS_LOAD_ERROR'));
      },
    });
  }

  protected confirm(precaution: IsolationPrecautionResponse, reason: string): void {
    if (this.busy()) return;
    this.busy.set(true);
    this.isolation
      .discontinuePrecaution(precaution.id, { discontinuationReason: reason })
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.lifting.set(null);
          this.rows.set(null);
          this.toast.success(this.translate.instant('BED_BOARD.PRECAUTION_LIFTED'));
          this.lifted.emit();
        },
        error: (err: unknown) => {
          this.busy.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('BED_BOARD.DISCONTINUE_ERROR'),
          );
        },
      });
  }
}
