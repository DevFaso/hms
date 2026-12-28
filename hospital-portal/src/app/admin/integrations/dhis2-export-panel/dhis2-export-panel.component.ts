import { DateTimePipe } from '../../../shared/pipes/date-time.pipe';
import { FormControlStyleDirective } from '../../../shared/forms/form-control-style.directive';
import { allRows } from '../../../shared/all-pages';
import {
  ChangeDetectionStrategy,
  Component,
  OnDestroy,
  OnInit,
  effect,
  inject,
  input,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Subscription } from 'rxjs';

import { Dhis2Service } from '../../../services/integrations/dhis2.service';
import {
  DHIS2_PERIOD_REGEX,
  DHIS2_UID_REGEX,
  Dhis2ExportRun,
  Dhis2FacilityConfig,
  Dhis2PeriodType,
  Dhis2RunStatus,
  Dhis2TriggerRequest,
} from '../../../services/integrations/dhis2.model';
import { RoleContextService } from '../../../core/role-context.service';
import { refusalReason } from '../../../shared/refusal-reason';
import { ToastService } from '../../../core/toast.service';
import { ServerTimePipe } from '../../../shared/pipes/server-time.pipe';

import { SubmitGuardDirective } from '../../../shared/forms/submit-guard.directive';
/**
 * Manual-trigger panel + last-N runs table.
 *
 * <p>Cancels in-flight load on hospital switch (clinical-safety pattern
 * from Storyboard / Chart Review / eMAR). The trigger button is
 * disabled while a request is pending so a double-click cannot fire
 * two runs.
 */
@Component({
  selector: 'app-dhis2-export-panel',
  standalone: true,
  imports: [
    DateTimePipe,
    FormControlStyleDirective,
    SubmitGuardDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="dhis2-export" data-testid="dhis2-export-panel">
      <header class="dhis2-export__header">
        <h2>{{ 'DHIS2.PANEL.HEADING' | translate }}</h2>
        <p class="dhis2-export__intro" data-testid="dhis2-export-intro">
          {{ 'DHIS2.PANEL.INTRO' | translate }}
        </p>
      </header>

      @if (needsConfig()) {
        <p class="dhis2-export__notice" role="status" data-testid="dhis2-export-needs-config">
          {{ 'DHIS2.PANEL.NEEDS_CONFIG' | translate }}
        </p>
      }

      <form
        class="dhis2-export__form form-card"
        (ngSubmit)="onTrigger()"
        data-testid="dhis2-export-form"
      >
        <label>
          {{ 'DHIS2.PANEL.DATASET_UID' | translate }} *
          <input
            appFormControl
            type="text"
            name="datasetUid"
            data-testid="dhis2-export-dataset"
            [(ngModel)]="datasetUid"
            required
            maxlength="11"
            [pattern]="uidPattern"
          />
        </label>

        <label>
          {{ 'DHIS2.PANEL.PERIOD_TYPE' | translate }}
          <select
            appFormControl
            name="periodType"
            data-testid="dhis2-export-period-type"
            [(ngModel)]="periodType"
          >
            <option value="MONTHLY">{{ 'DHIS2.PERIOD.MONTHLY' | translate }}</option>
            <option value="WEEKLY">{{ 'DHIS2.PERIOD.WEEKLY' | translate }}</option>
            <option value="YEARLY">{{ 'DHIS2.PERIOD.YEARLY' | translate }}</option>
          </select>
        </label>

        <label>
          {{ 'DHIS2.PANEL.PERIOD_ISO' | translate }} *
          <input
            appFormControl
            type="text"
            name="periodIso"
            data-testid="dhis2-export-period-iso"
            [(ngModel)]="periodIso"
            required
            [pattern]="periodPattern"
            placeholder="202604"
          />
        </label>

        <button
          type="submit"
          class="btn-primary"
          data-testid="dhis2-export-trigger"
          [disabled]="triggering()"
          [appSubmitGuard]="!canTrigger()"
          submitGuardRequired
        >
          {{ 'DHIS2.PANEL.TRIGGER' | translate }}
        </button>
      </form>

      @if (loading()) {
        <p data-testid="dhis2-export-loading">
          {{ 'DHIS2.PANEL.LOADING' | translate }}
        </p>
      }

      @if (error()) {
        <p class="dhis2-export__error" data-testid="dhis2-export-error">
          {{ 'DHIS2.PANEL.ERROR' | translate }}
        </p>
      }

      @if (!loading() && !error() && runs().length > 0) {
        <table class="data-table" data-testid="dhis2-export-runs">
          <thead>
            <tr>
              <th>{{ 'DHIS2.PANEL.COL_STARTED' | translate }}</th>
              <th>{{ 'DHIS2.PANEL.COL_DATASET' | translate }}</th>
              <th>{{ 'DHIS2.PANEL.COL_PERIOD' | translate }}</th>
              <th>{{ 'DHIS2.PANEL.COL_STATUS' | translate }}</th>
              <th>{{ 'DHIS2.PANEL.COL_VALUES' | translate }}</th>
              <th>{{ 'DHIS2.PANEL.COL_SKIPPED' | translate }}</th>
              <th>{{ 'DHIS2.PANEL.COL_OUTCOME' | translate }}</th>
            </tr>
          </thead>
          <tbody>
            @for (r of runs(); track trackById($index, r)) {
              <tr [attr.data-run-id]="r.id">
                <td>{{ r.startedAt | serverTime | dateTime: 'dateTime' }}</td>
                <td>{{ r.datasetUid }}</td>
                <td>{{ r.periodIso }}</td>
                <td>
                  <span class="status-pill" [ngClass]="statusClass(r.status)">{{
                    'DHIS2.RUN_STATUS.' + r.status | translate
                  }}</span>
                </td>
                <td>{{ r.valueCount }}</td>
                <td>{{ r.skippedCount }}</td>
                <td data-testid="dhis2-export-outcome">{{ outcome(r) }}</td>
              </tr>
            }
          </tbody>
        </table>
      }

      @if (!loading() && !error() && runs().length === 0) {
        <p class="dhis2-export__empty" data-testid="dhis2-export-empty">
          {{ 'DHIS2.PANEL.EMPTY' | translate }}
        </p>
      }
    </section>
  `,
  styles: [
    `
      .form-card {
        box-sizing: border-box;
        width: 100%;
        max-width: 100%;
        min-width: 0;
      }
      .dhis2-export__form > label {
        min-width: 0;
        flex: 1 1 14rem;
      }

      .dhis2-export {
        padding: 1.5rem;
      }
      .dhis2-export__form {
        display: flex;
        flex-wrap: wrap;
        gap: 1rem;
        align-items: flex-end;
        margin-bottom: 1rem;
      }
      .dhis2-export__form label {
        display: flex;
        flex-direction: column;
        font-size: 0.875rem;
      }
      .dhis2-export__intro {
        margin: 0.25rem 0 1rem;
        max-width: 60rem;
        color: var(--text-secondary, #5f6368);
      }
      .dhis2-export__notice {
        margin: 0 0 1rem;
        padding: 0.75rem 1rem;
        border-radius: 0.5rem;
        background: var(--warning-bg, #fef7e0);
        color: var(--warning, #b06000);
      }
      .dhis2-export__error {
        color: var(--danger, #b00020);
      }
      .status-pill {
        padding: 0.125rem 0.5rem;
        border-radius: 999px;
        font-size: 0.75rem;
      }
      .status-pill--success {
        background: var(--success-bg, #e6f4ea);
        color: var(--success, #1e8e3e);
      }
      .status-pill--partial {
        background: var(--warning-bg, #fef7e0);
        color: var(--warning, #b06000);
      }
      .status-pill--failed {
        background: var(--danger-bg, #fce8e6);
        color: var(--danger, #b00020);
      }
      .status-pill--pending {
        background: var(--neutral-bg, #f1f3f4);
        color: var(--neutral, #5f6368);
      }
    `,
  ],
})
export class Dhis2ExportPanelComponent implements OnInit, OnDestroy {
  /** The hospital's stored DHIS2 settings, or `null` when it has none (or they could not be read). */
  readonly config = input<Dhis2FacilityConfig | null>(null);
  /** Whether {@link config} was actually read: `null` then means "none stored", not "unknown". */
  readonly configKnown = input(false);

  protected readonly runs = signal<Dhis2ExportRun[]>([]);
  protected readonly loading = signal(false);
  protected readonly triggering = signal(false);
  protected readonly error = signal(false);

  protected datasetUid = '';
  protected periodType: Dhis2PeriodType = 'MONTHLY';
  protected periodIso = '';

  protected readonly uidPattern = DHIS2_UID_REGEX.source;
  protected readonly periodPattern = DHIS2_PERIOD_REGEX.source;

  private readonly dhis2 = inject(Dhis2Service);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private listSub?: Subscription;
  private triggerSub?: Subscription;
  private prefilledFor: string | null = null;

  constructor() {
    // The server refuses a period type other than the configured one, so the
    // form starts from the stored defaults. Once per stored config: what the
    // administrator then types is not overwritten.
    effect(() => {
      const cfg = this.config();
      if (!cfg || this.prefilledFor === cfg.id) return;
      this.prefilledFor = cfg.id;
      this.periodType = cfg.defaultPeriodType;
      if (!this.datasetUid && cfg.defaultDatasetUid) this.datasetUid = cfg.defaultDatasetUid;
    });
  }

  /** The server sends nothing without active settings; said before the attempt, not after. */
  protected needsConfig(): boolean {
    return this.configKnown() && this.config()?.active !== true;
  }

  /**
   * What happened to a run, in words. The stored error text is the remote
   * server's raw reply (or an exception message), so it is not shown; the
   * outcome is read from the status and the HTTP code the run recorded.
   *
   * <p>Nothing here says "not sent" or "nothing recorded". A run with no HTTP
   * code covers a refused address and an unreachable server, but also a reply
   * that timed out after the data left, and the run does not record which; a
   * refusal code can come with part of the values kept. Each text therefore
   * says what is known and sends the administrator to check in DHIS2.
   */
  protected outcome(run: Dhis2ExportRun): string {
    const status = run.httpStatus ?? 0;
    switch (run.status) {
      case 'PENDING':
        return this.translate.instant('DHIS2.RUN_OUTCOME.PENDING');
      case 'SUCCESS':
        return this.translate.instant(
          run.valueCount === 0 ? 'DHIS2.RUN_OUTCOME.NOTHING_TO_SEND' : 'DHIS2.RUN_OUTCOME.ACCEPTED',
        );
      case 'PARTIAL':
        return this.translate.instant('DHIS2.RUN_OUTCOME.PARTLY_IGNORED');
      default:
        if (status === 0) return this.translate.instant('DHIS2.RUN_OUTCOME.UNCONFIRMED');
        if (status === 401 || status === 403) {
          return this.translate.instant('DHIS2.RUN_OUTCOME.ACCESS_REFUSED', { status });
        }
        return this.translate.instant(
          status >= 500 ? 'DHIS2.RUN_OUTCOME.SERVER_ERROR' : 'DHIS2.RUN_OUTCOME.NOT_ACCEPTED',
          { status },
        );
    }
  }

  ngOnInit(): void {
    this.refreshRuns();
  }

  ngOnDestroy(): void {
    this.listSub?.unsubscribe();
    this.triggerSub?.unsubscribe();
  }

  protected canTrigger(): boolean {
    return (
      DHIS2_UID_REGEX.test(this.datasetUid) &&
      DHIS2_PERIOD_REGEX.test(this.periodIso) &&
      this.roleContext.effectiveHospitalIdForRequest() !== null
    );
  }

  protected onTrigger(): void {
    if (!this.canTrigger() || this.triggering()) return;
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    if (!hospitalId) return;

    const body: Dhis2TriggerRequest = {
      hospitalId,
      datasetUid: this.datasetUid,
      periodType: this.periodType,
      periodIso: this.periodIso,
    };
    this.triggering.set(true);
    this.triggerSub?.unsubscribe();
    this.triggerSub = this.dhis2.triggerExport(body).subscribe({
      next: (run) => {
        this.triggering.set(false);
        // The request succeeding only means a run was recorded: a run that
        // failed or was left unconfirmed is announced as such, not as a success.
        if (run.status === 'FAILED') {
          this.toast.error(this.outcome(run));
        } else {
          this.toast.success(this.translate.instant('DHIS2.PANEL.TRIGGERED'));
        }
        this.refreshRuns();
      },
      error: (err) => {
        this.triggering.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('DHIS2.PANEL.TRIGGER_FAILED'),
        );
      },
    });
  }

  protected refreshRuns(): void {
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    if (!hospitalId) {
      this.runs.set([]);
      return;
    }
    this.loading.set(true);
    this.error.set(false);
    this.listSub?.unsubscribe();
    // QA D1347: every export run (all pages), not the 20 newest.
    this.listSub = allRows((page, size) => this.dhis2.listRuns(hospitalId, page, size)).subscribe({
      next: (runs) => {
        this.runs.set(runs);
        this.loading.set(false);
      },
      error: () => {
        this.runs.set([]);
        this.loading.set(false);
        this.error.set(true);
      },
    });
  }

  protected statusClass(status: Dhis2RunStatus): string {
    switch (status) {
      case 'SUCCESS':
        return 'status-pill--success';
      case 'PARTIAL':
        return 'status-pill--partial';
      case 'FAILED':
        return 'status-pill--failed';
      default:
        return 'status-pill--pending';
    }
  }

  protected trackById(_i: number, r: Dhis2ExportRun): string {
    return r.id;
  }
}
