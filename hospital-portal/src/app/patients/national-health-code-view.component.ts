import {
  ChangeDetectionStrategy,
  Component,
  Input,
  OnChanges,
  OnDestroy,
  effect,
  inject,
} from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { PatientService } from '../services/patient.service';
import { RoleContextService } from '../core/role-context.service';
import { PATIENT_IDENTITY_EDIT_ROLES } from './patient-chart/chart-access';

/** The patient's national health code in the record header: its end, and the whole code on an audited request. */
@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-national-health-code-view',
  standalone: true,
  imports: [TranslatePipe],
  styles: [
    `
      .code-view {
        display: inline-flex;
        align-items: center;
        flex-wrap: wrap;
        gap: 0.5rem;
      }
      .code-label {
        font-weight: 600;
      }
      .code-value {
        font-variant-numeric: tabular-nums;
        overflow-wrap: anywhere;
      }
    `,
  ],
  template: `@if (masked) {
    <div class="code-view" data-testid="national-health-code-view">
      <span class="code-label">{{ 'NATIONAL_HEALTH_CODE.LABEL' | translate }}</span>
      <span class="code-value">{{ fullValue ?? masked }}</span>
      <!-- One toggle whose label switches: focus stays on it while the request runs. -->
      @if (canReveal() || fullValue) {
        <button
          type="button"
          class="btn-secondary"
          data-testid="national-health-code-toggle"
          (click)="toggle()"
          [attr.aria-disabled]="busy ? 'true' : null"
        >
          {{
            (fullValue ? 'NATIONAL_HEALTH_CODE.HIDE' : 'NATIONAL_HEALTH_CODE.SHOW_FULL') | translate
          }}
        </button>
      }
      @if (failed) {
        <small role="alert">{{ 'NATIONAL_HEALTH_CODE.UNAVAILABLE' | translate }}</small>
      }
    </div>
  }`,
})
export class NationalHealthCodeViewComponent implements OnChanges, OnDestroy {
  private readonly patients = inject(PatientService);
  private readonly roles = inject(RoleContextService);
  @Input() patientId!: string;
  @Input() masked?: string | null;
  fullValue: string | null = null;
  busy = false;
  failed = false;
  private epoch = 0;
  constructor() {
    effect(() => {
      this.roles.effectiveHospitalIdForRequest();
      this.canReveal();
      this.clear();
    });
  }
  canReveal(): boolean {
    return this.roles.hasAnyActiveRole(PATIENT_IDENTITY_EDIT_ROLES);
  }
  ngOnChanges(): void {
    this.clear();
  }
  ngOnDestroy(): void {
    this.clear();
  }
  clear(): void {
    this.epoch++;
    this.fullValue = null;
    this.busy = false;
    this.failed = false;
  }
  toggle(): void {
    if (this.fullValue) this.clear();
    else this.reveal();
  }
  reveal(): void {
    if (!this.canReveal() || this.busy) return;
    const epoch = ++this.epoch;
    this.busy = true;
    this.patients.revealNationalHealthCode(this.patientId).subscribe({
      next: (result) => {
        if (epoch !== this.epoch) return;
        this.fullValue = result.nationalHealthCode;
        this.busy = false;
      },
      error: () => {
        if (epoch === this.epoch) {
          this.busy = false;
          this.failed = true;
        }
      },
    });
  }
}
