import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { PharmacyEyebrowComponent } from '../shared/pharmacy-eyebrow/pharmacy-eyebrow.component';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnInit,
  inject,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';
import {
  StockConsumptionLine,
  StockConsumptionReport,
  StockCountService,
  StockStore,
} from '../services/stock-count.service';
import { saveBlob } from '../shared/download-file';
import { refusalReason } from '../shared/refusal-reason';
import { countUnit } from '../shared/pipes/count-unit.pipe';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { PluralKeyPipe } from '../shared/i18n/plural-key';
import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';

/** The longest period the server reports on (`PharmacyConsumptionService`: `DAYS.between(from, to) > 365` is refused). */
export const MAX_PERIOD_DAYS = 365;

/** Whole calendar days from `from` to `to` in the reader's calendar (negative when reversed). */
export function periodDays(from: string, to: string): number {
  const day = (iso: string): number => {
    const [y, m, d] = iso.split('-').map(Number);
    return Date.UTC(y, m - 1, d);
  };
  return Math.round((day(to) - day(from)) / 86_400_000);
}

/** One cell of a CSV line: quoted when it holds a separator, a quote or a line break. */
export function csvCell(value: string | number | null | undefined): string {
  const text = value === null || value === undefined ? '' : String(value);
  // A cell that starts like a formula is read as text by a spreadsheet, not run.
  const safe = /^[=+\-@\t\r]/.test(text) && Number.isNaN(Number(text)) ? `'${text}` : text;
  return /[";\n\r]/.test(safe) ? `"${safe.replaceAll('"', '""')}"` : safe;
}

/**
 * QA D4183 (r81): what a store issued and took back over a period, per medicine and recorded unit. The report of
 * #1344 had no screen. Period (30 days by default, a year at most: the server refuses more), store, medicine,
 * and an export of what is shown.
 *
 * QA D4192: the movements recorded before the unit was kept with each movement are shown with their quantities
 * and « unité non enregistrée »; the line was blank. They stay a line of their own: their unit is not known, so
 * they are never added to the others.
 */
import { CatalogFormPipe, catalogFormLabel } from './catalog-label';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { LocalDayService, followingPeriod } from '../shared/local-day.service';
import { textMatches } from '../shared/person-search';
import { earliestPeriodStart, latestPeriodEnd } from '../shared/forms/date-rules';
@Component({
  selector: 'app-stock-consumption',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    PharmacyEyebrowComponent,
    CatalogFormPipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    DashPipe,
    ServerTimePipe,
    PluralKeyPipe,
    FormControlStyleDirective,
  ],
  templateUrl: './stock-consumption.html',
  styleUrl: './stock-consumption.scss',
  changeDetection: ChangeDetectionStrategy.Eager,
})
export class StockConsumptionComponent implements OnInit {
  private readonly api = inject(StockCountService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  readonly stores = signal<StockStore[]>([]);
  readonly storesLoaded = signal(false);
  readonly storesFailed = signal(false);
  selectedStoreId = '';

  private readonly clock = inject(LocalDayService);
  /** QA R101-18: the report always has a period; an emptied field takes its default back when left. */
  get defaultFrom(): string {
    return this.clock.daysAgo(29);
  }
  get defaultTo(): string {
    return this.clock.today();
  }
  /**
   * The period the page opens on: the last 30 days (29 back and today), following the calendar past midnight while the
   * reader has changed neither end (follow-up to #1674, day change), then the reader's, both ends
   * kept together (review of #1687: an end moved alone is a period the reader chose).
   */
  private readonly period = followingPeriod(29, () => this.load());
  get from(): string {
    return this.period().start;
  }
  set from(day: string) {
    this.period.update((p) => ({ ...p, start: day }));
  }
  get to(): string {
    return this.period().end;
  }
  set to(day: string) {
    this.period.update((p) => ({ ...p, end: day }));
  }
  /**
   * r101 follow-up: the day an emptied bound takes back when left. The default (29 days ago, today)
   * only when the period it makes with the other bound is one the server reports on: in order and
   * at most a year long. Emptying « To » on a month more than a year back brought back today, and
   * the server's refusal replaced the report; the bound now keeps the day it held.
   */
  get restoreFrom(): string {
    return this.reportable(this.defaultFrom, this.to) ? this.defaultFrom : this.from;
  }
  get restoreTo(): string {
    return this.reportable(this.from, this.defaultTo) ? this.defaultTo : this.to;
  }

  /**
   * QA R105-06: a period longer than the server reports on is refused in the form, on the field
   * (« Date trop éloignée : au plus tard le … »), like any other out-of-bounds day, instead of the
   * server's refusal replacing the report.
   */
  get earliestFrom(): string | null {
    return earliestPeriodStart(this.to, MAX_PERIOD_DAYS + 1);
  }
  get latestTo(): string | null {
    return latestPeriodEnd(this.from, MAX_PERIOD_DAYS + 1);
  }

  private reportable(from: string, to: string): boolean {
    const days = periodDays(from, to);
    return days >= 0 && days <= MAX_PERIOD_DAYS;
  }
  search = '';

  readonly report = signal<StockConsumptionReport | null>(null);
  readonly loading = signal(false);
  /** The server's refusal (a period it does not take), or the generic failure. */
  readonly failure = signal<string | null>(null);
  /** r101 review: a read refused because a bound on screen shows a day the field refuses; the page asks for the period to be corrected. */
  readonly refused = signal(false);
  private loadSeq = 0;

  ngOnInit(): void {
    this.loadStores();
  }

  loadStores(): void {
    this.storesFailed.set(false);
    this.api.stores().subscribe({
      next: (list) => {
        this.stores.set(list ?? []);
        this.storesLoaded.set(true);
        if (!this.selectedStoreId && this.stores().length > 0) {
          this.selectedStoreId = this.stores()[0].pharmacyId;
        }
        this.load();
      },
      error: () => {
        this.storesLoaded.set(true);
        this.storesFailed.set(true);
      },
    });
  }

  load(): void {
    if (!this.selectedStoreId || !this.from || !this.to) return;
    // r101 follow-up: « Réessayer » stands outside the fields' region; like the fields' own reload
    // it never reads a period while a bound on screen shows a day the field refuses. The report
    // shown (another store's, or another period's) goes, and a read in flight is dropped: the
    // export must never label one store's quantities with another's name.
    if (refuseInvalidDates(this.host.nativeElement)) {
      this.loadSeq++;
      this.report.set(null);
      this.loading.set(false);
      this.failure.set(null);
      this.refused.set(true);
      return;
    }
    this.refused.set(false);
    const seq = ++this.loadSeq;
    this.loading.set(true);
    this.failure.set(null);
    this.api.consumption(this.selectedStoreId, this.from, this.to).subscribe({
      next: (report) => {
        if (seq !== this.loadSeq) return;
        this.report.set(report);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        if (seq !== this.loadSeq) return;
        this.report.set(null);
        this.loading.set(false);
        this.failure.set(
          refusalReason(err) ?? this.translate.instant('STOCK_CONSUMPTION.LOAD_FAILED'),
        );
      },
    });
  }

  /**
   * A bound corrected back to the very day it held emits no model change (the field never emits
   * the same day twice), so the refused read is retried on the field's own `change` (which a
   * refused draft never fires).
   */
  reloadIfRefused(): void {
    if (this.refused()) this.load();
  }

  /** The lines the medicine search keeps. */
  visible(): StockConsumptionLine[] {
    const query = this.search.trim();
    return (this.report()?.items ?? []).filter(
      (line) => !query || textMatches(line.medicationName, query),
    );
  }

  /** Issued minus taken back. */
  net(line: StockConsumptionLine): number {
    return Number(line.issuedQuantity ?? 0) - Number(line.returnedQuantity ?? 0);
  }

  /** « 51 comprimés », or the bare number when the unit of the movements was not recorded. */
  quantity(value: number | null | undefined, line: StockConsumptionLine): string {
    return countUnit(Number(value ?? 0), line.unitHistoryComparable ? line.unit : null);
  }

  storeName(): string {
    return this.stores().find((s) => s.pharmacyId === this.selectedStoreId)?.pharmacyName ?? '';
  }

  /** The lines shown, as a spreadsheet file (semicolons, UTF-8 with its mark: read by Excel in French). */
  exportCsv(): void {
    const lines = this.visible();
    // The button is disabled while nothing is shown.
    if (lines.length === 0) return;
    const t = (key: string): string => this.translate.instant(`STOCK_CONSUMPTION.${key}`);
    const header: (string | number)[] = [
      t('COL.MEDICINE'),
      t('COL.FORM'),
      t('COL.UNIT'),
      t('COL.ISSUED'),
      t('COL.RETURNED'),
      t('COL.NET'),
      t('COL.MOVEMENTS'),
    ];
    const rows: (string | number)[][] = lines.map((line) => [
      line.medicationName ?? '',
      line.form ? catalogFormLabel(this.translate, line.form) : '',
      line.unitHistoryComparable ? (line.unit ?? '') : t('UNIT_NOT_RECORDED'),
      Number(line.issuedQuantity ?? 0),
      Number(line.returnedQuantity ?? 0),
      this.net(line),
      line.sourceMovements,
    ]);
    const meta: (string | number)[][] = [
      [t('STORE'), this.storeName()],
      [t('PERIOD'), `${this.report()?.from ?? this.from} / ${this.report()?.to ?? this.to}`],
      [],
    ];
    const csv = [...meta, header, ...rows].map((row) => row.map(csvCell).join(';')).join('\r\n');
    saveBlob(
      new Blob(['﻿', csv, '\r\n'], { type: 'text/csv;charset=utf-8' }),
      `${t('FILE_NAME')}-${this.from}-${this.to}.csv`,
    );
  }
}
