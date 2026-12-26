import { refuseFields } from '../shared/forms/invalid-fields';
import { createBookingRequestId } from '../shared/booking-request-id';
import { hasValue, missingRequiredMessage } from '../shared/required-fields';
import { PersonNamePipe } from '../shared/pipes/person-name.pipe';
import {
  Component,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
  DestroyRef,
  ElementRef,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Subject, of } from 'rxjs';
import { catchError, debounceTime, map, switchMap } from 'rxjs/operators';
import { AppointmentService, AppointmentUpsertRequest } from '../services/appointment.service';
import { SlotInventoryService } from '../services/slot-inventory.service';
import { OVERBOOK_REASON_FIELD, freeSlotTimes, refusesForOverbookReason } from './published-slot';
import { PatientService, PatientResponse } from '../services/patient.service';
import { PatientSearchNoticeComponent } from '../shared/patient-search-notice/patient-search-notice.component';
import { StaffService, isClinicalProvider, StaffResponse } from '../services/staff.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { localDateString } from '../shared/date-utils';
import { PatientSublinePipe } from '../shared/patient-picker/patient-subline';
import { comboboxKey } from '../shared/a11y/combobox-keys';
import { labelledRefusalReason, refusalReason } from '../shared/refusal-reason';

import { rankPeopleByName, textMatches } from '../shared/person-search';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { LocalDayService } from '../shared/local-day.service';
import { TimeFieldDirective } from '../shared/forms/time-field.directive';
/** QA D984: the label each refused field is reported under. */
const APPOINTMENT_FIELD_LABELS: Readonly<Record<string, string>> = {
  appointmentDate: 'APPOINTMENTS.DATE',
  startTime: 'APPOINTMENTS.START_TIME',
  endTime: 'APPOINTMENTS.END_TIME',
  reason: 'APPOINTMENTS.REASON',
  notes: 'APPOINTMENTS.NOTES',
  overbookReason: 'APPOINTMENTS.OVERBOOK_REASON',
};

/** The clinician picker's search field. */
const STAFF_FIELD = 'apptStaffSearch';

interface DeptOption {
  id: string;
  name: string;
}

@Component({
  selector: 'app-appointment-form',
  standalone: true,
  imports: [
    TimeFieldDirective,
    DateFieldDirective,
    PersonNamePipe,
    PatientSublinePipe,
    FormsModule,
    RouterLink,
    TranslateModule,
    EnumLabelPipe,
    PatientSearchNoticeComponent,
  ],
  templateUrl: './appointment-form.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './appointment-form.scss',
})
export class AppointmentFormComponent implements OnInit {
  /** QA R101-14: a newly typed appointment day is today or later (the server refuses a past one). */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return this.clock.today();
  }
  private readonly appointmentService = inject(AppointmentService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly patientService = inject(PatientService);
  private readonly staffService = inject(StaffService);
  private readonly hospitalService = inject(HospitalService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly slots = inject(SlotInventoryService);

  saving = signal(false);

  /** QA D1429: the chosen time is not a published free slot, so the form asks why. */
  offSlot = signal(false);
  private readonly slotCheck$ = new Subject<void>();
  /** QA D1474: why this time cannot be booked at all, told at once, before any reason is asked. */
  timeRefusal = signal<string | null>(null);
  /** QA D1475: the clinician's free published slots of the chosen day. */
  freeSlots = signal<string[]>([]);
  /**
   * QA R115-P3-06: the slot at the chosen time was closed, and why, in the server's words: the desk reads
   * it before it writes an overbooking reason and confirms.
   */
  closedSlotNotice = signal<string | null>(null);
  /**
   * QA R115-P3-06: the time check answered for the choice on screen, so the form can say whether its slot was
   * closed. Until it has (still on its way, or failed) the reason is neither asked nor sent: the server
   * refuses the booking without one, and says why.
   */
  private readonly timeCheckRead = signal(false);
  /** The server asked for the overbooking reason (and said why): the field is open whatever was read. */
  private readonly reasonAskedByServer = signal(false);

  // ── Patient picker ──────────────────────────────────────
  patientQuery = signal('');
  patientSuggestions = signal<PatientResponse[]>([]);
  patientDropdownOpen = signal(false);
  /** QA D947: the suggestion the arrow keys are on (-1: none). */
  patientActive = signal(-1);
  patientSearchLoading = signal(false);
  selectedPatient = signal<PatientResponse | null>(null);
  private readonly patientSearch$ = new Subject<string>();

  // ── Staff picker ────────────────────────────────────────
  staffQuery = signal('');
  staffSuggestions = signal<StaffResponse[]>([]);
  staffDropdownOpen = signal(false);
  /** QA D947: the suggestion the arrow keys are on (-1: none). */
  staffActive = signal(-1);
  staffSearchLoading = signal(false);
  selectedStaff = signal<StaffResponse | null>(null);
  private readonly staffSearch$ = new Subject<string>();
  private allStaff: StaffResponse[] = [];
  private staffLoaded = false;

  // ── Hospital + Department dropdowns ─────────────────────
  hospitals = signal<HospitalResponse[]>([]);
  get isReceptionist(): boolean {
    return this.roleContext.isReceptionist();
  }
  get lockedHospital(): HospitalResponse | null {
    const id = this.lockedHospitalId;
    if (!id) return null;
    return this.hospitals().find((h) => h.id === id) ?? null;
  }
  get hospitalOptions(): HospitalResponse[] {
    if (this.isReceptionist) {
      return this.lockedHospital ? [this.lockedHospital] : [];
    }
    return this.hospitals();
  }
  departments = signal<DeptOption[]>([]);
  selectedHospitalId = signal('');

  /** Non-null when the logged-in user is scoped to a specific hospital */
  get lockedHospitalId(): string | null {
    const permitted = this.roleContext.permittedHospitalIds;
    if (permitted.length === 1) return permitted[0];
    // QA r118 (Y-1): staff holding a role at several hospitals act at the one they chose
    // (the shell's hospital choice): the booking is for that hospital. A dropdown here moved
    // the whole session to another hospital behind the person's back. Only a super-admin,
    // who belongs to no hospital, picks one in the form.
    if (!this.roleContext.isSuperAdmin()) return this.roleContext.activeHospitalId;
    return null;
  }

  get lockedHospitalName(): string {
    const id = this.lockedHospitalId;
    if (!id) return '';
    return this.hospitals().find((h) => h.id === id)?.name ?? id;
  }

  form: AppointmentUpsertRequest = {
    appointmentDate: '',
    startTime: '',
    reason: '',
    notes: '',
  };

  ngOnInit(): void {
    const lockedId = this.lockedHospitalId;

    if (lockedId) {
      // Scoped user (all non-admin staff, single-hospital admins):
      // locked to one hospital — never show a dropdown.
      this.hospitalService.getMyHospitalAsResponse().subscribe((h) => {
        this.hospitals.set([h]);
        this.selectedHospitalId.set(lockedId);
        this.form.hospitalId = lockedId;
        // Ensure the interceptor sends the correct X-Hospital-Id for this user.
        this.roleContext.activeHospitalId = lockedId;
        this.loadDepartmentsFor(lockedId);
      });

      // Load staff for the locked hospital once.
      // Bookable providers only (QA D56/D122): never an admin, a receptionist
      // or an account whose only role here is ROLE_PATIENT.
      this.staffService.list(lockedId).subscribe((list) => {
        this.allStaff = list.filter(isClinicalProvider);
        this.staffLoaded = true;
        this.setDeptsFromStaff(lockedId);
        this.applyPendingStaff();
      });
    } else {
      // Multi-hospital admin: load all hospitals for the dropdown.
      this.hospitalService.list().subscribe((h) => {
        this.hospitals.set(h);
      });
    }

    this.initPatientSearch();
    this.initStaffSearch();
    this.initSlotCheck();
    this.applyPrefill();
    this.checkSlot();
  }

  /**
   * QA D810: the prenatal calendar's "Book" action opens this form with the
   * patient, the recommended day, a suggested time and an antenatal reason
   * filled in. Each value is only a suggestion the user can change; a
   * malformed one is ignored, and a day in the past is not offered.
   */
  private applyPrefill(): void {
    const params = this.route.snapshot.queryParamMap;
    const date = params.get('date');
    if (date && /^\d{4}-\d{2}-\d{2}$/.test(date) && date >= localDateString()) {
      this.form.appointmentDate = date;
    }
    const time = params.get('time');
    if (time && /^\d{2}:\d{2}$/.test(time)) {
      this.form.startTime = time;
      // QA D1060: the visit's length is the clinician's slot length, set by
      // the server on every booking path; the calendar's suggested duration
      // (QA D1055) is no longer sent as an end time.
    }
    // QA D1055: the provider (and so the department) the calendar was planned with.
    const staffId = params.get('staffId');
    if (staffId && /^[0-9a-f-]{36}$/i.test(staffId)) {
      this.pendingStaffId = staffId;
      this.applyPendingStaff();
    }
    const reason = params.get('reason');
    if (reason) {
      this.form.reason = reason.trim().slice(0, 255);
    }
    // QA D985: booked from the recall list, the booking schedules that recall.
    const recallId = params.get('recallId');
    if (recallId && /^[0-9a-f-]{36}$/i.test(recallId)) {
      this.form.recallId = recallId;
    }
    const patientId = params.get('patientId');
    if (patientId && /^[0-9a-f-]{36}$/i.test(patientId)) {
      this.patientService.getById(patientId).subscribe({
        next: (patient) => this.selectPatient(patient),
        error: () => undefined,
      });
    }
  }

  private initSlotCheck(): void {
    this.slotCheck$
      .pipe(
        debounceTime(220),
        switchMap(() => freeSlotTimes(this.slots, this.form.staffId, this.form.appointmentDate)),
      )
      .subscribe((free) => {
        this.freeSlots.set(free ?? []);
        // Review of #1759: the server already asked the reason for this choice; a list read before that no longer
        // decides whether its field is shown.
        if (this.reasonAskedByServer()) return;
        const time = this.form.startTime?.slice(0, 5);
        // A failed read asks for nothing: the server decides, and its refusal opens the field.
        this.offSlot.set(!!free && !!time && !free.includes(time));
      });
    // QA D1474: on its own stream, so a slow answer never holds the slots back.
    this.slotCheck$
      .pipe(
        debounceTime(220),
        switchMap(() => {
          // Review of #1735: an answer counts only for the clinician, day and time it was asked about.
          const asked = this.slotKey();
          return this.readTimeCheck().pipe(map((check) => ({ asked, check })));
        }),
      )
      .subscribe(({ asked, check }) => {
        if (asked !== this.slotKey()) return;
        this.closedSlotNotice.set(check.closedSlotNotice);
        this.timeCheckRead.set(!check.failed);
        // Review of #1735: a choice already sent is the server's to refuse (on the field); a check still on its
        // way for it does not add a second warning.
        if (asked !== this.submittedKey) this.timeRefusal.set(check.refusal);
      });
  }

  /** QA D1474: a time that cannot be booked at all asks for no overbook reason. */
  needsOverbookReason(): boolean {
    if (!this.offSlot() || this.timeRefusal()) return false;
    // QA R115-P3-06: never asked up front while the form has not read whether the slot was closed.
    return this.timeCheckRead() || this.reasonAskedByServer();
  }

  /** The clinician, the date or the time changed: is it still a published free slot? */
  checkSlot(): void {
    // Review of #1735: a refusal is of the time it was given for; a new choice is not held to it while it is checked.
    this.timeRefusal.set(null);
    this.closedSlotNotice.set(null);
    this.timeCheckRead.set(false);
    this.reasonAskedByServer.set(false);
    // Review of #1752: a reason was written for the choice it was asked about; a new clinician, day or time
    // starts without one, so it never overbooks a slot whose closure was not shown.
    this.form.overbookReason = '';
    this.submittedKey = null;
    this.slotCheck$.next();
  }

  /** A refused time being asked about again on submit (review of #1735). */
  private recheckingTime = false;

  /** The clinician, day and time last sent to the server; their pending check is no longer applied. */
  private submittedKey: string | null = null;

  private slotKey(): string {
    const { staffId, appointmentDate, startTime } = this.form;
    return `${staffId ?? ''}|${appointmentDate ?? ''}|${startTime?.slice(0, 5) ?? ''}`;
  }

  /**
   * QA R115-P3-06: the refusal, the closed-slot notice, and whether the server answered at all. Only the
   * desk's warning: the server still decides at the booking, so a failed read says nothing.
   */
  private readTimeCheck() {
    const unread = { refusal: null as string | null, closedSlotNotice: null as string | null };
    const { staffId, appointmentDate, startTime } = this.form;
    if (!staffId || !appointmentDate || !startTime) return of({ ...unread, failed: false });
    return this.appointmentService.bookingTimeCheck(staffId, appointmentDate, startTime).pipe(
      map((answer) => ({
        refusal: answer?.refusal ?? null,
        closedSlotNotice: answer?.closedSlotNotice ?? null,
        failed: false,
      })),
      catchError(() => of({ ...unread, failed: true })),
    );
  }

  /** QA D1475: a free slot picked from the list is the time. */
  pickFreeSlot(time: string): void {
    this.form.startTime = time;
    this.checkSlot();
  }

  // ── Patient search ──────────────────────────────────────
  private initPatientSearch(): void {
    this.patientSearch$
      .pipe(
        debounceTime(220),
        switchMap((q) => {
          this.patientSearchLoading.set(true);
          return this.patientService.list(this.patientSearchHospitalId(), q || undefined);
        }),
      )
      .subscribe({
        next: (list) => {
          // QA D1239: ranked by how the name answers the query, then cut.
          this.patientSuggestions.set(rankPeopleByName(list, this.patientQuery()).slice(0, 8));
          // QA D947: a new list has no active option; Tab must not pick whoever
          // now sits where the old highlight was (review round 11).
          this.patientActive.set(-1);
          this.patientDropdownOpen.set(list.length > 0);
          this.patientSearchLoading.set(false);
        },
        error: () => this.patientSearchLoading.set(false),
      });
  }

  onPatientQueryChange(q: string): void {
    this.patientQuery.set(q);
    if (q.length >= 1) this.patientSearch$.next(q);
    else {
      this.patientSuggestions.set([]);
      // QA D947: a new list has no active option; Tab must not pick whoever
      // now sits where the old highlight was (review round 11).
      this.patientActive.set(-1);
      this.patientDropdownOpen.set(false);
    }
  }

  /** QA D947: ArrowDown/ArrowUp/Enter/Tab/Escape on the patient picker. */
  onPatientKeydown(event: KeyboardEvent): void {
    const options = this.patientDropdownOpen() ? this.patientSuggestions() : [];
    const step = comboboxKey(event, options.length, this.patientActive());
    if (step.pick) {
      this.selectPatient(options[step.active]);
    } else if (step.close) {
      this.patientDropdownOpen.set(false);
    }
    this.patientActive.set(step.close ? -1 : step.active);
  }

  /** QA D947: the same keyboard on the staff picker. */
  onStaffKeydown(event: KeyboardEvent): void {
    const options = this.staffDropdownOpen() ? this.staffSuggestions() : [];
    const step = comboboxKey(event, options.length, this.staffActive());
    if (step.pick) {
      this.selectStaff(options[step.active]);
    } else if (step.close) {
      this.staffDropdownOpen.set(false);
    }
    this.staffActive.set(step.close ? -1 : step.active);
  }

  selectPatient(p: PatientResponse): void {
    // QA D985 (review round 14): picking another patient drops the recall the
    // form was opened for, as clearing the patient does; it was theirs.
    if (this.form.patientId && this.form.patientId !== p.id) {
      delete this.form.recallId;
    }
    this.selectedPatient.set(p);
    this.form.patientId = p.id;
    delete this.form.patientEmail;
    this.patientDropdownOpen.set(false);
    this.patientQuery.set('');
  }

  clearPatient(): void {
    this.selectedPatient.set(null);
    delete this.form.patientId;
    // The recall belonged to the patient just cleared (QA D985).
    delete this.form.recallId;
    this.patientQuery.set('');
  }

  /**
   * QA D912 (#967 review): the hospital whose patients, and whose MRN, the
   * typeahead offers: the form's hospital, else the request scope, which for
   * a super-admin is the hospital the scope chip picked, not their home one.
   */
  private patientSearchHospitalId(): string | undefined {
    return this.form.hospitalId || this.roleContext.effectiveHospitalIdForRequest() || undefined;
  }

  patientInitials(p: PatientResponse): string {
    return ((p.firstName?.[0] ?? '') + (p.lastName?.[0] ?? '')).toUpperCase() || '?';
  }

  // ── Staff search ────────────────────────────────────────
  private initStaffSearch(): void {
    this.staffSearch$
      .pipe(
        debounceTime(220),
        switchMap((_q) => {
          this.staffSearchLoading.set(true);
          if (!this.staffLoaded) {
            // Single-hospital users: ngOnInit exclusively owns the staff API call.
            // Never fire a second concurrent request from the search path.
            if (this.lockedHospitalId) {
              return of(this.allStaff);
            }
            // Unrestricted / multi-hospital user only — safe to fetch staff here.
            return this.staffService
              .assignable()
              .pipe(map((list) => list.filter(isClinicalProvider)));
          }
          return of(this.allStaff);
        }),
      )
      .subscribe({
        next: (list) => {
          if (!this.staffLoaded) {
            this.allStaff = list;
            this.staffLoaded = true;
          }
          const q = this.staffQuery().trim();
          const filtered = q
            ? this.allStaff.filter(
                (s) =>
                  textMatches(s.name, q) ||
                  textMatches(s.jobTitle, q) ||
                  textMatches(s.email, q) ||
                  textMatches(s.hospitalName, q),
              )
            : this.allStaff;
          this.staffSuggestions.set(filtered.slice(0, 8));
          // QA D947: a new list has no active option; Tab must not pick whoever
          // now sits where the old highlight was (review round 11).
          this.staffActive.set(-1);
          this.staffDropdownOpen.set(filtered.length > 0);
          this.staffSearchLoading.set(false);
        },
        error: () => this.staffSearchLoading.set(false),
      });
  }

  onStaffQueryChange(q: string): void {
    this.staffQuery.set(q);
    if (q.length >= 1) this.staffSearch$.next(q);
    else {
      this.staffSuggestions.set([]);
      // QA D947: a new list has no active option; Tab must not pick whoever
      // now sits where the old highlight was (review round 11).
      this.staffActive.set(-1);
      this.staffDropdownOpen.set(false);
    }
  }

  /** QA D1055: a provider asked for by the link, applied once the staff list is in. */
  private pendingStaffId: string | null = null;

  private applyPendingStaff(): void {
    if (!this.pendingStaffId || !this.staffLoaded) return;
    const staff = this.allStaff.find((s) => s.id === this.pendingStaffId);
    this.pendingStaffId = null;
    if (!staff) return;
    this.selectStaff(staff);
    if (staff.departmentId && !this.form.departmentId) {
      this.form.departmentId = staff.departmentId;
    }
  }

  selectStaff(s: StaffResponse): void {
    // Boundary guard: reject staff not belonging to the currently selected hospital.
    // For single-hospital users, lockedHospitalId is non-null.
    // For multi-hospital users, check against the form's selected hospital.
    const activeHospital = this.form.hospitalId ?? this.lockedHospitalId;
    if (activeHospital && s.hospitalId && s.hospitalId !== activeHospital) {
      // QA D1306 (round 28): the clinician field is marked, not only a toast.
      const message = this.translate.instant('APPOINTMENTS.TOAST.STAFF_OTHER_HOSPITAL');
      refuseFields(this.host.nativeElement, [STAFF_FIELD], [STAFF_FIELD], message);
      this.toast.error(message);
      return;
    }

    this.selectedStaff.set(s);
    this.form.staffId = s.id;
    delete this.form.staffEmail;
    this.staffDropdownOpen.set(false);
    this.staffQuery.set('');
    this.checkSlot();
    // Auto-fill hospital when staff is selected (unrestricted users only —
    // locked users already have selectedHospitalId set from ngOnInit)
    if (s.hospitalId && !this.selectedHospitalId()) {
      this.selectedHospitalId.set(s.hospitalId);
      this.form.hospitalId = s.hospitalId;
      this.loadDepartmentsFor(s.hospitalId);
    }
  }

  clearStaff(): void {
    this.selectedStaff.set(null);
    delete this.form.staffId;
    this.staffQuery.set('');
    this.checkSlot();
  }

  staffInitials(s: StaffResponse): string {
    const parts = (s.name || '').trim().split(' ');
    return ((parts[0]?.[0] ?? '') + (parts[1]?.[0] ?? '')).toUpperCase() || '?';
  }

  // ── Hospital + Department ───────────────────────────────
  onHospitalChange(hospitalId: string): void {
    this.selectedHospitalId.set(hospitalId);
    this.form.hospitalId = hospitalId || undefined;
    this.form.departmentId = undefined;
    this.departments.set([]);
    // Update active hospital so the auth interceptor sends the correct
    // X-Hospital-Id header on subsequent API calls (POST /api/appointments, etc.)
    this.roleContext.activeHospitalId = hospitalId || null;
    if (hospitalId) this.loadDepartmentsFor(hospitalId);
  }

  private loadDepartmentsFor(hospitalId: string): void {
    // FIX 3 — boundary guard: a locked user can never load departments for a
    // foreign hospital regardless of which code path calls this method.
    const locked = this.lockedHospitalId;
    if (locked && hospitalId !== locked) {
      return;
    }

    // Departments come from staff already loaded — derive unique dept list
    if (this.staffLoaded) {
      this.setDeptsFromStaff(hospitalId);
    } else if (this.lockedHospitalId) {
      // Staff for the single locked hospital is being loaded in ngOnInit — wait for it
      // (setDeptsFromStaff will be called once staffLoaded is set)
    } else {
      // Unrestricted / multi-hospital user selected a hospital: fetch staff for it
      this.staffService.list(hospitalId).subscribe((list) => {
        if (!this.staffLoaded) {
          this.allStaff = [...this.allStaff, ...list.filter(isClinicalProvider)];
        }
        this.setDeptsFromStaff(hospitalId);
      });
    }
  }

  private setDeptsFromStaff(hospitalId: string): void {
    const seen = new Map<string, string>();
    this.allStaff
      .filter((s) => s.hospitalId === hospitalId && s.departmentId)
      .forEach((s) => {
        if (s.departmentId && !seen.has(s.departmentId)) {
          seen.set(s.departmentId, s.departmentName || s.departmentId);
        }
      });
    this.departments.set(Array.from(seen.entries()).map(([id, name]) => ({ id, name })));
  }

  hospitalNameById(id: string): string {
    return this.hospitals().find((h) => h.id === id)?.name ?? id;
  }

  // ── Submit ───────────────────────────────────────────────
  private readonly bookingRequestId = createBookingRequestId();

  /** The form of a booking sent whose answer never came (review of #1735, Rex); null once one is answered. */
  private unansweredBooking: string | null = null;

  submit(): void {
    if (this.saving()) return;
    // QA D1072: every missing field is marked and the first one focused.
    // QA D1256 class (round 27): the toast names every gap at once; it named
    // only the first (date, then patient, then clinician, one per press).
    const required = [
      { id: 'date', labelKey: 'APPOINTMENTS.APPOINTMENT_DATE', value: this.form.appointmentDate },
      { id: 'start', labelKey: 'APPOINTMENTS.START_TIME', value: this.form.startTime },
      { id: 'apptPatientSearch', labelKey: 'PATIENTS.PATIENT', value: this.form.patientId },
      { id: STAFF_FIELD, labelKey: 'APPOINTMENTS.DOCTOR_STAFF', value: this.form.staffId },
      ...(this.needsOverbookReason()
        ? [
            {
              id: OVERBOOK_REASON_FIELD,
              labelKey: 'APPOINTMENTS.OVERBOOK_REASON',
              value: this.form.overbookReason?.trim(),
            },
          ]
        : []),
    ];
    const allIds = required.map((f) => f.id);
    const missing = missingRequiredMessage(this.translate, required);
    if (missing) {
      refuseFields(
        this.host.nativeElement,
        required.filter((f) => !hasValue(f.value)).map((f) => f.id),
        allIds,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(missing);
      return;
    }
    refuseFields(this.host.nativeElement, [], allIds, '');
    // QA r111 P3-12: the time is already refused right under it; a booking would only repeat that in two toasts.
    // Review of #1735 (Rex): a booking sent whose answer never came may well exist: the slot check then sees that
    // very visit as the one taking the time. The same form is sent again as it was, with its booking request id,
    // which the server answers with the visit it already made, instead of being held back by its own booking.
    const unchangedRetry = this.unansweredBooking === JSON.stringify(this.form);
    if (this.timeRefusal() && !unchangedRetry) {
      // Review of #1735: the refusal may be stale (the other visit was cancelled since): ask once more, and
      // book if the time is free now; otherwise keep it said under the field, once.
      if (this.recheckingTime) return;
      this.recheckingTime = true;
      // Review of #1735 (Rex): the whole booking is held, not only the slot: a patient, reason or note changed
      // while the time was asked about is not booked without a new press; a left form books nothing.
      const asked = JSON.stringify(this.form);
      this.readTimeCheck()
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((check) => {
          this.recheckingTime = false;
          if (asked !== JSON.stringify(this.form)) return;
          const refusal = check.refusal;
          this.timeRefusal.set(refusal);
          // Review of #1752: the whole answer is kept. A time no longer taken may still be a slot closed by
          // hand: the notice is on screen, with the reason field, before the booking is tried again.
          this.closedSlotNotice.set(check.closedSlotNotice);
          this.timeCheckRead.set(!check.failed);
          if (refusal) {
            (this.host.nativeElement as HTMLElement).querySelector<HTMLElement>('#start')?.focus();
          } else {
            this.submit();
          }
        });
      return;
    }

    const sentKey = this.slotKey();
    const sentForm = JSON.stringify(this.form);
    this.submittedKey = sentKey;
    this.saving.set(true);

    const payload: AppointmentUpsertRequest = {
      ...this.form,
      // Review of #1752: the reason goes out only while its field is on screen; one left behind a hidden field
      // (the time check still on its way, or failed) is not sent, and the server asks for it, saying why.
      overbookReason: this.needsOverbookReason() ? this.form.overbookReason : undefined,
      bookingRequestId: this.bookingRequestId,
    };
    for (const key of Object.keys(payload) as (keyof AppointmentUpsertRequest)[]) {
      if (payload[key] === '' || payload[key] === undefined) {
        delete payload[key];
      }
    }

    this.appointmentService.create(payload).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('APPOINTMENTS.TOAST.CREATED'));
        this.router.navigate(['/appointments']);
      },
      error: (err) => {
        // Review of #1735 (Rex): no answer (offline, timeout, a server failure): the visit may have been made.
        const status = (err as { status?: number } | null)?.status;
        this.unansweredBooking = !status || status >= 500 ? sentForm : null;
        // QA D985: a recall the booking cannot answer (closed meanwhile, another
        // patient's) rolls the booking back; drop it so the next submit books
        // the visit without it, as the refusal says.
        if ((err as { error?: { field?: unknown } } | null)?.error?.field === 'recallId') {
          delete this.form.recallId;
        }
        // QA D1429: the slot changed since the form looked: the field opens, on the refusal.
        // Review of #1752: only for the clinician, day and time that were sent; a refusal that comes back after
        // the choice changed is said (the toast below) and opens nothing for the new one.
        if (refusesForOverbookReason(err) && this.slotKey() === sentKey) {
          // Follow-up to #1752: only the reason is missing now; a refusal read earlier no longer hides its field.
          this.timeRefusal.set(null);
          this.offSlot.set(true);
          this.reasonAskedByServer.set(true);
          // QA R115-P3-06: the server's own words under the field: a slot closed by hand is said so, with why.
          const message =
            refusalReason(err) ?? this.translate.instant('APPOINTMENTS.OVERBOOK_HINT');
          setTimeout(() =>
            refuseFields(
              this.host.nativeElement,
              [OVERBOOK_REASON_FIELD],
              [OVERBOOK_REASON_FIELD],
              message,
            ),
          );
        }
        // QA r111 P3-12: a refused time is said once, on the time field the server names (marked by the
        // field-errors interceptor), not again in the warning above it and in a toast.
        if ((err as { error?: { field?: unknown } } | null)?.error?.field === 'startTime') {
          // Review of #1735: only the warning of the time sent; one chosen and refused since stays.
          if (this.slotKey() === sentKey) this.timeRefusal.set(null);
          this.saving.set(false);
          return;
        }
        // QA D984: a validation refusal names the field and its reason
        // ("Date : must be today or later"), not the generic text.
        this.toast.error(
          labelledRefusalReason(err, this.translate, APPOINTMENT_FIELD_LABELS) ??
            this.translate.instant('APPOINTMENTS.TOAST.CREATE_FAILED'),
        );
        this.saving.set(false);
      },
    });
  }
}
