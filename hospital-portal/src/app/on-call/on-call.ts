import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import {
  Component,
  DestroyRef,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { refuseFields } from '../shared/forms/invalid-fields';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';

import {
  DepartmentOption,
  OnCallScheduleRequest,
  OnCallScheduleResponse,
  OnCallService,
} from '../services/on-call.service';
import { StaffService, StaffResponse } from '../services/staff.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { finalize } from 'rxjs';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { nowLocalDatetime } from '../shared/date-utils';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
/** Form model: datetime-local strings, converted to ISO with offset on submit. */
interface OnCallFormModel {
  staffId: string;
  departmentId: string;
  startLocal: string;
  endLocal: string;
  notes: string;
}

/**
 * On-call rota (P2 #13).
 *
 * This page is the first writer for clinical.on_call_schedules — the table
 * behind the dashboard's on-call pill, which could only ever say "Off duty"
 * because nothing wrote rota entries. Reads span six roles; writes are
 * HOSPITAL_ADMIN / SUPER_ADMIN only (mirroring the backend split), so the
 * write controls are gated in-component rather than at the route.
 */
/**
 * OnCallScheduleServiceImpl.ON_CALL_JOB_TITLES: the clinical titles the server
 * rosters. Offering anyone else (or an inactive account) only produced a 400
 * on save (D242).
 */
/** The shift dialog's inputs its submit may refuse. */
const ON_CALL_FIELD_IDS = ['oncall-staff', 'oncall-start', 'oncall-end'];

const ON_CALL_JOB_TITLES: ReadonlySet<string> = new Set([
  'DOCTOR',
  'PHYSICIAN',
  'SURGEON',
  'ANESTHESIOLOGIST',
  'RADIOLOGIST',
  'NURSE',
  'NURSE_PRACTITIONER',
  'MIDWIFE',
  'PHARMACIST',
  'LAB_TECHNICIAN',
  'LAB_SCIENTIST',
  'LABORATORY_SCIENTIST',
  'LAB_DIRECTOR',
  'TECHNICIAN',
  'PHYSIOTHERAPIST',
  'PSYCHOLOGIST',
]);

export function isRosterable(staff: StaffResponse): boolean {
  return staff.active !== false && !!staff.jobTitle && ON_CALL_JOB_TITLES.has(staff.jobTitle);
}

@Component({
  selector: 'app-on-call',
  standalone: true,
  imports: [
    DateTimeFieldComponent,
    DateFieldDirective,
    DateTimePipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    EnumLabelPipe,
  ],
  templateUrl: './on-call.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './on-call.scss',
})
export class OnCallComponent implements OnInit {
  private readonly destroyRef = inject(DestroyRef);
  private readonly onCallService = inject(OnCallService);
  private readonly staffService = inject(StaffService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly roleContext = inject(RoleContextService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  entries = signal<OnCallScheduleResponse[]>([]);
  loading = signal(true);
  error = signal<string | null>(null);

  staffOptions = signal<StaffResponse[]>([]);
  departments = signal<DepartmentOption[]>([]);

  /** Rota window filter (date-only; server default is now-1d → now+7d). */
  filterFrom = '';
  filterTo = '';

  /** Mirrors OnCallScheduleController.WRITE_ROLES. */
  canManage = computed(() =>
    this.roleContext.hasAnyActiveRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']),
  );

  modalOpen = signal(false);
  editingId = signal<string | null>(null);
  saving = signal(false);
  form: OnCallFormModel = this.emptyForm();

  deleteTarget = signal<OnCallScheduleResponse | null>(null);
  deleting = signal(false);

  ngOnInit(): void {
    this.load();
  }

  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  load(): void {
    // Follow-up to #1674: « Au » before « Du » is refused on the field (data-range-bound), so a
    // reversed rota window is never sent; the server's windowInverted is no longer the first word.
    if (refuseInvalidDates(this.host.nativeElement.querySelector('.filter-bar'))) return;
    this.readRota({ from: this.filterFrom, to: this.filterTo });
  }

  /**
   * The window of the rota on screen: set by the answer that is shown (the latest read's), never by a
   * request still in flight. A re-read after a save or a delete reads it (review of #1682).
   */
  private rotaWindow: { from: string; to: string } | null = null;
  /** The latest rota read: an earlier answer arriving after it is dropped. */
  private rotaRead = 0;

  reloadAfterChange(): void {
    this.readRota(this.rotaWindow ?? { from: this.filterFrom, to: this.filterTo });
  }

  private readRota(window: { from: string; to: string }): void {
    const read = ++this.rotaRead;
    this.loading.set(true);
    this.error.set(null);
    const from = window.from ? new Date(`${window.from}T00:00:00`).toISOString() : undefined;
    const to = window.to ? new Date(`${window.to}T23:59:59`).toISOString() : undefined;
    this.onCallService
      .list(from, to)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => {
          if (read === this.rotaRead) this.loading.set(false);
        }),
      )
      .subscribe({
        next: (list) => {
          if (read !== this.rotaRead) return;
          this.entries.set(list);
          this.rotaWindow = window;
          this.loading.set(false);
        },
        error: (err) => {
          if (read !== this.rotaRead) return;
          // The error state shows this window, so a re-read after a change reads it again.
          this.rotaWindow = window;
          // "The rota window ends before it starts." is actionable; keep it.
          this.error.set(err?.error?.message ?? this.translate.instant('ON_CALL.LOAD_ERROR'));
          this.loading.set(false);
        },
      });
  }

  openCreate(): void {
    this.form = this.emptyForm();
    this.editingId.set(null);
    this.ensureFormOptions();
    this.modalOpen.set(true);
  }

  openEdit(entry: OnCallScheduleResponse): void {
    this.form = {
      staffId: entry.staffId,
      departmentId: entry.departmentId ?? '',
      startLocal: this.toLocalInput(entry.startTime),
      endLocal: this.toLocalInput(entry.endTime),
      notes: entry.notes ?? '',
    };
    this.editingId.set(entry.id);
    this.ensureFormOptions();
    this.modalOpen.set(true);
  }

  closeModal(): void {
    this.modalOpen.set(false);
    this.editingId.set(null);
    this.form = this.emptyForm();
  }

  submit(): void {
    // QA D1306 (round 28): each refusal marks its field, not only a toast.
    const root = this.host.nativeElement;
    if (!this.form.staffId) {
      const message = this.translate.instant('ON_CALL.STAFF_REQUIRED');
      refuseFields(root, ['oncall-staff'], ON_CALL_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    if (!this.form.startLocal || !this.form.endLocal) {
      const message = this.translate.instant('ON_CALL.WINDOW_REQUIRED');
      const blank = [
        this.form.startLocal ? null : 'oncall-start',
        this.form.endLocal ? null : 'oncall-end',
      ].filter((id): id is string => id !== null);
      refuseFields(root, blank, ON_CALL_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    // Strict: the backend rejects a zero-length shift too.
    if (new Date(this.form.endLocal) <= new Date(this.form.startLocal)) {
      const message = this.translate.instant('ON_CALL.WINDOW_INVALID');
      refuseFields(root, ['oncall-end'], ON_CALL_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], ON_CALL_FIELD_IDS, '');

    const request: OnCallScheduleRequest = {
      staffId: this.form.staffId,
      departmentId: this.form.departmentId || undefined,
      startTime: new Date(this.form.startLocal).toISOString(),
      endTime: new Date(this.form.endLocal).toISOString(),
      notes: this.form.notes || undefined,
    };

    this.saving.set(true);
    const id = this.editingId();
    const request$ = id
      ? this.onCallService.update(id, request)
      : this.onCallService.create(request);

    request$.subscribe({
      next: () => {
        this.toast.success(this.translate.instant('ON_CALL.SAVED'));
        this.saving.set(false);
        this.closeModal();
        this.reloadAfterChange();
      },
      error: (err) => {
        // The overlap refusal ("already on call over part of that window") is
        // the whole point of the backend rule — surface it verbatim, never a
        // generic save-failed toast.
        this.toast.error(err?.error?.message ?? this.translate.instant('ON_CALL.SAVE_ERROR'));
        this.saving.set(false);
      },
    });
  }

  confirmDelete(entry: OnCallScheduleResponse): void {
    this.deleteTarget.set(entry);
  }

  cancelDelete(): void {
    this.deleteTarget.set(null);
  }

  executeDelete(): void {
    const target = this.deleteTarget();
    if (!target || this.deleting()) {
      return;
    }
    this.deleting.set(true);
    this.onCallService.delete(target.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('ON_CALL.DELETED'));
        this.deleting.set(false);
        this.deleteTarget.set(null);
        this.reloadAfterChange();
      },
      error: (err) => {
        this.toast.error(err?.error?.message ?? this.translate.instant('ON_CALL.DELETE_ERROR'));
        this.deleting.set(false);
      },
    });
  }

  /** Staff + department options load once, on first modal open. */
  private ensureFormOptions(): void {
    if (this.staffOptions().length === 0) {
      // The pinned hospital: only reachable from buttons that are disabled
      // while no hospital is in scope, so the id is never absent here.
      const hospitalId = this.roleContext.effectiveHospitalIdForRequest() ?? undefined;
      this.staffService.list(hospitalId ?? undefined).subscribe({
        next: (staff) => this.staffOptions.set(staff.filter(isRosterable)),
        error: () => this.toast.error(this.translate.instant('ON_CALL.STAFF_LOAD_ERROR')),
      });
    }
    if (this.departments().length === 0) {
      this.onCallService.listDepartments().subscribe({
        next: (deps) => this.departments.set(deps),
        // Department scope is optional — the form still works hospital-wide.
        error: () => this.departments.set([]),
      });
    }
  }

  /** ISO (with offset) → the local "YYYY-MM-DDTHH:mm" a datetime-local input needs. */
  private toLocalInput(iso: string): string {
    return nowLocalDatetime(new Date(iso));
  }

  private emptyForm(): OnCallFormModel {
    return { staffId: '', departmentId: '', startLocal: '', endLocal: '', notes: '' };
  }
}
