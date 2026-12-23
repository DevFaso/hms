import { refusalReason } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { PersonNamePipe, personName } from '../../shared/pipes/person-name.pipe';
import { DialogFocusDirective } from '../../shared/a11y/dialog-focus.directive';
import {
  Component,
  Output,
  EventEmitter,
  inject,
  signal,
  OnInit,
  computed,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { HttpClient } from '@angular/common/http';
import { debounceTime, Subject, switchMap, catchError, of } from 'rxjs';
import { PatientService, PatientResponse } from '../../services/patient.service';
import { PatientSearchNoticeComponent } from '../../shared/patient-search-notice/patient-search-notice.component';
import { StaffService, StaffResponse, isClinicalProvider } from '../../services/staff.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { PatientSublinePipe } from '../../shared/patient-picker/patient-subline';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { serverInstant } from '../../shared/date-utils';
import { rankPeopleByName, textMatches } from '../../shared/person-search';
import { ListEscapeDirective } from '../../shared/a11y/list-escape.directive';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { LocalDayService, utcDateString } from '../../shared/local-day.service';
/** The patient's latest open visit, as the desk's check returns it. */
interface OpenVisit {
  encounterDate: string;
  departmentName: string | null;
  departmentId?: string | null;
  encounterType?: string | null;
  status?: string | null;
}

/** The statuses in which the server refuses a second walk-in of the same type, department and day (D4115). */
const QUEUED_VISIT_STATUSES = ['ARRIVED', 'TRIAGE', 'WAITING_FOR_PHYSICIAN'];

type EncounterType = 'CONSULTATION' | 'FOLLOW_UP' | 'EMERGENCY' | 'OUTPATIENT' | 'INPATIENT';

@Component({
  selector: 'app-walkin-dialog',
  standalone: true,
  imports: [
    ListEscapeDirective,
    SubmitGuardDirective,
    PersonNamePipe,
    DialogFocusDirective,
    PatientSublinePipe,
    FormsModule,
    TranslateModule,
    PatientSearchNoticeComponent,
    DateTimePipe,
    ServerTimePipe,
  ],
  templateUrl: './walkin-dialog.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './walkin-dialog.component.scss',
})
export class WalkInDialogComponent implements OnInit {
  @Output() dismissed = new EventEmitter<void>();
  @Output() created = new EventEmitter<void>();

  private readonly http = inject(HttpClient);
  private readonly patientService = inject(PatientService);
  private readonly staffService = inject(StaffService);
  private readonly roleCtx = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly dateTime = new DateTimePipe();
  private readonly serverTime = new ServerTimePipe();
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /* ── Patient search ─────────────────────── */
  patientQuery = signal('');
  patientResults = signal<PatientResponse[]>([]);
  selectedPatient = signal<PatientResponse | null>(null);
  readonly openVisit = signal<OpenVisit | null>(null);
  readonly openVisitCheckFailed = signal(false);
  readonly loadingOpenVisit = signal(false);
  private openVisitRequest = 0;
  searchingPatients = signal(false);
  private patientSearch$ = new Subject<string>();

  /* ── Staff list ─────────────────────────── */
  allStaff = signal<StaffResponse[]>([]);
  staffQuery = signal('');
  filteredStaff = computed(() => {
    const q = this.staffQuery();
    return q ? this.allStaff().filter((s) => textMatches(s.name, q)) : this.allStaff();
  });
  selectedStaff = signal<StaffResponse | null>(null);
  /**
   * QA D1259: Escape closed the provider list (typing opens it again). QA R117: it is closed until the provider
   * field is entered, and again when the patient is searched: it opened by itself over the patient's results.
   */
  readonly staffListDismissed = signal(true);
  readonly staffListShown = computed(
    () => this.filteredStaff().length > 0 && !this.selectedStaff() && !this.staffListDismissed(),
  );

  /**
   * QA R103-02: what the open-visit notice says. The server refuses a walk-in of the same type, in the
   * same department, on the same day as a visit still in the queue (never an EMERGENCY one); anything else may
   * continue. An open inpatient visit is worded as an admission, not a consultation. Only the patient's latest open
   * visit is known here, so a refusal on an older one still comes back from the server.
   */
  private readonly clock = inject(LocalDayService);

  readonly openVisitMessageKey = computed(() => {
    const visit = this.openVisit();
    if (!visit) return null;
    // The server reads the submitted ISO timestamp as UTC and compares calendar days (EncounterServiceImpl,
    // assertNoOpenSameDayVisit), and stores the visit's date as UTC: compare the UTC day on both sides.
    // Follow-up to #1674 (day change): reading the shared UTC day makes it a dependency, so a dialog
    // left open across 00:00 UTC re-judges the warning; the clock itself is read now, so a visit
    // loaded in the minute before that signal moves is judged against the right day too.
    this.clock.utcToday();
    const visitDay = visit.encounterDate ? serverInstant(visit.encounterDate) : null;
    const sameDay = !!visitDay && utcDateString(visitDay) === utcDateString();
    const refused =
      sameDay &&
      this.encounterType() !== 'EMERGENCY' &&
      visit.encounterType === this.encounterType() &&
      !!visit.departmentId &&
      visit.departmentId === this.departmentId() &&
      QUEUED_VISIT_STATUSES.includes(visit.status ?? '');
    if (refused) return 'RECEPTION.OPEN_VISIT_DUPLICATE_WARNING';
    return visit.encounterType === 'INPATIENT'
      ? 'RECEPTION.OPEN_VISIT_ADMISSION_WARNING'
      : 'RECEPTION.OPEN_VISIT_WARNING';
  });

  onStaffQueryChange(value: string): void {
    this.staffQuery.set(value);
    this.selectedStaff.set(null);
    this.staffListDismissed.set(false);
  }

  /* ── Department ─────────────────────────
     Required by the backend (EncounterRequestDTO.departmentId is @NotNull)
     and never collected here, so walk-in registration returned 400 every
     time. Pre-filled from the chosen provider, but EDITABLE: an emergency
     walk-in seen by a midwife belongs in the emergency queue, not in
     maternity, and this field is what decides which queue they land in. */
  private readonly allDepartments = signal<{ id: string; name: string }[]>([]);
  readonly showAllDepartments = signal(false);
  /** Match appointment scheduling where provider information is available. */
  readonly clinicalDepartmentIds = computed(() => {
    const hospitalId = this.roleCtx.effectiveHospitalIdForRequest();
    return new Set(
      this.allStaff()
        .filter((staff) => !hospitalId || staff.hospitalId === hospitalId)
        .map((staff) => staff.departmentId)
        .filter(Boolean),
    );
  });
  readonly departments = computed(() => {
    const ids = this.clinicalDepartmentIds();
    const selectedId = this.departmentId();
    const all = this.allDepartments();
    const visible =
      !ids.size || this.showAllDepartments()
        ? [...all]
        : all.filter((department) => ids.has(department.id) || department.id === selectedId);
    if (selectedId && !visible.some((department) => department.id === selectedId)) {
      visible.push({
        id: selectedId,
        name:
          this.selectedStaff()?.departmentId === selectedId
            ? this.selectedStaff()?.departmentName ||
              this.translate.instant('RECEPTION.WALKIN_SELECTED_SERVICE')
            : this.translate.instant('RECEPTION.WALKIN_SELECTED_SERVICE'),
      });
    }
    return visible;
  });
  readonly departmentsFallback = computed(
    () => !this.clinicalDepartmentIds().size && this.allDepartments().length > 0,
  );
  readonly selectedOutsideClinical = computed(() => {
    const ids = this.clinicalDepartmentIds();
    return ids.size > 0 && !!this.departmentId() && !ids.has(this.departmentId());
  });
  readonly canShowAllDepartments = computed(
    () =>
      this.clinicalDepartmentIds().size > 0 &&
      !this.showAllDepartments() &&
      this.allDepartments().some(
        (department) => !this.departments().some((visible) => visible.id === department.id),
      ),
  );
  departmentId = signal('');

  /* ── Form ───────────────────────────────── */
  encounterType = signal<EncounterType>('OUTPATIENT');
  notes = signal('');
  saving = signal(false);

  readonly encounterTypes: EncounterType[] = [
    'OUTPATIENT',
    'CONSULTATION',
    'FOLLOW_UP',
    'EMERGENCY',
    'INPATIENT',
  ];

  ngOnInit(): void {
    // QA D912 (#967 review): the request scope, so a super-admin scoped to
    // another hospital searches its patients (and MRNs), not their home one.
    const hospitalId = this.roleCtx.effectiveHospitalIdForRequest() ?? undefined;
    this.staffService.list(hospitalId).subscribe({
      next: (list) => this.allStaff.set((list ?? []).filter(isClinicalProvider)),
      error: () => this.allStaff.set([]),
    });

    // GET /departments admits RECEPTIONIST (verified against the controller).
    this.http.get<{ id: string; name: string }[]>('/departments').subscribe({
      next: (list) => this.allDepartments.set(list ?? []),
      error: () => this.allDepartments.set([]),
    });

    this.patientSearch$
      .pipe(
        debounceTime(300),
        switchMap((q) => {
          if (!q || q.length < 2) return of([]);
          this.searchingPatients.set(true);
          return this.patientService.list(hospitalId, q).pipe(catchError(() => of([])));
        }),
      )
      .subscribe((results) => {
        this.patientResults.set(
          rankPeopleByName(results as PatientResponse[], this.patientQuery()),
        );
        this.searchingPatients.set(false);
      });
  }

  onPatientQueryChange(value: string): void {
    this.patientQuery.set(value);
    this.staffListDismissed.set(true);
    this.openVisitRequest++;
    this.loadingOpenVisit.set(false);
    this.selectedPatient.set(null);
    this.patientSearch$.next(value);
  }

  selectPatient(p: PatientResponse): void {
    this.selectedPatient.set(p);
    this.patientQuery.set(personName(p));
    this.patientResults.set([]);
    this.openVisit.set(null);
    this.openVisitCheckFailed.set(false);
    this.loadingOpenVisit.set(true);
    const request = ++this.openVisitRequest;
    const hospitalId = this.roleCtx.effectiveHospitalIdForRequest();
    this.http.get<OpenVisit | null>(`/reception/patients/${p.id}/open-visit`).subscribe({
      next: (visit) => {
        if (
          this.openVisitRequest === request &&
          this.selectedPatient()?.id === p.id &&
          this.roleCtx.effectiveHospitalIdForRequest() === hospitalId
        ) {
          this.openVisit.set(visit);
          this.loadingOpenVisit.set(false);
        }
      },
      error: () => {
        if (
          this.openVisitRequest === request &&
          this.selectedPatient()?.id === p.id &&
          this.roleCtx.effectiveHospitalIdForRequest() === hospitalId
        ) {
          this.openVisitCheckFailed.set(true);
          this.loadingOpenVisit.set(false);
        }
      },
    });
  }

  selectStaff(s: StaffResponse): void {
    this.selectedStaff.set(s);
    this.staffQuery.set(s.name);
    // Pre-fill only while the receptionist has not chosen for themselves —
    // picking a provider afterwards must not silently reroute the patient.
    if (!this.departmentId() && s.departmentId) {
      this.departmentId.set(s.departmentId);
    }
  }

  submit(): void {
    if (this.loadingOpenVisit()) return;
    const patient = this.selectedPatient();
    const staff = this.selectedStaff();
    // The walk-in is registered where its patient was searched.
    const hospitalId = this.roleCtx.effectiveHospitalIdForRequest();

    if (!patient || !staff || !hospitalId || !this.departmentId()) {
      // QA D1072: the missing field is marked and focused.
      refuseFields(
        this.host.nativeElement,
        [
          !patient ? 'patientSearch' : null,
          !staff ? 'staffSearch' : null,
          !this.departmentId() ? 'walkinDept' : null,
        ].filter((id): id is string => id !== null),
        ['patientSearch', 'staffSearch', 'walkinDept'],
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(this.translate.instant('RECEPTION.WALKIN_VALIDATION_ERROR'));
      return;
    }

    this.saving.set(true);
    const body = {
      patientId: patient.id,
      staffId: staff.id,
      hospitalId,
      departmentId: this.departmentId(),
      encounterType: this.encounterType(),
      encounterDate: new Date().toISOString(),
      // QA D944: the "Motif principal" is the visit's chief complaint: the
      // queue shows it and triage starts from it. It used to travel as notes.
      chiefComplaint: this.notes().trim() || undefined,
      status: 'ARRIVED',
    };

    this.http
      .post<{ existingOpenVisit?: { encounterDate: string; departmentName: string | null } }>(
        '/encounters',
        body,
      )
      .subscribe({
        next: (response) => {
          const prior = response?.existingOpenVisit;
          if (prior && !this.openVisit()) {
            this.toast.warning(
              `${this.translate.instant('RECEPTION.OPEN_VISIT_WARNING')} ${this.dateTime.transform(this.serverTime.transform(prior.encounterDate), 'date')} · ${prior.departmentName || this.translate.instant('RECEPTION.OPEN_VISIT_UNKNOWN_DEPARTMENT')}`,
            );
          }
          this.saving.set(false);
          this.created.emit();
        },
        error: (err) => {
          this.saving.set(false);
          const msg = refusalReason(err) ?? this.translate.instant('RECEPTION.WALKIN_FAILED');
          this.toast.error(msg);
        },
      });
  }
}
