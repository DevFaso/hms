import { DateTimePipe } from '../pipes/date-time.pipe';
import {
  ChangeDetectionStrategy,
  Component,
  OnChanges,
  OnDestroy,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { TranslateModule } from '@ngx-translate/core';
import { Observable, Subscription } from 'rxjs';

import {
  AllergySeverity,
  PatientSafetySummary,
  StoryboardService,
} from '../../services/storyboard.service';
import { EnumLabelPipe } from '../pipes/enum-label.pipe';
import { KeyLabelPipe } from '../pipes/key-label.pipe';
import { ServerTimePipe } from '../pipes/server-time.pipe';
import { serverDateOrInstant } from '../date-utils';
import { BloodGroupStatusComponent } from '../blood-group-status/blood-group-status.component';
import { hasBloodGroupContent } from '../blood-group-status/blood-group-status';
import { BloodRequestLinkComponent } from '../blood-request-link/blood-request-link.component';
import { LocalDayService } from '../local-day.service';

type LoadState = 'loading' | 'ready' | 'error' | 'hidden';

const SEVERE: ReadonlySet<AllergySeverity> = new Set(['SEVERE', 'LIFE_THREATENING']);

/**
 * QA r70 D3220 (owner priority): the patient-safety header of every clinical screen. The blood group was recorded
 * on the chart and appeared nowhere a clinical decision is made (the consultation, the nurse station, the lab,
 * pharmacy dispensing, the discharge). One component, so a screen cannot show the identity and forget the group:
 * name, age, sex, latest weight (dated), blood group (always labelled, « Non renseigné » when none) and the
 * allergies.
 *
 * <p>It reads the storyboard ({@code GET /patients/:id/storyboard}), which the server opens to the clinical roles
 * only (doctor, nurse, midwife, pharmacist, lab) and refuses to the front desk (RCPT-CLIN: the blood group is a
 * clinical field). A refused read renders nothing, so a non-clinical viewer of a shared screen sees no empty
 * band; any other failure says the header is unavailable, never a silent gap.
 *
 * <p>R116-RT1-M1: with {@link dispensePrescriptionId} it reads the dispense form's strip instead, which the
 * server opens to every dispensing role: age, sex, weight and allergies, with no name and no blood group. The
 * reader is about to hand a medicine over, so a refused read says so there instead of hiding.
 *
 * <p>`patient-safety-header.test.mjs` keeps it on every clinical screen and keeps the blood group in it.
 */
@Component({
  selector: 'app-patient-safety-header',
  standalone: true,
  imports: [
    DateTimePipe,
    DecimalPipe,
    TranslateModule,
    EnumLabelPipe,
    KeyLabelPipe,
    ServerTimePipe,
    BloodGroupStatusComponent,
    BloodRequestLinkComponent,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './patient-safety-header.component.html',
  styleUrl: './patient-safety-header.component.scss',
})
export class PatientSafetyHeaderComponent implements OnChanges, OnDestroy {
  readonly patientId = input<string | null | undefined>(null);
  readonly hospitalId = input<string | null | undefined>(null);
  /** Hide the name line where the host already shows the patient's name prominently. */
  readonly nameLabel = input('');
  readonly showName = input<boolean>(true);
  /**
   * QA D3220: « Demander du sang » beside the blood group, on the cards where bleeding is watched (labour and
   * delivery, post-partum) and where the prescriber writes orders. Off on the other screens.
   */
  readonly bloodRequest = input<boolean>(false);
  /** The order being filled, on the dispense form of a role that does not read the chart. */
  readonly dispensePrescriptionId = input<string | null | undefined>(null);
  /** QA D4950: a flag from another hospital is not « missing » even with no group here. */
  protected readonly hasBloodGroupContent = hasBloodGroupContent;

  protected readonly state = signal<LoadState>('loading');
  protected readonly summary = signal<PatientSafetySummary | null>(null);

  protected readonly patient = computed(() => this.summary()?.patient ?? null);
  protected readonly allergies = computed(() => this.summary()?.allergies ?? []);
  /**
   * QA R116-P5-04: other hospitals' records are withheld from this read: no « none recorded » statement (allergies,
   * blood group, weight) is made as if nothing existed elsewhere.
   */
  protected readonly withheld = computed(
    () => !!this.summary()?.allergiesWithheld || !!this.summary()?.recordsWithheld,
  );
  protected readonly hasSevereAllergy = computed(() =>
    this.allergies().some((a) => !!a.severity && SEVERE.has(a.severity)),
  );
  /** Under a year: months, which is what a child's dose is read against. */
  protected readonly age = computed(() => {
    // A baby's age in months moves with the calendar, not only with the record (review of #1686).
    this.localDay.today();
    const p = this.patient();
    if (!p) return null;
    if (p.ageYears != null && p.ageYears >= 1) {
      return { key: 'PATIENT_SAFETY.AGE_YEARS', n: p.ageYears };
    }
    if (p.dateOfBirth) {
      const born = serverDateOrInstant(p.dateOfBirth);
      if (!Number.isNaN(born.getTime())) {
        const now = new Date();
        const months =
          (now.getFullYear() - born.getFullYear()) * 12 + (now.getMonth() - born.getMonth());
        return { key: 'PATIENT_SAFETY.AGE_MONTHS', n: Math.max(0, months) };
      }
    }
    // QA D4114 (r81): a baby with no date of birth read « 0 ans »; under a year with no date, no age is shown.
    return p.ageYears != null && p.ageYears >= 1
      ? { key: 'PATIENT_SAFETY.AGE_YEARS', n: p.ageYears }
      : null;
  });

  private readonly storyboard = inject(StoryboardService);
  private readonly localDay = inject(LocalDayService);
  private inFlight?: Subscription;

  ngOnChanges(): void {
    this.inFlight?.unsubscribe();
    const id = this.patientId();
    if (!id) {
      this.summary.set(null);
      this.state.set('hidden');
      return;
    }
    this.state.set('loading');
    // One read per patient; a stale answer for the previous patient is dropped with its subscription.
    const prescriptionId = this.dispensePrescriptionId();
    const read: Observable<PatientSafetySummary> = prescriptionId
      ? this.storyboard.getDispenseStrip(prescriptionId, id)
      : this.storyboard.getStoryboard(id, this.hospitalId() ?? undefined);
    this.inFlight = read.subscribe({
      next: (s) => {
        this.summary.set(s ?? null);
        this.state.set(s ? 'ready' : 'error');
      },
      error: (err: unknown) => {
        this.summary.set(null);
        const status = err instanceof HttpErrorResponse ? err.status : 0;
        // Refused (a non-clinical role): nothing to show, and nothing to apologise for.
        this.state.set(status === 403 && !prescriptionId ? 'hidden' : 'error');
      },
    });
  }

  ngOnDestroy(): void {
    this.inFlight?.unsubscribe();
  }

  protected isSevere(severity?: AllergySeverity | null): boolean {
    return !!severity && SEVERE.has(severity);
  }
}
