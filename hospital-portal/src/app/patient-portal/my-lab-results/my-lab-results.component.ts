import {
  Component,
  ElementRef,
  computed,
  OnInit,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslateModule } from '@ngx-translate/core';
import { LabCorrectionBadgeComponent } from '../../lab/shared/lab-correction-badge.component';
import {
  PatientPortalService,
  LabResultHistory,
  LabResultSummary,
} from '../../services/patient-portal.service';
import { LabResultPager } from '../lab-result-pager';
import { focusWhenRendered } from '../../shared/a11y/focus-when-rendered';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { localizeDecimals } from '../../shared/i18n/app-locale';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { labTrend, labTrendBeyondHistory } from './lab-range-trend';
import { PatientLabRangeBarComponent } from './patient-lab-range-bar.component';
import { PatientLabTrendComponent } from './patient-lab-trend.component';

@Component({
  selector: 'app-my-lab-results',
  standalone: true,
  imports: [
    DateTimePipe,
    LabCorrectionBadgeComponent,
    ServerTimePipe,
    CommonModule,
    EnumLabelPipe,
    TranslateModule,
    PatientLabRangeBarComponent,
    PatientLabTrendComponent,
  ],
  templateUrl: './my-lab-results.component.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrls: ['./my-lab-results.component.scss', '../patient-portal-pages.scss'],
})
export class MyLabResultsComponent implements OnInit {
  private readonly portal = inject(PatientPortalService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** QA D1213: every current result, page by page (see LabResultPager). */
  readonly pager = new LabResultPager((offset) => this.portal.getMyLabResultsPage(offset));
  /** QA D1399: the server's count of my results; null until it answered. */
  readonly labTotal = signal<number | null>(null);
  readonly results = this.pager.results;
  /** The server's reason the last read failed (a 4xx), when it gave one. */
  readonly failureReason = this.pager.failureReason;
  /** The first read only: a later page keeps the list on screen. */
  readonly loading = computed(() => this.pager.loading() && this.results().length === 0);
  /** The first read failed: the page says so (and why), never "no results". */
  readonly firstReadFailed = computed(() => this.pager.loadFailed() && this.results().length === 0);
  expandedId = signal<string | null>(null);

  /**
   * r95-m item 6: every result the patient can see, read once when a result is
   * first opened. A trend is drawn from all of them, never from the rows the
   * list happens to show. Null until that read ends; if it fails, the rows on
   * the page stand in for it.
   */
  private readonly history = signal<LabResultHistory | null>(null);
  private historyAsked = false;
  /** The trend that ends at the open result; null while the history is read, or with under two points. */
  readonly trend = computed(() => {
    const id = this.expandedId();
    const history = this.history();
    const open = id ? this.results().find((r) => r.id === id) : undefined;
    if (!open || !history || labTrendBeyondHistory(open, history)) return null;
    return labTrend(open, history.items);
  });
  /**
   * The history was cut short and the open result is older than what was
   * read: a note says its trend cannot be shown, rather than a partial one.
   */
  readonly trendTruncated = computed(() => {
    const id = this.expandedId();
    const history = this.history();
    const open = id ? this.results().find((r) => r.id === id) : undefined;
    return !!open && !open.isPending && !!history && labTrendBeyondHistory(open, history);
  });

  ngOnInit() {
    this.pager.reload();
    // A total that could not be read only hides the count: the rows still page.
    this.portal.getMyLabResultTotal().subscribe({
      next: (total) => this.labTotal.set(total),
      error: () => this.labTotal.set(null),
    });
  }

  /** Reads the first page again after it failed. */
  retry(): void {
    this.pager.reload();
  }

  /**
   * Shows the older results. When none are left the button goes, so the
   * keyboard moves to the first result just added (or, when the page added
   * nothing, the last one shown) rather than the page body.
   */
  loadMore(): void {
    this.pager.loadMore((fresh) => {
      if (this.pager.hasMore()) return;
      // The first row just added, or (a page that added nothing) the last row shown.
      const target = fresh[0] ?? this.results().at(-1);
      if (target) {
        focusWhenRendered(this.host.nativeElement, `[data-lab-id="${CSS.escape(target.id)}"]`);
      }
    });
  }

  toggleExpand(id: string): void {
    this.expandedId.set(this.expandedId() === id ? null : id);
    if (this.expandedId()) this.loadHistory();
  }

  private loadHistory(): void {
    if (this.historyAsked) return;
    this.historyAsked = true;
    this.portal.getAllMyLabResults().subscribe({
      next: (history) => this.history.set(history),
      // The rows shown stand in; they are a cut history when older ones remain to load.
      error: () => this.history.set({ items: this.results(), truncated: this.pager.hasMore() }),
    });
  }

  /**
   * Three states, not two: a result the lab has not released yet carries no
   * value at all, so drawing it with the "all clear" check beside an empty
   * value told the patient their test was normal before anyone had read it.
   */
  labIcon(lab: LabResultSummary): string {
    if (lab.isPending) return 'hourglass_top';
    if (lab.isUngraded) return 'info';
    return lab.isAbnormal ? 'warning' : 'check_circle';
  }

  labIconBackground(lab: LabResultSummary): string {
    if (lab.isPending) return '#fef3c7';
    if (lab.isUngraded) return '#eef2f7';
    return lab.isAbnormal ? '#fee2e2' : '#d1fae5';
  }

  labIconColor(lab: LabResultSummary): string {
    if (lab.isPending) return '#b45309';
    if (lab.isUngraded) return '#33415c';
    return lab.isAbnormal ? '#dc2626' : '#059669';
  }

  interpretation(lab: LabResultSummary): string {
    if (lab.isPending) return 'PORTAL.LAB_RESULTS.PENDING_INTERPRETATION';
    // Not compared with a range in its unit: "within normal limits" would be a claim nobody made.
    if (lab.isUngraded) return 'PORTAL.LAB_RESULTS.NOT_GRADED_RESULT';
    return lab.isAbnormal
      ? 'PORTAL.LAB_RESULTS.ABNORMAL_RESULT'
      : 'PORTAL.LAB_RESULTS.NORMAL_RESULT';
  }

  /** QA D344: a numeric result in the patient's notation ("7,9" in French). */
  displayResult(result: string | null | undefined): string {
    return localizeDecimals(result ?? '');
  }
}
