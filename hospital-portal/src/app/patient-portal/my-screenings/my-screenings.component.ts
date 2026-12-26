import { PortalWriteDirective } from '../portal-write.directive';
import {
  Component,
  ElementRef,
  OnInit,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Subject, catchError, of, switchMap, tap } from 'rxjs';

import {
  ProAnswers,
  ProInstrumentView,
  ProScreeningService,
  ProSelfReportAvailable,
  ProSelfReportEntry,
} from '../../services/pro-screening.service';
import { ToastService } from '../../core/toast.service';
import {
  ProInstrumentFormComponent,
  unansweredItems,
} from '../../shared/pro-instrument-form/pro-instrument-form.component';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { refusalReason } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';

/** Must match `idPrefix` of the questionnaire in the template. */
const PRO_ID_PREFIX = 'my-pro';
/**
 * A mother answers her own mental-health screening (EPDS) from home while a
 * postpartum plan is open for her (Tier 2 item 47).
 *
 * Deliberately score-free. The backend never sends a total to this surface
 * and this page never computes one: a number without a conversation is not
 * something to hand a new mother at 3 a.m. What she sees afterwards is
 * whether her care team will follow up, and whether they were alerted
 * straight away.
 */
/** The first option of each item (of `only`, when given): where an unanswered item is marked. */
function itemIds(instrument: ProInstrumentView, only?: readonly number[]): string[] {
  return instrument.items
    .filter((item) => !only || only.includes(item.itemNo))
    .filter((item) => item.options.length > 0)
    .map((item) => `${PRO_ID_PREFIX}-item-${item.itemNo}-opt-${item.options[0].optionNo}`);
}

@Component({
  selector: 'app-my-screenings',
  standalone: true,
  imports: [
    PortalWriteDirective,
    DateTimePipe,
    SubmitGuardDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    ProInstrumentFormComponent,
  ],
  templateUrl: './my-screenings.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: ['./my-screenings.component.scss', '../patient-portal-pages.scss'],
})
export class MyScreeningsComponent implements OnInit {
  private readonly screenings = inject(ProScreeningService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  loading = signal(true);
  /**
   * Distinguished from "nothing available" on purpose: an empty list reads
   * as "no screening is open for you", which is the wrong thing to tell a
   * patient when the request simply failed.
   */
  failed = signal(false);
  /** QA D1212: the server's reason the read failed (a 4xx), when it gave one. */
  failureReason = signal<string | null>(null);
  available = signal<ProSelfReportAvailable[]>([]);
  history = signal<ProSelfReportEntry[]>([]);

  /* ── Answering ── */
  active = signal<ProSelfReportAvailable | null>(null);
  instrument = signal<ProInstrumentView | null>(null);
  instrumentLoading = signal(false);
  instrumentFailed = signal(false);
  answers = signal<ProAnswers>({});
  submitting = signal(false);
  language = '';

  /**
   * One pipeline for the instrument, keyed on (code, language): a language
   * switch cancels the request before it, so a slow first answer can never
   * overwrite the wording the mother chose. Cancelling clears the key so a
   * late response for a closed form is dropped too.
   */
  private readonly instrumentRequests = new Subject<{ code: string; language: string } | null>();

  constructor() {
    this.instrumentRequests
      .pipe(
        tap((request) => {
          this.instrumentLoading.set(request !== null);
          this.instrumentFailed.set(false);
        }),
        switchMap((request) =>
          request
            ? this.screenings
                .myInstrument(request.code, request.language || undefined)
                .pipe(catchError(() => of('failed' as const)))
            : of(null),
        ),
        takeUntilDestroyed(),
      )
      .subscribe((view) => {
        this.instrumentLoading.set(false);
        if (view === 'failed') {
          this.instrument.set(null);
          this.instrumentFailed.set(true);
          return;
        }
        this.instrument.set(view);
        if (view) this.language = view.language;
      });
  }

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.failed.set(false);
    this.screenings.myScreenings().subscribe({
      next: (report) => {
        this.available.set(report.available ?? []);
        this.history.set(report.history ?? []);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        this.failureReason.set(refusalReason(err));
        this.failed.set(true);
        this.loading.set(false);
      },
    });
  }

  start(instrument: ProSelfReportAvailable): void {
    this.active.set(instrument);
    this.answers.set({});
    this.language = this.translate.getCurrentLang() || '';
    this.instrumentRequests.next({ code: instrument.code, language: this.language });
  }

  cancel(): void {
    this.active.set(null);
    this.instrumentRequests.next(null);
  }

  changeLanguage(language: string): void {
    const active = this.active();
    if (!active) return;
    this.language = language;
    this.instrumentRequests.next({ code: active.code, language });
  }

  unanswered(): number[] {
    const instrument = this.instrument();
    return instrument ? unansweredItems(instrument, this.answers()) : [];
  }

  submit(): void {
    const instrument = this.instrument();
    if (!instrument) return;
    const missing = this.unanswered();
    const allItems = itemIds(instrument);
    if (missing.length > 0) {
      // QA D1306 (round 28): each unanswered item is marked, not only a toast.
      refuseFields(
        this.host.nativeElement,
        itemIds(instrument, missing),
        allItems,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.warning(this.translate.instant('PRO.INCOMPLETE', { items: missing.join(', ') }));
      return;
    }
    refuseFields(this.host.nativeElement, [], allItems, '');
    this.submitting.set(true);
    this.screenings
      .submitMine({
        instrumentCode: instrument.code,
        language: instrument.language,
        answers: this.answers(),
      })
      .subscribe({
        next: (entry) => {
          this.submitting.set(false);
          this.history.update((list) => [entry, ...list]);
          this.cancel();
          this.toast.success(this.translate.instant('PRO.MY.SUBMITTED'));
        },
        error: (err: unknown) => {
          this.toast.error(refusalReason(err) ?? this.translate.instant('PRO.MY.SUBMIT_ERROR'));
          this.submitting.set(false);
        },
      });
  }
}
