import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ReasonDialogComponent } from '../../shared/reason-dialog/reason-dialog.component';
import { focusWhenRendered } from '../../shared/a11y/focus-when-rendered';
import { refusalReason } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { PersonNamePipe, personName } from '../../shared/pipes/person-name.pipe';
import { RouterLink } from '@angular/router';
import { DialogFocusDirective } from '../../shared/a11y/dialog-focus.directive';
import {
  Component,
  inject,
  signal,
  OnInit,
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
  RecallRequest,
  RecallResponse,
  RecallStatus,
  RecallType,
} from '../reception.service';
import { PatientService, PatientResponse } from '../../services/patient.service';
import { ReferralService, DepartmentMinimal } from '../../services/referral.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { debounceTime, Subject, switchMap, catchError, of } from 'rxjs';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { localDateString } from '../../shared/date-utils';
import { isBeforeToday } from '../../shared/forms/date-rules';
import { PatientSublinePipe } from '../../shared/patient-picker/patient-subline';

import { rankPeopleByName } from '../../shared/person-search';
import { ListEscapeDirective } from '../../shared/a11y/list-escape.directive';
import { DashPipe } from '../../shared/pipes/dash.pipe';
import { missingRequiredMessage } from '../../shared/required-fields';
import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { LocalDayService } from '../../shared/local-day.service';
import { ListLoadFailedComponent } from '../../shared/list-load-failed/list-load-failed.component';
type RecallFilter = 'ALL' | RecallStatus;

/**
 * Patient recalls (P3 #22): the return visits the practice owes patients.
 * Fed by checkout follow-up requests and manual desk entry; the sweep
 * notifies patients as due dates approach, and the desk books from here.
 */
/** Every field the add form may refuse, so a corrected one loses its mark. */
const RECALL_FIELDS = ['rc-patient', 'rc-due', 'rc-reason'];

@Component({
  selector: 'app-recalls-panel',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    DateFieldDirective,
    DateTimePipe,
    DashPipe,
    ListEscapeDirective,
    ReasonDialogComponent,
    PersonNamePipe,
    DialogFocusDirective,
    PatientSublinePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    RouterLink,
  ],
  templateUrl: './recalls-panel.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './recalls-panel.component.scss',
})
export class RecallsPanelComponent implements OnInit {
  @Output() patientClicked = new EventEmitter<string>();

  private readonly receptionService = inject(ReceptionService);
  private readonly patientService = inject(PatientService);
  private readonly referralService = inject(ReferralService);
  private readonly roleCtx = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  /** r96: a platform administrator holding no role at the hospital reads the recalls. */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /* ── List state ─────────── */
  recalls = signal<RecallResponse[]>([]);
  loading = signal(false);
  /** QA r117: the last read failed; said as such with a retry, never as an empty list. */
  readonly loadFailed = signal(false);
  /** Only the latest read's answer is applied; an older one landing late changes nothing. */
  private recallsRequest = 0;
  /** The status filter the recalls on screen answer; a failed read of another one drops them. */
  private recallsView: string | null = null;
  statusFilter = signal<RecallFilter>('PENDING');
  readonly statusOptions: RecallFilter[] = [
    'ALL',
    'PENDING',
    'NOTIFIED',
    'SCHEDULED',
    'CLOSED',
    'CANCELLED',
  ];
  actingOnId = signal<string | null>(null);

  /* ── Create-recall modal ── */
  showAddForm = signal(false);
  saving = signal(false);
  patientQuery = signal('');
  patientResults = signal<PatientResponse[]>([]);
  selectedPatient = signal<PatientResponse | null>(null);
  private patientSearch$ = new Subject<string>();

  departments = signal<DepartmentMinimal[]>([]);
  selectedDeptId = signal('');
  recallType = signal<RecallType>('FOLLOW_UP');
  readonly recallTypes: RecallType[] = ['FOLLOW_UP', 'PREVENTIVE', 'RESULT_FOLLOW_UP', 'OTHER'];
  dueDate = signal('');
  /** QA D1215: the earliest due date the picker offers (a recall is never due in the past). */
  private readonly clock = inject(LocalDayService);
  /** Today, live past midnight (r101 follow-up): the floor of a recall's due day. */
  readonly today = this.clock.today;
  reason = signal('');
  notes = signal('');

  ngOnInit(): void {
    // QA D912 (#967 review): the request scope, so a super-admin scoped to
    // another hospital searches its patients (and MRNs), not their home one.
    const hospitalId = this.roleCtx.effectiveHospitalIdForRequest() ?? undefined;
    if (hospitalId) {
      this.referralService.getDepartmentsByHospital(hospitalId).subscribe({
        next: (list) => this.departments.set(list),
      });
    }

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

    this.loadRecalls();
  }

  loadRecalls(): void {
    const request = ++this.recallsRequest;
    const view = this.statusFilter();
    this.loading.set(true);
    const status =
      this.statusFilter() === 'ALL' ? undefined : (this.statusFilter() as RecallStatus);
    this.receptionService.getRecalls({ status }).subscribe({
      next: (list) => {
        if (request !== this.recallsRequest) return;
        this.recalls.set(list);
        this.recallsView = view;
        this.loadFailed.set(false);
        this.loading.set(false);
      },
      error: () => {
        if (request !== this.recallsRequest) return;
        // QA r117: the recalls of the same filter stay, marked as possibly out of date; those of
        // another filter go.
        if (view !== this.recallsView) this.recalls.set([]);
        this.loadFailed.set(true);
        this.toast.error(this.translate.instant('RECEPTION.LOAD_RECALLS_FAILED'));
        this.loading.set(false);
      },
    });
  }

  onPatientQueryChange(value: string): void {
    this.patientQuery.set(value);
    this.patientSearch$.next(value);
  }

  selectPatient(p: PatientResponse): void {
    this.selectedPatient.set(p);
    this.patientQuery.set(personName(p));
    this.patientResults.set([]);
  }

  openAddForm(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.clock.refresh();
    this.selectedPatient.set(null);
    this.patientQuery.set('');
    this.selectedDeptId.set('');
    this.recallType.set('FOLLOW_UP');
    this.dueDate.set('');
    this.reason.set('');
    this.notes.set('');
    this.showAddForm.set(true);
  }

  submitAdd(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    if (!this.selectedPatient() || !this.dueDate() || !this.reason().trim()) {
      // QA D1072: the missing field is marked and focused.
      refuseFields(
        this.host.nativeElement,
        [
          !this.selectedPatient() ? 'rc-patient' : null,
          !this.dueDate() ? 'rc-due' : null,
          !this.reason().trim() ? 'rc-reason' : null,
        ].filter((id): id is string => id !== null),
        RECALL_FIELDS,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      // QA D1358: name the blank fields, not a fixed list.
      this.toast.error(
        missingRequiredMessage(this.translate, [
          { labelKey: 'PATIENTS.PATIENT', value: this.selectedPatient() },
          { labelKey: 'RECEPTION.RECALL_DUE', value: this.dueDate() },
          { labelKey: 'RECEPTION.REASON', value: this.reason() },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED'),
      );
      return;
    }
    // QA D1215 (round 23): a recall due in 2020 sat at the top of the list as
    // overdue the moment it was made. The picker starts at today; a typed past
    // date is refused here, on the field, with the reason. r101 follow-up: the clock is read now,
    // not at its last tick (a form submitted just after midnight).
    this.clock.refresh();
    if (isBeforeToday(this.dueDate(), this.today())) {
      const message = this.translate.instant('DATE_RULES.NOT_IN_PAST');
      refuseFields(this.host.nativeElement, ['rc-due'], RECALL_FIELDS, message);
      this.toast.error(message);
      return;
    }
    if (this.saving()) return;
    const req: RecallRequest = {
      patientId: this.selectedPatient()!.id,
      departmentId: this.selectedDeptId() || null,
      recallType: this.recallType(),
      dueDate: this.dueDate(),
      reason: this.reason().trim(),
      notes: this.notes().trim() || null,
    };
    this.saving.set(true);
    this.receptionService.createRecall(req).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.RECALL_CREATED'));
        this.showAddForm.set(false);
        this.saving.set(false);
        this.loadRecalls();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('RECEPTION.RECALL_CREATE_FAILED'),
        );
        this.saving.set(false);
      },
    });
  }

  closeRecall(recall: RecallResponse): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    if (this.actingOnId()) return;
    this.actingOnId.set(recall.id);
    this.receptionService.closeRecall(recall.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.RECALL_CLOSED'));
        this.actingOnId.set(null);
        // QA D1199 (round 22): the row leaves the open list with its "Fermer":
        // the keyboard lands on the list's filter, as after a cancel, not the page body.
        focusWhenRendered(this.host.nativeElement, '.filter-btn.active');
        this.loadRecalls();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('RECEPTION.RECALL_ACTION_FAILED'),
        );
        this.actingOnId.set(null);
      },
    });
  }

  /** QA D1157: "Annuler" asks why before anything is sent. */
  readonly cancelling = signal<RecallResponse | null>(null);

  askCancelRecall(recall: RecallResponse): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    if (this.actingOnId()) return;
    this.cancelling.set(recall);
  }

  cancelRecall(recall: RecallResponse, reason: string): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    if (this.actingOnId()) return;
    this.actingOnId.set(recall.id);
    this.receptionService.cancelRecall(recall.id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.RECALL_CANCELLED'));
        this.actingOnId.set(null);
        this.cancelling.set(null);
        // The row leaves the open list: the keyboard lands on the list's filter, not the page body.
        focusWhenRendered(this.host.nativeElement, '.filter-btn.active');
        this.loadRecalls();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('RECEPTION.RECALL_ACTION_FAILED'),
        );
        this.actingOnId.set(null);
      },
    });
  }

  isOverdue(recall: RecallResponse): boolean {
    if (recall.status !== 'PENDING' && recall.status !== 'NOTIFIED') return false;
    return recall.dueDate < localDateString();
  }

  isOpen(recall: RecallResponse): boolean {
    return recall.status === 'PENDING' || recall.status === 'NOTIFIED';
  }

  filterLabel(status: RecallFilter): string {
    if (status === 'ALL') return this.translate.instant('COMMON.ALL');
    return this.translate.instant('RECEPTION.RECALL_STATUS_' + status);
  }

  statusClass(status: string): string {
    return 'recall-status-' + status.toLowerCase();
  }
}
