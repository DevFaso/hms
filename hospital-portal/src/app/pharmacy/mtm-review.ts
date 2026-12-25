import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { allRows } from '../shared/all-pages';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import {
  Component,
  DestroyRef,
  ElementRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';
import { PharmacyService, MtmReviewRequest, MtmReviewResponse } from '../services/pharmacy.service';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { PatientResponse } from '../services/patient.service';
import { RoleContextService } from '../core/role-context.service';
import { finalize } from 'rxjs';
import { hospitalDateString } from '../shared/hospital-clock';
import { LocalDayService } from '../shared/local-day.service';
import { refusalReason } from '../shared/refusal-reason';
import { InlineSubFormDirective } from '../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../shared/a11y/inline-discard-ask.component';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refuseFields } from '../shared/forms/invalid-fields';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
/**
 * P-09: MTM (Medication Therapy Management) review screen — pharmacist-led
 * chronic disease review, adherence counselling flag, polypharmacy alert,
 * intervention record. This is a foundation skeleton; the workflow integrates
 * with the existing retrospective timeline produced by MedicationHistoryService.
 */
/** The review field the form may refuse (QA D1306). */
const MTM_FIELD_IDS = ['mtmPatient'];

@Component({
  selector: 'app-mtm-review',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    DateFieldDirective,
    DateTimePipe,
    SubmitGuardDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    EnumLabelPipe,
    PatientPickerComponent,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
  ],
  templateUrl: './mtm-review.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './mtm-review.scss',
})
export class MtmReviewComponent implements OnInit {
  private readonly destroyRef = inject(DestroyRef);
  private readonly svc = inject(PharmacyService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly translate = inject(TranslateService);
  private readonly clock = inject(LocalDayService);

  /**
   * QA D2120: a medication therapy review is the pharmacist's clinical act
   * (MtmReviewController gates it with ClinicalActor.holdsOwnRole on PHARMACIST);
   * a super-admin reads the reviews and never starts or edits one.
   */
  readonly canAct = this.roleContext.hasAnyActiveRole(['ROLE_PHARMACIST']);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  reviews = signal<MtmReviewResponse[]>([]);
  loading = signal(false);
  /** QA r117: the last read failed; said as such with a retry, never as an empty list. */
  readonly loadFailed = signal(false);
  /** Only the latest read's answer is applied; an older one landing late changes nothing. */
  private reviewsRequest = 0;
  /** The hospital the reviews on screen belong to; a failed read of another one drops them. */
  private reviewsHospital = '';
  saving = signal(false);

  // Form state
  showForm = signal(false);
  selectedReviewId: string | null = null;
  /** QA D886: the status of the review being edited, to offer only the moves the server allows. */
  editingStatus: string | null = null;
  form: MtmReviewRequest = this.emptyForm();
  /**
   * QA D900: the patient is picked by name or MRN at the pinned hospital, not
   * typed as a UUID. A review's patient is fixed once started (the server
   * ignores a changed one), so an edit shows who it is for instead.
   */
  readonly pickedPatient = signal<PatientResponse | null>(null);
  editingPatientLabel: string | null = null;
  /** The follow-up day the review held when its edit opened: the server lets it stand, even past. */
  private keptFollowUp = '';
  /**
   * QA D886: a follow-up is in the future; the picker stops before today. Review of #1687: read
   * live, at the hospital's day as the server judges it (`requireFollowUpNotInPast`), so a form
   * left open past midnight no longer offers yesterday; a kept earlier day stays allowed on edit.
   */
  get minFollowUp(): string {
    // A dependency on the shared clock: the page re-reads the bound when the day moves.
    this.clock.today();
    const today = hospitalDateString();
    return this.keptFollowUp && this.keptFollowUp < today ? this.keptFollowUp : today;
  }

  ngOnInit(): void {
    this.loadReviews();
  }

  loadReviews(): void {
    // The route gate renders this page only with a hospital pinned; the null
    // check narrows the type and never falls back to another hospital.
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    const request = ++this.reviewsRequest;
    if (hospitalId == null) {
      this.reviews.set([]);
      this.loading.set(false);
      return;
    }
    this.loading.set(true);
    // QA D1347: every review (all pages), not the 50 newest.
    allRows((page, size) => this.svc.listMtmReviewsByHospital(hospitalId, page, size))
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => {
          if (request === this.reviewsRequest) this.loading.set(false);
        }),
      )
      .subscribe({
        next: (reviews) => {
          if (request !== this.reviewsRequest) return;
          this.reviews.set(reviews);
          this.reviewsHospital = hospitalId;
          this.loadFailed.set(false);
          this.loading.set(false);
        },
        error: () => {
          if (request !== this.reviewsRequest) return;
          // QA r117: the same hospital's reviews stay, marked as possibly out of date; another
          // hospital's go.
          if (hospitalId !== this.reviewsHospital) this.reviews.set([]);
          this.loadFailed.set(true);
          this.loading.set(false);
          this.toast.error(this.translate.instant('PHARMACY.MTM_LOAD_FAILED'));
        },
      });
  }

  openCreate(): void {
    this.selectedReviewId = null;
    this.editingStatus = null;
    this.keptFollowUp = '';
    this.form = this.emptyForm();
    this.form.hospitalId = this.roleContext.effectiveHospitalIdForRequest() ?? '';
    this.pickedPatient.set(null);
    this.editingPatientLabel = null;
    this.showForm.set(true);
  }

  onPatientPicked(patient: PatientResponse | null): void {
    this.pickedPatient.set(patient);
    this.form.patientId = patient?.id ?? '';
  }

  /** QA D900: "Name · MRN" for the list and the edit form; never the UUID. */
  patientLabel(review: MtmReviewResponse): string {
    const name = review.patientName?.trim();
    const mrn = review.patientMrn?.trim();
    if (name && mrn) return `${name} · ${mrn}`;
    return name || mrn || '—';
  }

  /**
   * QA D886: a COMPLETED review is closed (the server refuses any change), so
   * it is not offered for editing; a REFERRED one may only stay referred or be
   * completed.
   */
  canEdit(review: MtmReviewResponse): boolean {
    return this.canAct && review.status !== 'COMPLETED';
  }

  canChooseDraft(): boolean {
    return this.editingStatus !== 'REFERRED';
  }

  openEdit(review: MtmReviewResponse): void {
    if (!this.canEdit(review)) return;
    this.selectedReviewId = review.id;
    this.editingStatus = review.status;
    this.pickedPatient.set(null);
    this.editingPatientLabel = this.patientLabel(review);
    // A kept follow-up date that has since passed stays valid (the server does not re-judge it).
    this.keptFollowUp = review.followUpDate ?? '';
    this.form = {
      patientId: review.patientId,
      hospitalId: review.hospitalId,
      chronicConditionFocus: review.chronicConditionFocus,
      adherenceConcern: review.adherenceConcern,
      interventionSummary: review.interventionSummary,
      recommendedActions: review.recommendedActions,
      status: review.status,
      followUpDate: review.followUpDate,
    };
    this.showForm.set(true);
  }

  closeForm(): void {
    this.showForm.set(false);
    this.selectedReviewId = null;
  }

  submit(): void {
    const root = this.host.nativeElement;
    if (!this.form.patientId || !this.form.hospitalId) {
      // QA D1306 (round 28): a blank patient is marked; the hospital is the scope.
      const message = this.translate.instant('PHARMACY.MTM_PATIENT_HOSPITAL_REQUIRED');
      refuseFields(root, this.form.patientId ? [] : MTM_FIELD_IDS, MTM_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], MTM_FIELD_IDS, '');
    this.saving.set(true);
    const stream = this.selectedReviewId
      ? this.svc.updateMtmReview(this.selectedReviewId, this.form)
      : this.svc.startMtmReview(this.form);
    // load-failure-ok: a save; its refusal is said below, and the list is read again by loadReviews.
    stream.subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY.MTM_SAVED'));
        this.saving.set(false);
        this.closeForm();
        this.loadReviews();
      },
      error: (err) => {
        this.saving.set(false);
        this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.MTM_SAVE_FAILED'));
      },
    });
  }

  statusBadgeClass(status: string): string {
    switch (status) {
      case 'COMPLETED':
        return 'badge-success';
      case 'REFERRED':
        return 'badge-warning';
      default:
        return 'badge-info';
    }
  }

  private emptyForm(): MtmReviewRequest {
    return {
      patientId: '',
      hospitalId: '',
      chronicConditionFocus: '',
      adherenceConcern: false,
      interventionSummary: '',
      recommendedActions: '',
      status: 'DRAFT',
      followUpDate: '',
    };
  }
}
