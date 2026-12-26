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
import { TranslateModule } from '@ngx-translate/core';
import { Subscription } from 'rxjs';
import { RoleContextService } from '../../core/role-context.service';
import { ChartReviewMedication, ChartReviewService } from '../../services/chart-review.service';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { FrequencyLabelPipe } from '../../shared/pipes/frequency-label.pipe';
import { MedicationLinePipe } from '../../shared/pipes/medication-line.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { CHART_REVIEW_VIEW_ROLES, isFrontDeskOnly } from '../patient-chart/chart-access';
import { isActiveMedication } from './active-medications';
import { HospitalDayService } from '../../shared/hospital-day.service';

/** The largest page the chart review serves (ChartReviewServiceImpl.MAX_LIMIT). */
const PAGE = 100;

/**
 * QA R96-N5: the medications the patient is on now, in the record's clinical summary. Read from
 * the chart review's medications (the list its own tab shows), with the record's hospital.
 *
 * Clinical content: shown to the roles that read the chart review, never to the front desk. The
 * component holds that rule itself, so a page that embeds it cannot show it more widely.
 */
@Component({
  selector: 'app-active-medications-summary',
  standalone: true,
  imports: [TranslateModule, ServerTimePipe, DateTimePipe, FrequencyLabelPipe, MedicationLinePipe],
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
