import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import {
  Component,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';

import { RouterModule } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  LabInstrumentService,
  LabInstrumentResponse,
  LabInstrumentRequest,
} from '../../services/lab-instrument.service';
import { AuthService } from '../../auth/auth.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { ToastService } from '../../core/toast.service';
import { labelledRefusalReason, refusalReason } from '../../shared/refusal-reason';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
/**
 * QA D1193 (round 22): a field the server refuses is named with its label, not
 * shown as the bare constraint ("ne doit pas être vide").
 */
const SAVE_FIELD_LABELS: Readonly<Record<string, string>> = {
  name: 'LAB_INSTRUMENTS.NAME',
  serialNumber: 'LAB_INSTRUMENTS.SERIAL',
  manufacturer: 'LAB_INSTRUMENTS.MANUFACTURER',
  modelNumber: 'LAB_INSTRUMENTS.MODEL',
  notes: 'LAB_INSTRUMENTS.NOTES',
  installationDate: 'LAB_INSTRUMENTS.INSTALLATION_DATE',
  lastCalibrationDate: 'LAB_INSTRUMENTS.LAST_CALIBRATION_DATE',
  nextCalibrationDate: 'LAB_INSTRUMENTS.NEXT_CALIBRATION_DATE',
  lastMaintenanceDate: 'LAB_INSTRUMENTS.LAST_MAINTENANCE_DATE',
  nextMaintenanceDate: 'LAB_INSTRUMENTS.NEXT_MAINTENANCE_DATE',
};

/** QA D4153: the dates of an instrument the form edits. */
const INSTRUMENT_DATE_FIELDS = [
  'installationDate',
  'lastCalibrationDate',
  'nextCalibrationDate',
  'lastMaintenanceDate',
  'nextMaintenanceDate',
] as const;

@Component({
  selector: 'app-lab-instruments',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    RouterModule,
    FormsModule,
    TranslateModule,
  ],
  templateUrl: './lab-instruments.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './lab-instruments.scss',
})
export class LabInstrumentsComponent implements OnInit {
  private readonly instrumentService = inject(LabInstrumentService);
  private readonly auth = inject(AuthService);
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  /** QA D1229: the in-app confirmation, never the browser's. */
  private readonly confirmService = inject(ConfirmService);

  loading = signal(true);
  error = signal<string | null>(null);
  instruments = signal<LabInstrumentResponse[]>([]);
  totalElements = signal(0);
  /** QA D4314: also list the deactivated instruments, to reactivate one. */
  showInactive = signal(false);

  /** Whether user can create/edit/delete instruments. */
  canManage = computed(() => {
    const roles = this.auth.getRoles();
    return (
      roles.includes('ROLE_SUPER_ADMIN') ||
      roles.includes('ROLE_HOSPITAL_ADMIN') ||
      roles.includes('ROLE_LAB_DIRECTOR') ||
      roles.includes('ROLE_LAB_MANAGER')
    );
  });

  /**
   * r96: the register is read by the administrators and the laboratory; adding, editing,
   * deactivating or reactivating an analyser needs a role held at the hospital (the server decides).
   */
  canChange = computed(() => this.capabilities.canWrite('labQualityWrite') && this.canManage());

  showForm = signal(false);
  editingId = signal<string | null>(null);
  saving = signal(false);

  form: LabInstrumentRequest = this.emptyForm();

  ngOnInit(): void {
    this.loadInstruments();
  }

  loadInstruments(): void {
    // Opening the page and Refresh also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const hospitalId = this.auth.getHospitalId();
    if (!hospitalId) {
      this.error.set(this.translate.instant('LAB_INSTRUMENTS.NO_HOSPITAL'));
      this.loading.set(false);
      return;
    }

    this.loading.set(true);
    this.error.set(null);

    this.instrumentService
      .getInstruments(hospitalId, undefined, undefined, this.showInactive())
      .subscribe({
        next: (page) => {
          this.instruments.set(page.content ?? []);
          this.totalElements.set(page.totalElements ?? 0);
          this.loading.set(false);
        },
        error: (err) => {
          console.error('Failed to load instruments', err);
          this.error.set(this.translate.instant('LAB_INSTRUMENTS.LOAD_ERROR'));
          this.loading.set(false);
        },
      });
  }

  /**
   * The server computes calibrationOverdue from the next calibration date. It is a warning, never a
   * block: the instrument stays usable. It is shown on an instrument still in service; a retired or
   * out-of-service one is not waiting for a calibration.
   */
  calibrationWarning(instrument: LabInstrumentResponse): boolean {
    return (
      instrument.calibrationOverdue === true &&
      instrument.active !== false &&
      instrument.status !== 'RETIRED' &&
      instrument.status !== 'OUT_OF_SERVICE'
    );
  }

  anyCalibrationWarning(): boolean {
    return this.instruments().some((instrument) => this.calibrationWarning(instrument));
  }

  /** The instrument open in the form is overdue for calibration, as last loaded. */
  editingCalibrationOverdue(): boolean {
    const id = this.editingId();
    return (
      id !== null &&
      this.instruments().some(
        (instrument) => instrument.id === id && this.calibrationWarning(instrument),
      )
    );
  }

  openCreate(): void {
    if (!this.canChange()) return;
    this.form = this.emptyForm();
    this.editingId.set(null);
    this.showForm.set(true);
  }

  openEdit(instrument: LabInstrumentResponse): void {
    if (!this.canChange()) return;
    this.form = {
      name: instrument.name,
      manufacturer: instrument.manufacturer,
      modelNumber: instrument.modelNumber,
      serialNumber: instrument.serialNumber,
      departmentId: instrument.departmentId,
      status: instrument.status,
      installationDate: instrument.installationDate,
      lastCalibrationDate: instrument.lastCalibrationDate,
      nextCalibrationDate: instrument.nextCalibrationDate,
      lastMaintenanceDate: instrument.lastMaintenanceDate,
      nextMaintenanceDate: instrument.nextMaintenanceDate,
      notes: instrument.notes,
    };
    this.editingId.set(instrument.id);
    this.showForm.set(true);
  }

  cancelForm(): void {
    this.showForm.set(false);
    this.editingId.set(null);
    this.form = this.emptyForm();
  }

  /**
   * QA D4153: the installation, calibration and maintenance dates are entered in the form. A date
   * field left or made empty is sent as no date, never as an empty string.
   */
  private datedForm(): LabInstrumentRequest {
    const body: LabInstrumentRequest = { ...this.form };
    for (const field of INSTRUMENT_DATE_FIELDS) {
      if (!body[field]) body[field] = undefined;
    }
    return body;
  }

  save(): void {
    if (!this.canChange()) return;
    const hospitalId = this.auth.getHospitalId();
    if (!hospitalId) return;
    this.saving.set(true);

    const id = this.editingId();
    const body = this.datedForm();
    const op = id
      ? this.instrumentService.updateInstrument(id, body)
      : this.instrumentService.createInstrument(hospitalId, body);

    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(id ? 'LAB_INSTRUMENTS.UPDATED' : 'LAB_INSTRUMENTS.CREATED'),
        );
        this.cancelForm();
        this.loadInstruments();
        this.saving.set(false);
      },
      error: (err) => {
        console.error('Save instrument failed', err);
        // QA D879: the server's reason (a duplicate serial number, a field
        // limit) is what the user needs; the generic text is the fallback.
        this.toast.error(
          labelledRefusalReason(err, this.translate, SAVE_FIELD_LABELS) ??
            this.translate.instant('LAB_INSTRUMENTS.SAVE_ERROR'),
        );
        this.saving.set(false);
      },
    });
  }

  toggleInactive(show: boolean): void {
    this.showInactive.set(show);
    this.loadInstruments();
  }

  /** QA D4314: a deactivated instrument comes back. */
  reactivate(instrument: LabInstrumentResponse): void {
    if (!this.canChange()) return;
    this.instrumentService.reactivateInstrument(instrument.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('LAB_INSTRUMENTS.REACTIVATED'));
        this.loadInstruments();
      },
      error: (err) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('LAB_INSTRUMENTS.REACTIVATE_ERROR'),
        ),
    });
  }

  async deactivate(instrument: LabInstrumentResponse): Promise<void> {
    if (!this.canChange()) return;
    if (!(await this.confirmService.ask({ titleKey: 'LAB_INSTRUMENTS.CONFIRM_DEACTIVATE' })))
      return;

    this.instrumentService.deactivateInstrument(instrument.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('LAB_INSTRUMENTS.DEACTIVATED'));
        this.loadInstruments();
      },
      error: (err) => {
        console.error('Deactivate instrument failed', err);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('LAB_INSTRUMENTS.DEACTIVATE_ERROR'),
        );
      },
    });
  }

  private emptyForm(): LabInstrumentRequest {
    return {
      name: '',
      serialNumber: '',
      manufacturer: '',
      modelNumber: '',
      status: 'ACTIVE',
    };
  }
}
