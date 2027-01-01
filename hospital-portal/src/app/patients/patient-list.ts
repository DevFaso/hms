import { EmailAddressComponent } from '../shared/email-address.component';
import { formatPhone } from '../shared/pipes/phone.pipe';
import { shownBloodGroup } from '../shared/blood-group-status/blood-group-status';
import { BloodGroupStatusComponent } from '../shared/blood-group-status/blood-group-status.component';
import { PersonNamePipe, personName } from '../shared/pipes/person-name.pipe';
import { exactIdentifierFirst, patientMatchesTerm } from '../shared/person-search';
import {
  Component,
  inject,
  OnDestroy,
  OnInit,
  signal,
  computed,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { Subject, Subscription, debounceTime, takeUntil } from 'rxjs';
import { PatientService, PatientResponse } from '../services/patient.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { isHospitalIdShape } from '../core/hospital-scope-gate.service';
import { isFrontDeskOnly } from './patient-chart/chart-access';
import { NATIONAL_IU_SEARCH_ROLES, normalizedNationalUniqueId } from './national-unique-id';
import { normalizedNationalHealthCode } from './national-health-code';
import { TranslatePipe } from '@ngx-translate/core';
import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';

import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { takePatientSearch } from '../shared/patient-search-handoff';
import {
  CardSortChange,
  CardSortColumn,
  CardSortComponent,
  CardSortDirection,
} from '../shared/card-sort/card-sort.component';
type SortField = 'name' | 'mrn' | 'gender' | 'status' | 'createdAt';
type SortDir = 'asc' | 'desc';

@Component({
  selector: 'app-patient-list',
  standalone: true,
  imports: [
    EmailAddressComponent,
    BloodGroupStatusComponent,
    DashPipe,
    PersonNamePipe,
    CommonModule,
    RouterLink,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    CardSortComponent,
    FormControlStyleDirective,
  ],
  templateUrl: './patient-list.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './patient-list.scss',
})
export class PatientListComponent implements OnInit, OnDestroy {
  private readonly patientService = inject(PatientService);
  private readonly hospitalService = inject(HospitalService);
  private readonly permissions = inject(PermissionService);
  private readonly roleContext = inject(RoleContextService);
  /** r96: registering a patient needs a role held at the hospital (the server decides). */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly route = inject(ActivatedRoute);
  private readonly destroy$ = new Subject<void>();
  private readonly searchInput$ = new Subject<string>();

  /** Preserve an explicit scope, or use the record's hospital for a global super-admin. */
  recordQuery(patient: PatientResponse): { hospitalId: string } | null {
    if (!this.roleContext.isSuperAdmin()) return null;
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest() ?? patient.hospitalId;
    return isHospitalIdShape(hospitalId) && hospitalId !== '00000000-0000-0000-0000-000000000000'
      ? { hospitalId }
      : null;
  }

  patients = signal<PatientResponse[]>([]);
  filtered = signal<PatientResponse[]>([]);
  loading = signal(true);
  canCreate = this.permissions.hasPermission('Register Patients');

  /* Filters */
  searchTerm = '';
  genderFilter = '';
  statusFilter = '';
  bloodTypeFilter = '';
  /** RCPT-CLIN: the desk neither reads the blood type nor filters on it. */
  frontDeskOnly(): boolean {
    return isFrontDeskOnly((roles) => this.roleContext.hasAnyActiveRole(roles));
  }
  private readonly selectedHospital = signal('');
  get hospitalFilter(): string {
    return this.selectedHospital();
  }
  set hospitalFilter(value: string) {
    this.selectedHospital.set(value);
  }
  showFilters = signal(true);
  contactFilter = '';
  readonly loadError = signal(false);
  /**
   * QA D2521 (r65): the patients whose IU is the typed term (12 digits). The list holds the
   * masked IU only, so the exact IU search is asked and its patients are kept by the filter.
   */
  private readonly iuMatchIds = signal<ReadonlySet<string>>(new Set<string>());
  private iuRequest = 0;
  private readonly healthCodeMatchIds = signal<ReadonlySet<string>>(new Set<string>());
  private healthCodeRequest = 0;
  /** The search by national health code did not answer: the page says so instead of « nobody found ». */
  readonly healthCodeSearchFailed = signal(false);

  /** The patients the server found by an identifier the rows do not carry: the IU or the national health code. */
  private exactIdentifierMatchIds(): ReadonlySet<string> {
    const byCode = this.healthCodeMatchIds();
    return byCode.size === 0 ? this.iuMatchIds() : new Set([...this.iuMatchIds(), ...byCode]);
  }
  private listRequest = 0;
  private listSubscription?: Subscription;

  /**
   * QA R117-P-02: the one hospital this list is about (the hospital chosen in the header, or the only one
   * the reader has), named on the page instead of offered as a filter. Null when a filter makes sense.
   */
  readonly listedHospital = computed<HospitalResponse | null>(() => {
    const all = this.hospitals();
    if (!this.roleContext.isSuperAdmin()) return all.length === 1 ? all[0] : null;
    const chosen = this.roleContext.effectiveHospitalIdForRequest();
    return all.find((h) => h.id === chosen) ?? null;
  });

  private readonly metrics = computed(() => {
    const rows = this.patients();
    return [
      {
        id: 'all',
        label: 'PATIENTS.LOADED_RECORDS',
        icon: 'people',
        count: rows.length,
        tone: 'total',
      },
      {
        id: 'active',
        label: 'PATIENTS.ACTIVE_REGISTRATIONS',
        icon: 'how_to_reg',
        count: rows.filter((p) => p.active).length,
        tone: 'active',
      },
      {
        id: 'inactive',
        label: 'PATIENTS.INACTIVE_REGISTRATIONS',
        icon: 'person_off',
        count: rows.filter((p) => !p.active).length,
        tone: 'inactive',
      },
      {
        id: 'no-contact',
        label: 'PATIENTS.NO_CONTACT',
        icon: 'contact_phone',
        count: rows.filter((p) => !this.hasContact(p)).length,
        tone: 'contact',
      },
    ];
  });

  get directoryMetrics() {
    return this.metrics();
  }

  hasContact(p: PatientResponse): boolean {
    return !!(this.displayPhone(p) || this.displayEmail(p));
  }

  displayPhone(p: PatientResponse): string {
    return formatPhone(p.phoneNumberPrimary?.trim() || p.phoneNumberSecondary?.trim() || '');
  }

  displayEmail(p: PatientResponse): string {
    return p.email?.trim() || '';
  }

  metricSelected(id: string): boolean {
    if (id === 'all')
      return (
        !this.statusFilter &&
        !this.contactFilter &&
        !this.searchTerm.trim() &&
        !this.genderFilter &&
        !this.bloodTypeFilter
      );
    if (id === 'no-contact') return this.contactFilter === 'missing' && !this.statusFilter;
    return this.statusFilter === id && !this.contactFilter;
  }

  selectMetric(id: string): void {
    this.genderFilter = '';
    this.bloodTypeFilter = '';
    this.searchTerm = '';
    this.statusFilter = id === 'active' || id === 'inactive' ? id : '';
    this.contactFilter = id === 'no-contact' ? 'missing' : '';
    this.onFilterChange();
  }

  changePageSize(size: number): void {
    if (![10, 20, 50].includes(size)) return;
    this.pageSize = size;
    this.currentPage.set(0);
  }

  /* Sort */
  sortField = signal<SortField>('name');
  sortDir = signal<SortDir>('asc');

  /* Pagination */
  pageSize = 20;
  currentPage = signal(0);

  /* Hospitals for the filter dropdown */
  hospitals = signal<HospitalResponse[]>([]);

  readonly genderOptions = ['MALE', 'FEMALE', 'OTHER', 'PREFER_NOT_TO_SAY'];
  readonly bloodTypes = ['A+', 'A-', 'B+', 'B-', 'AB+', 'AB-', 'O+', 'O-'];

  get activeFilterCount(): number {
    return [
      this.genderFilter,
      this.statusFilter,
      this.bloodTypeFilter,
      this.hospitalFilter,
      this.contactFilter,
    ].filter(Boolean).length;
  }

  get pagedFiltered(): PatientResponse[] {
    const start = this.currentPage() * this.pageSize;
    return this.filtered().slice(start, start + this.pageSize);
  }

  get totalPages(): number {
    return Math.ceil(this.filtered().length / this.pageSize);
  }

  ngOnInit(): void {
    const hospitalId = this.route.snapshot.queryParamMap.get('hospitalId');
    if (this.roleContext.isSuperAdmin() && isHospitalIdShape(hospitalId)) {
      this.roleContext.scopeToHospital(hospitalId);
    }
    // Debounce the search input
    this.searchInput$.pipe(debounceTime(300), takeUntil(this.destroy$)).subscribe(() => {
      this.currentPage.set(0);
      this.lookUpNationalUniqueId();
      this.lookUpNationalHealthCode();
      this.applyFilter();
    });

    // QA D3750: a search typed in the dashboard's header arrives in the navigation state.
    const carried = takePatientSearch();
    if (carried) {
      this.searchTerm = carried;
      this.lookUpNationalUniqueId();
      this.lookUpNationalHealthCode();
    }

    this.loadPatients();
    this.loadHospitals();
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  onSearchChange(value: string): void {
    this.searchTerm = value;
    // Invalidate an outstanding exact-IU response immediately, before the debounce.
    this.iuRequest++;
    this.iuMatchIds.set(new Set<string>());
    this.healthCodeRequest++;
    this.healthCodeMatchIds.set(new Set<string>());
    this.healthCodeSearchFailed.set(false);
    this.searchInput$.next(value);
  }

  /**
   * The rows are filtered here, and carry no national health code: the server says which patients hold
   * exactly the code typed (same roles as the IU search), and they are kept and listed first. A match
   * is a patient to check on the other identity details shown, never a link.
   */
  private lookUpNationalHealthCode(): void {
    const request = ++this.healthCodeRequest;
    this.healthCodeSearchFailed.set(false);
    const code = normalizedNationalHealthCode(this.searchTerm.trim());
    if (this.healthCodeMatchIds().size > 0) this.healthCodeMatchIds.set(new Set<string>());
    if (!code || !this.roleContext.hasAnyActiveRoleExactly([...NATIONAL_IU_SEARCH_ROLES])) return;
    this.patientService
      .searchNationalHealthCode(code)
      .pipe(takeUntil(this.destroy$))
      .subscribe({
        next: (rows) => {
          if (
            request !== this.healthCodeRequest ||
            code !== normalizedNationalHealthCode(this.searchTerm.trim()) ||
            !this.roleContext.hasAnyActiveRoleExactly([...NATIONAL_IU_SEARCH_ROLES])
          )
            return;
          this.healthCodeMatchIds.set(new Set((Array.isArray(rows) ? rows : []).map((r) => r.id)));
          this.applyFilter();
        },
        error: () => {
          // The list keeps answering by name, MRN, phone and date, and says the code was not searched.
          if (request !== this.healthCodeRequest) return;
          this.healthCodeMatchIds.set(new Set<string>());
          this.healthCodeSearchFailed.set(true);
        },
      });
  }

  /** QA D2521: asks the exact IU search when the term is an IU and the role may search by IU. */
  private lookUpNationalUniqueId(): void {
    const request = ++this.iuRequest;
    const iu = normalizedNationalUniqueId(this.searchTerm.trim());
    if (!iu || !this.roleContext.hasAnyActiveRoleExactly([...NATIONAL_IU_SEARCH_ROLES])) {
      if (this.iuMatchIds().size > 0) this.iuMatchIds.set(new Set<string>());
      return;
    }
    this.iuMatchIds.set(new Set<string>());
    this.patientService
      .searchNationalUniqueId(iu)
      .pipe(takeUntil(this.destroy$))
      .subscribe({
        next: (rows) => {
          if (
            request !== this.iuRequest ||
            iu !== normalizedNationalUniqueId(this.searchTerm.trim()) ||
            !this.roleContext.hasAnyActiveRoleExactly([...NATIONAL_IU_SEARCH_ROLES])
          )
            return;
          this.iuMatchIds.set(new Set((rows ?? []).map((r) => r.id)));
          this.applyFilter();
        },
        error: () => {
          if (request !== this.iuRequest) return;
          this.iuMatchIds.set(new Set<string>());
        },
      });
  }

  loadPatients(): void {
    // Opening the page and Refresh also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const request = ++this.listRequest;
    this.listSubscription?.unsubscribe();
    this.loading.set(true);
    this.loadError.set(false);
    // QA R117-P-01: the server answers which patients are registered at the hospital. A patient of several
    // hospitals carries only one of them on their row, so the rows cannot be filtered here.
    const listed = this.hospitalFilter
      ? this.patientService.list(this.hospitalFilter)
      : this.patientService.list();
    this.listSubscription = listed.pipe(takeUntil(this.destroy$)).subscribe({
      next: (data) => {
        if (request !== this.listRequest) return;
        this.patients.set(data ?? []);
        this.applyFilter();
        this.loading.set(false);
      },
      error: () => {
        if (request !== this.listRequest) return;
        this.patients.set([]);
        this.filtered.set([]);
        this.currentPage.set(0);
        this.loadError.set(true);
        this.loading.set(false);
      },
    });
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
    let result = this.patients();

    // QA D1019 / D1020: accents, the full name and every written phone
    // format are folded, like the server's patient search.
    const term = this.searchTerm.trim();
    if (term) {
      // QA D1274: and the birth date, in any format the desk types it.
      // QA D2521: or whose IU is the typed term (found by the exact IU search).
      const byIu = this.exactIdentifierMatchIds();
      result = result.filter((p) => patientMatchesTerm(p, term) || byIu.has(p.id));
    }
    if (this.genderFilter) {
      result = result.filter((p) => (p.gender ?? '').toUpperCase() === this.genderFilter);
    }
    if (this.statusFilter === 'active') result = result.filter((p) => p.active);
    if (this.statusFilter === 'inactive') result = result.filter((p) => !p.active);
    if (this.bloodTypeFilter) {
      // QA D3901: the group shown, the laboratory's when there is one, not the typed one behind it.
      result = result.filter(
        (p) => shownBloodGroup(p.bloodGroup, p.bloodType) === this.bloodTypeFilter,
      );
    }
    if (this.contactFilter)
      result = result.filter((p) => this.hasContact(p) === (this.contactFilter === 'recorded'));

    // Sort
    const field = this.sortField();
    const dir = this.sortDir() === 'asc' ? 1 : -1;
    result = [...result].sort((a, b) => {
      switch (field) {
        case 'name':
          return dir * personName(a).localeCompare(personName(b));
        case 'mrn':
          return dir * (a.mrn ?? '').localeCompare(b.mrn ?? '');
        case 'gender':
          return dir * (a.gender ?? '').localeCompare(b.gender ?? '');
        case 'status':
          return dir * ((a.active ? 1 : 0) - (b.active ? 1 : 0));
        case 'createdAt':
          return dir * (a.createdAt ?? '').localeCompare(b.createdAt ?? '');
        default:
          return 0;
      }
    });
    // QA D1218: the patient whose MRN is exactly what was typed comes first.
    if (term) result = exactIdentifierFirst(result, term, (p) => p.mrn);
    // QA D2521: the patient whose IU was typed comes first of all.
    if (term && this.exactIdentifierMatchIds().size > 0) {
      const byIu = this.exactIdentifierMatchIds();
      result = [...result.filter((p) => byIu.has(p.id)), ...result.filter((p) => !byIu.has(p.id))];
    }

    this.filtered.set(result);
    this.currentPage.set(Math.max(0, Math.min(this.currentPage(), this.totalPages - 1)));
  }

  /** The sortable headers, for the card-mode « Trier par » (the header row is hidden there). */
  readonly sortColumns: readonly (CardSortColumn & { field: SortField })[] = [
    { field: 'name', label: 'PATIENTS.PATIENT_NAME' },
    { field: 'mrn', label: 'PATIENTS.MRN' },
    { field: 'gender', label: 'PATIENTS.GENDER' },
    { field: 'status', label: 'COMMON.STATUS' },
  ];

  sort(field: SortField): void {
    if (this.sortField() === field) {
      this.setSort(field, this.sortDir() === 'asc' ? 'desc' : 'asc');
    } else {
      this.setSort(field, 'asc');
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

  clearFilters(): void {
    const hospitalCleared = !!this.hospitalFilter;
    this.genderFilter = '';
    this.statusFilter = '';
    this.bloodTypeFilter = '';
    this.hospitalFilter = '';
    this.contactFilter = '';
    this.searchTerm = '';
    this.currentPage.set(0);
    if (hospitalCleared) this.loadPatients();
    else this.applyFilter();
  }

  removeFilter(key: 'gender' | 'status' | 'bloodType' | 'hospital' | 'contact'): void {
    if (key === 'gender') this.genderFilter = '';
    if (key === 'status') this.statusFilter = '';
    if (key === 'bloodType') this.bloodTypeFilter = '';
    if (key === 'hospital') this.hospitalFilter = '';
    if (key === 'contact') this.contactFilter = '';
    this.currentPage.set(0);
    if (key === 'hospital') this.loadPatients();
    else this.applyFilter();
  }

  /** The hospital is asked of the server, unlike the other filters (QA R117-P-01). */
  onHospitalChange(): void {
    this.currentPage.set(0);
    this.loadPatients();
  }

  onFilterChange(): void {
    this.currentPage.set(0);
    this.applyFilter();
  }

  goToPage(page: number): void {
    if (page >= 0 && page < this.totalPages) {
      this.currentPage.set(page);
    }
  }

  /**
   * Locale-aware gender label. Same three-tier lookup as the `enumLabel` pipe:
   * the raw enum under `PORTAL.ENUM.GENDER.*` first, then a prettified fallback
   * so an unmapped value never renders as a raw translation key.
   */
  hospitalName(id: string): string {
    return this.hospitals().find((h) => h.id === id)?.name ?? id;
  }
}
