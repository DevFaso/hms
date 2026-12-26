import {
  Component,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { catchError, of } from 'rxjs';

import { DataResidencyService } from '../../services/data-residency.service';
import {
  OrganizationRegion,
  OrganizationRegionChange,
  OrganizationRegionRow,
} from '../../services/data-residency.model';
import { ToastService } from '../../core/toast.service';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { OrgTextPipe } from '../../shared/pipes/org-text.pipe';
import { InlineSubFormDirective } from '../../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../../shared/a11y/inline-discard-ask.component';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';

interface EditState {
  organizationId: string;
  organizationName: string;
  organizationCode: string;
  region: OrganizationRegion;
  originalRegion: OrganizationRegion;
  regionConfirmed: boolean;
  reason: string;
  busy: boolean;
  error: string | null;
  /** QA r82 D4709: why the reason was refused (a key, or the server's own words), shown under it. */
  reasonError: string | null;
}

/** QA r82 D4709: the region changes of one organisation, read from its audit trail. */
interface HistoryState {
  organizationId: string;
  organizationName: string;
  organizationCode: string;
  loading: boolean;
  error: boolean;
  changes: OrganizationRegionChange[];
}

const REASON_FIELD_ID = 'org-region-reason';

function focusReason(): void {
  // After the error renders, so a screen reader reads it with the field.
  setTimeout(() => document.getElementById(REASON_FIELD_ID)?.focus());
}

@Component({
  selector: 'app-super-admin-data-residency',
  standalone: true,
  imports: [
    KeyLabelPipe,
    FormsModule,
    RouterLink,
    TranslateModule,
    OrgTextPipe,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
    DateTimePipe,
    ServerTimePipe,
    SubmitGuardDirective,
  ],
  templateUrl: './data-residency.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './data-residency.scss',
})
export class DataResidencyComponent implements OnInit {
  private readonly service = inject(DataResidencyService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  readonly reasonFieldId = REASON_FIELD_ID;

  readonly loading = signal(true);
  readonly errored = signal(false);
  readonly rows = signal<OrganizationRegionRow[]>([]);
  readonly availableRegions = signal<OrganizationRegion[]>([]);
  readonly filterRegion = signal<OrganizationRegion | ''>('');
  readonly editing = signal<EditState | null>(null);
  readonly history = signal<HistoryState | null>(null);

  readonly visibleRows = computed<OrganizationRegionRow[]>(() => {
    const filter = this.filterRegion();
    const all = this.rows();
    return filter ? all.filter((r) => r.region === filter) : all;
  });

  readonly distribution = computed<Map<OrganizationRegion, number>>(() => {
    const counts = new Map<OrganizationRegion, number>();
    for (const row of this.rows()) {
      counts.set(row.region, (counts.get(row.region) ?? 0) + 1);
    }
    return counts;
  });

  /** Sorted distribution entries (highest count first) for the chip strip. */
  readonly distributionEntries = computed<{ region: OrganizationRegion; count: number }[]>(() =>
    Array.from(this.distribution().entries())
      .map(([region, count]) => ({ region, count }))
      .sort((a, b) => b.count - a.count),
  );

  ngOnInit(): void {
    this.refresh();
  }

  refresh(): void {
    this.loading.set(true);
    this.errored.set(false);
    // Fire both calls in parallel via Promise.all-equivalent: the picker is
    // tiny (13 codes) so request order does not matter.
    this.service
      .listAvailableRegions()
      .pipe(catchError(() => of([] as OrganizationRegion[])))
      .subscribe((regions) => this.availableRegions.set(regions));

    this.service
      .getRegionSnapshot()
      .pipe(
        catchError(() => {
          this.errored.set(true);
          return of([] as OrganizationRegionRow[]);
        }),
      )
      .subscribe((rows) => {
        this.rows.set(rows);
        this.loading.set(false);
      });
  }

  startEdit(row: OrganizationRegionRow): void {
    this.editing.set({
      organizationId: row.organizationId,
      organizationName: row.organizationName,
      organizationCode: row.organizationCode,
      region: row.region,
      originalRegion: row.region,
      regionConfirmed: false,
      reason: '',
      busy: false,
      error: null,
      reasonError: null,
    });
    // The organisation's past changes sit next to the form, so the reason is
    // written knowing what was decided before.
    this.openHistory(row);
  }

  /** QA r82 D4709: show the organisation's region changes, newest first. */
  openHistory(
    row: Pick<OrganizationRegionRow, 'organizationId' | 'organizationName' | 'organizationCode'>,
  ): void {
    this.history.set({
      organizationId: row.organizationId,
      organizationName: row.organizationName,
      organizationCode: row.organizationCode,
      loading: true,
      error: false,
      changes: [],
    });
    this.service.getRegionHistory(row.organizationId).subscribe({
      next: (changes) =>
        this.history.update((current) =>
          current?.organizationId === row.organizationId
            ? { ...current, loading: false, changes }
            : current,
        ),
      error: () =>
        this.history.update((current) =>
          current?.organizationId === row.organizationId
            ? { ...current, loading: false, error: true }
            : current,
        ),
    });
  }

  closeHistory(): void {
    this.history.set(null);
  }

  cancelEdit(): void {
    this.editing.set(null);
  }

  patchEdit<K extends keyof EditState>(key: K, value: EditState[K]): void {
    this.editing.update((current) => (current ? { ...current, [key]: value } : current));
  }

  submitEdit(): void {
    const state = this.editing();
    if (!state || state.busy) return;
    const reason = state.reason?.trim() ?? '';
    // QA r82 D4709: a region change is audited with its reason; none, no call.
    if (!reason) {
      this.editing.set({ ...state, error: null, reasonError: 'ORG_REGION.ERROR.REASON_REQUIRED' });
      focusReason();
      return;
    }
    if (!state.regionConfirmed) {
      this.editing.set({ ...state, error: 'PLATFORM_QA.CONFIRM' });
      return;
    }
    this.editing.set({ ...state, busy: true, error: null, reasonError: null });
    this.service
      .updateRegion(state.organizationId, {
        region: state.region,
        reason,
        regionConfirmed: state.regionConfirmed,
      })
      .pipe(
        catchError((err: unknown) => {
          const onReason = refusedFieldReasons(err, { reason: REASON_FIELD_ID })[0]?.[1] ?? null;
          this.editing.update((current) =>
            current
              ? {
                  ...current,
                  busy: false,
                  reasonError: onReason,
                  error: onReason ? null : (refusalReason(err) ?? 'ORG_REGION.ERROR.UPDATE_FAILED'),
                }
              : current,
          );
          if (onReason) focusReason();
          return of(null);
        }),
      )
      .subscribe((updated) => {
        if (!updated) return;
        this.rows.update((rows) =>
          rows.map((r) => (r.organizationId === updated.organizationId ? updated : r)),
        );
        this.editing.set(null);
        // QA r82 D4709: the save is confirmed, and the history shows it at once.
        this.toast.success(
          this.translate.instant('ORG_REGION.SAVED', {
            org: updated.organizationName,
            region: this.translate.instant('ORG_REGION.CODE.' + updated.region),
          }),
        );
        this.openHistory(updated);
      });
  }

  regionTitle(region: string): string {
    const key = 'ORG_REGION.CODE.' + region;
    const value = this.translate.instant(key);
    return value === key ? '—' : value;
  }

  setFilter(region: OrganizationRegion | ''): void {
    this.filterRegion.set(region);
  }
}
