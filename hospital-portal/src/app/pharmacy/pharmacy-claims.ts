import { RoleContextService } from '../core/role-context.service';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { map } from 'rxjs';
import { allRows } from '../shared/all-pages';
import { PluralKeyPipe } from '../shared/i18n/plural-key';
import { CommonModule } from '@angular/common';
import {
  Component,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  PharmacyClaimResponse,
  PharmacyClaimStatus,
  PharmacyService,
} from '../services/pharmacy.service';
import { ToastService } from '../core/toast.service';
import { CfaPipe } from '../shared/pipes/cfa.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { PatientIdLineComponent } from '../shared/patient-id-line/patient-id-line.component';
import { ConfirmDialogComponent } from '../shared/confirm-dialog/confirm-dialog.component';
import { ReasonDialogComponent } from '../shared/reason-dialog/reason-dialog.component';
import { refusalReason } from '../shared/refusal-reason';
import { saveBlob } from '../shared/download-file';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';

interface StatusOption {
  value: PharmacyClaimStatus;
  labelKey: string;
}

/**
 * T-50: Claims management UI.
 * - Lists claims for the active hospital with French status filter.
 * - Lifecycle actions: submit / accept / reject / pay.
 * - CSV + FHIR export (T-48) surfaced as download buttons.
 */
@Component({
  selector: 'app-pharmacy-claims',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    DateTimePipe,
    ReasonDialogComponent,
    ConfirmDialogComponent,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    CfaPipe,
    PatientIdLineComponent,
    PluralKeyPipe,
  ],
  templateUrl: './pharmacy-claims.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './pharmacy-claims.scss',
})
export class PharmacyClaimsComponent implements OnInit {
  private readonly pharmacy = inject(PharmacyService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly roleContext = inject(RoleContextService);
  /**
   * Lane K-W12: a platform administrator reads this page; its writes go through a role held at the
   * hospital (the server gates them with ClinicalActor.actsWithOwnRole), so they are not offered.
   */
  readonly readsOnly =
    this.roleContext.hasAnyActiveRoleExactly(['ROLE_SUPER_ADMIN']) &&
    !this.roleContext.hasAnyActiveRoleExactly([
      'ROLE_PHARMACIST',
      'ROLE_BILLING_SPECIALIST',
      'ROLE_CLAIMS_REVIEWER',
      'ROLE_ACCOUNTANT',
      'ROLE_HOSPITAL_ADMIN',
    ]);

  readonly loading = signal(false);
  /** QA r117: the last read failed; said as such with a retry, never as an empty list. */
  readonly loadFailed = signal(false);
  /** Only the latest read's answer is applied; an older one landing late changes nothing. */
  private claimsRequest = 0;
  readonly claims = signal<PharmacyClaimResponse[]>([]);
  readonly filter = signal<PharmacyClaimStatus | 'ALL'>('ALL');

  readonly statusOptions: StatusOption[] = [
    { value: 'DRAFT', labelKey: 'PHARMACY_CLAIMS.STATUS.DRAFT' },
    { value: 'SUBMITTED', labelKey: 'PHARMACY_CLAIMS.STATUS.SUBMITTED' },
    { value: 'ACCEPTED', labelKey: 'PHARMACY_CLAIMS.STATUS.ACCEPTED' },
    { value: 'REJECTED', labelKey: 'PHARMACY_CLAIMS.STATUS.REJECTED' },
    { value: 'PAID', labelKey: 'PHARMACY_CLAIMS.STATUS.PAID' },
  ];

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    const request = ++this.claimsRequest;
    this.loading.set(true);
    // QA D1347: every claim (all pages), not the 100 newest.
    allRows((page, size) =>
      this.pharmacy.listClaimsByHospital(page, size).pipe(map((r) => r?.data)),
    ).subscribe({
      next: (claims) => {
        if (request !== this.claimsRequest) return;
        this.claims.set(claims);
        this.loadFailed.set(false);
        this.loading.set(false);
      },
      error: () => {
        if (request !== this.claimsRequest) return;
        // QA r117: the claims on screen stay, marked as possibly out of date.
        this.loadFailed.set(true);
        this.toast.error(this.translate.instant('PHARMACY.CLAIMS_LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  filtered = computed<PharmacyClaimResponse[]>(() => {
    const f = this.filter();
    const all = this.claims();
    return f === 'ALL' ? all : all.filter((c) => c.claimStatus === f);
  });

  statusLabel(s: PharmacyClaimStatus): string {
    const key = this.statusOptions.find((o) => o.value === s)?.labelKey;
    return key ? this.translate.instant(key) : s;
  }

  /** R116-P1-02: the claim about to be sent; the shared dialog asks first. */
  submitting = signal<PharmacyClaimResponse | null>(null);
  submitBusy = signal(false);

  submit(c: PharmacyClaimResponse): void {
    if (this.submitBusy()) return;
    this.submitBusy.set(true);
    this.pharmacy.submitClaim(c.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY.CLAIM_SUBMITTED'));
        this.submitBusy.set(false);
        this.submitting.set(null);
        this.load();
      },
      error: (err: unknown) => {
        this.submitBusy.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.CLAIM_SUBMIT_FAILED'),
        );
      },
    });
  }

  accept(c: PharmacyClaimResponse): void {
    this.pharmacy.acceptClaim(c.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY.CLAIM_ACCEPTED'));
        this.load();
      },
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.CLAIM_ACCEPT_FAILED'),
        ),
    });
  }

  /** QA D1201: the claim being rejected; the shared reason dialog asks why. */
  rejecting = signal<PharmacyClaimResponse | null>(null);
  rejectBusy = signal(false);

  reject(c: PharmacyClaimResponse): void {
    this.rejecting.set(c);
  }

  confirmReject(c: PharmacyClaimResponse, reason: string): void {
    if (this.rejectBusy()) return;
    this.rejectBusy.set(true);
    this.pharmacy.rejectClaim(c.id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY.CLAIM_REJECTED'));
        this.rejectBusy.set(false);
        this.rejecting.set(null);
        this.load();
      },
      error: (err: unknown) => {
        this.rejectBusy.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.CLAIM_REJECT_FAILED'),
        );
      },
    });
  }

  /** QA D5041 (review of #1482): the credit owed to the payer after returns on a PAID claim is settled. */
  clearCredit(c: PharmacyClaimResponse): void {
    this.pharmacy.clearClaimCredit(c.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY_CLAIMS.CREDIT_CLEARED'));
        this.load();
      },
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY_CLAIMS.CREDIT_CLEAR_FAILED'),
        ),
    });
  }

  pay(c: PharmacyClaimResponse): void {
    this.pharmacy.payClaim(c.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY.PAYMENT_RECORDED'));
        this.load();
      },
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.CLAIM_PAY_FAILED')),
    });
  }

  /**
   * QA D4757 (r82): the export follows the status shown (« Tous » is every status), and an empty
   * selection says so instead of downloading an empty file.
   */
  exportStatuses(): PharmacyClaimStatus[] | null {
    if (this.filtered().length === 0) {
      this.toast.info(this.translate.instant('R82_PHARMACY_LANE.CLAIMS.EXPORT_UNAVAILABLE_EMPTY'));
      return null;
    }
    const f = this.filter();
    return f === 'ALL' ? this.statusOptions.map((o) => o.value) : [f];
  }

  exportCsv(): void {
    const statuses = this.exportStatuses();
    if (!statuses) return;
    this.pharmacy.exportClaimsCsv(statuses).subscribe({
      next: (blob) => this.download(blob, 'pharmacy-claims.csv'),
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.CLAIM_EXPORT_CSV_FAILED'),
        ),
    });
  }

  exportFhir(): void {
    const statuses = this.exportStatuses();
    if (!statuses) return;
    this.pharmacy.exportClaimsFhir(statuses).subscribe({
      next: (blob) => this.download(blob, 'pharmacy-claims.fhir.json'),
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.CLAIM_EXPORT_FHIR_FAILED'),
        ),
    });
  }

  private download(blob: Blob, filename: string): void {
    saveBlob(blob, filename);
  }
}
