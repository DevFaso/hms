import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { textMatches } from '../shared/person-search';
import { appointmentNeedsReview } from '../shared/work-ageing';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import {
  Component,
  ElementRef,
  computed,
  inject,
  OnDestroy,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import {
  Subject,
  catchError,
  debounceTime,
  filter,
  map,
  of,
  switchMap,
  takeUntil,
  tap,
} from 'rxjs';
import {
  AppointmentService,
  AppointmentResponse,
  AppointmentStatus,
} from '../services/appointment.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { PermissionService } from '../core/permission.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { localDateString } from '../shared/date-utils';
import { ClockTimePipe } from '../shared/pipes/clock-time.pipe';
import {
  CardSortChange,
  CardSortColumn,
  CardSortComponent,
  CardSortDirection,
} from '../shared/card-sort/card-sort.component';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import {
  clearRefusedDates,
  invalidDateInputs,
  refuseInvalidDates,
} from '../shared/forms/date-submit-guard';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
type SortField = 'patient' | 'doctor' | 'date' | 'status';
type SortDir = 'asc' | 'desc';

@Component({
  selector: 'app-appointment-list',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    DateFieldDirective,
    DateTimePipe,
    ClockTimePipe,
    ServerTimePipe,
    CommonModule,
    RouterLink,
    FormsModule,
    TranslateModule,
    EnumLabelPipe,
    CardSortComponent,
  ],
  templateUrl: './appointment-list.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './appointment-list.scss',
})
export class AppointmentListComponent implements OnInit, OnDestroy {
  readonly appointmentNeedsReview = appointmentNeedsReview;
  private readonly appointmentService = inject(AppointmentService);
  private readonly hospitalService = inject(HospitalService);
  private readonly permissions = inject(PermissionService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly capabilities = inject(ActingCapabilitiesService);
  private readonly translate = inject(TranslateService);
  private readonly destroy$ = new Subject<void>();
  private readonly searchInput$ = new Subject<{ term: string; edit: number }>();
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  /** Loader guards: a search typed while a filter date is refused, run once the dates are fixed. */
  private searchHeld = false;
  /** A filter change taken by its field while another date was refused: applied once they are fixed. */
  private filterHeld = false;
  /**
   * Review of #1687: every edit of the search, the last one included, numbers it; an answer for an
   * earlier number (a search still in flight when the reader typed another) is dropped, so one
   * term's matches never show under another.
   */
  private searchEdit = 0;

  /**
   * Loader guards (follow-up to #1674): the list is never filtered while a date of the filter row
   * shows a day the field refuses (it would filter with the last accepted one). The row is folded
   * away with its fields: nothing on screen then, nothing refused.
   */
  private datesRefused(focus = true): boolean {
    return refuseInvalidDates(
      this.host.nativeElement.querySelector('.filter-row'),
      undefined,
      focus,
    );
  }

  appointments = signal<AppointmentResponse[]>([]);
  /**
   * QA D1322 (round 29; the D1310 / D1274 class): what the SERVER finds for
   * the typed term — its `?search=` goes through the patient-search router
   * (MRN, phone, e-mail, birth date as well as names). The page filtered
   * only the four names it holds, so "CHW1112", "70291801" or "14/08/1979"
   * found nothing. `null`: no term, or the answer is not back yet.
   */
  private readonly serverMatches = signal<AppointmentResponse[] | null>(null);
  filtered = signal<AppointmentResponse[]>([]);
  loading = signal(true);
  /** The last read of the list failed: said in the page with a Retry, never as "no appointment". */
  readonly loadFailed = signal(false);
  /** The server search failed: the rows shown are only the page's own matches. */
  readonly searchFailed = signal(false);
  /** The server search is on its way: the page's own matches are not yet its answer. */
  readonly searching = signal(false);
  /** Only the latest read's answer is applied. */
  private listRequest = 0;
  get canCreate(): boolean {
    return (
      this.capabilities.canWrite('appointmentWrite') &&
      this.permissions.hasPermission('Create Appointments')
    );
  }

  /* Filters */
  searchTerm = '';
  statusFilter = '';
  readonly filterStatuses: readonly AppointmentStatus[] = [
    'SCHEDULED',
    'CONFIRMED',
    'CHECKED_IN',
    'PENDING',
    'IN_PROGRESS',
    'COMPLETED',
    'CANCELLED',
    'NO_SHOW',
    'RESCHEDULED',
    'FAILED',
    'UNKNOWN',
  ];
  dateFrom = '';
  dateTo = '';
  hospitalFilter = '';
  showFilters = signal(true);

  /* Sort */
  sortField = signal<SortField>('date');
  sortDir = signal<SortDir>('desc');

  /* Pagination */
  pageSize = 20;
  currentPage = signal(0);

  hospitals = signal<HospitalResponse[]>([]);

  /** The hospital list may fail independently of the appointment search. */
  readonly showHospitalColumn = computed(() => {
    if (this.hospitals().length > 1) return true;
    const rows = [...this.appointments(), ...(this.serverMatches() ?? [])];
    return new Set(rows.map((row) => row.hospitalId || row.hospitalName).filter(Boolean)).size > 1;
  });

  get activeFilterCount(): number {
    return [this.statusFilter, this.dateFrom, this.dateTo, this.hospitalFilter].filter(Boolean)
      .length;
  }

  get pagedFiltered(): AppointmentResponse[] {
    const start = this.currentPage() * this.pageSize;
    return this.filtered().slice(start, start + this.pageSize);
  }

  get totalPages(): number {
    return Math.ceil(this.filtered().length / this.pageSize);
  }

  ngOnInit(): void {
    this.searchInput$
      .pipe(
        debounceTime(300),
        // Review of #1687: a term queued in the debounce carries the edit it was typed at; one the
        // reader has typed past (a held search after it included) is dropped before any request.
        filter(({ edit }) => edit === this.searchEdit),
        tap(() => {
          this.currentPage.set(0);
          this.serverMatches.set(null);
          // A failure stays said, with its busy Retry, until the answer of this search lands.
          this.applyFilter();
        }),
        switchMap(({ term: value, edit }) => {
          const term = value.trim();
          if (!term) return of({ edit, rows: null, failed: false });
          // A failed search keeps the names the page holds; it never empties the list.
          return this.appointmentService.list({ search: term }).pipe(
            map((rows) => ({ edit, rows: rows as AppointmentResponse[] | null, failed: false })),
            catchError(() => of({ edit, rows: null, failed: true })),
          );
        }),
        takeUntil(this.destroy$),
      )
      .subscribe(({ edit, rows, failed }) => {
        if (edit !== this.searchEdit) return;
        this.serverMatches.set(rows);
        // The page's own matches are not the answer of a search that failed.
        this.searchFailed.set(failed);
        this.searching.set(false);
        this.applyFilter();
      });

    this.loadAppointments();
    this.loadHospitals();
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  /** The search term, numbered with the edit it belongs to (see `searchEdit`). */
  private runSearch(term: string): void {
    this.searching.set(term.trim().length > 0);
    this.searchInput$.next({ term, edit: this.searchEdit });
  }

  onSearchChange(value: string): void {
    this.searchTerm = value;
    this.searchEdit++;
    this.searchFailed.set(false);
    // The field keeps the focus: the refused date says why, the search waits for it. The matches of
    // the term before are no longer this search's.
    this.searchHeld = this.datesRefused(false);
    if (this.searchHeld) {
      // Review of #1687: the rows on screen are the previous term's; none are shown under this one.
      this.serverMatches.set(null);
      this.filtered.set([]);
      this.searching.set(false);
      return;
    }
    this.runSearch(value);
  }

  /**
   * Review of #1687: folding the filter row away takes its refused draft with it (the model keeps
   * the last accepted days), so a search held for that draft runs then.
   */
  toggleFilters(): void {
    const closing = this.showFilters();
    this.showFilters.set(!closing);
    if (closing) this.runHeld();
  }

  /**
   * Review of #1687: a held search runs as soon as the row's dates are ones the fields accept,
   * however they got there. A date typed back to the day the model already holds emits no change
   * (the field emits only a new day), so this listens to the row's typing itself.
   */
  onDateDraft(): void {
    if (!this.searchHeld && !this.filterHeld) return;
    if (invalidDateInputs(this.host.nativeElement.querySelector('.filter-row')).length > 0) return;
    this.runHeld();
  }

  /** What waited for the row's dates: the held search, and the held filter change. */
  private runHeld(): void {
    if (this.filterHeld) {
      this.filterHeld = false;
      this.currentPage.set(0);
      this.applyFilter();
    }
    if (this.searchHeld) {
      this.searchHeld = false;
      this.runSearch(this.searchTerm);
    }
  }

  loadAppointments(): void {
    const request = ++this.listRequest;
    this.loading.set(true);
    this.appointmentService.list().subscribe({
      next: (data) => {
        if (request !== this.listRequest) return;
        // Sort newest-first by default
        this.appointments.set(
          data.sort((a, b) => b.appointmentDate.localeCompare(a.appointmentDate)),
        );
        this.loadFailed.set(false);
        this.applyFilter();
        this.loading.set(false);
      },
      error: () => {
        if (request !== this.listRequest) return;
        this.loadFailed.set(true);
        this.toast.error(this.translate.instant('APPOINTMENTS.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  /** Retry of the failure block: the list if it failed, then the search that failed. */
  retryLoad(): void {
    if (this.loadFailed()) this.loadAppointments();
    if (this.searchFailed()) this.runSearch(this.searchTerm);
  }

  loadHospitals(): void {
    // ── TENANT ISOLATION: only SUPER_ADMIN loads full hospital list for filter ──
    if (this.roleContext.isSuperAdmin()) {
      this.hospitalService.list().subscribe({
        next: (h) => this.hospitals.set(h),
        error: () => {
          /* silent */
        },
      });
    } else {
      this.hospitalService.getMyHospitalAsResponse().subscribe({
        next: (h) => this.hospitals.set([h]),
      });
    }
  }

  applyFilter(): void {
    // Review of #1687: whoever asks (a late read of the list, a sort, a search answering), nothing
    // is filtered with a row date the field refuses on screen: the list stays empty and the filter
    // waits for the dates (onDateDraft). Folded away, the row holds no draft.
    // The row's drafts count only while it is shown: folded away (toggleFilters), its fields are
    // going and the model holds the last accepted days, even before Angular removes them.
    const row = this.showFilters() ? this.host.nativeElement.querySelector('.filter-row') : null;
    if (invalidDateInputs(row).length > 0) {
      this.filterHeld = true;
      this.filtered.set([]);
      return;
    }
    const term = this.searchTerm.toLowerCase().trim();
    const server = term ? this.serverMatches() : null;
    const serverIds = new Set((server ?? []).map((a) => a.id));
    // The server may know a match the page has not loaded: both are read.
    let result = server
      ? [
          ...this.appointments(),
          ...server.filter((a) => !this.appointments().some((b) => b.id === a.id)),
        ]
      : this.appointments();

    if (this.statusFilter) {
      result = result.filter((a) => a.status === this.statusFilter);
    }
    if (this.dateFrom) {
      result = result.filter((a) => a.appointmentDate >= this.dateFrom);
    }
    if (this.dateTo) {
      result = result.filter((a) => a.appointmentDate <= this.dateTo);
    }
    if (this.hospitalFilter) {
      result = result.filter((a) => a.hospitalId === this.hospitalFilter);
    }
    if (term) {
      result = result.filter(
        (a) =>
          serverIds.has(a.id) ||
          textMatches(a.patientName, term) ||
          textMatches(a.staffName, term) ||
          textMatches(a.reason, term) ||
          textMatches(a.hospitalName, term),
      );
    }

    // Sort
    const field = this.sortField();
    const dir = this.sortDir() === 'asc' ? 1 : -1;
    result = [...result].sort((a, b) => {
      switch (field) {
        case 'patient':
          return dir * a.patientName.localeCompare(b.patientName);
        case 'doctor':
          return dir * a.staffName.localeCompare(b.staffName);
        case 'date':
          return (
            dir *
            `${a.appointmentDate}T${a.startTime}`.localeCompare(
              `${b.appointmentDate}T${b.startTime}`,
            )
          );
        case 'status':
          return dir * a.status.localeCompare(b.status);
        default:
          return 0;
      }
    });

    this.filtered.set(result);
  }

  /** The sortable headers, for the card-mode « Trier par » (the header row is hidden there). */
  readonly sortColumns: readonly (CardSortColumn & { field: SortField })[] = [
    { field: 'patient', label: 'PATIENTS.PATIENT_NAME' },
    { field: 'doctor', label: 'APPOINTMENTS.DOCTOR' },
    { field: 'date', label: 'APPOINTMENTS.DATE_TIME' },
    { field: 'status', label: 'COMMON.STATUS' },
  ];

  sort(field: SortField): void {
    if (this.sortField() === field) {
      this.setSort(field, this.sortDir() === 'asc' ? 'desc' : 'asc');
    } else {
      this.setSort(field, field === 'date' ? 'desc' : 'asc');
    }
  }

  /** The card-mode sort control: the same sort state as a header click. */
  onCardSort(change: CardSortChange): void {
    const field = this.sortColumns.find((c) => c.field === change.field)?.field;
    if (field) this.setSort(field, change.direction);
  }

  private setSort(field: SortField, dir: CardSortDirection): void {
    this.sortField.set(field);
    this.sortDir.set(dir);
    this.currentPage.set(0);
    this.applyFilter();
  }

  sortIcon(field: SortField): string {
    if (this.sortField() !== field) return 'unfold_more';
    return this.sortDir() === 'asc' ? 'arrow_upward' : 'arrow_downward';
  }

  /**
   * Review of #1687: a status (pill or select) or a hospital chosen while a date of the row is
   * refused is not taken: the choice stays the one the list on screen was filtered with (the pill
   * stays lit, the select shows it again), so no filter is shown as applied that is not.
   */
  setStatus(status: string): void {
    if (this.choiceRefused('#apptStatus', this.statusFilter)) return;
    this.statusFilter = status;
    this.onFilterChange();
  }

  setHospital(hospitalId: string): void {
    if (this.choiceRefused('#apptHospital', this.hospitalFilter)) return;
    this.hospitalFilter = hospitalId;
    this.onFilterChange();
  }

  private choiceRefused(selectId: string, kept: string): boolean {
    if (!this.datesRefused()) return false;
    const select = this.host.nativeElement.querySelector<HTMLSelectElement>(selectId);
    if (select) select.value = kept;
    return true;
  }

  onFilterChange(): void {
    if (this.datesRefused()) {
      // Review of #1687: a change the field did take (the start, while the end is refused) is
      // applied once the row's dates are accepted, see onDateDraft.
      this.filterHeld = true;
      return;
    }
    this.filterHeld = false;
    if (this.searchHeld) {
      this.searchHeld = false;
      this.runSearch(this.searchTerm);
    }
    this.currentPage.set(0);
    this.applyFilter();
  }

  clearFilters(): void {
    // A refused draft never reached the model: the field itself is emptied, not just the model.
    clearRefusedDates(this.host.nativeElement.querySelector('.filter-row'));
    this.searchHeld = false;
    this.filterHeld = false;
    this.searchEdit++;
    this.searchFailed.set(false);
    this.statusFilter = '';
    this.dateFrom = '';
    this.dateTo = '';
    this.hospitalFilter = '';
    this.searchTerm = '';
    this.runSearch('');
    this.currentPage.set(0);
    this.applyFilter();
  }

  removeFilter(key: 'status' | 'dateFrom' | 'dateTo' | 'hospital'): void {
    if (this.datesRefused()) return;
    if (key === 'status') this.statusFilter = '';
    if (key === 'dateFrom') this.dateFrom = '';
    if (key === 'dateTo') this.dateTo = '';
    if (key === 'hospital') this.hospitalFilter = '';
    this.currentPage.set(0);
    this.applyFilter();
  }

  goToPage(page: number): void {
    if (page >= 0 && page < this.totalPages) this.currentPage.set(page);
  }

  getStatusClass(status: string): string {
    const base = 'status-badge ';
    switch (status) {
      case 'SCHEDULED':
      case 'CONFIRMED':
        return base + 'scheduled';
      case 'COMPLETED':
        return base + 'completed';
      case 'CANCELLED':
      case 'NO_SHOW':
        return base + 'cancelled';
      case 'IN_PROGRESS':
        return base + 'in-progress';
      default:
        return base;
    }
  }

  hospitalName(id: string): string {
    return this.hospitals().find((h) => h.id === id)?.name ?? id;
  }

  todayIso(): string {
    return localDateString();
  }
}
