import { FormControlStyleDirective } from '../../../shared/forms/form-control-style.directive';
import { allRows } from '../../../shared/all-pages';
import {
  ChangeDetectionStrategy,
  Component,
  OnDestroy,
  effect,
  inject,
  input,
  signal,
  untracked,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Subscription } from 'rxjs';

import { Dhis2Service } from '../../../services/integrations/dhis2.service';
import {
  DHIS2_DISEASES,
  DHIS2_MAPPING_KINDS,
  DHIS2_SYSTEM_DIAGNOSIS,
  DHIS2_SYSTEM_DISEASE,
  DHIS2_SYSTEM_INDICATOR,
  DHIS2_SYSTEM_VACCINE,
  DHIS2_UID_REGEX,
  dhis2UidMalformed,
  Dhis2DataElementMapping,
  Dhis2DataElementMappingRequest,
  Dhis2FacilityConfig,
  Dhis2MappingKind,
  Dhis2PeriodType,
  dhis2MappingKind,
} from '../../../services/integrations/dhis2.model';
import { RoleContextService } from '../../../core/role-context.service';
import { refusalReason } from '../../../shared/refusal-reason';
import { ToastService } from '../../../core/toast.service';

import { SubmitGuardDirective } from '../../../shared/forms/submit-guard.directive';
/**
 * Per-hospital editor for HMS-concept-code → DHIS2-dataElement-UID
 * mappings. Filters by datasetUid because DHIS2 dataElements live
 * inside datasets and a code can map differently per dataset.
 */
import { ConfirmService } from '../../../shared/confirm-dialog/confirm.service';

@Component({
  selector: 'app-dhis2-mapping-editor',
  standalone: true,
  imports: [FormControlStyleDirective, SubmitGuardDirective, FormsModule, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="dhis2-mappings" data-testid="dhis2-mapping-editor">
      <header class="dhis2-mappings__header">
        <h2>{{ 'DHIS2.MAPPINGS.HEADING' | translate }}</h2>
        <p class="dhis2-mappings__intro" data-testid="dhis2-mapping-intro">
          {{ 'DHIS2.MAPPINGS.INTRO' | translate }}
        </p>
      </header>

      <div class="dhis2-mappings__filter">
        <label>
          {{ 'DHIS2.MAPPINGS.FILTER_DATASET' | translate }}
          <input
            appFormControl
            type="text"
            data-testid="dhis2-mapping-filter-dataset"
            [(ngModel)]="filterDatasetUid"
            (ngModelChange)="onFilterChange()"
            maxlength="11"
            [pattern]="uidPattern"
          />
        </label>
      </div>

      @if (loading()) {
        <p data-testid="dhis2-mapping-loading">
          {{ 'DHIS2.MAPPINGS.LOADING' | translate }}
        </p>
      }

      @if (error()) {
        <p class="dhis2-mappings__error" data-testid="dhis2-mapping-error">
          {{ 'DHIS2.MAPPINGS.ERROR' | translate }}
        </p>
      }

      @if (!loading() && !error() && rows().length > 0) {
        <table class="data-table" data-testid="dhis2-mapping-table">
          <thead>
            <tr>
              <th>{{ 'DHIS2.MAPPINGS.COL_WHAT' | translate }}</th>
              <th>{{ 'DHIS2.MAPPINGS.COL_CODE' | translate }}</th>
              <th>{{ 'DHIS2.MAPPINGS.COL_DATAELEMENT' | translate }}</th>
              <th>{{ 'DHIS2.MAPPINGS.COL_COC' | translate }}</th>
              <th>{{ 'DHIS2.MAPPINGS.COL_PERIOD' | translate }}</th>
              <th>{{ 'DHIS2.MAPPINGS.COL_ACTIVE' | translate }}</th>
              <th>{{ 'COMMON.ACTIONS' | translate }}</th>
            </tr>
          </thead>
          <tbody>
            @for (m of rows(); track trackById($index, m)) {
              <tr [attr.data-mapping-id]="m.id">
                <td data-testid="dhis2-mapping-what">{{ whatLabel(m) }}</td>
                <td>{{ codeLabel(m) }}</td>
                <td>{{ m.dhis2DataElementUid }}</td>
                <td>{{ m.dhis2CategoryOptionComboUid || '—' }}</td>
                <td>{{ 'DHIS2.PERIOD.' + m.periodType | translate }}</td>
                <td>{{ m.active ? '✓' : '·' }}</td>
                <td>
                  <button
                    type="button"
                    class="btn-secondary btn-sm"
                    (click)="onDelete(m.id)"
                    data-testid="dhis2-mapping-delete"
                  >
                    {{ 'COMMON.DELETE' | translate }}
                  </button>
                </td>
              </tr>
            }
          </tbody>
        </table>
      }

      @if (!datasetChosen()) {
        <!-- QA DV-02: nothing was looked up yet. « No mapping » is said only of a dataset that was read. -->
        <p class="dhis2-mappings__empty" role="status" data-testid="dhis2-mapping-needs-dataset">
          {{ 'DHIS2.MAPPINGS.NEEDS_DATASET' | translate }}
        </p>
      } @else if (!loading() && !error() && rows().length === 0) {
        <p class="dhis2-mappings__empty" data-testid="dhis2-mapping-empty">
          {{ 'DHIS2.MAPPINGS.EMPTY' | translate }}
        </p>
      }

      <form
        class="dhis2-mappings__add form-card"
        (ngSubmit)="onAdd()"
        data-testid="dhis2-mapping-add-form"
      >
        <h3>{{ 'DHIS2.MAPPINGS.ADD' | translate }}</h3>
        <label>
          {{ 'DHIS2.MAPPINGS.COL_WHAT' | translate }} *
          <select
            appFormControl
            data-testid="dhis2-mapping-add-kind"
            [(ngModel)]="kind"
            (ngModelChange)="onKindChange()"
            name="kind"
            required
            aria-describedby="dhis2-mapping-kind-help"
          >
            @for (k of kinds; track k) {
              <option [value]="k">{{ 'DHIS2.INDICATOR.' + k | translate }}</option>
            }
          </select>
        </label>
        @if (kind === 'VACCINE' || kind === 'DIAGNOSIS') {
          <label>
            {{ 'DHIS2.MAPPINGS.CODE_' + kind | translate }} *
            <input
              appFormControl
              type="text"
              data-testid="dhis2-mapping-add-code"
              [(ngModel)]="newRow.hmsConceptCode"
              name="hmsConceptCode"
              maxlength="64"
              required
            />
          </label>
        }
        @if (kind === 'DISEASE') {
          <label>
            {{ 'DHIS2.MAPPINGS.CODE_DISEASE' | translate }} *
            <select
              appFormControl
              data-testid="dhis2-mapping-add-disease"
              [(ngModel)]="newRow.hmsConceptCode"
              name="hmsConceptDisease"
              required
            >
              @for (d of diseases; track d) {
                <option [value]="d">{{ 'MORBIDITY.DISEASE.' + d | translate }}</option>
              }
            </select>
          </label>
        }
        <!-- What the chosen figure counts, said before it is mapped. -->
        <p
          class="dhis2-mappings__help"
          id="dhis2-mapping-kind-help"
          data-testid="dhis2-mapping-kind-help"
        >
          {{ 'DHIS2.INDICATOR_HELP.' + kind | translate }}
        </p>
        <label>
          {{ 'DHIS2.MAPPINGS.COL_DATAELEMENT' | translate }} *
          <input
            appFormControl
            type="text"
            data-testid="dhis2-mapping-add-dataelement"
            [(ngModel)]="newRow.dhis2DataElementUid"
            name="dhis2DataElementUid"
            required
            [pattern]="uidPattern"
            maxlength="11"
          />
        </label>
        <label>
          {{ 'DHIS2.MAPPINGS.COL_COC' | translate }}
          <input
            appFormControl
            type="text"
            data-testid="dhis2-mapping-add-coc"
            [(ngModel)]="newRow.dhis2CategoryOptionComboUid"
            name="dhis2CategoryOptionComboUid"
            [pattern]="uidPattern"
            maxlength="11"
          />
        </label>
        <label>
          {{ 'DHIS2.MAPPINGS.COL_PERIOD' | translate }}
          <select
            appFormControl
            data-testid="dhis2-mapping-add-period"
            [(ngModel)]="newRow.periodType"
            name="periodType"
          >
            <option value="MONTHLY">{{ 'DHIS2.PERIOD.MONTHLY' | translate }}</option>
            <option value="WEEKLY">{{ 'DHIS2.PERIOD.WEEKLY' | translate }}</option>
            <option value="YEARLY">{{ 'DHIS2.PERIOD.YEARLY' | translate }}</option>
          </select>
        </label>
        <button
          type="submit"
          class="btn-primary"
          data-testid="dhis2-mapping-add-submit"
          [disabled]="saving()"
          [appSubmitGuard]="addGuard()"
          submitGuardRequired
        >
          {{ 'COMMON.ADD' | translate }}
        </button>
      </form>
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
      .dhis2-mappings__add > label {
        min-width: 0;
        flex: 1 1 14rem;
      }

      .dhis2-mappings {
        padding: 1.5rem;
      }
      .dhis2-mappings__intro {
        margin: 0.25rem 0 1rem;
        max-width: 60rem;
        color: var(--text-secondary, #5f6368);
      }
      .dhis2-mappings__help {
        flex-basis: 100%;
        margin: 0;
        font-size: 0.875rem;
        color: var(--text-secondary, #5f6368);
      }
      .dhis2-mappings__error {
        color: var(--danger, #b00020);
      }
      .dhis2-mappings__add {
        margin-top: 1.5rem;
        display: flex;
        flex-wrap: wrap;
        gap: 1rem;
        align-items: flex-end;
      }
      .dhis2-mappings__add label {
        display: flex;
        flex-direction: column;
        font-size: 0.875rem;
      }
    `,
  ],
})
export class Dhis2MappingEditorComponent implements OnDestroy {
  protected readonly rows = signal<Dhis2DataElementMapping[]>([]);
  protected readonly loading = signal(false);
  protected readonly error = signal(false);
  protected readonly saving = signal(false);

  protected filterDatasetUid = '';
  /** What the new mapping sends; it decides the (system, code) pair the server stores. */
  protected kind: Exclude<Dhis2MappingKind, 'OTHER'> = 'VACCINE';
  protected newRow: Dhis2DataElementMappingRequest = this.emptyRow();

  protected readonly kinds = DHIS2_MAPPING_KINDS;
  protected readonly diseases = DHIS2_DISEASES;

  protected readonly uidPattern = DHIS2_UID_REGEX.source;

  private readonly dhis2 = inject(Dhis2Service);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private listSub?: Subscription;

  /** The hospital's stored settings, when the page has read them: the filter starts from their dataset. */
  readonly config = input<Dhis2FacilityConfig | null>(null);
  private prefilledFor: string | null = null;

  constructor() {
    // QA DV-02: the tab opened on an empty filter and said « no mapping » although the default
    // dataset was known and had mappings. Once per stored config, and only into an empty filter:
    // what the administrator typed is not overwritten.
    effect(() => {
      const cfg = this.config();
      if (!cfg || this.prefilledFor === cfg.id) return;
      this.prefilledFor = cfg.id;
      if (!this.filterDatasetUid && cfg.defaultDatasetUid) {
        this.filterDatasetUid = cfg.defaultDatasetUid;
        untracked(() => this.onFilterChange());
      }
    });
  }

  /** A dataset is named in the filter, so its mappings are (being) read. */
  protected datasetChosen(): boolean {
    return DHIS2_UID_REGEX.test(this.filterDatasetUid);
  }

  ngOnDestroy(): void {
    this.listSub?.unsubscribe();
  }

  protected onFilterChange(): void {
    // Keep the create-row's datasetUid in sync with the filter, otherwise
    // newRow.datasetUid stays stuck on whatever filterDatasetUid was when
    // emptyRow() ran (typically blank), and canAdd() / createMapping()
    // would respectively block forever or send the wrong dataset.
    this.newRow.datasetUid = this.filterDatasetUid;
    if (DHIS2_UID_REGEX.test(this.filterDatasetUid)) {
      this.refresh();
    } else {
      // No dataset is named any more: the read in flight is for another filter and must not land,
      // and its error or its spinner says nothing about this one.
      this.listSub?.unsubscribe();
      this.loading.set(false);
      this.error.set(false);
      this.rows.set([]);
    }
  }

  /** The chosen kind fixes the system, and the code too when the figure has none of its own. */
  protected onKindChange(): void {
    switch (this.kind) {
      case 'VACCINE':
        this.newRow.hmsConceptSystem = DHIS2_SYSTEM_VACCINE;
        this.newRow.hmsConceptCode = '';
        break;
      case 'DIAGNOSIS':
        this.newRow.hmsConceptSystem = DHIS2_SYSTEM_DIAGNOSIS;
        this.newRow.hmsConceptCode = '';
        break;
      case 'DISEASE':
        this.newRow.hmsConceptSystem = DHIS2_SYSTEM_DISEASE;
        this.newRow.hmsConceptCode = DHIS2_DISEASES[0];
        break;
      default:
        this.newRow.hmsConceptSystem = DHIS2_SYSTEM_INDICATOR;
        this.newRow.hmsConceptCode = this.kind;
    }
  }

  /** What a stored mapping sends, in words; a system this screen does not offer is shown as stored. */
  protected whatLabel(m: Dhis2DataElementMapping): string {
    const kind = dhis2MappingKind(m.hmsConceptSystem, m.hmsConceptCode);
    return kind === 'OTHER'
      ? m.hmsConceptSystem
      : this.translate.instant('DHIS2.INDICATOR.' + kind);
  }

  /** The code beside it: a disease by its name, a figure without a code by a dash. */
  protected codeLabel(m: Dhis2DataElementMapping): string {
    const kind = dhis2MappingKind(m.hmsConceptSystem, m.hmsConceptCode);
    if (kind === 'DISEASE') {
      const key = 'MORBIDITY.DISEASE.' + m.hmsConceptCode;
      const name = this.translate.instant(key);
      return name === key ? m.hmsConceptCode : name;
    }
    return kind === 'VACCINE' || kind === 'DIAGNOSIS' || kind === 'OTHER' ? m.hmsConceptCode : '—';
  }

  protected canAdd(): boolean {
    return (
      DHIS2_UID_REGEX.test(this.newRow.dhis2DataElementUid) &&
      DHIS2_UID_REGEX.test(this.newRow.datasetUid) &&
      !!this.newRow.hmsConceptSystem.trim() &&
      !!this.newRow.hmsConceptCode.trim() &&
      this.roleContext.effectiveHospitalIdForRequest() !== null
    );
  }

  /** Why « Add » is refused: a malformed identifier is named as such (QA DF-09), else what is missing. */
  protected addGuard(): string | boolean {
    const malformed = dhis2UidMalformed(
      this.newRow.datasetUid,
      this.newRow.dhis2DataElementUid,
      this.newRow.dhis2CategoryOptionComboUid,
    );
    return malformed ? this.translate.instant('DHIS2.UID_FORMAT') : !this.canAdd();
  }

  protected onAdd(): void {
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    if (!hospitalId || this.addGuard() || this.saving()) return;
    this.saving.set(true);
    // An emptied optional field is no identifier: sent as null, never as an empty string.
    const body: Dhis2DataElementMappingRequest = {
      ...this.newRow,
      dhis2CategoryOptionComboUid: this.newRow.dhis2CategoryOptionComboUid?.trim() || null,
    };
    this.dhis2.createMapping(hospitalId, body).subscribe({
      next: () => {
        this.saving.set(false);
        this.toast.success(this.translate.instant('DHIS2.MAPPINGS.ADDED'));
        this.newRow = this.emptyRow();
        // The kind stays chosen: its system and code are put back on the fresh row.
        this.onKindChange();
        this.refresh();
      },
      error: (err) => {
        this.saving.set(false);
        this.toast.error(refusalReason(err) ?? this.translate.instant('DHIS2.MAPPINGS.ADD_FAILED'));
      },
    });
  }

  protected async onDelete(id: string): Promise<void> {
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    if (!hospitalId) return;
    // QA CX-010: one click removed the mapping.
    const confirmed = await this.confirm.ask({
      titleKey: 'DHIS2.MAPPINGS.DELETE_CONFIRM',
      confirmKey: 'COMMON.DELETE',
    });
    if (!confirmed) return;
    this.dhis2.deleteMapping(id, hospitalId).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('DHIS2.MAPPINGS.DELETED'));
        this.refresh();
      },
      error: (err) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('DHIS2.MAPPINGS.DELETE_FAILED'),
        ),
    });
  }

  protected refresh(): void {
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    if (!hospitalId || !DHIS2_UID_REGEX.test(this.filterDatasetUid)) {
      this.rows.set([]);
      return;
    }
    this.loading.set(true);
    this.error.set(false);
    this.listSub?.unsubscribe();
    // QA D1347: every mapping of the data set (all pages), not the first 20.
    const datasetUid = this.filterDatasetUid;
    this.listSub = allRows((page, size) =>
      this.dhis2.listMappings(hospitalId, datasetUid, page, size),
    ).subscribe({
      next: (rows) => {
        this.rows.set(rows);
        this.loading.set(false);
      },
      error: () => {
        this.rows.set([]);
        this.loading.set(false);
        this.error.set(true);
      },
    });
  }

  protected trackById(_i: number, m: Dhis2DataElementMapping): string {
    return m.id;
  }

  private emptyRow(): Dhis2DataElementMappingRequest {
    return {
      hmsConceptSystem: DHIS2_SYSTEM_VACCINE,
      hmsConceptCode: '',
      dhis2DataElementUid: '',
      dhis2CategoryOptionComboUid: null,
      periodType: 'MONTHLY' as Dhis2PeriodType,
      datasetUid: this.filterDatasetUid,
      active: true,
    };
  }
}
