import { PluralPipe } from '../shared/i18n/plural';
import { EnumLabelService } from '../core/enum-label.service';
import {
  Component,
  inject,
  OnInit,
  signal,
  computed,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { Subject, Subscription, debounceTime, distinctUntilChanged, map } from 'rxjs';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import {
  AuditLogService,
  AuditEventLog,
  AuditEventTypeStatus,
} from '../services/audit-log.service';
import { ToastService } from '../core/toast.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { AuditTabsComponent } from '../super-admin/audit-tabs.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import {
  AuditDescriptionService,
  AuditRowDetail,
  auditRowDetail,
} from './audit-description.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { toServerDateTime } from '../shared/date-utils';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';

/** QA D794: how long the search box waits after the last keystroke before asking the server. */
const SEARCH_DEBOUNCE_MS = 300;

@Component({
  selector: 'app-audit-logs',
  standalone: true,
  imports: [
    DateTimeFieldComponent,
    PluralPipe,
    DateTimePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    RoleLabelPipe,
    AuditTabsComponent,
  ],
  templateUrl: './audit-logs.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './audit-logs.scss',
})
export class AuditLogsComponent implements OnInit {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly auditService = inject(AuditLogService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly descriptions = inject(AuditDescriptionService);

  readonly pageSize = 20;

  /** QA D330: the entity in the reader's language. */
  entityLabel(entityType: string | null | undefined): string {
    return this.descriptions.entityLabel(entityType);
  }

  /** QA D330 / D774 / D894: the description in the reader's language. */
  describe(log: AuditEventLog): string {
    return this.descriptions.describe(log);
  }

  /**
   * Which record the row is about (which hospital was suspended, which organisation), as the
   * server names it: only for the entities whose rows keep a business name, never a person.
   */
  entityName(log: AuditEventLog): string {
    return log.entityName?.trim() ?? '';
  }

  /**
   * QA D4226 (round 81): what a row keeps beyond its description (the masked
   * recipients of a mailed invoice, their kind, the clerk's reason); null for
   * a row that keeps nothing to show, which then has no detail to open.
   */
  detailOf(log: AuditEventLog): AuditRowDetail | null {
    return auditRowDetail(log.details);
  }

  /** QA r111 P3-06: a changed field's name, and its old or new value, in the reader's language. */
  fieldLabel(field: string): string {
    return this.descriptions.fieldLabel(field);
  }

  fieldValue(field: string, value: string | null): string {
    return this.descriptions.fieldValue(field, value);
  }

  /** The row whose detail is open, by its place in the page; null when none. */
  openDetail = signal<number | null>(null);

  toggleDetail(index: number): void {
    this.openDetail.update((open) => (open === index ? null : index));
  }

  logs = signal<AuditEventLog[]>([]);
  eventTypes = signal<AuditEventTypeStatus[]>([]);
  private readonly eventLabels = inject(EnumLabelService);
  private readonly eventLanguage = toSignal(
    this.translate.onLangChange.pipe(map((event) => event.lang)),
    { initialValue: this.translate.getCurrentLang() || 'fr' },
  );
  readonly sortedEventTypes = computed(() => {
    const collator = new Intl.Collator(this.eventLanguage() || 'fr', {
      sensitivity: 'base',
      numeric: true,
    });
    return [...this.eventTypes()].sort((a, b) =>
      collator.compare(
        this.eventLabels.transform(a.eventType, 'auditEventType'),
        this.eventLabels.transform(b.eventType, 'auditEventType'),
      ),
    );
  });
  loading = signal(true);
  currentPage = signal(0);
  totalElements = signal(0);
  totalPages = signal(0);

  searchTerm = '';
  selectedEventType = '';
  fromDate = '';
  toDate = '';

  /**
   * QA D794: the search box and the event-type filter are applied by the
   * server over every audit row the reader may see. They used to filter the
   * 20 rows on screen, so a match on another page was never found.
   */
  private readonly searchChanges = new Subject<string>();
  private loadSub?: Subscription;

  constructor() {
    this.searchChanges
      .pipe(debounceTime(SEARCH_DEBOUNCE_MS), distinctUntilChanged(), takeUntilDestroyed())
      .subscribe(() => {
        // Review of #1674: refused before the page moves back to the first.
        if (this.datesRefused()) return;
        this.currentPage.set(0);
        this.load();
      });
  }

  ngOnInit(): void {
    this.load();
    this.loadEventTypes();
  }

  /** Review of #1674: no read while a date-time on screen is one the fields refuse (it would read the last accepted one). */
  private datesRefused(): boolean {
    return refuseInvalidDates(this.host.nativeElement.querySelector('.filter-bar'));
  }

  load(): void {
    if (this.datesRefused()) return;
    this.loading.set(true);
    const search = this.searchTerm.trim();
    // A newer query replaces an older one still in flight, so a slow page
    // never overwrites the result of the latest search.
    this.loadSub?.unsubscribe();
    this.loadSub = this.auditService
      .list({
        page: this.currentPage(),
        size: this.pageSize,
        // QA D777/D784: the picker gives local wall time; the server keeps UTC.
        fromDate: this.fromDate ? toServerDateTime(this.fromDate) : undefined,
        toDate: this.toDate ? toServerDateTime(this.toDate) : undefined,
        eventType: this.selectedEventType || undefined,
        search: search || undefined,
      })
      .subscribe({
        next: (res) => {
          // The open detail belongs to a row of the page being replaced, not to the row that
          // takes its place.
          this.openDetail.set(null);
          this.logs.set(res?.content ?? []);
          this.totalElements.set(res?.totalElements ?? 0);
          this.totalPages.set(res?.totalPages ?? 0);
          this.loading.set(false);
        },
        error: () => {
          this.toast.error(this.translate.instant('AUDIT.LOAD_FAILED'));
          this.loading.set(false);
        },
      });
  }

  private loadEventTypes(): void {
    this.auditService.getEventTypeStatus().subscribe({
      next: (types) => this.eventTypes.set(Array.isArray(types) ? types : []),
      error: () => {
        /* event types optional */
      },
    });
  }

  applyDateFilter(): void {
    if (this.datesRefused()) return;
    this.currentPage.set(0);
    this.load();
  }

  clearDateFilter(): void {
    this.fromDate = '';
    this.toDate = '';
    this.currentPage.set(0);
    this.load();
  }

  onEventTypeChange(): void {
    // Review of #1674: refused before the page moves back to the first.
    if (this.datesRefused()) return;
    this.currentPage.set(0);
    this.load();
  }

  onSearchInput(): void {
    this.searchChanges.next(this.searchTerm.trim());
  }

  prevPage(): void {
    if (this.datesRefused()) return;
    if (this.currentPage() > 0) {
      this.currentPage.update((p) => p - 1);
      this.load();
    }
  }

  nextPage(): void {
    if (this.datesRefused()) return;
    if (this.currentPage() < this.totalPages() - 1) {
      this.currentPage.update((p) => p + 1);
      this.load();
    }
  }

  getStatusClass(status: string): string {
    switch (status?.toUpperCase()) {
      case 'SUCCESS':
        return 'status-success';
      case 'FAILURE':
      case 'ERROR':
        return 'status-failure';
      default:
        return 'status-info';
    }
  }
}
