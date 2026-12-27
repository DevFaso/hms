import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import {
  ChangeDetectionStrategy,
  Component,
  EventEmitter,
  Input,
  OnChanges,
  OnInit,
  Output,
  inject,
  signal,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  EligibilityCheckType,
  EligibilityResponse,
  EligibilityScheme,
  EligibilityService,
} from '../../services/eligibility.service';
import { ToastService } from '../../core/toast.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { refusalReason } from '../../shared/refusal-reason';

interface SchemeOption {
  value: EligibilityScheme;
  label: string;
}

/**
 * Eligibility / prior-auth dialog (P1 #12 follow-up #4 — item 4). Opened only
 * when the server says a check can be run; while no insurer is connected it
 * says so, and every result that is not an insurer's answer is labelled.
 *
 * Picks the public-payer scheme, member id, and (for prior-auth) service code,
 * runs the synchronous round-trip, and renders the persisted response inline.
 * The encounter detail panel reuses the dialog by toggling its `open` flag.
 */
@Component({
  selector: 'app-eligibility-check-dialog',
  standalone: true,
  imports: [
    DateTimePipe,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    ServerTimePipe,
    ModalDialogDirective,
    SubmitGuardDirective,
  ],
  templateUrl: './eligibility-check-dialog.component.html',
  styleUrl: './eligibility-check-dialog.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class EligibilityCheckDialogComponent implements OnInit, OnChanges {
  private readonly eligibilityService = inject(EligibilityService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  @Input() open = false;
  @Input() patientId: string | null = null;
  @Input() hospitalId: string | null = null;
  /** No insurer is connected: the answers come from the server's simulation. */
  @Input() simulated = true;
  @Output() readonly closed = new EventEmitter<void>();

  /**
   * Scheme picker options. The five national schemes are proper nouns and stay
   * verbatim in every locale; only the catch-all entry is prose. Localised on
   * every read so the list follows a runtime language switch.
   */
  get schemes(): SchemeOption[] {
    return [
      { value: 'NHIS_GH', label: 'NHIS — Ghana' },
      { value: 'NHIA_NG', label: 'NHIA — Nigeria' },
      { value: 'CNAMGS_GA', label: 'CNAMGS — Gabon' },
      { value: 'MUTUELLE_RW', label: 'Mutuelle — Rwanda' },
      { value: 'MUTUELLE_BF', label: 'RAMU — Burkina Faso' },
      { value: 'GENERIC', label: this.translate.instant('ENCOUNTERS.ELIGIBILITY.SCHEME_GENERIC') },
    ];
  }

  readonly types: EligibilityCheckType[] = ['COVERAGE', 'PRIOR_AUTH'];

  readonly scheme = signal<EligibilityScheme>('NHIS_GH');
  readonly checkType = signal<EligibilityCheckType>('COVERAGE');
  readonly memberId = signal<string>('');
  readonly serviceCode = signal<string>('');
  readonly running = signal(false);
  readonly latest = signal<EligibilityResponse | null>(null);

  ngOnInit(): void {
    this.refreshLatest();
  }

  ngOnChanges(): void {
    if (this.open && this.patientId) {
      this.refreshLatest();
    }
  }

  refreshLatest(): void {
    if (!this.patientId) return;
    this.eligibilityService
      .latestForPatient(this.patientId, this.scheme(), this.checkType())
      .subscribe({
        next: (resp) => this.latest.set(resp),
      });
  }

  onSchemeChange(value: EligibilityScheme): void {
    this.scheme.set(value);
    this.refreshLatest();
  }

  onTypeChange(value: EligibilityCheckType): void {
    this.checkType.set(value);
    this.refreshLatest();
  }

  run(): void {
    if (!this.patientId || !this.hospitalId) {
      this.toast.error(this.translate.instant('ENCOUNTERS.ELIGIBILITY.MISSING_CONTEXT'));
      return;
    }
    // QA D1256 class (round 27): the submit guard names the member id and, for
    // a prior authorisation, the service code together; one per press before.
    if (!this.memberId().trim()) return;
    if (this.checkType() === 'PRIOR_AUTH' && !this.serviceCode().trim()) return;
    this.running.set(true);
    const payload = {
      patientId: this.patientId,
      hospitalId: this.hospitalId,
      scheme: this.scheme(),
      checkType: this.checkType(),
      memberId: this.memberId().trim(),
      serviceCode: this.serviceCode().trim() || undefined,
    };
    const op =
      this.checkType() === 'PRIOR_AUTH'
        ? this.eligibilityService.requestPriorAuth(payload)
        : this.eligibilityService.checkCoverage(payload);
    op.subscribe({
      next: (resp) => {
        this.latest.set(resp);
        this.running.set(false);
        if (this.isVerified(resp)) {
          this.toast.success(
            resp.status === 'ELIGIBLE'
              ? this.translate.instant('ENCOUNTERS.ELIGIBILITY.COVERAGE_ACTIVE')
              : this.translate.instant('ENCOUNTERS.ELIGIBILITY.RESULT', {
                  status: this.translate.instant(`PORTAL.ENUM.STATUS.${resp.status}`),
                }),
          );
        } else {
          // Recorded, but never announced as an insurer's answer ("Coverage active").
          this.toast.info(this.translate.instant('ENCOUNTERS.ELIGIBILITY.NOT_VERIFIED_TOAST'));
        }
      },
      error: (err: unknown) => {
        this.running.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.ELIGIBILITY.CHECK_FAILED'),
        );
      },
    });
  }

  /** Only an explicit true from the server counts as an insurer's answer. */
  isVerified(result: EligibilityResponse): boolean {
    return result.verifiedWithInsurer === true;
  }

  statusClass(status: EligibilityResponse['status']): string {
    return `status status--${status.toLowerCase()}`;
  }

  close(): void {
    this.closed.emit();
  }
}
