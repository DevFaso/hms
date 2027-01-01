import { PharmacyEyebrowComponent } from '../shared/pharmacy-eyebrow/pharmacy-eyebrow.component';
import { HospitalOfPipe } from '../shared/hospital-names/hospital-of.pipe';
import { finalize, map } from 'rxjs';
import { allRows } from '../shared/all-pages';
import { refusalReason } from '../shared/refusal-reason';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  inject,
  LOCALE_ID,
  OnInit,
  signal,
} from '@angular/core';
import { CommonModule, formatNumber } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';
import { DocumentContextService } from '../core/document-context.service';
import {
  ControlledRegister,
  ControlledRegisterDrug,
  InventoryItemResponse,
  PharmacyResponse,
  PharmacyService,
} from '../services/pharmacy.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { FieldRefusal, refuseFields } from '../shared/forms/invalid-fields';
import { missingRequiredMessage } from '../shared/required-fields';
import { DashPipe } from '../shared/pipes/dash.pipe';

import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { earliestPeriodStart, latestPeriodEnd } from '../shared/forms/date-rules';
import { showDate } from '../shared/forms/date-text';
import { saveBlob } from '../shared/download-file';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
import { UnitForCountPipe } from '../shared/pipes/count-unit.pipe';
/** The period's two date inputs. */
const REGISTER_PERIOD_IDS = ['register-from', 'register-to'];
/** The longest period the server reads, both ends counted (`ControlledDrugRegisterService.MAX_DAYS`). */
const REGISTER_MAX_DAYS = 366;
/** ISO date (YYYY-MM-DD) in the browser's calendar. */
function localIsoDate(d: Date): string {
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const dd = String(d.getDate()).padStart(2, '0');
  return `${d.getFullYear()}-${mm}-${dd}`;
}

/**
 * QA D967: the controlled-drug (stupéfiants) register. Only the general
 * ledger existed: no medicine column, no patient or prescriber, no balance.
 * This page reads the register the server builds from the ledger - per
 * controlled drug, every movement with its running balance, the patient and
 * prescriber of a dispense, who recorded it and the witness - for a period,
 * and exports it as CSV or PDF for an inspection.
 */
@Component({
  selector: 'app-controlled-register',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    DateFieldDirective,
    PharmacyEyebrowComponent,
    HospitalOfPipe,
    DashPipe,
    SubmitGuardDirective,
    CommonModule,
    FormsModule,
    TranslatePipe,
    ServerTimePipe,
    DateTimePipe,
    EnumLabelPipe,
    UnitForCountPipe,
  ],
  templateUrl: './controlled-register.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './controlled-register.scss',
})
export class ControlledRegisterComponent implements OnInit {
  private readonly svc = inject(PharmacyService);
  private readonly toast = inject(ToastService);
  private readonly documentContext = inject(DocumentContextService);
  private readonly locale = inject(LOCALE_ID);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly pharmacies = signal<PharmacyResponse[]>([]);
  readonly pharmaciesLoaded = signal(false);
  /** QA r117: the pharmacies could not be read; said as such with a retry, never as « no pharmacy ». */
  readonly pharmaciesLoadFailed = signal(false);
  readonly pharmaciesLoading = signal(false);
  /** The pharmacy's controlled items, for the drug filter. */
  readonly controlledItems = signal<InventoryItemResponse[]>([]);
  readonly register = signal<ControlledRegister | null>(null);
  readonly loading = signal(false);
  readonly failed = signal(false);
  readonly exporting = signal(false);

  selectedPharmacyId = '';
  /** Empty: every controlled drug of the pharmacy. */
  selectedItemId = '';
  from = '';
  to = '';
  private loadSeq = 0;

  ngOnInit(): void {
    const today = new Date();
    this.to = localIsoDate(today);
    this.from = localIsoDate(new Date(today.getFullYear(), today.getMonth(), 1));
    this.loadPharmacies();
  }

  loadPharmacies(): void {
    this.pharmaciesLoading.set(true);
    // QA D1347: every pharmacy (all pages), not the first 100.
    allRows((page, size) => this.svc.listStores(page, size)).subscribe({
      next: (list) => {
        this.pharmacies.set(list);
        this.pharmaciesLoaded.set(true);
        this.pharmaciesLoadFailed.set(false);
        this.pharmaciesLoading.set(false);
        if (list.length > 0) {
          this.selectedPharmacyId = list[0].id;
          this.onPharmacyChange();
        }
      },
      error: () => {
        this.pharmaciesLoadFailed.set(true);
        this.pharmaciesLoading.set(false);
      },
    });
  }

  onPharmacyChange(): void {
    // Review of #1729: another pharmacy is another subject: the previous one's register export
    // still on its way is cancelled, never saved under this pharmacy's register.
    this.documentContext.subjectChanged();
    this.selectedItemId = '';
    this.controlledItems.set([]);
    this.register.set(null);
    // #1709 review: the other pharmacy's read still in flight is dropped, whether or not this
    // pharmacy's period can be read, so its late answer never fills this pharmacy's register.
    this.dropPendingRead();
    if (!this.selectedPharmacyId) return;
    // QA D1347: every inventory item (all pages), not the first 500.
    allRows((page, size) =>
      this.svc
        .listInventoryByPharmacy(this.selectedPharmacyId, page, size)
        .pipe(map((r) => r?.data)),
    ).subscribe({
      next: (items) => this.controlledItems.set(items.filter((item) => !!item.controlled)),
      error: () => this.controlledItems.set([]),
    });
    this.load();
  }

  /**
   * QA R105-06: the register is read for at most a year, both ends counted
   * (`ControlledDrugRegisterService.MAX_DAYS`); a longer period is refused on the field.
   */
  earliestFrom(): string | null {
    return earliestPeriodStart(this.to, REGISTER_MAX_DAYS);
  }
  latestTo(): string | null {
    return latestPeriodEnd(this.from, REGISTER_MAX_DAYS);
  }

  /**
   * True when the period can be read: both dates, the end not before the start, and no longer
   * than the server reads (#1709 review: the export and a pharmacy change read it too).
   */
  periodValid(): boolean {
    return this.periodRefusals().length === 0;
  }

  /**
   * QA D1337 (round 29): each refused date with its own reason — a blank
   * "Du" / "Au" is named as missing ("Champs obligatoires manquants : Du,
   * Au"), only two filled dates in the wrong order say "end before start".
   * Round 28 gave every case the period sentence.
   */
  private periodRefusals(): FieldRefusal[] {
    const required = this.translate.instant('COMMON.FIELD_REQUIRED');
    const blank: FieldRefusal[] = [];
    if (!this.from) blank.push({ id: 'register-from', message: required });
    if (!this.to) blank.push({ id: 'register-to', message: required });
    if (blank.length > 0) return blank;
    if (this.from > this.to) {
      return [
        { id: 'register-to', message: this.translate.instant('PHARMACY.REGISTER_PERIOD_INVALID') },
      ];
    }
    // #1709 review: a field refusing a day past its bound still hands the day to the model, so
    // the period's length is checked here too, for the read, the pharmacy change and the export
    // alike, with the field's own sentence.
    const latest = this.latestTo();
    return latest && this.to > latest
      ? [
          {
            id: 'register-to',
            message: this.translate.instant('DATE_FIELD.TOO_LATE', { date: showDate(latest) }),
          },
        ]
      : [];
  }

  /**
   * Why an export refuses the period (QA D1337: a blank date is named as
   * missing, not as "end before start"), or `false` when it can be read.
   */
  periodReason(): string | false {
    const refusals = this.periodRefusals();
    if (refusals.length === 0) return false;
    const missing = refusals.some((r) => (r.id === 'register-from' ? !this.from : !this.to));
    if (missing) return this.periodMessage(refusals);
    // An end before the start keeps the period rule; a period too long says how far « Au » may go.
    return this.from > this.to
      ? this.translate.instant('SUBMIT_GUARD.PERIOD')
      : refusals[0].message;
  }

  /** The sentence for the refused dates: the missing ones by label, else the period rule. */
  private periodMessage(refusals: readonly FieldRefusal[]): string {
    const missing = missingRequiredMessage(this.translate, [
      { labelKey: 'PHARMACY.REGISTER_FROM', value: this.from },
      { labelKey: 'PHARMACY.REGISTER_TO', value: this.to },
    ]);
    return missing ?? refusals[0]?.message ?? '';
  }

  load(): void {
    if (!this.selectedPharmacyId) return;
    const refusals = this.periodRefusals();
    if (refusals.length > 0) {
      // A refused period reads nothing, and a read already in flight answers for another period.
      this.dropPendingRead();
      // QA D1306 (round 28): the wrong date is marked, not only a toast.
      refuseFields(this.host.nativeElement, refusals, REGISTER_PERIOD_IDS);
      this.toast.error(this.periodMessage(refusals));
      return;
    }
    refuseFields(this.host.nativeElement, [], REGISTER_PERIOD_IDS, '');
    const seq = ++this.loadSeq;
    this.loading.set(true);
    this.failed.set(false);
    this.svc
      .getControlledRegister(
        this.selectedPharmacyId,
        this.from,
        this.to,
        this.selectedItemId || undefined,
      )
      .subscribe({
        next: (res) => {
          if (seq !== this.loadSeq) return;
          this.register.set(res?.data ?? null);
          this.loading.set(false);
        },
        error: (err) => {
          if (seq !== this.loadSeq) return;
          this.loading.set(false);
          this.failed.set(true);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY.REGISTER_LOAD_FAILED'),
          );
        },
      });
  }

  /** A read in flight is forgotten: its answer is ignored and the page stops waiting for it. */
  private dropPendingRead(): void {
    this.loadSeq++;
    this.loading.set(false);
  }

  /** The shelf differs from what the register carries out: for the inspector to see. */
  hasDiscrepancy(drug: ControlledRegisterDrug): boolean {
    return (
      drug.closingBalance != null &&
      drug.quantityOnHand != null &&
      Number(drug.quantityOnHand) !== Number(drug.closingBalance)
    );
  }

  signed(quantity: number): string {
    const q = Number(quantity);
    return (q > 0 ? '+' : '') + formatNumber(q, this.locale, '1.0-20');
  }

  export(format: 'csv' | 'pdf'): void {
    // The buttons' guard shows why a period is refused (`periodReason`); a click that gets here
    // with one (#1709 review: a period past a year) asks nothing of the server.
    if (!this.selectedPharmacyId || !this.periodValid()) return;
    this.exporting.set(true);
    this.svc
      .exportControlledRegister(
        format,
        this.selectedPharmacyId,
        this.from,
        this.to,
        this.selectedItemId || undefined,
      )
      // Review of #1729: an export cancelled by another pharmacy completes without a value; the
      // buttons come back then too.
      .pipe(finalize(() => this.exporting.set(false)))
      .subscribe({
        next: (blob) => {
          this.exporting.set(false);
          this.download(
            blob,
            `${this.translate.instant('PHARMACY.REGISTER_FILE_STEM')}-${this.from}-${this.to}.${format}`,
          );
        },
        error: (err: unknown) => {
          this.exporting.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('PHARMACY.REGISTER_EXPORT_FAILED'),
          );
        },
      });
  }

  private download(blob: Blob, filename: string): void {
    saveBlob(blob, filename);
  }
}
