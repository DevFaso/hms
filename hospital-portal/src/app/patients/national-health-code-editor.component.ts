import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  EventEmitter,
  Input,
  OnChanges,
  OnDestroy,
  Output,
  SimpleChanges,
  effect,
  inject,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { PatientService } from '../services/patient.service';
import { RoleContextService } from '../core/role-context.service';
import { PATIENT_IDENTITY_EDIT_ROLES } from './patient-chart/chart-access';
import { focusFirstInvalid } from '../shared/forms/invalid-fields';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import {
  NATIONAL_HEALTH_CODE_MAX,
  NationalHealthCodeChange,
  NationalHealthCodeMatch,
  normalizedNationalHealthCode,
} from './national-health-code';

/**
 * The national health code of a patient record: optional free text. A code another patient of the
 * hospital already holds is never a link: the other record's identity is shown, and the person at the
 * desk either opens it or decides, with a reason, to save the code on this record too.
 *
 * The whole code lives only in this editor and is dropped when the patient or the scope changes.
 */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-national-health-code-editor',
  standalone: true,
  imports: [FormsModule, RouterLink, TranslatePipe, DateTimePipe, ServerTimePipe],
  template: `
    <div class="form-group">
      <label [for]="inputId">{{ 'NATIONAL_HEALTH_CODE.LABEL' | translate }}</label>
      @if (masked) {
        <p data-testid="national-health-code-masked">{{ masked }}</p>
      }
      @if (patientId && masked && canEditIdentity()) {
        <button type="button" class="btn-secondary" (click)="reveal()" [disabled]="busy">
          {{ 'NATIONAL_HEALTH_CODE.SHOW_FULL' | translate }}
        </button>
      }
      @if (masked && canEditIdentity()) {
        <button
          type="button"
          class="btn-secondary"
          data-testid="clear-national-health-code"
          (click)="change('')"
          [disabled]="busy"
        >
          {{ 'NATIONAL_HEALTH_CODE.CLEAR' | translate }}
        </button>
      }
      <input
        [id]="inputId"
        type="text"
        autocomplete="off"
        autocapitalize="characters"
        spellcheck="false"
        [attr.maxlength]="maxLength"
        [disabled]="!canEditIdentity()"
        [ngModel]="value"
        [ngModelOptions]="{ standalone: true }"
        (ngModelChange)="change($event)"
        [attr.aria-invalid]="errorKey || serverError ? true : null"
        [attr.aria-describedby]="inputId + '-help ' + inputId + '-error'"
      />
      <small [id]="inputId + '-help'">{{ 'NATIONAL_HEALTH_CODE.HINT' | translate }}</small>
      <p [id]="inputId + '-error'" class="field-error" role="alert">
        {{ errorKey ? (errorKey | translate) : serverError }}
      </p>
      @if (busy) {
        <p role="status">{{ 'NATIONAL_HEALTH_CODE.CHECKING' | translate }}</p>
      }
      @if (matches.length) {
        <div role="status" data-testid="national-health-code-matches">
          <p>{{ 'NATIONAL_HEALTH_CODE.EXISTS_HERE' | translate }}</p>
          <ul>
            @for (match of matches; track match.id) {
              <li>
                <a [routerLink]="['/patients', match.id]">
                  {{ match.lastName }} {{ match.firstName }}
                  @if (match.dateOfBirth) {
                    · {{ match.dateOfBirth | serverTime | dateTime: 'date' }}
                  }
                  @if (match.mrn) {
                    · {{ 'PATIENTS.MRN' | translate }} {{ match.mrn }}
                  }
                </a>
              </li>
            }
          </ul>
          <p>{{ 'NATIONAL_HEALTH_CODE.COMPARE' | translate }}</p>
          <label class="duplicate-choice">
            <input
              type="checkbox"
              [id]="inputId + '-override'"
              [attr.aria-invalid]="
                refusalKey === 'NATIONAL_HEALTH_CODE.CONFIRM_DUPLICATE' ? true : null
              "
              [attr.aria-describedby]="inputId + '-refusal'"
              [(ngModel)]="override"
              [ngModelOptions]="{ standalone: true }"
              (ngModelChange)="emit()"
            />
            <span>{{ 'NATIONAL_HEALTH_CODE.SAVE_ANYWAY' | translate }}</span>
          </label>
          <label class="duplicate-reason-label" [for]="inputId + '-reason'">{{
            'NATIONAL_HEALTH_CODE.REASON' | translate
          }}</label>
          <textarea
            [id]="inputId + '-reason'"
            [attr.aria-invalid]="
              refusalKey === 'NATIONAL_HEALTH_CODE.REASON_REQUIRED' ? true : null
            "
            [attr.aria-describedby]="inputId + '-refusal'"
            [(ngModel)]="reason"
            [ngModelOptions]="{ standalone: true }"
            maxlength="1000"
            (ngModelChange)="emit()"
          ></textarea>
        </div>
      }
      <p [id]="inputId + '-refusal'" class="field-error" role="alert">
        {{ refusalKey ? (refusalKey | translate) : '' }}
      </p>
    </div>
  `,
  styles: [
    `
      /* QA DF-05: the tick and the reason are two questions, each on its own line. */
      .duplicate-choice {
        display: flex;
        align-items: flex-start;
        gap: 0.5rem;
        margin: 0.75rem 0;
      }
      .duplicate-choice input {
        flex: none;
        width: auto;
        margin-top: 0.2rem;
      }
      .duplicate-reason-label {
        display: block;
        margin-bottom: 0.25rem;
      }
    `,
  ],
})
export class NationalHealthCodeEditorComponent implements OnChanges, OnDestroy {
  private readonly patients = inject(PatientService);
  private readonly roles = inject(RoleContextService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  constructor() {
    effect(() => {
      this.roles.effectiveHospitalIdForRequest();
      this.roles.hasAnyActiveRole(PATIENT_IDENTITY_EDIT_ROLES);
      this.reset();
    });
  }
  @Input() patientId?: string;
  @Input() masked?: string | null;
  @Input() scope: string | null = null;
  @Input() inputId = 'nationalHealthCode';
  @Input() serverError?: string | null;
  @Output() updated = new EventEmitter<NationalHealthCodeChange>();
  @Output() ready = new EventEmitter<boolean>();
  /** Room for the blanks a code is copied with; the server counts the code without them. */
  readonly maxLength = NATIONAL_HEALTH_CODE_MAX * 2;
  value = '';
  reason = '';
  override = false;
  busy = false;
  errorKey = '';
  /** Why the last save was refused, shown under the field until it is fixed. */
  refusalKey = '';
  matches: NationalHealthCodeMatch[] = [];
  private epoch = 0;
  private timer?: ReturnType<typeof setTimeout>;
  private touched = false;

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['patientId'] || changes['masked'] || changes['scope']) this.reset();
    // Another desk can save the same code after the check: ask again, so the other record is shown.
    if (changes['serverError']?.currentValue && this.touched && this.value) this.change(this.value);
  }

  canEditIdentity(): boolean {
    return this.roles.hasAnyActiveRole(PATIENT_IDENTITY_EDIT_ROLES);
  }

  ngOnDestroy(): void {
    this.epoch++;
    clearTimeout(this.timer);
    this.value = '';
    this.reason = '';
  }

  private reset(): void {
    this.epoch++;
    clearTimeout(this.timer);
    this.value = '';
    this.reason = '';
    this.override = false;
    this.matches = [];
    this.busy = false;
    this.errorKey = '';
    this.refusalKey = '';
    this.touched = false;
    this.updated.emit({});
    this.ready.emit(true);
  }

  change(value: string): void {
    this.value = value;
    this.touched = true;
    this.reason = '';
    this.override = false;
    this.matches = [];
    this.errorKey = '';
    this.refusalKey = '';
    const epoch = ++this.epoch;
    clearTimeout(this.timer);
    const canonical = normalizedNationalHealthCode(value);
    if (canonical === null) {
      this.busy = false;
      this.errorKey = 'NATIONAL_HEALTH_CODE.INVALID';
      this.ready.emit(false);
      this.updated.emit({});
      return;
    }
    if (!canonical) {
      this.busy = false;
      this.emit();
      return;
    }
    this.busy = true;
    this.ready.emit(false);
    this.timer = setTimeout(
      () =>
        this.patients.checkNationalHealthCode(canonical, this.patientId).subscribe({
          next: (warning) => {
            if (epoch !== this.epoch) return;
            this.busy = false;
            this.matches = Array.isArray(warning?.matches) ? warning.matches : [];
            this.emit();
          },
          error: () => {
            if (epoch !== this.epoch) return;
            this.busy = false;
            this.errorKey = 'NATIONAL_HEALTH_CODE.UNAVAILABLE';
            this.ready.emit(false);
          },
        }),
      300,
    );
  }

  emit(): void {
    const canonical = normalizedNationalHealthCode(this.value);
    const ready =
      !this.busy &&
      !this.errorKey &&
      canonical !== null &&
      (!this.matches.length || (this.override && this.reason.trim().length > 0));
    if (this.refusalKey) this.refusalKey = this.blockingKey() ?? '';
    this.ready.emit(ready);
    this.updated.emit(
      this.touched && ready
        ? {
            nationalHealthCode: canonical ?? '',
            allowNationalHealthCodeDuplicate: this.override,
            nationalHealthCodeDuplicateReason: this.reason.trim() || undefined,
          }
        : {},
    );
  }

  /** What still blocks saving, or null when the code is ready. */
  blockingKey(): string | null {
    if (this.busy) return 'NATIONAL_HEALTH_CODE.WAIT_CHECK';
    if (this.errorKey) return this.errorKey;
    if (normalizedNationalHealthCode(this.value) === null) return 'NATIONAL_HEALTH_CODE.INVALID';
    if (this.matches.length && !this.override) return 'NATIONAL_HEALTH_CODE.CONFIRM_DUPLICATE';
    if (this.matches.length && !this.reason.trim()) return 'NATIONAL_HEALTH_CODE.REASON_REQUIRED';
    return null;
  }

  /**
   * The form calls this when its save is refused because the code is not ready: the reason is shown
   * under the field, focus moves to the control to fix, and both are returned for the form's message.
   */
  refuseSubmit(): { key: string; fieldId: string } {
    const key = this.blockingKey() ?? 'NATIONAL_HEALTH_CODE.WAIT_CHECK';
    this.refusalKey = key;
    let fieldId = this.inputId;
    if (key === 'NATIONAL_HEALTH_CODE.CONFIRM_DUPLICATE') fieldId = `${this.inputId}-override`;
    else if (key === 'NATIONAL_HEALTH_CODE.REASON_REQUIRED') fieldId = `${this.inputId}-reason`;
    focusFirstInvalid(this.host.nativeElement, [fieldId]);
    return { key, fieldId };
  }

  reveal(): void {
    if (!this.patientId || this.busy || !this.canEditIdentity()) return;
    const epoch = ++this.epoch;
    clearTimeout(this.timer);
    this.busy = true;
    this.patients.revealNationalHealthCode(this.patientId).subscribe({
      next: (response) => {
        if (epoch !== this.epoch) return;
        this.reset();
        this.value = response.nationalHealthCode ?? '';
      },
      error: () => {
        if (epoch !== this.epoch) return;
        this.busy = false;
        this.errorKey = 'NATIONAL_HEALTH_CODE.UNAVAILABLE';
      },
    });
  }
}
