import { NumberEntryDirective } from '../../../shared/forms/number-entry.directive';
import {
  holdsUnreadableNumber,
  injectUnreadableNumberCheck,
} from '../../../shared/forms/number-entry';
import { DateTimePipe } from '../../../shared/pipes/date-time.pipe';
import { refusalReason } from '../../../shared/refusal-reason';
import {
  ChangeDetectorRef,
  Component,
  ElementRef,
  EventEmitter,
  Input,
  OnChanges,
  OnInit,
  Output,
  inject,
  signal,
  ChangeDetectionStrategy,
  DestroyRef,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  PatientPortalService,
  PortalAppointment,
  QuestionnaireDTO,
  QuestionnaireQuestion,
  PreCheckInRequest,
  QuestionnaireSubmission,
  PatientProfileDTO,
} from '../../../services/patient-portal.service';
import { ServerTimePipe } from '../../../shared/pipes/server-time.pipe';
import { ClockTimePipe } from '../../../shared/pipes/clock-time.pipe';
import { DialogA11yDirective } from '../../../shared/a11y/dialog-a11y.directive';

import { SubmitGuardDirective } from '../../../shared/forms/submit-guard.directive';
import { refuseFields } from '../../../shared/forms/invalid-fields';
import { isEmailAddress } from '../../../shared/forms/email-address';
import {
  PhoneFieldDirective,
  refuseInvalidPhones,
} from '../../../shared/forms/phone-field.directive';
import { isFacilityPhone } from '../../../shared/phone-number';
/** The e-mail field, marked when its address is refused (QA D1179 class). */
const EMAIL_FIELD_ID = 'email';
/** The details step's two phone inputs (QA D1289 class). */
const PHONE_FIELD_IDS = ['phone', 'ecPhone'];

@Component({
  selector: 'app-pre-checkin-form',
  standalone: true,
  imports: [
    NumberEntryDirective,
    DateTimePipe,
    PhoneFieldDirective,
    SubmitGuardDirective,
    ClockTimePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    DialogA11yDirective,
  ],
  templateUrl: './pre-checkin-form.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './pre-checkin-form.component.scss',
})
export class PreCheckinFormComponent implements OnInit, OnChanges {
  @Input() appointment: PortalAppointment | null = null;
  @Output() dismissed = new EventEmitter<void>();
  @Output() preCheckinCompleted = new EventEmitter<void>();

  private readonly portal = inject(PatientPortalService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly destroyRef = inject(DestroyRef);
  readonly currentContact = signal<PatientProfileDTO | null>(null);
  readonly contactLoadFailed = signal(false);
  readonly contactFailureReason = signal<string | null>(null);

  currentAddress(): string {
    const contact = this.currentContact();
    if (!contact) return '—';
    return (
      [
        contact.addressLine1,
        contact.addressLine2,
        contact.city,
        contact.state,
        contact.zipCode,
        contact.country,
      ]
        .map((part) => part?.trim())
        .filter(Boolean)
        .join(', ') ||
      contact.address?.trim() ||
      '—'
    );
  }

  // ── State ──────────────────────────────────────────────────────────
  step = signal<'demographics' | 'questionnaires' | 'review'>('demographics');
  saving = signal(false);
  errorMessage = signal<string | null>(null);
  successMessage = signal<string | null>(null);

  // ── Questionnaires ─────────────────────────────────────────────────
  questionnaires = signal<QuestionnaireDTO[]>([]);
  parsedQuestions = signal<Map<string, QuestionnaireQuestion[]>>(new Map());
  answers = signal<Map<string, Record<string, unknown>>>(new Map());

  // ── Demographics form ──────────────────────────────────────────────
  phoneNumber = '';
  email = '';
  addressLine1 = '';
  city = '';
  state = '';
  zipCode = '';
  emergencyContactName = '';
  emergencyContactPhone = '';
  emergencyContactRelationship = '';
  insuranceProvider = '';
  insuranceMemberId = '';
  insurancePlan = '';

  // ── Consent ────────────────────────────────────────────────────────
  consentAcknowledged = false;

  ngOnInit(): void {
    this.loadQuestionnaires();
    this.portal
      .getMyProfile()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (profile) => this.currentContact.set(profile),
        error: (err) => {
          this.contactFailureReason.set(refusalReason(err));
          this.contactLoadFailed.set(true);
        },
      });
  }

  ngOnChanges(): void {
    this.loadQuestionnaires();
  }

  private loadQuestionnaires(): void {
    if (!this.appointment) return;
    this.portal.getQuestionnairesForAppointment(this.appointment.id).subscribe({
      next: (qs) => {
        this.questionnaires.set(qs);
        const parsed = new Map<string, QuestionnaireQuestion[]>();
        const answersMap = new Map<string, Record<string, unknown>>();
        for (const q of qs) {
          try {
            const questions = JSON.parse(q.questions) as QuestionnaireQuestion[];
            parsed.set(q.id, questions);
            const defaultAnswers: Record<string, unknown> = {};
            for (const question of questions) {
              defaultAnswers[question.id] = question.type === 'YES_NO' ? false : '';
            }
            answersMap.set(q.id, defaultAnswers);
          } catch {
            parsed.set(q.id, []);
            answersMap.set(q.id, {});
          }
        }
        this.parsedQuestions.set(parsed);
        this.answers.set(answersMap);
      },
    });
  }

  goToStep(s: 'demographics' | 'questionnaires' | 'review'): void {
    // QA D1289 (round 27): the details step is not left with a phone number the
    // server refuses; the submit, two steps later, could no longer show it.
    if (
      this.step() === 'demographics' &&
      s !== 'demographics' &&
      refuseInvalidPhones(this.host.nativeElement)
    ) {
      return;
    }
    // QA R110 (R110-01 class): a numeric answer typed as text that is not a number ("1e") reads as an empty
    // value; it was kept as 0 and sent two steps later. The questionnaires step is not left with one.
    if (
      this.step() === 'questionnaires' &&
      s !== 'questionnaires' &&
      this.refuseUnreadableNumbers()
    ) {
      return;
    }
    this.step.set(s);
    this.errorMessage.set(null);
  }

  /**
   * A numeric answer as typed: a number, or the unanswered '' the form starts with when the field is empty
   * (it was kept as 0, the value of `+''`). Text that is not a number leaves the answer as it was: the field
   * keeps the text and is refused.
   */
  onNumberAnswer(questionnaireId: string, questionId: string, field: HTMLInputElement): void {
    if (holdsUnreadableNumber(field)) return;
    const raw = field.value.trim();
    this.onAnswerChange(questionnaireId, questionId, raw === '' ? '' : Number(raw));
  }

  get canSubmit(): boolean {
    return this.consentAcknowledged && !this.saving();
  }

  onAnswerChange(questionnaireId: string, questionId: string, value: unknown): void {
    const current = this.answers();
    const existing = current.get(questionnaireId);
    const qAnswers = existing ? { ...existing } : ({} as Record<string, unknown>);
    qAnswers[questionId] = value;
    const updated = new Map(current);
    updated.set(questionnaireId, qAnswers);
    this.answers.set(updated);
  }

  /** The phone inputs whose number the server would refuse, in reading order. */
  private badPhoneIds(): string[] {
    return [
      isFacilityPhone(this.phoneNumber) ? null : 'phone',
      isFacilityPhone(this.emergencyContactPhone) ? null : 'ecPhone',
    ].filter((id): id is string => id !== null);
  }

  submit(): void {
    if (!this.appointment || this.saving()) return;
    // QA D1289: a number that slipped past the details step goes back to it.
    if (!isFacilityPhone(this.phoneNumber) || !isFacilityPhone(this.emergencyContactPhone)) {
      const message = this.translate.instant('USERS.PHONE_INVALID');
      this.step.set('demographics');
      // QA D1306 (round 28): render the details step so the bad number is marked there.
      this.cdr.detectChanges();
      refuseFields(this.host.nativeElement, this.badPhoneIds(), PHONE_FIELD_IDS, message);
      this.errorMessage.set(message);
      return;
    }
    // QA D1179 class: a malformed address is refused on its field before anything is sent.
    const email = this.email.trim();
    if (email !== '' && !isEmailAddress(email)) {
      refuseFields(
        this.host.nativeElement,
        [EMAIL_FIELD_ID],
        [EMAIL_FIELD_ID],
        this.translate.instant('PRE_CHECKIN.EMAIL_INVALID'),
      );
      return;
    }
    refuseFields(this.host.nativeElement, [], [EMAIL_FIELD_ID], '');
    this.saving.set(true);
    this.errorMessage.set(null);

    const questionnaireResponses: QuestionnaireSubmission[] = [];
    for (const q of this.questionnaires()) {
      const qAnswers = this.answers().get(q.id);
      if (qAnswers && Object.keys(qAnswers).length > 0) {
        questionnaireResponses.push({
          questionnaireId: q.id,
          responses: JSON.stringify(qAnswers),
        });
      }
    }

    const dto: PreCheckInRequest = {
      appointmentId: this.appointment.id,
      phoneNumber: this.phoneNumber || undefined,
      email: email || undefined,
      addressLine1: this.addressLine1 || undefined,
      city: this.city || undefined,
      state: this.state || undefined,
      zipCode: this.zipCode || undefined,
      emergencyContactName: this.emergencyContactName || undefined,
      emergencyContactPhone: this.emergencyContactPhone || undefined,
      emergencyContactRelationship: this.emergencyContactRelationship || undefined,
      insuranceProvider: this.insuranceProvider || undefined,
      insuranceMemberId: this.insuranceMemberId || undefined,
      insurancePlan: this.insurancePlan || undefined,
      questionnaireResponses,
      consentAcknowledged: this.consentAcknowledged,
    };

    this.portal.submitPreCheckIn(this.appointment.id, dto).subscribe({
      next: () => {
        this.saving.set(false);
        this.successMessage.set(this.translate.instant('PRE_CHECKIN.SUCCESS'));
        setTimeout(() => this.preCheckinCompleted.emit(), 1500);
      },
      error: (err) => {
        this.saving.set(false);
        this.errorMessage.set(refusalReason(err) ?? this.translate.instant('PRE_CHECKIN.ERROR'));
      },
    });
  }

  close(): void {
    this.dismissed.emit();
  }

  trackByIndex(index: number): number {
    return index;
  }
}
