import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { CountUnitPipe } from '../shared/pipes/count-unit.pipe';
import {
  ChangeDetectionStrategy,
  Component,
  OnInit,
  computed,
  inject,
  signal,
  ElementRef,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import {
  MedicationTimelineService,
  DrugInteraction,
  InteractionSeverity,
  MedicationTimelineEntry,
  MedicationTimelineResponse,
  PharmacyFillRequest,
  PharmacyFillResponse,
} from '../services/medication-timeline.service';
import { PatientResponse } from '../services/patient.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { MedicationRoutePipe } from '../shared/pipes/medication-route.pipe';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refusalReason } from '../shared/refusal-reason';
import { PhoneFieldDirective } from '../shared/forms/phone-field.directive';
import { missingRequiredMessage } from '../shared/required-fields';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
/**
 * Medication-history workspace (Phase 3 task 15): the /medication-history
 * timeline (prescriptions + external pharmacy fills with overlap/interaction
 * detection) and pharmacy-fill recording. Route roles mirror the backend
 * timeline gate exactly: DOCTOR/NURSE/PHARMACIST/LAB_SCIENTIST.
 */
@Component({
  selector: 'app-medication-history',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    NumberEntryDirective,
    DateFieldDirective,
    DateTimePipe,
    CountUnitPipe,
    PhoneFieldDirective,
    SubmitGuardDirective,
    ModalDialogDirective,
    MedicationRoutePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    PatientPickerComponent,
    EnumLabelPipe,
  ],
  templateUrl: './medication-history.html',
  styleUrl: './medication-history.scss',
})
export class MedicationHistoryComponent implements OnInit {
  /** The page's element (absent when the class is built outside a template, as some specs do). */
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });
  private readonly timelineService = inject(MedicationTimelineService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  private hospitalId: string | null = null;

  /** Fill create/update = DOCTOR/PHARMACIST on the backend. */
  readonly canRecordFill = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_PHARMACIST']);
  /** Fill reads exclude LAB_SCIENTIST (timeline-only role). */
  readonly canSeeFills = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_PHARMACIST',
  ]);

  patient = signal<PatientResponse | null>(null);
  startDate = '';
  endDate = '';

  timeline = signal<MedicationTimelineResponse | null>(null);
  timelineLoading = signal(false);
  timelineError = signal(false);

  fills = signal<PharmacyFillResponse[]>([]);
  fillsLoading = signal(false);

  showFillModal = signal(false);
  editingFillId = signal<string | null>(null);
  fillSaving = signal(false);
  fillForm: PharmacyFillRequest = this.emptyFillForm();

  readonly severityOrder: InteractionSeverity[] = [
    'CONTRAINDICATED',
    'MAJOR',
    'MODERATE',
    'MINOR',
    'UNKNOWN',
  ];

  /** Interactions sorted most-severe first. */
  readonly sortedInteractions = computed<DrugInteraction[]>(() => {
    const interactions = this.timeline()?.detectedInteractions ?? [];
    return [...interactions].sort(
      (a, b) =>
        this.severityOrder.indexOf(a.severity ?? 'UNKNOWN') -
        this.severityOrder.indexOf(b.severity ?? 'UNKNOWN'),
    );
  });

  ngOnInit(): void {
    this.hospitalId = this.roleContext.effectiveHospitalIdForRequest();
  }

  /**
   * E9 #61 — provenance on the timeline row: the hospital that prescribed or
   * dispensed is on every row, and one from another hospital is marked
   * structurally. Compared on the id, never the name; no id means local.
   */
  isForeignRow(row: { hospitalId?: string }): boolean {
    return !!row.hospitalId && !!this.hospitalId && row.hospitalId !== this.hospitalId;
  }

  private todayIso(): string {
    const d = new Date();
    const pad = (n: number): string => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  }

  onPatientPicked(p: PatientResponse | null): void {
    this.patient.set(p);
    this.timeline.set(null);
    this.timelineError.set(false);
    this.fills.set([]);
    if (p) {
      this.readTimeline();
    }
  }

  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  load(): void {
    if (refuseInvalidDates(this.host?.nativeElement.querySelector('.range-picker'))) return;
    this.readTimeline();
  }

  /** The timeline of the patient picked, for the period held, unchecked: a draft never applied to the former patient's list is no reason to keep that list under the new patient. */
  readTimeline(): void {
    const patient = this.patient();
    if (!patient || !this.hospitalId) return;
    const hospitalId = this.hospitalId;
    this.timelineLoading.set(true);
    this.timelineError.set(false);
    this.timelineService
      .timeline(patient.id, hospitalId, this.startDate || undefined, this.endDate || undefined)
      .subscribe({
        next: (timeline) => {
          this.timeline.set(timeline);
          this.timelineLoading.set(false);
        },
        error: () => {
          this.timeline.set(null);
          this.timelineError.set(true);
          this.timelineLoading.set(false);
          this.toast.error(this.translate.instant('MED_TIMELINE.LOAD_ERROR'));
        },
      });
    if (this.canSeeFills) {
      this.fillsLoading.set(true);
      this.timelineService.fillsForPatient(patient.id, hospitalId).subscribe({
        next: (fills) => {
          this.fills.set(fills ?? []);
          this.fillsLoading.set(false);
        },
        error: () => {
          this.fills.set([]);
          this.fillsLoading.set(false);
          this.toast.error(this.translate.instant('MED_TIMELINE.FILLS_LOAD_ERROR'));
        },
      });
    }
  }

  severityClass(severity: InteractionSeverity | undefined): string {
    switch (severity) {
      case 'CONTRAINDICATED':
      case 'MAJOR':
        return 'sev-badge sev-high';
      case 'MODERATE':
        return 'sev-badge sev-mid';
      case 'MINOR':
        return 'sev-badge sev-low';
      default:
        return 'sev-badge';
    }
  }

  entryTypeClass(entry: MedicationTimelineEntry): string {
    return entry.entryType === 'PHARMACY_FILL' ? 'type-badge type-fill' : 'type-badge type-rx';
  }

  /* ── Fill recording ── */

  emptyFillForm(): PharmacyFillRequest {
    return {
      patientId: '',
      hospitalId: '',
      medicationName: '',
      fillDate: this.todayIso(),
      refillNumber: 0,
    };
  }

  openRecordFill(): void {
    const patient = this.patient();
    if (!patient) return;
    this.fillForm = {
      ...this.emptyFillForm(),
      patientId: patient.id,
      hospitalId: this.hospitalId ?? '',
    };
    this.editingFillId.set(null);
    this.showFillModal.set(true);
  }

  openEditFill(fill: PharmacyFillResponse): void {
    // PUT is a full replace — round-trip the complete record.
    this.fillForm = {
      ...fill,
      patientId: fill.patientId,
      hospitalId: fill.hospitalId,
      medicationName: fill.medicationName ?? '',
      fillDate: fill.fillDate ?? this.todayIso(),
    };
    this.editingFillId.set(fill.id);
    this.showFillModal.set(true);
  }

  closeFillModal(): void {
    this.showFillModal.set(false);
  }

  submitFill(): void {
    const form = this.fillForm;
    if (!form.medicationName.trim() || !form.fillDate) {
      // QA D1358: name the blank fields, not a fixed list.
      this.toast.error(
        missingRequiredMessage(this.translate, [
          { labelKey: 'MED_TIMELINE.MEDICATION', value: form.medicationName.trim() },
          { labelKey: 'MED_TIMELINE.FILL_DATE', value: form.fillDate },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED'),
      );
      return;
    }
    this.fillSaving.set(true);
    const editingId = this.editingFillId();
    const op = editingId
      ? this.timelineService.updateFill(editingId, form)
      : this.timelineService.createFill(form);
    op.subscribe({
      next: (saved) => {
        this.toast.success(
          this.translate.instant(
            editingId ? 'MED_TIMELINE.FILL_UPDATED' : 'MED_TIMELINE.FILL_CREATED',
          ),
        );
        this.fillSaving.set(false);
        this.closeFillModal();
        // Patch the fills list in place; the timeline is server-computed
        // (overlaps/interactions), so refetch only that.
        this.fills.update((list) =>
          editingId ? list.map((f) => (f.id === saved.id ? saved : f)) : [saved, ...list],
        );
        this.reloadTimelineOnly();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('MED_TIMELINE.FILL_SAVE_ERROR'),
        );
        this.fillSaving.set(false);
      },
    });
  }

  private reloadTimelineOnly(): void {
    const patient = this.patient();
    if (!patient || !this.hospitalId) return;
    this.timelineLoading.set(true);
    this.timelineService
      .timeline(patient.id, this.hospitalId, this.startDate || undefined, this.endDate || undefined)
      .subscribe({
        next: (timeline) => {
          this.timeline.set(timeline);
          this.timelineLoading.set(false);
        },
        error: () => {
          this.timelineError.set(true);
          this.timelineLoading.set(false);
        },
      });
  }
}
