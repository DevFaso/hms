import { DateTimePipe } from '../../../shared/pipes/date-time.pipe';
import { FormControlStyleDirective } from '../../../shared/forms/form-control-style.directive';
import {
  ChangeDetectionStrategy,
  Component,
  OnDestroy,
  computed,
  effect,
  inject,
  signal,
  untracked,
} from '@angular/core';
import { Subscription } from 'rxjs';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import { Dhis2Service } from '../../../services/integrations/dhis2.service';
import {
  DHIS2_UID_REGEX,
  dhis2UidMalformed,
  Dhis2FacilityConfig,
  Dhis2FacilityConfigRequest,
  ENV_VAR_REGEX,
} from '../../../services/integrations/dhis2.model';
import { RoleContextService } from '../../../core/role-context.service';
import { ToastService } from '../../../core/toast.service';
import { Dhis2ExportPanelComponent } from '../dhis2-export-panel/dhis2-export-panel.component';
import { Dhis2MappingEditorComponent } from '../dhis2-mapping-editor/dhis2-mapping-editor.component';
import { ServerTimePipe } from '../../../shared/pipes/server-time.pipe';
import { refusalReason } from '../../../shared/refusal-reason';

import { SubmitGuardDirective } from '../../../shared/forms/submit-guard.directive';
import { PageHeaderComponent } from '../../../shared/page-header/page-header.component';
import { ConfirmService } from '../../../shared/confirm-dialog/confirm.service';

type Tab = 'config' | 'mappings' | 'exports';

function blankConfigForm(): Dhis2FacilityConfigRequest {
  return {
    baseUrl: '',
    authMode: 'PAT',
    authSecretEnvVar: '',
    defaultPeriodType: 'MONTHLY',
    defaultDatasetUid: null,
    dhis2OrgUnitUid: null,
    active: true,
  };
}

/**
 * Three-tab shell at {@code /admin/integrations/dhis2}: facility
 * config form, dataElement mappings editor, manual export panel.
 *
 * <p>Tabs use the WAI-ARIA APG pattern: stable {@code id} on each
 * tab + matching {@code aria-controls}, plus {@code aria-labelledby}
 * pointing back from each tabpanel.
 */
@Component({
  selector: 'app-dhis2-admin-page',
  standalone: true,
  imports: [
    DateTimePipe,
    FormControlStyleDirective,
    SubmitGuardDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    Dhis2ExportPanelComponent,
    Dhis2MappingEditorComponent,
    PageHeaderComponent,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="dhis2-admin" data-testid="dhis2-admin-page">
      <app-page-header [title]="'DHIS2.ADMIN.HEADING' | translate" />
      <p class="dhis2-admin__intro" data-testid="dhis2-admin-intro">
        {{ 'DHIS2.ADMIN.INTRO' | translate }}
      </p>

      @if (!hospitalKey().length) {
        <!-- A super-administrator looking at every hospital: these settings
             belong to one hospital, so one has to be chosen first. -->
        <p class="dhis2-admin__no-hospital" role="status" data-testid="dhis2-no-hospital">
          {{ 'DHIS2.ADMIN.NO_HOSPITAL' | translate }}
        </p>
      }
      <div [hidden]="!hospitalKey().length" data-testid="dhis2-admin-body">
        <nav role="tablist" class="dhis2-admin__tabs">
          <button
            type="button"
            role="tab"
            id="dhis2-tab-config"
            data-testid="dhis2-tab-config"
            aria-controls="dhis2-panel-config"
            [attr.aria-selected]="activeTab() === 'config'"
            [attr.tabindex]="activeTab() === 'config' ? 0 : -1"
            (click)="activeTab.set('config')"
          >
            {{ 'DHIS2.ADMIN.TAB_CONFIG' | translate }}
          </button>
          <button
            type="button"
            role="tab"
            id="dhis2-tab-mappings"
            data-testid="dhis2-tab-mappings"
            aria-controls="dhis2-panel-mappings"
            [attr.aria-selected]="activeTab() === 'mappings'"
            [attr.tabindex]="activeTab() === 'mappings' ? 0 : -1"
            (click)="activeTab.set('mappings')"
          >
            {{ 'DHIS2.ADMIN.TAB_MAPPINGS' | translate }}
          </button>
          <button
            type="button"
            role="tab"
            id="dhis2-tab-exports"
            data-testid="dhis2-tab-exports"
            aria-controls="dhis2-panel-exports"
            [attr.aria-selected]="activeTab() === 'exports'"
            [attr.tabindex]="activeTab() === 'exports' ? 0 : -1"
            (click)="activeTab.set('exports')"
          >
            {{ 'DHIS2.ADMIN.TAB_EXPORTS' | translate }}
          </button>
        </nav>

        <section
          role="tabpanel"
          id="dhis2-panel-config"
          aria-labelledby="dhis2-tab-config"
          [hidden]="activeTab() !== 'config'"
        >
          @if (configLoadFailed()) {
            <!-- A failed read is not "nothing configured yet": the form stays
               out of reach so a blank save cannot replace the stored settings. -->
            <div class="dhis2-admin__load-error" role="alert" data-testid="dhis2-config-load-error">
              <p>{{ 'DHIS2.CONFIG.LOAD_FAILED' | translate }}</p>
              <button
                type="button"
                class="btn-secondary"
                data-testid="dhis2-config-retry"
                (click)="loadConfig()"
              >
                {{ 'COMMON.RETRY' | translate }}
              </button>
            </div>
          } @else if (!configReady()) {
            <p class="dhis2-admin__loading" role="status" data-testid="dhis2-config-loading">
              {{ 'DHIS2.CONFIG.LOADING' | translate }}
            </p>
          }
          <!-- Reachable only once the stored settings were actually read for
             the active hospital: not while a read (or a retry) is in flight. -->
          <form
            [hidden]="!configReady()"
            class="dhis2-admin__config-form form-card"
            (ngSubmit)="onSaveConfig()"
            data-testid="dhis2-config-form"
          >
            <label>
              {{ 'DHIS2.CONFIG.BASE_URL' | translate }} *
              <input
                appFormControl
                type="url"
                data-testid="dhis2-config-base-url"
                [(ngModel)]="configForm.baseUrl"
                name="baseUrl"
                required
              />
            </label>
            <label>
              {{ 'DHIS2.CONFIG.AUTH_MODE' | translate }}
              <select
                appFormControl
                data-testid="dhis2-config-auth-mode"
                [(ngModel)]="configForm.authMode"
                name="authMode"
              >
                <option value="PAT">{{ 'DHIS2.AUTH_MODE.PAT' | translate }}</option>
                <option value="BASIC">{{ 'DHIS2.AUTH_MODE.BASIC' | translate }}</option>
              </select>
            </label>
            <label>
              {{ 'DHIS2.CONFIG.AUTH_SECRET_ENV_VAR' | translate }} *
              <input
                appFormControl
                type="text"
                data-testid="dhis2-config-auth-env-var"
                [(ngModel)]="configForm.authSecretEnvVar"
                name="authSecretEnvVar"
                required
                [pattern]="envVarPattern"
              />
            </label>
            <label>
              {{ 'DHIS2.CONFIG.DEFAULT_PERIOD_TYPE' | translate }}
              <select
                appFormControl
                data-testid="dhis2-config-period-type"
                [(ngModel)]="configForm.defaultPeriodType"
                name="defaultPeriodType"
              >
                <!-- QA D875: the period in words, like the other two tabs. -->
                <option value="MONTHLY">{{ 'DHIS2.PERIOD.MONTHLY' | translate }}</option>
                <option value="WEEKLY">{{ 'DHIS2.PERIOD.WEEKLY' | translate }}</option>
                <option value="YEARLY">{{ 'DHIS2.PERIOD.YEARLY' | translate }}</option>
              </select>
            </label>
            <label>
              {{ 'DHIS2.CONFIG.DEFAULT_DATASET_UID' | translate }}
              <input
                appFormControl
                type="text"
                data-testid="dhis2-config-dataset-uid"
                [(ngModel)]="configForm.defaultDatasetUid"
                name="defaultDatasetUid"
                maxlength="11"
                [pattern]="uidPattern"
              />
            </label>
            <label>
              {{ 'DHIS2.CONFIG.ORG_UNIT_UID' | translate }}
              <input
                appFormControl
                type="text"
                data-testid="dhis2-config-org-unit"
                [(ngModel)]="configForm.dhis2OrgUnitUid"
                name="dhis2OrgUnitUid"
                maxlength="11"
                [pattern]="uidPattern"
                aria-describedby="dhis2-config-org-unit-hint"
              />
            </label>
            <p
              class="dhis2-admin__hint"
              id="dhis2-config-org-unit-hint"
              data-testid="dhis2-config-org-unit-hint"
            >
              {{ 'DHIS2.CONFIG.ORG_UNIT_HINT' | translate }}
            </p>
            <label class="dhis2-admin__inline-toggle">
              <input
                type="checkbox"
                data-testid="dhis2-config-active"
                [(ngModel)]="configForm.active"
                name="active"
              />
              {{ 'DHIS2.CONFIG.ACTIVE' | translate }}
            </label>
            @if (saveError(); as reason) {
              <p class="dhis2-admin__error" role="alert" data-testid="dhis2-config-error">
                {{ reason }}
              </p>
            }
            <button
              type="submit"
              class="btn-primary"
              data-testid="dhis2-config-save"
              [disabled]="saving()"
              [appSubmitGuard]="saveGuard()"
              submitGuardRequired
            >
              {{ 'COMMON.SAVE' | translate }}
            </button>

            @if (loadedConfig(); as cfg) {
              <p class="dhis2-admin__last-export" data-testid="dhis2-config-last-export">
                {{ 'DHIS2.CONFIG.LAST_EXPORT' | translate }}{{ 'COMMON.COLON' | translate }}
                {{
                  cfg.lastExportAt ? (cfg.lastExportAt | serverTime | dateTime: 'dateTime') : '—'
                }}
                ·
                {{ 'DHIS2.CONFIG.SECRET_CONFIGURED' | translate }}{{ 'COMMON.COLON' | translate }}
                {{ cfg.authSecretConfigured ? '✓' : '✗' }}
              </p>
            }
          </form>
        </section>

        <section
          role="tabpanel"
          id="dhis2-panel-mappings"
          aria-labelledby="dhis2-tab-mappings"
          [hidden]="activeTab() !== 'mappings'"
        >
          <!-- Keyed by hospital: a switch rebuilds the editor, so its list and
             its actions always concern the same hospital. -->
          @for (hospital of hospitalKey(); track hospital) {
            @if (activeTab() === 'mappings') {
              <app-dhis2-mapping-editor [config]="loadedConfig()" />
            }
          }
        </section>

        <section
          role="tabpanel"
          id="dhis2-panel-exports"
          aria-labelledby="dhis2-tab-exports"
          [hidden]="activeTab() !== 'exports'"
        >
          @for (hospital of hospitalKey(); track hospital) {
            @if (activeTab() === 'exports') {
              <app-dhis2-export-panel [config]="loadedConfig()" [configKnown]="configReady()" />
            }
          }
        </section>
      </div>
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
      .dhis2-admin__config-form > label {
        min-width: 0;
        flex: 1 1 14rem;
      }

      .dhis2-admin {
        padding: 1rem;
      }
      .dhis2-admin__tabs {
        display: flex;
        gap: 0.5rem;
        border-bottom: 1px solid var(--border, #ccc);
      }
      .dhis2-admin__tabs button {
        background: none;
        border: 0;
        padding: 0.5rem 0.75rem;
        cursor: pointer;
      }
      .dhis2-admin__tabs button[aria-selected='true'] {
        font-weight: 600;
        border-bottom: 2px solid var(--primary);
      }
      .dhis2-admin__config-form {
        display: flex;
        flex-wrap: wrap;
        gap: 1rem;
        align-items: flex-end;
        padding: 1.5rem;
      }
      .dhis2-admin__config-form[hidden] {
        display: none;
      }
      .dhis2-admin__config-form label {
        display: flex;
        flex-direction: column;
        font-size: 0.875rem;
      }
      .dhis2-admin__inline-toggle {
        flex-direction: row !important;
        align-items: center;
        gap: 0.5rem;
      }
      .dhis2-admin__intro {
        margin: 0 0 1rem;
        max-width: 60rem;
        color: var(--text-secondary, #5f6368);
      }
      .dhis2-admin__no-hospital {
        padding: 1.5rem;
        color: var(--text-secondary, #5f6368);
      }
      .dhis2-admin__loading {
        padding: 1.5rem;
        color: var(--text-secondary, #5f6368);
      }
      .dhis2-admin__load-error {
        padding: 1.5rem;
        color: var(--danger, #b00020);
      }
      .dhis2-admin__error {
        flex-basis: 100%;
        margin: 0;
        color: var(--danger, #b00020);
      }
      .dhis2-admin__hint {
        flex-basis: 100%;
        margin: 0;
        font-size: 0.875rem;
        color: var(--text-secondary, #5f6368);
      }
      .dhis2-admin__last-export {
        flex-basis: 100%;
        font-size: 0.875rem;
        color: var(--text-secondary, #5f6368);
      }
    `,
  ],
})
export class Dhis2AdminPageComponent implements OnDestroy {
  protected readonly activeTab = signal<Tab>('config');
  protected readonly loadedConfig = signal<Dhis2FacilityConfig | null>(null);
  /** The hospital whose stored settings the form holds; `null` until a read has answered. */
  private readonly configHospitalId = signal<string | null>(null);
  /** The last read failed (cleared when a new one starts; the form stays withheld until it answers). */
  protected readonly configLoadFailed = signal(false);
  protected readonly saving = signal(false);
  /**
   * QA D875: the last refused save, under the form. It replaces the error
   * toast, which outlived a later successful save; a new attempt clears it.
   */
  protected readonly saveError = signal<string | null>(null);

  protected configForm: Dhis2FacilityConfigRequest = blankConfigForm();

  protected readonly uidPattern = DHIS2_UID_REGEX.source;
  protected readonly envVarPattern = ENV_VAR_REGEX.source;

  private readonly dhis2 = inject(Dhis2Service);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private loadSub?: Subscription;

  /**
   * The stored settings were read for the hospital that is active now
   * (a hospital with none yet counts as read). Everything that shows or
   * saves the form asks this, never "the last read did not fail".
   */
  protected readonly configReady = computed(() => {
    const loadedFor = this.configHospitalId();
    return loadedFor !== null && loadedFor === this.roleContext.effectiveHospitalIdForRequest();
  });
  protected readonly hospitalKey = computed(() => {
    const id = this.roleContext.effectiveHospitalIdForRequest();
    return id ? [id] : [];
  });

  constructor() {
    // Read on arrival and again whenever the active hospital changes: the
    // form must never hold one hospital's settings while a save targets another.
    effect(() => {
      this.roleContext.effectiveHospitalIdForRequest();
      untracked(() => this.loadConfig());
    });
  }

  protected loadConfig(): void {
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    // Until this read answers, nothing is known about the stored settings:
    // the form is out of reach (no save over what was not seen) and blank
    // (nothing left from a previous hospital or a previous attempt).
    this.loadSub?.unsubscribe();
    this.configHospitalId.set(null);
    this.loadedConfig.set(null);
    this.configLoadFailed.set(false);
    this.saveError.set(null);
    this.configForm = blankConfigForm();
    if (!hospitalId) return;
    this.loadSub = this.dhis2.getFacilityConfig(hospitalId).subscribe({
      next: (cfg) => {
        this.loadedConfig.set(cfg);
        if (cfg) {
          this.configForm = {
            baseUrl: cfg.baseUrl,
            authMode: cfg.authMode,
            authSecretEnvVar: cfg.authSecretEnvVar,
            defaultPeriodType: cfg.defaultPeriodType,
            defaultDatasetUid: cfg.defaultDatasetUid,
            dhis2OrgUnitUid: cfg.dhis2OrgUnitUid,
            active: cfg.active,
          };
        }
        // Last: this is what gives the form back. A 204 (nothing stored yet)
        // arrives here as null and counts as read.
        this.configHospitalId.set(hospitalId);
      },
      error: () => this.configLoadFailed.set(true),
    });
  }

  ngOnDestroy(): void {
    this.loadSub?.unsubscribe();
  }

  protected canSaveConfig(): boolean {
    return (
      !!this.configForm.baseUrl &&
      ENV_VAR_REGEX.test(this.configForm.authSecretEnvVar) &&
      // Empty is allowed (the hospital then has none); anything typed must be a DHIS2 identifier.
      (!this.orgUnit() || DHIS2_UID_REGEX.test(this.orgUnit())) &&
      this.configReady()
    );
  }

  /** Why « Save » is refused: a malformed identifier is named as such (QA DF-09), else what is missing. */
  protected saveGuard(): string | boolean {
    const malformed = dhis2UidMalformed(this.orgUnit(), this.configForm.defaultDatasetUid?.trim());
    return malformed ? this.translate.instant('DHIS2.UID_FORMAT') : !this.canSaveConfig();
  }

  private orgUnit(): string {
    return (this.configForm.dhis2OrgUnitUid ?? '').trim();
  }

  protected async onSaveConfig(): Promise<void> {
    const hospitalId = this.configHospitalId();
    if (!hospitalId || this.saveGuard() || this.saving()) return;
    // An empty field never removes the organisation unit by itself: the server
    // keeps the hospital's (one this form may never have been shown). Emptying a
    // unit that WAS shown is a removal, and it is confirmed before it is sent.
    const removesOrgUnit = !this.orgUnit() && !!this.loadedConfig()?.dhis2OrgUnitUid;
    if (removesOrgUnit) {
      const confirmed = await this.confirm.ask({
        titleKey: 'DHIS2.CONFIG.ORG_UNIT_REMOVE_CONFIRM',
        confirmKey: 'DHIS2.CONFIG.ORG_UNIT_REMOVE',
      });
      if (!confirmed || this.configHospitalId() !== hospitalId || this.saving()) return;
    }
    this.saving.set(true);
    this.saveError.set(null);
    const body: Dhis2FacilityConfigRequest = {
      ...this.configForm,
      // Sent as it was checked: trimmed, and null when nothing was typed.
      defaultDatasetUid: this.configForm.defaultDatasetUid?.trim() || null,
      dhis2OrgUnitUid: this.orgUnit() || null,
      ...(removesOrgUnit ? { clearDhis2OrgUnit: true } : {}),
    };
    this.dhis2.upsertFacilityConfig(hospitalId, body).subscribe({
      next: (cfg) => {
        this.saving.set(false);
        // An answer that lands after a hospital switch belongs to the other
        // hospital: it is not shown as this one's settings.
        if (this.configHospitalId() !== hospitalId) return;
        this.loadedConfig.set(cfg);
        // The unit the hospital now has, as the server holds it: one kept
        // although the form was empty is shown, not left looking absent.
        this.configForm.dhis2OrgUnitUid = cfg?.dhis2OrgUnitUid ?? null;
        this.toast.success(this.translate.instant('DHIS2.CONFIG.SAVED'));
      },
      error: (err) => {
        this.saving.set(false);
        if (this.configHospitalId() !== hospitalId) return;
        // QA D875: the server's field reason ("must start with http(s)://")
        // says what to fix; the generic text is only the fallback.
        this.saveError.set(
          refusalReason(err) ?? this.translate.instant('DHIS2.CONFIG.SAVE_FAILED'),
        );
      },
    });
  }
}
