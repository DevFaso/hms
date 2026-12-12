import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import {
  Component,
  Input,
  Output,
  EventEmitter,
  OnChanges,
  SimpleChanges,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { CfaPipe } from '../../shared/pipes/cfa.pipe';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ReceptionService, FrontDeskPatientSnapshot } from '../reception.service';
import { ToastService } from '../../core/toast.service';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { refusalReason } from '../../shared/refusal-reason';

@Component({
  selector: 'app-patient-snapshot-drawer',
  standalone: true,
  imports: [
    DateTimePipe,
    ModalDialogDirective,
    ServerTimePipe,
    CfaPipe,
    CommonModule,
    FormsModule,
    TranslateModule,
  ],
  templateUrl: './patient-snapshot-drawer.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './patient-snapshot-drawer.component.scss',
})
export class PatientSnapshotDrawerComponent implements OnChanges {
  @Input() patientId: string | null = null;
  @Output() panelClosed = new EventEmitter<void>();
  /** QA R97-01: the self-pay declaration changed; the desk's insurance-problem lists are stale. */
  @Output() selfPayChanged = new EventEmitter<void>();

  private readonly receptionService = inject(ReceptionService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  snapshot = signal<FrontDeskPatientSnapshot | null>(null);
  loading = signal(false);
  error = signal<string | null>(null);

  // ── MVP 11: Eligibility attestation ──────────────────────────────────────
  showAttestModal = signal(false);
  attestNotes = signal('');
  attestSaving = signal(false);

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['patientId'] && this.patientId) {
      this.loadSnapshot(this.patientId);
    }
  }

  private loadSnapshot(patientId: string): void {
    this.loading.set(true);
    this.error.set(null);
    this.snapshot.set(null);
    this.receptionService.getPatientSnapshot(patientId).subscribe({
      next: (s) => {
        this.snapshot.set(s);
        this.loading.set(false);
      },
      error: () => {
        this.error.set(this.translate.instant('RECEPTION.LOAD_SNAPSHOT_FAILED'));
        this.loading.set(false);
      },
    });
  }

  /** QA R97-01: a declaration is being saved. */
  selfPaySaving = signal(false);

  /**
   * QA R97-01: « Sans assurance (paie lui-même) ». Declared, the patient leaves the insurance-problem
   * worklist; withdrawn, they are listed again. The server audits both.
   */
  setSelfPay(declared: boolean): void {
    const patientId = this.patientId;
    if (!patientId || this.selfPaySaving()) return;
    this.selfPaySaving.set(true);
    const call = declared
      ? this.receptionService.declareSelfPay(patientId)
      : this.receptionService.withdrawSelfPay(patientId);
    call.subscribe({
      next: () => {
        this.selfPaySaving.set(false);
        this.toast.success(
          this.translate.instant(declared ? 'R97.SELF_PAY.DECLARED' : 'R97.SELF_PAY.WITHDRAWN'),
        );
        this.selfPayChanged.emit();
        this.loadSnapshot(patientId);
      },
      error: (err: unknown) => {
        this.selfPaySaving.set(false);
        this.toast.error(refusalReason(err) ?? this.translate.instant('R97.SELF_PAY.FAILED'));
      },
    });
  }

  openAttestModal(): void {
    this.attestNotes.set('');
    this.showAttestModal.set(true);
  }

  submitAttestation(): void {
    const insuranceId = this.snapshot()?.insurance?.insuranceId;
    if (!insuranceId) {
      this.toast.error(this.translate.instant('RECEPTION.NO_INSURANCE_TO_ATTEST'));
      return;
    }
    this.attestSaving.set(true);
    this.receptionService.attestEligibility(insuranceId, this.attestNotes()).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('RECEPTION.ELIGIBILITY_VERIFIED_SUCCESS'));
        this.showAttestModal.set(false);
        this.attestSaving.set(false);
        if (this.patientId) this.loadSnapshot(this.patientId);
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('RECEPTION.ATTEST_FAILED'));
        this.attestSaving.set(false);
      },
    });
  }
}
