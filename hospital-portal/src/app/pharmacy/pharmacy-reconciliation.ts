import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { finalize } from 'rxjs';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { CountUnitPipe } from '../shared/pipes/count-unit.pipe';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';
import { DocumentContextService } from '../core/document-context.service';
import { refusalReason, refusedFieldReasons } from '../shared/refusal-reason';
import { saveBlob } from '../shared/download-file';
import { refuseFields } from '../shared/forms/invalid-fields';
import { formatCfa } from '../shared/i18n/app-locale';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { CfaPipe } from '../shared/pipes/cfa.pipe';
import { KeyLabelPipe } from '../shared/pipes/key-label.pipe';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { PluralKeyPipe } from '../shared/i18n/plural-key';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import {
  PharmacyMoneyService,
  PharmacyReconciliation,
  PharmacyRefund,
} from '../services/pharmacy-money.service';

import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { LocalDayService, followingToday } from '../shared/local-day.service';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
/**
 * QA D2673 (r65, billing plan PR 13, scorecard M4): a pharmacy's day, money against stock. The server lists
 * every line that does not reconcile; this page shows the money, the stock per medication and lot with the
 * differences highlighted, the controlled balances, the fills handed over « à facturer », and exports the day.
 * QA D2676: the open refunds of patient returns are decided (another admin or accountant) and paid out here.
 */
@Component({
  selector: 'app-pharmacy-reconciliation',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    DateFieldDirective,
    FormControlStyleDirective,
    CommonModule,
    FormsModule,
    TranslateModule,
    CfaPipe,
    DashPipe,
    ServerTimePipe,
    DateTimePipe,
    KeyLabelPipe,
    SubmitGuardDirective,
    PluralKeyPipe,
    CountUnitPipe,
  ],
  templateUrl: './pharmacy-reconciliation.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './pharmacy-reconciliation.scss',
})
export class PharmacyReconciliationComponent implements OnInit {
  private readonly money = inject(PharmacyMoneyService);
  private readonly toast = inject(ToastService);
  private readonly documentContext = inject(DocumentContextService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** QA D2673: read from the reconciliation itself, so an accountant (no registry access) can pick one. */
  readonly pharmacies = signal<{ id: string; name: string }[]>([]);
  readonly pharmaciesLoaded = signal(false);
  /** QA r117: the pharmacies could not be read; said as such with a retry, never as « no pharmacy ». */
  readonly pharmaciesLoadFailed = signal(false);
  readonly pharmaciesLoading = signal(false);
  readonly selectedPharmacyId = signal('');
  /** QA R101-18: the page always shows a day; the emptied field takes today back when left. */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return this.clock.today();
  }
  // Follow-up to #1674 (day change): the day shown follows the calendar past midnight until the reader picks one.
  readonly date = followingToday((day) => this.onDateChange(day));
  readonly day = signal<PharmacyReconciliation | null>(null);
  readonly loading = signal(false);
  readonly failed = signal(false);
  readonly exporting = signal(false);

  readonly refunds = signal<PharmacyRefund[]>([]);
  readonly refundsFailed = signal(false);
  readonly refundBusy = signal<string | null>(null);
  /** The refund being rejected, and its reason. */
  readonly rejecting = signal<string | null>(null);
  rejectReason = '';

  readonly reconciled = computed(() => (this.day()?.differences.length ?? 1) === 0);
  readonly salesMethods = computed(() => Object.entries(this.day()?.money.salesByMethod ?? {}));
  readonly paymentMethods = computed(() =>
    Object.entries(this.day()?.money.dispensePaymentsByMethod ?? {}),
  );

  private loadSeq = 0;

  ngOnInit(): void {
    this.loadPharmacies();
    this.loadRefunds();
  }

  loadPharmacies(): void {
    this.pharmaciesLoading.set(true);
    this.money.reconciliationPharmacies().subscribe({
      next: (res) => {
        const list = (res?.data ?? []).map((p) => ({ id: p.pharmacyId, name: p.pharmacyName }));
        this.pharmacies.set(list);
        this.pharmaciesLoaded.set(true);
        this.pharmaciesLoadFailed.set(false);
        this.pharmaciesLoading.set(false);
        if (list.length > 0) {
          this.selectedPharmacyId.set(list[0].id);
          this.load();
        }
      },
      error: () => {
        this.pharmaciesLoadFailed.set(true);
        this.pharmaciesLoading.set(false);
      },
    });
  }

  onPharmacyChange(id: string): void {
    // Review of #1687: refused while the day shows one the field refuses, and the select goes back
    // to the pharmacy whose report is on screen (and whose read may be in flight); the export and
    // the totals never name one pharmacy with another's figures.
    if (this.dateRefused()) {
      const select = this.host.nativeElement.querySelector<HTMLSelectElement>(
        '[data-testid="recon-pharmacy"]',
      );
      if (select) select.value = this.selectedPharmacyId();
      return;
    }
    // Review of #1729: another pharmacy is another subject: the previous one's export still on its
    // way is cancelled, never saved while this pharmacy's day is on screen.
    if (id !== this.selectedPharmacyId()) this.documentContext.subjectChanged();
    this.selectedPharmacyId.set(id);
    this.load();
  }

  onDateChange(value: string): void {
    this.date.set(value);
    this.load();
  }

  load(): void {
    const pharmacyId = this.selectedPharmacyId();
    const date = this.date();
    if (!pharmacyId || !date) return;
    const seq = ++this.loadSeq;
    this.loading.set(true);
    this.failed.set(false);
    this.money.reconciliation(pharmacyId, date).subscribe({
      next: (res) => {
        if (seq !== this.loadSeq) return;
        this.day.set(res?.data ?? null);
        this.loading.set(false);
      },
      error: () => {
        if (seq !== this.loadSeq) return;
        this.day.set(null);
        this.failed.set(true);
        this.loading.set(false);
      },
    });
  }

  /**
   * Loader guards (follow-up to #1674): a read the reader asks for (another pharmacy, the CSV
   * export) never uses the last accepted day while the day field shows one it refuses.
   */
  private dateRefused(): boolean {
    return refuseInvalidDates(this.host.nativeElement.querySelector('.recon-filters'));
  }

  exportCsv(): void {
    if (this.dateRefused()) return;
    const pharmacyId = this.selectedPharmacyId();
    const date = this.date();
    if (!pharmacyId || !date) return;
    this.exporting.set(true);
    this.money
      .reconciliationExport(pharmacyId, date)
      // Review of #1729: an export cancelled by another pharmacy completes without a value; the
      // button comes back then too.
      .pipe(finalize(() => this.exporting.set(false)))
      .subscribe({
        next: (blob) => {
          saveBlob(blob, `rapprochement-pharmacie-${date}.csv`);
          this.exporting.set(false);
        },
        error: (err) => {
          this.exporting.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY_MONEY.RECON.EXPORT_FAILED'),
          );
        },
      });
  }

  loadRefunds(): void {
    this.refundsFailed.set(false);
    this.money.refunds(['REQUESTED', 'APPROVED']).subscribe({
      next: (res) => this.refunds.set(res?.data ?? []),
      error: () => {
        this.refunds.set([]);
        this.refundsFailed.set(true);
      },
    });
  }

  approve(refund: PharmacyRefund): void {
    this.refundBusy.set(refund.id);
    this.money
      .approveRefund(refund.id)
      .subscribe(this.afterRefundStep('PHARMACY_MONEY.REFUND.APPROVED'));
  }

  startReject(refund: PharmacyRefund): void {
    this.rejecting.set(refund.id);
    this.rejectReason = '';
  }

  async confirmReject(refund: PharmacyRefund): Promise<void> {
    const reason = this.rejectReason.trim();
    if (!reason) {
      const id = 'refundRejectReason';
      const message = this.translate.instant('PHARMACY_MONEY.REFUND.REASON_REQUIRED');
      refuseFields(this.host.nativeElement, [id], [id], message);
      this.toast.error(message);
      return;
    }
    const ok = await this.confirm.ask({
      titleKey: 'PHARMACY_MONEY.REFUND.REJECT_CONFIRM',
      confirmKey: 'PHARMACY_MONEY.REFUND.REJECT',
    });
    if (!ok) return;
    this.refundBusy.set(refund.id);
    this.money.rejectRefund(refund.id, reason).subscribe({
      next: this.afterRefundStep('PHARMACY_MONEY.REFUND.REJECTED').next,
      error: (err: unknown) => {
        this.refundBusy.set(null);
        // A 400 that names the reason marks the field under it.
        const idByField = { reason: 'refundRejectReason' };
        const refused = refusedFieldReasons(err, idByField);
        if (refused.length > 0) {
          refuseFields(
            this.host.nativeElement,
            refused.map(([id, message]) => ({ id, message })),
            Object.values(idByField),
          );
        }
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY_MONEY.REFUND.FAILED'),
        );
      },
    });
  }

  /** QA r117 M-08: one question names the amount before the money leaves the till. */
  async pay(refund: PharmacyRefund): Promise<void> {
    if (this.refundBusy()) return;
    const ok = await this.confirm.ask({
      titleKey: 'PHARMACY_MONEY.REFUND.PAY_CONFIRM',
      params: {
        amount: formatCfa(refund.amount, 'XOF'),
        medicine: refund.medicationName ?? '—',
      },
      confirmKey: 'PHARMACY_MONEY.REFUND.PAY',
    });
    if (!ok || this.refundBusy()) return;
    this.refundBusy.set(refund.id);
    this.money.payRefund(refund.id).subscribe(this.afterRefundStep('PHARMACY_MONEY.REFUND.PAID'));
  }

  private afterRefundStep(successKey: string) {
    return {
      next: () => {
        this.refundBusy.set(null);
        this.rejecting.set(null);
        this.toast.success(this.translate.instant(successKey));
        this.loadRefunds();
        this.load();
      },
      error: (err: unknown) => {
        this.refundBusy.set(null);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY_MONEY.REFUND.FAILED'),
        );
      },
    };
  }
}
