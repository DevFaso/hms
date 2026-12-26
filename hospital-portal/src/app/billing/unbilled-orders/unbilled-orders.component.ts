import {
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Subscription } from 'rxjs';

import { ToastService } from '../../core/toast.service';
import { DashPipe } from '../../shared/pipes/dash.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { refusalReason } from '../../shared/refusal-reason';
import { RangePagerComponent } from '../../shared/range-pager/range-pager.component';
import {
  SetAsideReason,
  UnbilledCounts,
  UnbilledOrder,
  UnbilledOrderType,
  UnbilledOrdersService,
} from './unbilled-orders.service';

const TYPES: UnbilledOrderType[] = ['PROCEDURE_ORDER', 'TRANSFUSION', 'LAB_ORDER', 'IMAGING_ORDER'];

/**
 * QA r115: the orders carried out that no invoice names (an act or a transfusion with no visit, that could not be
 * billed on its own). Shown on the billing page as soon as there is one: each is billed on a draft, or taken off the
 * list with why.
 */
@Component({
  selector: 'app-unbilled-orders',
  standalone: true,
  imports: [
    RangePagerComponent,
    TranslateModule,
    DashPipe,
    DateTimePipe,
    KeyLabelPipe,
    ServerTimePipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './unbilled-orders.component.html',
  styleUrl: './unbilled-orders.component.scss',
})
export class UnbilledOrdersComponent {
  private readonly service = inject(UnbilledOrdersService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);

  /** Whether the reader bills (the server checks again); the others read the list. */
  readonly canBill = input(false);
  /** The draft an order was billed on, for the page to open and refresh. */
  readonly billed = output<string>();

  readonly reasons: SetAsideReason[] = ['BILLED_BY_HAND', 'NOT_CHARGED'];
  readonly pageSize = 20;
  readonly counts = signal<UnbilledCounts>({});
  readonly types = computed(() => TYPES.filter((type) => (this.counts()[type] ?? 0) > 0));
  readonly total = computed(() =>
    this.types().reduce((sum, type) => sum + (this.counts()[type] ?? 0), 0),
  );
  /** The kind of order shown. */
  readonly type = signal<UnbilledOrderType | null>(null);
  readonly page = signal(0);
  readonly typeTotal = signal(0);
  readonly rows = signal<UnbilledOrder[]>([]);
  private rowsRead?: Subscription;
  readonly failed = signal(false);
  /** The order being written, so no other step starts meanwhile. */
  readonly busy = signal<string | null>(null);
  /** The order asked why it leaves the list. */
  readonly settingAside = signal<string | null>(null);

  constructor() {
    this.load();
  }

  load(): void {
    this.failed.set(false);
    this.service
      .counts()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (counts) => {
          this.counts.set(counts ?? {});
          const shown = this.type();
          const type = shown && this.types().includes(shown) ? shown : (this.types()[0] ?? null);
          if (type) {
            this.show(type, type === shown ? this.page() : 0);
          } else {
            this.type.set(null);
            this.rows.set([]);
          }
        },
        error: () => this.failRead(),
      });
  }

  /** One kind of order, a page at a time; an older answer never replaces a newer choice. */
  show(type: UnbilledOrderType, page = 0): void {
    this.type.set(type);
    this.page.set(page);
    this.settingAside.set(null);
    this.rowsRead?.unsubscribe();
    this.rowsRead = this.service
      .page(type, page, this.pageSize)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (answer) => {
          // The last row of the last page was billed: the page before it is shown.
          if (!answer.content.length && page > 0) {
            this.show(type, page - 1);
            return;
          }
          this.rows.set(answer.content);
          this.typeTotal.set(answer.totalElements);
        },
        error: () => this.failRead(),
      });
  }

  private failRead(): void {
    this.rows.set([]);
    this.failed.set(true);
  }

  bill(order: UnbilledOrder): void {
    if (this.busy()) return;
    this.busy.set(order.orderId);
    this.service
      .bill(order)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ({ invoiceId }) => {
          this.done('BILLING.UNBILLED.BILLED');
          this.billed.emit(invoiceId);
        },
        error: (err: unknown) => this.refused(err),
      });
  }

  setAside(order: UnbilledOrder, reason: SetAsideReason): void {
    if (this.busy()) return;
    this.busy.set(order.orderId);
    this.service
      .setAside(order, reason)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: () => this.done('BILLING.UNBILLED.SET_ASIDE_DONE'),
        error: (err: unknown) => this.refused(err),
      });
  }

  private done(messageKey: string): void {
    this.busy.set(null);
    this.settingAside.set(null);
    this.toast.success(this.translate.instant(messageKey));
    this.load();
  }

  private refused(err: unknown): void {
    this.busy.set(null);
    this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.UNBILLED.FAILED'));
    // Someone else may have billed it: the list is read again.
    this.load();
  }
}
