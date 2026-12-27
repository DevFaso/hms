import { MinorReadOnlyService } from '../minor-read-only.service';
import { PortalWriteDirective } from '../portal-write.directive';
import {
  Component,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  PatientPortalService,
  PatientEducationItem,
  PatientEducationQuestion,
} from '../../services/patient-portal.service';
import { EDUCATION_QUESTIONS_UI } from '../../core/education-questions-ui';
import { ToastService } from '../../core/toast.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { DialogA11yDirective } from '../../shared/a11y/dialog-a11y.directive';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { refusalReason } from '../../shared/refusal-reason';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';

/** QA D1281: the ask-a-question dialog's required field. */
const ASK_TEXT_ID = 'askText';

type EducationTab = 'assigned' | 'completed' | 'questions';

@Component({
  selector: 'app-my-education',
  standalone: true,
  imports: [
    PortalWriteDirective,
    DateTimePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    EnumLabelPipe,
    TranslatePipe,
    DialogA11yDirective,
    SubmitGuardDirective,
  ],
  templateUrl: './my-education.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: ['./my-education.component.scss', '../patient-portal-pages.scss'],
})
export class MyEducationComponent implements OnInit {
  private readonly portal = inject(PatientPortalService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  /** Whether a patient can ask a question at all (core/education-questions-ui.ts). */
  readonly questionsUi = inject(EDUCATION_QUESTIONS_UI);

  items = signal<PatientEducationItem[]>([]);
  questions = signal<PatientEducationQuestion[]>([]);
  loading = signal(true);
  /** True only after a read that succeeded: « none » is said on that evidence alone. */
  questionsLoaded = signal(false);
  /** A read of the questions is under way (the first one, or a retry). */
  questionsLoading = signal(false);
  /**
   * Why the last read of the questions failed (the server's reason, else a generic sentence), or
   * null. Said on the tab, with a retry; a failed read is never shown as « none ». It is kept
   * while a retry is pending and cleared only by a read that succeeds, so the tab stays put.
   */
  questionsFailure = signal<string | null>(null);
  readonly questionsFailed = computed(() => this.questionsFailure() !== null);
  activeTab = signal<EducationTab>('assigned');

  /** Anything not yet finished — what the patient still needs to read. */
  readonly assigned = computed(() => this.items().filter((i) => !i.completedAt));
  readonly completed = computed(() => this.items().filter((i) => !!i.completedAt));
  /** Warning-sign material is safety content; surface it first. */
  readonly warningSigns = computed(() =>
    this.assigned().filter((i) => i.isWarningSignContent === true),
  );

  // ── Reader state ────────────────────────────────────────────────
  reading = signal<PatientEducationItem | null>(null);
  savingProgress = signal(false);

  // ── Question state ──────────────────────────────────────────────
  askTarget = signal<PatientEducationItem | null>(null);
  askText = '';
  askUrgent = false;
  askSubmitting = signal(false);

  ngOnInit(): void {
    this.load();
    // While asking is hidden, the « My questions » tab is shown only to a patient who already
    // has saved questions, so they are read up front; nobody else sees a tab they cannot fill.
    if (!this.questionsUi) this.loadQuestions();
  }

  /**
   * The questions tab: always while asking is offered; else when there is a history, or when
   * the history could not be read (the tab is then the place to retry, and it stays while the
   * retry is pending). Hidden only after a read that succeeded and found nothing.
   */
  readonly questionsTabShown = computed(
    () => this.questionsUi || this.questions().length > 0 || this.questionsFailed(),
  );

  private load(): void {
    this.loading.set(true);
    this.portal.getMyEducation().subscribe({
      next: (items) => {
        this.items.set(items);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  selectTab(tab: EducationTab): void {
    this.activeTab.set(tab);
    if (tab === 'questions' && !this.questionsLoaded()) this.loadQuestions();
  }

  loadQuestions(): void {
    if (this.questionsLoading()) return;
    this.questionsLoading.set(true);
    this.portal.getMyEducationQuestions().subscribe({
      next: (qs) => {
        this.questions.set(qs);
        this.questionsLoaded.set(true);
        this.questionsFailure.set(null);
        this.questionsLoading.set(false);
        // A read that found nothing hides the tab: do not leave the patient on a tab that is gone.
        if (this.activeTab() === 'questions' && !this.questionsTabShown()) {
          this.activeTab.set('assigned');
        }
      },
      error: (err) => {
        this.questionsFailure.set(
          refusalReason(err) ?? this.translate.instant('PORTAL.EDUCATION.QUESTIONS_LOAD_FAILED'),
        );
        this.questionsLoading.set(false);
      },
    });
  }

  // ── Reading ──────────────────────────────────────────────────────

  private readonly minorReadOnly = inject(MinorReadOnlyService);

  openReader(item: PatientEducationItem): void {
    this.reading.set(item);
    // Opening counts as starting: record it so staff can see engagement,
    // but never downgrade a resource the patient already finished.
    // QA D6403: a read-only minor's account records nothing (the server refuses the write).
    if (
      !this.minorReadOnly.readOnly() &&
      !item.completedAt &&
      (item.progressPercentage ?? 0) === 0
    ) {
      this.saveProgress(item, { progressPercentage: 1 }, false);
    }
  }

  closeReader(): void {
    this.reading.set(null);
  }

  markComplete(item: PatientEducationItem): void {
    this.saveProgress(item, { progressPercentage: 100 }, true);
  }

  confirmUnderstanding(item: PatientEducationItem): void {
    this.saveProgress(item, { progressPercentage: 100, confirmedUnderstanding: true }, true);
  }

  rate(item: PatientEducationItem, rating: number): void {
    this.saveProgress(item, { rating }, true);
  }

  private saveProgress(
    item: PatientEducationItem,
    update: Parameters<PatientPortalService['updateMyEducationProgress']>[1],
    notify: boolean,
  ): void {
    this.savingProgress.set(true);
    this.portal.updateMyEducationProgress(item.resourceId, update).subscribe({
      next: (updated) => {
        this.items.update((list) =>
          list.map((i) => (i.resourceId === updated.resourceId ? updated : i)),
        );
        if (this.reading()?.resourceId === updated.resourceId) {
          this.reading.set(updated);
        }
        this.savingProgress.set(false);
        if (notify) {
          this.toast.success(this.translate.instant('PORTAL.EDUCATION.SAVED'));
        }
      },
      error: (err: unknown) => {
        this.savingProgress.set(false);
        if (notify) {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PORTAL.EDUCATION.SAVE_FAILED'),
          );
        }
      },
    });
  }

  // ── Questions ────────────────────────────────────────────────────

  /**
   * QA D1130: the dialog's open state is its own signal. It was derived as
   * `askTarget() !== null`, and the general "Poser une question" opens with
   * no resource (`openAsk(null)`), so it never opened.
   */
  readonly askOpen = signal(false);

  openAsk(item: PatientEducationItem | null): void {
    if (!this.questionsUi) return;
    this.askTarget.set(item);
    this.askText = '';
    this.askUrgent = false;
    this.askOpen.set(true);
  }

  closeAsk(): void {
    this.askOpen.set(false);
    this.askTarget.set(null);
    this.askText = '';
  }

  /** QA D1281: why the question cannot be sent yet (the guard marks the field), or null. */
  questionRefusal(): string | null {
    if (this.askText.trim().length >= 5) return null;
    return this.translate.instant('PORTAL.EDUCATION.QUESTION_TOO_SHORT');
  }

  submitQuestion(): void {
    if (!this.questionsUi) return;
    const text = this.askText.trim();
    if (text.length < 5) {
      const message = this.translate.instant('PORTAL.EDUCATION.QUESTION_TOO_SHORT');
      refuseFields(this.host.nativeElement, [ASK_TEXT_ID], [ASK_TEXT_ID], message);
      this.toast.error(message);
      return;
    }
    this.askSubmitting.set(true);
    this.portal
      .submitMyEducationQuestion({
        resourceId: this.askTarget()?.resourceId,
        questionText: text,
        isUrgent: this.askUrgent,
      })
      .subscribe({
        next: (question) => {
          this.questions.update((list) => [question, ...list]);
          this.questionsLoaded.set(true);
          this.askSubmitting.set(false);
          this.closeAsk();
          this.toast.success(this.translate.instant('PORTAL.EDUCATION.QUESTION_SENT'));
        },
        error: (err: unknown) => {
          this.askSubmitting.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PORTAL.EDUCATION.QUESTION_FAILED'),
          );
        },
      });
  }

  /** Stars are 1-5; render as an array for the template. */
  readonly stars = [1, 2, 3, 4, 5];
}
