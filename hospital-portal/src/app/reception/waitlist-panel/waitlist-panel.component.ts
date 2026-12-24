import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ReasonDialogComponent } from '../../shared/reason-dialog/reason-dialog.component';
import { focusWhenRendered } from '../../shared/a11y/focus-when-rendered';
import { refusalReason } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { PersonNamePipe, personName } from '../../shared/pipes/person-name.pipe';
import { DialogFocusDirective } from '../../shared/a11y/dialog-focus.directive';
import {
  Component,
  inject,
  signal,
  OnInit,
  computed,
  Output,
  EventEmitter,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  ReceptionService,
  WaitlistEntryRequest,
  WaitlistEntryResponse,
} from '../reception.service';
import {
  SlotInventoryService,
  AppointmentSlotResponse,
} from '../../services/slot-inventory.service';
import { PatientService, PatientResponse } from '../../services/patient.service';
import { ReferralService, DepartmentMinimal } from '../../services/referral.service';
import { StaffService, isClinicalProvider, StaffResponse } from '../../services/staff.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { debounceTime, Subject, switchMap, catchError, of, Observable, forkJoin, map } from 'rxjs';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { serverInstant } from '../../shared/date-utils';
import { endsBeforeStart, isBeforeToday } from '../../shared/forms/date-rules';
import { PatientSublinePipe } from '../../shared/patient-picker/patient-subline';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { rankPeopleByName, textMatches } from '../../shared/person-search';
import { comboboxKey } from '../../shared/a11y/combobox-keys';
import { ListEscapeDirective } from '../../shared/a11y/list-escape.directive';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { DashPipe } from '../../shared/pipes/dash.pipe';
import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { LocalDayService } from '../../shared/local-day.service';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';
import { ListLoadFailedComponent } from '../../shared/list-load-failed/list-load-failed.component';
type WaitlistStatus = 'ALL' | 'WAITING' | 'OFFERED' | 'CLOSED';
/** Every status a waitlist entry can hold (ReceptionServiceImpl WAITLIST_STATUS_*). */
const WAITLIST_STATUSES: readonly Exclude<WaitlistStatus, 'ALL'>[] = [
  'WAITING',
  'OFFERED',
  'CLOSED',
];

/** Every field the add form may refuse, so a corrected one loses its mark. */
const WAITLIST_FIELDS = ['wl-patient', 'wl-dept', 'wl-to'];
/** QA D1306 (round 28): the offer dialog's slot list, refused when no slot is picked. */
const OFFER_SLOT_IDS = ['waitlist-offer-slots'];

@Component({
  selector: 'app-waitlist-panel',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    NumberEntryDirective,
    DateFieldDirective,
    DateTimePipe,
    DashPipe,
    KeyLabelPipe,
    ListEscapeDirective,
    ReasonDialogComponent,
    SubmitGuardDirective,
    PersonNamePipe,
    DialogFocusDirective,
    PatientSublinePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
  ],
  templateUrl: './waitlist-panel.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './waitlist-panel.component.scss',
})
export class WaitlistPanelComponent implements OnInit {
  @Output() patientClicked = new EventEmitter<string>();

  private readonly receptionService = inject(ReceptionService);
  private readonly slotInventoryService = inject(SlotInventoryService);
  private readonly patientService = inject(PatientService);
  private readonly referralService = inject(ReferralService);
  private readonly staffService = inject(StaffService);
  private readonly roleCtx = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  /** r96: a platform administrator holding no role at the hospital reads the waiting list. */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /* ── List state ─────────── */
  entries = signal<WaitlistEntryResponse[]>([]);
  loading = signal(false);
  /** QA r117: the last read failed; said as such with a retry, never as an empty list. */
  readonly loadFailed = signal(false);
  /** Only the latest read's answer is applied; an older one landing late changes nothing. */
  private entriesRequest = 0;
  /** The status filter the entries on screen answer; a failed read of another one drops them. */
  private entriesView: string | null = null;
  statusFilter = signal<WaitlistStatus>('WAITING');
  readonly statusOptions: WaitlistStatus[] = ['ALL', 'WAITING', 'OFFERED', 'CLOSED'];

  /* ── Add-to-waitlist modal ─ */
  showAddForm = signal(false);
  saving = signal(false);

  /* ── Patient search ──────── */
  patientQuery = signal('');
  patientResults = signal<PatientResponse[]>([]);
  selectedPatient = signal<PatientResponse | null>(null);
  private patientSearch$ = new Subject<string>();

  /* ── Departments & Staff ─── */
  departments = signal<DepartmentMinimal[]>([]);
  allStaff = signal<StaffResponse[]>([]);
  filteredStaff = computed(() => {
    const q = this.staffQuery();
    return q ? this.allStaff().filter((s) => textMatches(s.name, q)) : this.allStaff();
  });
  staffQuery = signal('');
  selectedStaff = signal<StaffResponse | null>(null);
  /** QA D1251: the active suggestion of the provider combobox (-1: none). */
  staffActive = signal(-1);
  /**
   * QA D1251: the provider suggestions stayed open after a pick and covered
   * the date fields. They show only while a name is being typed and nothing
   * is picked; Escape closes them.
   */
  private readonly staffListDismissed = signal(false);
  readonly staffListOpen = computed(
    () =>
      this.staffQuery().length > 0 &&
      !this.selectedStaff() &&
      !this.staffListDismissed() &&
      this.filteredStaff().length > 0,
  );

  /* ── Form fields ─────────── */
  selectedDeptId = signal('');
  dateFrom = signal('');
  dateTo = signal('');
  /**
   * QA D1215 (round 23, portal half): the server refuses a window that ends
   * before today (`waitlist.dateRange.past`); the picker never offers one.
   */
  private readonly clock = inject(LocalDayService);
  readonly today = this.clock.today;

  /** The earliest end the picker offers: the start, and never before today. */
  dateToMin(): string {
    const from = this.dateFrom();
    return from && from > this.today() ? from : this.today();
  }
  priority = signal<'ROUTINE' | 'URGENT' | 'STAT'>('ROUTINE');
  reason = signal('');
  readonly priorities = ['ROUTINE', 'URGENT', 'STAT'] as const;

  /* ── Offer-a-slot modal (P3 #22) ─ */
  offerEntry = signal<WaitlistEntryResponse | null>(null);
  offerSlots = signal<AppointmentSlotResponse[]>([]);
  offerSlotsLoading = signal(false);
  selectedSlotId = signal('');
  offerHours = signal(48);
  offering = signal(false);
  actingOnEntryId = signal<string | null>(null);

  ngOnInit(): void {
    // QA D912 (#967 review): the request scope, so a super-admin scoped to
    // another hospital searches its patients (and MRNs), not their home one.
    const hospitalId = this.roleCtx.effectiveHospitalIdForRequest() ?? undefined;

    if (hospitalId) {
      this.referralService.getDepartmentsByHospital(hospitalId).subscribe({
        next: (list) => this.departments.set(list),
      });
    }

    this.staffService.list(hospitalId).subscribe({
      next: (list) => this.allStaff.set(list.filter(isClinicalProvider)),
    });

    this.patientSearch$
      .pipe(
        debounceTime(300),
        switchMap((q) => {
          if (!q || q.length < 2) return of([]);
          return this.patientService.list(hospitalId, q).pipe(catchError(() => of([])));
        }),
      )
      .subscribe((results) =>
        this.patientResults.set(
          rankPeopleByName(results as PatientResponse[], this.patientQuery()),
        ),
      );

    this.loadEntries();
  }

  /**
   * QA D1324 (round 29): "Tous" lists every entry. The list call without a
   * status answered only the waiting ones (the server's default), so "Tous"
   * showed what "En attente" showed and the offered entry was missing. Every
   * status is asked for and merged, oldest first, as the server orders one.
   */
  private waitlistRows(): Observable<WaitlistEntryResponse[]> {
    const status = this.statusFilter();
    if (status !== 'ALL') return this.receptionService.getWaitlist({ status });
    return forkJoin(
      WAITLIST_STATUSES.map((s) => this.receptionService.getWaitlist({ status: s })),
    ).pipe(
      map((lists) =>
        lists.flat().sort((a, b) => (a.createdAt ?? '').localeCompare(b.createdAt ?? '')),
      ),
    );
  }

  loadEntries(focusEntryId?: string): void {
    const request = ++this.entriesRequest;
    const view = this.statusFilter();
    this.loading.set(true);
    this.waitlistRows().subscribe({
      next: (list) => {
        if (request !== this.entriesRequest) return;
        this.entries.set(list);
        this.entriesView = view;
        this.loadFailed.set(false);
        this.loading.set(false);
        if (focusEntryId) this.focusEntry(focusEntryId);
      },
      error: () => {
        if (request !== this.entriesRequest) return;
        // QA r117: the entries of the same filter stay, marked as possibly out of date; those of
        // another filter go.
        if (view !== this.entriesView) this.entries.set([]);
        this.loadFailed.set(true);
        this.toast.error(this.translate.instant('RECEPTION.LOAD_WAITLIST_FAILED'));
        this.loading.set(false);
      },
    });
  }

  /**
   * QA D1270 (round 26): an offer, an acceptance or a refusal re-renders the
   * row (the list reloads and the button pressed is gone), and focus fell to
   * the panel. It goes to the row's first action now — "Accepter" after an
   * offer — or, when the row has left the filtered list, to the active filter.
   */
  private focusEntry(id: string): void {
    setTimeout(() => {
      const root = this.host.nativeElement;
      const row = root.querySelector<HTMLElement>(`tr[data-entry-id="${CSS.escape(id)}"]`);
      const target =
        row?.querySelector<HTMLElement>('.actions-cell button:not([disabled])') ??
        root.querySelector<HTMLElement>('.filter-btn.active');
      target?.focus();
    }, 0);
  }

  onPatientQueryChange(value: string): void {
    this.patientQuery.set(value);
    // Typing another name drops the patient picked before: the entry must
    // never go to someone the field no longer names.
    if (this.selectedPatient() && value !== personName(this.selectedPatient()!)) {
      this.selectedPatient.set(null);
    }
    this.patientSearch$.next(value);
  }

  selectPatient(p: PatientResponse): void {
    this.selectedPatient.set(p);
    this.patientQuery.set(personName(p));
    this.patientResults.set([]);
    // QA D1251: the picked option leaves the page; focus goes on to the next field.
    focusWhenRendered(this.host.nativeElement, '#wl-dept');
  }

  /** QA D1251: typing a provider name reopens the list and drops an earlier pick. */
  onStaffQueryChange(value: string): void {
    this.staffQuery.set(value);
    this.selectedStaff.set(null);
    this.staffListDismissed.set(false);
    this.staffActive.set(-1);
  }

  /** QA D1251: a pick closes the list and moves on to the date range. */
  pickStaff(s: StaffResponse): void {
    this.selectedStaff.set(s);
    this.staffQuery.set(s.name);
    this.staffActive.set(-1);
    focusWhenRendered(this.host.nativeElement, '#wl-from');
  }

  /** QA D1251 (D947 pattern): ArrowDown/ArrowUp/Enter/Tab/Escape on the provider field. */
  onStaffKeydown(event: KeyboardEvent): void {
    const options = this.staffListOpen() ? this.filteredStaff() : [];
    const step = comboboxKey(event, options.length, this.staffActive());
    if (step.pick) {
      this.pickStaff(options[step.active]);
      return;
    }
    if (step.close) this.staffListDismissed.set(true);
    this.staffActive.set(step.close ? -1 : step.active);
  }

  openAddForm(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.selectedPatient.set(null);
    this.patientQuery.set('');
    this.selectedDeptId.set('');
    this.selectedStaff.set(null);
    this.staffQuery.set('');
    this.dateFrom.set('');
    this.dateTo.set('');
    this.clock.refresh();
    this.priority.set('ROUTINE');
    this.reason.set('');
    this.showAddForm.set(true);
  }

  submitAdd(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    if (!this.selectedPatient() || !this.selectedDeptId()) {
      // QA D1072: the missing field is marked and focused.
      refuseFields(
        this.host.nativeElement,
        [
          !this.selectedPatient() ? 'wl-patient' : null,
          !this.selectedDeptId() ? 'wl-dept' : null,
        ].filter((id): id is string => id !== null),
        WAITLIST_FIELDS,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(this.translate.instant('RECEPTION.PATIENT_DEPT_REQUIRED'));
      return;
    }
    // QA D1215 (round 23): a window that ends before it starts can never be
    // offered a slot. The picker bounds each end by the other; a typed date
    // that slips past them is refused here, on the field, with the reason.
    if (endsBeforeStart(this.dateFrom(), this.dateTo())) {
      const message = this.translate.instant('DATE_RULES.END_BEFORE_START');
      refuseFields(this.host.nativeElement, ['wl-to'], WAITLIST_FIELDS, message);
      this.toast.error(message);
      return;
    }
    // QA D1215 (round 23): a window that is already over can never be offered a slot.
    this.clock.refresh();
    if (isBeforeToday(this.dateTo(), this.today())) {
      const message = this.translate.instant('DATE_RULES.NOT_IN_PAST');
      refuseFields(this.host.nativeElement, ['wl-to'], WAITLIST_FIELDS, message);
      this.toast.error(message);
      return;
    }
    const req: WaitlistEntryRequest = {
      patientId: this.selectedPatient()!.id,
      departmentId: this.selectedDeptId(),
      preferredProviderId: this.selectedStaff()?.id ?? null,
      requestedDateFrom: this.dateFrom() || null,
      requestedDateTo: this.dateTo() || null,
      priority: this.priority(),
      reason: this.reason() || null,
    };
    this.saving.set(true);
    this.receptionService.addToWaitlist(req).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.ADDED_TO_WAITLIST'));
        this.showAddForm.set(false);
        this.saving.set(false);
        this.loadEntries();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('RECEPTION.ADD_WAITLIST_FAILED'),
        );
        this.saving.set(false);
      },
    });
  }

  openOfferModal(entry: WaitlistEntryResponse): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.offerEntry.set(entry);
    this.offerSlots.set([]);
    this.selectedSlotId.set('');
    this.offerHours.set(48);
    this.offerSlotsLoading.set(true);
    // QA D1390 (D1347 class): every open slot of the entry's window, all
    // pages read; the picker showed the earliest 50 of a list cut at 200.
    this.slotInventoryService
      .searchAllOpen({
        departmentId: entry.departmentId,
        staffId: entry.preferredProviderId ?? undefined,
        from: entry.requestedDateFrom ?? undefined,
        to: entry.requestedDateTo ?? undefined,
      })
      .subscribe({
        next: ({ rows }) => {
          this.offerSlots.set(rows);
          this.offerSlotsLoading.set(false);
        },
        error: (err: unknown) => {
          // A window longer than the server reads is refused in words (slot.search.tooLong).
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('RECEPTION.LOAD_SLOTS_FAILED'),
          );
          this.offerSlotsLoading.set(false);
        },
      });
  }

  submitOffer(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    const entry = this.offerEntry();
    const slotId = this.selectedSlotId();
    if (!entry || !slotId || this.offering()) {
      if (!slotId) {
        // QA D1306 (round 28): the slot list is marked, not only a toast.
        const message = this.translate.instant('RECEPTION.SELECT_SLOT_FIRST');
        refuseFields(this.host.nativeElement, OFFER_SLOT_IDS, OFFER_SLOT_IDS, message);
        this.toast.error(message);
      }
      return;
    }
    refuseFields(this.host.nativeElement, [], OFFER_SLOT_IDS, '');
    this.offering.set(true);
    this.receptionService.offerWaitlistSlot(entry.id, slotId, this.offerHours() || 48).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.SLOT_OFFERED'));
        this.offering.set(false);
        this.offerEntry.set(null);
        this.loadEntries(entry.id);
      },
      error: (err) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('RECEPTION.OFFER_FAILED'));
        this.offering.set(false);
      },
    });
  }

  acceptOffer(entry: WaitlistEntryResponse): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    if (this.actingOnEntryId()) return;
    this.actingOnEntryId.set(entry.id);
    this.receptionService.acceptWaitlistOffer(entry.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.OFFER_ACCEPTED'));
        this.actingOnEntryId.set(null);
        this.loadEntries(entry.id);
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('RECEPTION.ACCEPT_OFFER_FAILED'),
        );
        this.actingOnEntryId.set(null);
      },
    });
  }

  declineOffer(entry: WaitlistEntryResponse): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    if (this.actingOnEntryId()) return;
    this.actingOnEntryId.set(entry.id);
    this.receptionService.declineWaitlistOffer(entry.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.OFFER_DECLINED'));
        this.actingOnEntryId.set(null);
        this.loadEntries(entry.id);
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('RECEPTION.DECLINE_OFFER_FAILED'),
        );
        this.actingOnEntryId.set(null);
      },
    });
  }

  offerExpired(entry: WaitlistEntryResponse): boolean {
    return !!entry.offerExpiresAt && serverInstant(entry.offerExpiresAt).getTime() < Date.now();
  }

  /** QA D1157: "Fermer" asks why before anything is sent. */
  readonly closing = signal<WaitlistEntryResponse | null>(null);
  readonly closeBusy = signal(false);

  askCloseEntry(entry: WaitlistEntryResponse): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.closing.set(entry);
  }

  closeEntry(id: string, reason: string): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    if (this.closeBusy()) return;
    this.closeBusy.set(true);
    this.receptionService.closeWaitlistEntry(id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.ENTRY_CLOSED'));
        this.closeBusy.set(false);
        this.closing.set(null);
        // The row leaves the list: the keyboard lands on the list's filter, not the page body.
        focusWhenRendered(this.host.nativeElement, '.filter-btn.active');
        this.loadEntries();
      },
      error: (err: unknown) => {
        this.closeBusy.set(false);
        this.toast.error(refusalReason(err) ?? this.translate.instant('RECEPTION.CLOSE_FAILED'));
      },
    });
  }

  filterLabel(status: WaitlistStatus): string {
    if (status === 'ALL') return this.translate.instant('COMMON.ALL');
    return this.translate.instant('RECEPTION.' + status);
  }

  priorityClass(priority: string): string {
    return 'priority-' + priority.toLowerCase();
  }

  statusClass(status: string): string {
    return 'status-' + status.toLowerCase();
  }
}
