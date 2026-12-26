import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';

import { RouterLink } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { LabCorrectionBadgeComponent } from '../../lab/shared/lab-correction-badge.component';
import { DoctorResultQueueItem } from '../../services/dashboard.service';
import { HospitalScopeChipComponent } from '../../shared/hospital-scope-chip/hospital-scope-chip.component';
import { HospitalScopeHintComponent } from '../../shared/hospital-scope-chip/hospital-scope-hint.component';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { LabValuePipe } from '../../lab/shared/lab-value.pipe';
import { inHospitalZone } from '../../shared/hospital-clock';
import { clockTimeOptions } from '../../shared/i18n/app-locale';

/** QA D731 sibling: resultedAt is a zone-less UTC wall time. */
const SERVER_TIME = new ServerTimePipe();

const LOCALE_MAP: Record<string, string> = {
  en: 'en-US',
  fr: 'fr-FR',
  es: 'es-ES',
};

/**
 * QA D6001 (r94): a released result still waiting on its physician: not yet acknowledged. The panel lists only
 * these, under « Résultats à examiner »; a row the physician has acknowledged is reviewed and leaves it (the
 * in-basket copy of the queue keeps it, with its state).
 */
export function awaitsReview(item: DoctorResultQueueItem): boolean {
  return !item.acknowledged;
}

/**
 * QA D6001 (r94): the « Critique » rows of the panel, and the ONE rule the dashboard's « Résultats critiques à
 * examiner » tile counts by on the server (`ResultReviewServiceImpl.criticalAwaitingReview`): not acknowledged, and
 * graded CRITICAL or paged as critical with its read-back still owed. A paged result the queue grades ABNORMAL
 * still needs its physician, so it is listed (and counted) here, never under « Anormal ». The tile read 0 above
 * ten critical rows when it was counted by a query of its own.
 */
export function criticalAwaitingReview(item: DoctorResultQueueItem): boolean {
  return awaitsReview(item) && (item.readBackRequired === true || item.abnormalFlag === 'CRITICAL');
}

@Component({
  selector: 'app-doctor-results-panel',
  standalone: true,
  imports: [
    LabCorrectionBadgeComponent,
    RouterLink,
    TranslatePipe,
    HospitalScopeChipComponent,
    HospitalScopeHintComponent,
    LabValuePipe,
  ],
  templateUrl: './doctor-results-panel.html',
  styleUrl: './doctor-results-panel.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DoctorResultsPanelComponent {
  private readonly translate = inject(TranslateService);

  results = input<DoctorResultQueueItem[]>([]);
  /**
   * True when the last read of the review queue failed.
   *
   * The service no longer turns a failure into an empty array, because a 403
   * or an outage drawn as "nothing to review" is how a released result
   * reaches nobody — and this panel is the one most physicians actually look
   * at, so it needs the explicit state too, not just an empty list.
   */
  loadError = input(false);
  /**
   * A read is in flight.
   *
   * Without it, Retry cleared the error and left an empty `results` behind,
   * so the panel flipped to the green "all results reviewed" card for the
   * whole request window — the very rendering this state exists to prevent.
   * The same window opened on the first load of the page.
   */
  loading = input(false);
  /**
   * A hospital is in scope, so the queue could be read at all.
   *
   * `GET /me/results/review-queue` filters by the hospital the caller is
   * acting in and answers 404 when none resolves, so an unscoped physician —
   * or a super-admin in global view — must be shown the scope hint, not the
   * green "all results reviewed" card. That card over a queue that was never
   * read is how a released CRITICAL result reaches nobody.
   */
  scoped = input(true);
  /** Ids with an acknowledge in flight; their ✓ is disabled until it lands. */
  acknowledging = input<string[]>([]);
  patientSelected = output<string>();
  resultAcknowledged = output<string>();
  reloadRequested = output<void>();

  /** QA D6001 (r94): what is still to review; the sections and the header count read only these. */
  toReview = computed(() => this.results().filter(awaitsReview));
  criticalResults = computed(() => this.results().filter(criticalAwaitingReview));
  /**
   * Abnormal, plus anything this panel does not recognise.
   *
   * `ResultReviewServiceImpl.toQueueItem` collapses the flag to the
   * three-value family today, but a second producer of the DTO could send
   * something else — and with three exact matches such a row counted towards
   * the header badge while every section stayed empty, so the panel drew a
   * count above nothing at all (the "all reviewed" card is gated on a
   * zero-length list, so it did not appear either).
   *
   * The catch-all goes HERE, not in `normalResults`: a grade this panel
   * cannot read must never be presented to the ordering physician as normal.
   * The panel has three sections and no room for an "unknown" heading; the
   * in-basket copy of this queue, which has one, gives such a row its own.
   */
  abnormalResults = computed(() =>
    this.toReview().filter((r) => !criticalAwaitingReview(r) && r.abnormalFlag !== 'NORMAL'),
  );
  normalResults = computed(() =>
    this.toReview().filter((r) => !criticalAwaitingReview(r) && r.abnormalFlag === 'NORMAL'),
  );

  selectPatient(patientId: string): void {
    this.patientSelected.emit(patientId);
  }

  acknowledgeResult(resultId: string): void {
    this.resultAcknowledged.emit(resultId);
  }

  requestReload(): void {
    this.reloadRequested.emit();
  }

  formatDate(iso: string): string {
    if (!iso) return '';
    const d = new Date(SERVER_TIME.transform(iso));
    const lang = this.translate.getCurrentLang() || this.translate.getFallbackLang() || 'en';
    const locale = LOCALE_MAP[lang] ?? 'en-US';
    // 12-hour « 2:04 AM » for English; « 02:04 » for French and Spanish (QA Low 2026-12-16: « 2:04 »).
    return d.toLocaleTimeString(locale, inHospitalZone(clockTimeOptions(locale)));
  }
}
