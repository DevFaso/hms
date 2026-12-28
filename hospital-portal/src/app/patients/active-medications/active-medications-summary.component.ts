import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  Input,
  OnChanges,
  computed,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe } from '@ngx-translate/core';
import { Subscription } from 'rxjs';
import { RoleContextService } from '../../core/role-context.service';
import { ChartReviewMedication, ChartReviewService } from '../../services/chart-review.service';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { FrequencyLabelPipe } from '../../shared/pipes/frequency-label.pipe';
import { MedicationLinePipe } from '../../shared/pipes/medication-line.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { SourceHospitalChipComponent } from '../../shared/source-hospital-chip/source-hospital-chip.component';
import { mixesHospitals } from '../../shared/source-hospital-chip/mixes-hospitals';
import { CHART_REVIEW_VIEW_ROLES, isFrontDeskOnly } from '../patient-chart/chart-access';
import { isActiveMedication } from './active-medications';
import { HospitalDayService } from '../../shared/hospital-day.service';

/** The largest page the chart review serves (ChartReviewServiceImpl.MAX_LIMIT). */
const PAGE = 100;

/**
 * QA R96-N5: the medications the patient is on now, in the record's clinical summary. Read from
 * the chart review's medications (the list its own tab shows), with the record's hospital.
 *
 * QA J125-04: the list follows the patient across hospitals, so a line prescribed at another
 * hospital names it (the chart review's own chip); the same medicine prescribed at three hospitals
 * read as three identical lines. When the lines come from more than one hospital, the reader's own
 * are named too. `scripts/chart-row-source.test.mjs` keeps the chip on the list.
 *
 * Clinical content: shown to the roles that read the chart review, never to the front desk. The
 * component holds that rule itself, so a page that embeds it cannot show it more widely.
 */
@Component({
  selector: 'app-active-medications-summary',
  standalone: true,
  imports: [
    TranslatePipe,
    ServerTimePipe,
    DateTimePipe,
    FrequencyLabelPipe,
    MedicationLinePipe,
    SourceHospitalChipComponent,
  ],
  templateUrl: './active-medications-summary.component.html',
  styleUrl: './active-medications-summary.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ActiveMedicationsSummaryComponent implements OnChanges {
  @Input({ required: true }) patientId!: string;
  /** The record's hospital; absent for staff, whose requests carry their own. */
  @Input() hospitalId?: string | null;
  /**
   * QA R116-P5-04: other hospitals' records are withheld from this chart (the patient opted out): an empty list
   * says « none at this hospital, the list may be incomplete », never « no current medication ».
   */
  @Input() withheld = false;

  private readonly service = inject(ChartReviewService);
  private readonly roleContext = inject(RoleContextService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly hospitalDay = inject(HospitalDayService);

  readonly canRead =
    this.roleContext.hasAnyActiveRole(CHART_REVIEW_VIEW_ROLES) &&
    !isFrontDeskOnly((roles) => this.roleContext.hasAnyActiveRole(roles));

  readonly state = signal<'loading' | 'ready' | 'failed'>('loading');
  /** Every medication the chart review answered, in force or not. */
  private readonly read = signal<ChartReviewMedication[]>([]);
  /**
   * The ones the patient is on now. A `computed`, not a list filtered once on arrival:
   * `isActiveMedication` judges the treatment's end on the hospital's calendar
   * (`displayTimeZone`), and the hospital's zone can arrive after the chart review did
   * (QA Low 2026-12-16); the summary follows it. It also reads the hospital's day (review of
   * #1686): a chart left open past the hospital's midnight drops a course that ended yesterday.
   */
  readonly medications = computed(() => {
    this.hospitalDay.today();
    return this.read().filter((m) => isActiveMedication(m));
  });
  /**
   * QA J125-04: the hospital the reader acts at; its own lines carry no hospital. Never the hospital
   * the read was scoped to (review of #1922): a platform administrator with no hospital selected reads
   * with the patient's registration hospital, and its lines would then lose their hospital.
   */
  readonly readerHospitalId = computed(
    () => this.roleContext.effectiveHospitalIdForRequest() ?? null,
  );
  /** The lines shown come from more than one hospital: each names its own, the reader's included. */
  readonly mixed = computed(() => mixesHospitals(this.medications()));
  /** The patient has more prescriptions than one page: older ones were not looked at. */
  readonly partial = signal(false);

  private request?: Subscription;

  ngOnChanges(): void {
    this.load();
  }

  load(): void {
    this.request?.unsubscribe();
    this.read.set([]);
    this.partial.set(false);
    if (!this.canRead || !this.patientId) return;
    this.state.set('loading');
    this.request = this.service
      .getChartReview(this.patientId, this.hospitalId ?? undefined, PAGE, 'MEDICATIONS')
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (chart) => {
          const all = chart?.medications ?? [];
          this.read.set(all);
          this.partial.set((chart?.totals?.medications ?? all.length) > all.length);
          this.state.set('ready');
        },
        error: () => this.state.set('failed'),
      });
  }
}
