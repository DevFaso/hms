import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import { OrganizationPlanUse, OutOfPlanModuleUse } from '../../services/subscription.model';
import { SubscriptionService } from '../../services/subscription.service';
import { featureKeyTitleKey } from '../../shared/feature-key-labels';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { OrgTextPipe } from '../../shared/pipes/org-text.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';

/**
 * R115-P4b-M1: what every subscribed organisation uses beside what its plan includes.
 *
 * <p>A hospital administrator is shown their own plan's overage in the shell. The
 * platform was shown it only after picking that hospital, and never on a platform
 * page. Here are the same two facts (staff seats used against the seats agreed,
 * and the modules used outside the plan) for every organisation at once. Nothing
 * is blocked by a plan; this is what to follow up.
 */
@Component({
  selector: 'app-plan-usage',
  standalone: true,
  imports: [TranslatePipe, DateTimePipe, ServerTimePipe, OrgTextPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="pu-card" data-testid="plan-usage" aria-labelledby="pu-title">
      <h2 id="pu-title" class="pu-title">{{ 'PLATFORM_SETUP.PLAN_USE.TITLE' | translate }}</h2>
      <p class="pu-help">{{ 'PLATFORM_SETUP.PLAN_USE.HELP' | translate }}</p>

      @if (loadFailed()) {
        <p class="pu-error" role="alert" data-testid="plan-usage-failed">
          {{ 'PLATFORM_SETUP.PLAN_USE.LOAD_FAILED' | translate }}
        </p>
      } @else if (loaded() && rows().length === 0) {
        <p class="pu-help" data-testid="plan-usage-none">
          {{ 'PLATFORM_SETUP.PLAN_USE.NONE' | translate }}
        </p>
      } @else {
        <ul class="pu-list">
          @for (row of rows(); track row.organizationId) {
            <li
              class="pu-row"
              [class.pu-row-over]="hasOverage(row)"
              data-testid="plan-usage-row"
              [attr.data-organisation]="row.organizationId"
            >
              <p class="pu-head">
                <strong class="pu-org">{{
                  row.organizationName | orgText: row.organizationCode
                }}</strong>
                <span class="pu-plan">{{ row.planName }}</span>
                @if (hasOverage(row)) {
                  {{ ' '
                  }}<span class="pu-badge" data-testid="plan-usage-flag">{{
                    'PLATFORM_SETUP.PLAN_USE.FLAGGED' | translate
                  }}</span>
                }
              </p>
              <p class="pu-line" data-testid="plan-usage-seats">
                {{
                  'PLATFORM_SETUP.PLAN_USE.SEATS'
                    | translate: { used: row.used, allowed: row.allowed }
                }}
                @if (row.used > row.allowed) {
                  <span class="pu-over" data-testid="plan-usage-over-seats">
                    · {{ 'PLATFORM_SETUP.PLAN_USE.OVER_SEATS' | translate }}</span
                  >
                }
                @if (row.endsAt) {
                  {{ ' '
                  }}<span class="pu-meta">
                    ·
                    {{
                      'PLATFORM_SETUP.PLAN_USE.ENDS'
                        | translate: { date: (row.endsAt | serverTime | dateTime: 'date') }
                    }}</span
                  >
                }
              </p>
              @for (hospital of row.hospitals; track hospital.hospitalId) {
                <p class="pu-line pu-over" data-testid="plan-usage-out-of-plan">
                  <span class="pu-hospital">{{ hospital.hospitalName }}</span>
                  · {{ 'PLATFORM_SETUP.PLAN_USE.OUT_OF_PLAN' | translate }} ·
                  @for (use of hospital.outOfPlan; track use.module; let last = $last) {
                    <span class="pu-module"
                      >{{ moduleName(use) }}
                      <span class="pu-meta" data-testid="module-uses">
                        {{ 'PLATFORM_SETUP.PLAN_USE.USAGE' | translate }} {{ use.uses }}
                      </span>
                      @if (use.lastUsedAt) {
                        {{ ' ' }}
                        <span class="pu-meta"
                          >({{
                            'PLATFORM_SETUP.PLAN_USE.LAST_USE'
                              | translate
                                : { date: (use.lastUsedAt | serverTime | dateTime: 'date') }
                          }})</span
                        >
                      }
                      {{ last ? '' : ', ' }}</span
                    >
                  }
                </p>
              }
              @if (!hasOverage(row)) {
                <p class="pu-line pu-meta" data-testid="plan-usage-within">
                  {{ 'PLATFORM_SETUP.PLAN_USE.WITHIN' | translate }}
                </p>
              }
            </li>
          }
        </ul>
      }
    </section>
  `,
  styles: [
    `
      :host {
        display: block;
        min-width: 0;
        margin-top: 24px;
      }
      .pu-card {
        background: #fff;
        border: 1px solid var(--border);
        border-radius: 12px;
        padding: 16px;
        overflow-wrap: anywhere;
      }
      .pu-title {
        margin: 0 0 4px;
        font-size: 1.0625rem;
        color: var(--text-primary);
      }
      .pu-help {
        margin: 0 0 12px;
        font-size: 0.875rem;
        color: var(--text-secondary);
      }
      .pu-error {
        margin: 0;
        font-size: 0.875rem;
        color: var(--danger-text);
      }
      .pu-list {
        list-style: none;
        margin: 0;
        padding: 0;
        display: grid;
        gap: 8px;
      }
      .pu-row {
        min-width: 0;
        padding: 10px 12px;
        border: 1px solid var(--border);
        border-radius: 8px;
      }
      .pu-row-over {
        border-color: var(--warning-text);
      }
      .pu-head {
        margin: 0 0 4px;
        display: flex;
        flex-wrap: wrap;
        align-items: baseline;
        gap: 4px 10px;
        min-width: 0;
      }
      .pu-org {
        color: var(--text-primary);
      }
      .pu-plan,
      .pu-meta {
        font-size: 0.875rem;
        color: var(--text-secondary);
      }
      .pu-badge {
        font-size: 0.75rem;
        font-weight: 600;
        padding: 2px 8px;
        border: 1px solid var(--warning-text);
        border-radius: 999px;
        color: var(--warning-text);
      }
      .pu-line {
        margin: 0;
        font-size: 0.875rem;
        color: var(--text-primary);
      }
      .pu-over {
        color: var(--warning-text);
      }
      .pu-hospital {
        font-weight: 600;
      }
    `,
  ],
})
export class PlanUsageComponent implements OnInit {
  private readonly subscriptions = inject(SubscriptionService);
  private readonly translate = inject(TranslateService);

  protected readonly rows = signal<OrganizationPlanUse[]>([]);
  protected readonly loaded = signal(false);
  protected readonly loadFailed = signal(false);
  /** A slow answer to an earlier load never replaces a later one. */
  private generation = 0;

  ngOnInit(): void {
    this.reload();
  }

  /** Also called by the page after a plan is assigned or ended. */
  reload(): void {
    const generation = ++this.generation;
    this.loadFailed.set(false);
    this.subscriptions.usage().subscribe({
      next: (rows) => {
        if (generation !== this.generation) return;
        this.rows.set(rows ?? []);
        this.loaded.set(true);
      },
      error: () => {
        if (generation !== this.generation) return;
        this.rows.set([]);
        this.loaded.set(true);
        this.loadFailed.set(true);
      },
    });
  }

  protected hasOverage(row: OrganizationPlanUse): boolean {
    return row.used > row.allowed || row.hospitals.some((h) => h.outOfPlan.length > 0);
  }

  protected moduleName(use: OutOfPlanModuleUse): string {
    return this.translate.instant(featureKeyTitleKey(use.module) ?? use.module);
  }
}
