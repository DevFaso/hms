import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import {
  Component,
  DestroyRef,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { RouterLink } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { catchError, of } from 'rxjs';
import { AuditTabsComponent } from '../audit-tabs.component';

import { AuditSearchService } from '../../services/audit-search.service';
import { HospitalDirectoryEntry, HospitalService } from '../../services/hospital.service';
import { UserService, UserSummary } from '../../services/user.service';
import { allRows } from '../../shared/all-pages';
import { personName } from '../../shared/pipes/person-name.pipe';
import {
  AggregatedAuditEvent,
  AggregatedAuditPage,
  AuditSearchFilter,
  AuditSearchPage,
  AuditSearchRow,
  AuditSource,
} from '../../services/audit-search.model';
import { DataResidencyService } from '../../services/data-residency.service';
import { OrganizationRegion } from '../../services/data-residency.model';
import {
  AuditSavedSearchService,
  SavedAuditSearch,
} from '../../services/audit-saved-search.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { RoleLabelPipe } from '../../shared/pipes/role-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';

const DEFAULT_PAGE_SIZE = 25;
// MVP-c3 added PLATFORM_CONFIG so platform-administration writes
// surface under their own toggle. The order here drives the toggle
// row in the aggregation tab.
const ALL_SOURCES: AuditSource[] = ['SUPPORT', 'FRONTEND', 'PERMISSION_MATRIX', 'PLATFORM_CONFIG'];

type ActiveTab = 'support' | 'aggregated';

import { EnumLabelService } from '../../core/enum-label.service';
import { AuditDescriptionService } from '../../audit-logs/audit-description.service';
import { toLocalInputValue, toServerDateTime } from '../../shared/date-utils';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { DateTimeFieldComponent } from '../../shared/forms/date-time-field.component';
import { clearRefusedDates, refuseInvalidDates } from '../../shared/forms/date-submit-guard';

@Component({
  selector: 'app-super-admin-audit-search',
  standalone: true,
  imports: [
    DateTimeFieldComponent,
    DateTimePipe,
    KeyLabelPipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    RouterLink,
    TranslateModule,
    EnumLabelPipe,
    RoleLabelPipe,
    AuditTabsComponent,
  ],
  templateUrl: './audit-search.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './audit-search.scss',
})
export class SuperAdminAuditSearchComponent implements OnInit {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly service = inject(AuditSearchService);
  private readonly destroyRef = inject(DestroyRef);
  private searchRequest = 0;
  private readonly route = inject(ActivatedRoute);
  readonly excludeRoutineSuccesses = signal(false);
  readonly hospitalId = signal('');
  /** QA D3508: the hospital filter is a picker over the directory, never a UUID typed by hand. */
  readonly hospitals = signal<HospitalDirectoryEntry[]>([]);
  private readonly hospitalService = inject(HospitalService);
  /**
   * QA D4083 (r82): « Emprunteur » is chosen by name. Only a platform administrator can
   * take another account's identity, so the list is the platform administrators.
   */
  private readonly userService = inject(UserService);
  readonly impersonators = signal<UserSummary[]>([]);
  private readonly enumLabels = inject(EnumLabelService);
  /** QA D619: an audit entity token as its keyed label (core/enum-label.service). */
  /** QA r81: the audit writer's placeholder for a missing id is not an id (« Unknown Resource »). */
  shownResourceId(raw: string | null | undefined): string | null {
    const id = (raw ?? '').trim();
    return !id || id === 'Unknown Resource' ? null : id;
  }

  entityLabel(raw: string | null | undefined): string | null {
    return this.enumLabels.auditEntityLabel(raw);
  }

  private readonly descriptions = inject(AuditDescriptionService);

  /**
   * QA D894: SUPPORT and PLATFORM_CONFIG rows carry the server's English
   * audit description (SuperAdminAuditAggregationServiceImpl.toDto), so they
   * are read through the same patterns as /super-admin/audit-logs. FRONTEND
   * (portal metadata) and PERMISSION_MATRIX summaries are not audit
   * descriptions and stay as they are; the raw text is kept in the tooltip.
   */
  summaryText(row: AggregatedAuditEvent): string {
    if (!row.summary) return '';
    if (row.source !== 'SUPPORT' && row.source !== 'PLATFORM_CONFIG') return row.summary;
    return this.descriptions.describe({ eventDescription: row.summary });
  }

  private readonly residencyService = inject(DataResidencyService);
  private readonly savedSearchService = inject(AuditSavedSearchService);
  private readonly confirm = inject(ConfirmService);
  /** The last delete of a saved search was refused. */
  readonly savedDeleteFailed = signal(false);

  readonly loading = signal(false);
  readonly errored = signal(false);
  readonly page = signal<AuditSearchPage | null>(null);

  readonly userName = signal('');
  readonly impersonatorUserId = signal('');
  readonly entityType = signal('');
  readonly resourceId = signal('');
  readonly status = signal('');
  readonly fromDate = signal('');
  readonly toDate = signal('');
  readonly tenantRegion = signal<OrganizationRegion | ''>('');
  readonly availableRegions = signal<OrganizationRegion[]>([]);
  readonly pageNumber = signal(0);

  readonly rows = computed<AuditSearchRow[]>(() => this.page()?.content ?? []);
  readonly totalElements = computed(() => this.page()?.totalElements ?? 0);
  readonly totalPages = computed(() => this.page()?.totalPages ?? 0);

  readonly hasPrev = computed(() => this.pageNumber() > 0);
  readonly hasNext = computed(() => this.pageNumber() < this.totalPages() - 1);

  readonly statusOptions = ['SUCCESS', 'FAILURE', 'PENDING'];
  readonly exporting = signal(false);
  readonly exportError = signal<string | null>(null);

  // ── MVP-8c — server-backed saved searches ──────────────────────────
  readonly savedSearches = signal<SavedAuditSearch[]>([]);
  readonly newSavedSearchName = signal('');
  readonly newSavedSearchShared = signal(false);
  readonly saveError = signal<string | null>(null);

  // ── MVP-8c — aggregation tab ───────────────────────────────────────
  /** Exposed for the template's @for over source toggles. */
  readonly allSources: readonly AuditSource[] = ALL_SOURCES;
  readonly activeTab = signal<ActiveTab>('support');
  readonly aggregatedSources = signal<AuditSource[]>([...ALL_SOURCES]);
  readonly aggregatedPage = signal<AggregatedAuditPage | null>(null);
  readonly aggregatedPageNumber = signal(0);
  readonly aggregatedLoading = signal(false);
  readonly aggregatedError = signal(false);

  readonly aggregatedRows = computed<AggregatedAuditEvent[]>(
    () => this.aggregatedPage()?.content ?? [],
  );
  readonly aggregatedTotalPages = computed(() => this.aggregatedPage()?.totalPages ?? 0);
  readonly aggregatedHasPrev = computed(() => this.aggregatedPageNumber() > 0);
  readonly aggregatedHasNext = computed(
    () => this.aggregatedPageNumber() < this.aggregatedTotalPages() - 1,
  );

  /** A person's name as the impersonator picker shows it. */
  impersonatorName(user: UserSummary): string {
    const name = personName(user);
    return name || user.email || user.username || user.id;
  }

  /** A saved search may name someone no longer listed; the picker keeps that choice visible. */
  readonly impersonatorUnlisted = computed(() => {
    const id = this.impersonatorUserId();
    return !!id && !this.impersonators().some((u) => u.id === id);
  });

  ngOnInit(): void {
    this.hospitalService
      .directory()
      .pipe(catchError(() => of([] as HospitalDirectoryEntry[])))
      .subscribe((list) => this.hospitals.set(list));

    allRows((page, size) => this.userService.search(page, size, { role: 'ROLE_SUPER_ADMIN' }))
      .pipe(catchError(() => of([] as UserSummary[])))
      .subscribe((users) => this.impersonators.set(users));

    this.residencyService
      .listAvailableRegions()
      .pipe(catchError(() => of([] as OrganizationRegion[])))
      .subscribe((regions) => this.availableRegions.set(regions));

    // MVP-8c — upload any pre-existing localStorage saved searches to
    // the server (one-shot, idempotent), then load the merged list.
    this.savedSearchService
      .migrateLegacyEntries()
      .pipe(catchError(() => of([] as SavedAuditSearch[])))
      .subscribe(() => this.refreshSavedSearches());

    const params = this.route.snapshot.queryParamMap;
    this.excludeRoutineSuccesses.set(params.get('excludeRoutineSuccesses') === 'true');
    this.hospitalId.set(params.get('hospitalId') ?? '');
    const status = params.get('status') ?? '';
    this.status.set(this.statusOptions.includes(status) ? status : '');
    for (const [key, target] of [
      ['fromDate', this.fromDate],
      ['toDate', this.toDate],
    ] as const) {
      const value = params.get(key);
      if (value && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$/.test(value)) {
        target.set(this.fromIsoForInput(value) + ':' + value.slice(17, 19));
      }
    }
    this.runSearch();
  }

  /** Review of #1674: no search, page or export while a date-time on screen is one the fields refuse. */
  private datesRefused(): boolean {
    return refuseInvalidDates(this.host.nativeElement);
  }

  applyFilters(): void {
    if (this.datesRefused()) return;
    this.pageNumber.set(0);
    this.runSearch();
  }

  resetFilters(): void {
    this.excludeRoutineSuccesses.set(false);
    this.hospitalId.set('');
    this.userName.set('');
    this.impersonatorUserId.set('');
    this.entityType.set('');
    this.resourceId.set('');
    this.status.set('');
    this.fromDate.set('');
    this.toDate.set('');
    this.tenantRegion.set('');
    this.pageNumber.set(0);
    this.runSearch();
  }

  goToPrev(): void {
    if (this.datesRefused()) return;
    if (this.hasPrev()) {
      this.pageNumber.update((n) => n - 1);
      this.runSearch();
    }
  }

  goToNext(): void {
    if (this.datesRefused()) return;
    if (this.hasNext()) {
      this.pageNumber.update((n) => n + 1);
      this.runSearch();
    }
  }

  /** The failed-search Retry: it reads the filters on screen, so a refused date-time holds it. */
  retrySearch(): void {
    if (this.datesRefused()) return;
    this.runSearch();
  }

  runSearch(): void {
    const request = ++this.searchRequest;
    this.loading.set(true);
    this.errored.set(false);

    this.service
      .search({ ...this.currentFilterSnapshot(), page: this.pageNumber(), size: DEFAULT_PAGE_SIZE })
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        catchError(() => {
          if (request === this.searchRequest) this.errored.set(true);
          return of(null);
        }),
      )
      .subscribe((page) => {
        if (request !== this.searchRequest) return;
        this.page.set(page);
        this.loading.set(false);
      });
  }

  // ── MVP-8c aggregation tab ──────────────────────────────────────────

  selectTab(tab: ActiveTab): void {
    // Review of #1674: both tabs read the same period, so a refused date-time holds the switch (and
    // the aggregated tab's first read) instead of reading without it.
    if (this.datesRefused()) return;
    this.activeTab.set(tab);
    if (tab === 'aggregated' && this.aggregatedPage() === null) {
      this.runAggregatedSearch();
    }
  }

  toggleAggregatedSource(source: AuditSource): void {
    this.aggregatedSources.update((current) => {
      if (current.includes(source)) {
        // Copilot review fix — block deselecting the last source.
        // Backend treats an empty `sources` list as "all three", so an
        // operator who unchecks everything would silently get the
        // opposite of what they expect; refusing the toggle keeps the
        // checkbox state honest.
        if (current.length === 1) {
          return current;
        }
        return current.filter((s) => s !== source);
      }
      return [...current, source];
    });
  }

  /** True when the source is the only remaining selection. */
  isLastActiveSource(source: AuditSource): boolean {
    const active = this.aggregatedSources();
    return active.length === 1 && active[0] === source;
  }

  isSourceActive(source: AuditSource): boolean {
    return this.aggregatedSources().includes(source);
  }

  applyAggregatedFilters(): void {
    if (this.datesRefused()) return;
    this.aggregatedPageNumber.set(0);
    this.runAggregatedSearch();
  }

  goToAggregatedPrev(): void {
    if (this.datesRefused()) return;
    if (this.aggregatedHasPrev()) {
      this.aggregatedPageNumber.update((n) => n - 1);
      this.runAggregatedSearch();
    }
  }

  goToAggregatedNext(): void {
    if (this.datesRefused()) return;
    if (this.aggregatedHasNext()) {
      this.aggregatedPageNumber.update((n) => n + 1);
      this.runAggregatedSearch();
    }
  }

  /** The aggregated tab's Retry: it reads the filters on screen, so a refused date-time holds it. */
  retryAggregatedSearch(): void {
    if (this.datesRefused()) return;
    this.runAggregatedSearch();
  }

  runAggregatedSearch(): void {
    this.aggregatedLoading.set(true);
    this.aggregatedError.set(false);
    this.service
      .searchAggregated({
        sources: this.aggregatedSources(),
        fromDate: this.toIsoDateTime(this.fromDate()),
        toDate: this.toIsoDateTime(this.toDate()),
        page: this.aggregatedPageNumber(),
        size: DEFAULT_PAGE_SIZE,
      })
      .pipe(
        catchError(() => {
          this.aggregatedError.set(true);
          return of(null);
        }),
      )
      .subscribe((page) => {
        this.aggregatedPage.set(page);
        this.aggregatedLoading.set(false);
      });
  }

  // ── helpers ─────────────────────────────────────────────────────────

  private trimOrUndefined(value: string): string | undefined {
    const v = value?.trim();
    return v && v.length > 0 ? v : undefined;
  }

  private toIsoDateTime(value: string): string | undefined {
    const v = this.trimOrUndefined(value);
    if (!v) return undefined;
    // QA D777/D784: the picker gives local wall time; the server keeps UTC.
    return toServerDateTime(v);
  }

  exportCsv(): void {
    if (this.exporting() || this.datesRefused()) return;
    this.exporting.set(true);
    this.exportError.set(null);
    this.service
      .exportCsv(this.currentFilterSnapshot())
      .pipe(
        catchError(() => {
          this.exportError.set('AUDIT_SEARCH.EXPORT.FAILED');
          return of(null);
        }),
      )
      .subscribe((blob) => {
        this.exporting.set(false);
        if (!blob) return;
        this.triggerBrowserDownload(blob, 'audit-search.csv');
      });
  }

  private currentFilterSnapshot(): AuditSearchFilter {
    return {
      excludeRoutineSuccesses: this.excludeRoutineSuccesses() || undefined,
      hospitalId: this.trimOrUndefined(this.hospitalId()),
      userName: this.trimOrUndefined(this.userName()),
      impersonatorUserId: this.trimOrUndefined(this.impersonatorUserId()),
      entityType: this.trimOrUndefined(this.entityType()),
      resourceId: this.trimOrUndefined(this.resourceId()),
      status: this.trimOrUndefined(this.status()),
      fromDate: this.toIsoDateTime(this.fromDate()),
      toDate: this.toIsoDateTime(this.toDate()),
      tenantRegion: this.tenantRegion() === '' ? undefined : this.tenantRegion(),
    };
  }

  // ── MVP-8c saved searches (REST) ───────────────────────────────────

  refreshSavedSearches(): void {
    this.savedSearchService
      .list()
      .pipe(catchError(() => of([] as SavedAuditSearch[])))
      .subscribe((list) => this.savedSearches.set(list));
  }

  saveCurrent(): void {
    // Review of #1674: a saved search keeps the period on screen, never the last one accepted.
    if (this.datesRefused()) return;
    const name = this.newSavedSearchName().trim();
    if (!name) {
      this.saveError.set('AUDIT_SEARCH.SAVED.NAME_REQUIRED');
      return;
    }
    this.savedSearchService
      .create(name, this.currentFilterSnapshot(), this.newSavedSearchShared())
      .pipe(
        catchError(() => {
          this.saveError.set('AUDIT_SEARCH.SAVED.SAVE_FAILED');
          return of(null);
        }),
      )
      .subscribe((created) => {
        if (!created) return;
        this.savedSearches.update((current) => [created, ...current]);
        this.newSavedSearchName.set('');
        this.newSavedSearchShared.set(false);
        this.saveError.set(null);
      });
  }

  applySaved(saved: SavedAuditSearch): void {
    // Loader guards (follow-up to #1674): the saved search replaces every filter. A draft the fields
    // refuse is emptied first, as « Effacer » does, so the saved day is written over it; the check
    // below then holds the search only if a refused draft is somehow still on screen.
    clearRefusedDates(this.host.nativeElement);
    const f = saved.filter;
    this.excludeRoutineSuccesses.set(f.excludeRoutineSuccesses ?? false);
    this.hospitalId.set(f.hospitalId ?? '');
    this.userName.set(f.userName ?? '');
    this.impersonatorUserId.set(f.impersonatorUserId ?? '');
    this.entityType.set(f.entityType ?? '');
    this.resourceId.set(f.resourceId ?? '');
    this.status.set(f.status ?? '');
    this.fromDate.set(this.fromIsoForInput(f.fromDate));
    this.toDate.set(this.fromIsoForInput(f.toDate));
    this.tenantRegion.set((f.tenantRegion as OrganizationRegion | undefined) ?? '');
    if (refuseInvalidDates(this.host.nativeElement)) return;
    this.pageNumber.set(0);
    this.runSearch();
  }

  async deleteSaved(saved: SavedAuditSearch): Promise<void> {
    // QA CX-010: the × removed the search on one click.
    const confirmed = await this.confirm.ask({
      titleKey: 'AUDIT_SEARCH.SAVED.DELETE_CONFIRM',
      params: { name: saved.name },
      confirmKey: 'COMMON.DELETE',
    });
    if (!confirmed) return;
    this.savedDeleteFailed.set(false);
    this.savedSearchService.delete(saved.id).subscribe({
      next: () => this.savedSearches.update((current) => current.filter((s) => s.id !== saved.id)),
      // A refused delete used to drop the chip anyway: the search came back on reload.
      error: () => this.savedDeleteFailed.set(true),
    });
  }

  private fromIsoForInput(value: string | undefined): string {
    if (!value) return '';
    // #948 review: a saved filter keeps the UTC bounds the search was sent;
    // shown raw, every apply-and-save moved the window by the reader's offset.
    return toLocalInputValue(value);
  }

  private triggerBrowserDownload(blob: Blob, filename: string): void {
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  }

  statusPillClass(status: string | null): string {
    const normalised = (status ?? '').toUpperCase();
    if (normalised === 'SUCCESS' || normalised === 'COMPLETED') {
      return 'status-pill pill-success';
    }
    if (normalised === 'FAILURE' || normalised === 'FAILED' || normalised === 'ERROR') {
      return 'status-pill pill-fail';
    }
    if (normalised === 'PENDING' || normalised === 'IN_PROGRESS') {
      return 'status-pill pill-pending';
    }
    return 'status-pill pill-neutral';
  }
}
