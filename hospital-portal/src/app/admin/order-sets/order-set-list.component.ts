import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { allRows } from '../../shared/all-pages';
import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Subject, Subscription, debounceTime, switchMap } from 'rxjs';

import { OrderSetService, OrderSetSummary } from '../../services/order-set.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { AuthService } from '../../auth/auth.service';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { ReasonDialogComponent } from '../../shared/reason-dialog/reason-dialog.component';
import { refusalReason } from '../../shared/refusal-reason';

/**
 * Admin list view for CPOE order-set templates. Hospital-scoped via
 * RoleContextService; supports name-search typeahead, edit / deactivate
 * row actions, and links to {@code /admin/order-sets/new} for authoring.
 */
@Component({
  selector: 'app-order-set-list',
  standalone: true,
  imports: [
    DateTimePipe,
    ReasonDialogComponent,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    RouterLink,
    TranslatePipe,
    EnumLabelPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="order-set-admin" data-testid="order-set-admin">
      <header class="order-set-admin__header">
        <h1>{{ 'ORDER_SETS.ADMIN_TITLE' | translate }}</h1>
        <a class="btn-primary" routerLink="/admin/order-sets/new" data-testid="order-set-new">
          {{ 'ORDER_SETS.NEW' | translate }}
        </a>
      </header>

      <input
        type="search"
        class="order-set-admin__search"
        data-testid="order-set-admin-search"
        [placeholder]="'ORDER_SETS.SEARCH_PLACEHOLDER' | translate"
        [ngModel]="searchTerm()"
        (ngModelChange)="onSearch($event)"
      />

      @if (loading()) {
        <p data-testid="order-set-admin-loading">
          {{ 'ORDER_SETS.SEARCHING' | translate }}
        </p>
      }

      @if (error()) {
        <p class="order-set-admin__error" data-testid="order-set-admin-error">
          {{ 'ORDER_SETS.ERROR' | translate }}
        </p>
      }

      @if (!loading() && !error() && rows().length > 0) {
        <table class="data-table" data-testid="order-set-admin-table">
          <thead>
            <tr>
              <th>{{ 'ORDER_SETS.COL_NAME' | translate }}</th>
              <th>{{ 'ORDER_SETS.COL_VERSION' | translate }}</th>
              <th>{{ 'ORDER_SETS.COL_ITEM_COUNT' | translate }}</th>
              <th>{{ 'ORDER_SETS.COL_TYPE' | translate }}</th>
              <th>{{ 'ORDER_SETS.COL_LAST_MODIFIED' | translate }}</th>
              <th>{{ 'COMMON.ACTIONS' | translate }}</th>
            </tr>
          </thead>
          <tbody>
            @for (os of rows(); track trackById($index, os)) {
              <tr [attr.data-os-id]="os.id">
                <td>{{ os.name }}</td>
                <td>v{{ os.version }}</td>
                <td>{{ os.orderCount }}</td>
                <!-- QA D859: ELECTIVE was shown raw in FR and ES -->
                <td>{{ os.admissionType | enumLabel: 'admissionType' }}</td>
                <td>{{ os.updatedAt | serverTime | dateTime: 'dateTime' }}</td>
                <td class="actions">
                  <a
                    class="action-link"
                    [routerLink]="['/admin/order-sets', os.id]"
                    data-testid="order-set-admin-edit"
                  >
                    {{ 'COMMON.EDIT' | translate }}
                  </a>
                  <button
                    type="button"
                    class="action-link delete-link"
                    (click)="deactivate(os)"
                    data-testid="order-set-admin-deactivate"
                  >
                    {{ 'ORDER_SETS.DEACTIVATE' | translate }}
                  </button>
                </td>
              </tr>
            }
          </tbody>
        </table>
      }

      @if (!loading() && !error() && rows().length === 0) {
        <p class="order-set-admin__empty" data-testid="order-set-admin-empty">
          {{ 'ORDER_SETS.NO_RESULTS' | translate }}
        </p>
      }
    </section>

    <!-- QA D1201 (round 22): the reason is asked in the shared dialog, never a browser prompt. -->
    @if (deactivating(); as os) {
      <app-reason-dialog
        titleKey="ORDER_SETS.DEACTIVATE_REASON_PROMPT"
        confirmKey="ORDER_SETS.DEACTIVATE"
        [busy]="deactivateBusy()"
        (confirmed)="confirmDeactivate(os, $event)"
        (cancelled)="deactivating.set(null)"
      />
    }
  `,
  styles: [
    `
      .order-set-admin {
        padding: 1.5rem;
      }
      .order-set-admin__header {
        flex-wrap: wrap;
        gap: 1rem;
        display: flex;
        justify-content: space-between;
        align-items: center;
      }
      .order-set-admin__search {
        margin: 0.75rem 0;
        padding: 0.5rem;
        width: 100%;
        max-width: 480px;
      }
      .order-set-admin__error {
        color: var(--danger, #b00020);
      }
      .actions {
        display: flex;
        gap: 0.5rem;
      }
    `,
  ],
})
export class OrderSetListComponent implements OnInit {
  protected readonly rows = signal<OrderSetSummary[]>([]);
  protected readonly searchTerm = signal('');
  protected readonly loading = signal(false);
  protected readonly error = signal(false);

  private readonly orderSetService = inject(OrderSetService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly auth = inject(AuthService);
  private readonly translate = inject(TranslateService);
  private readonly searchSubject = new Subject<string>();
  private searchSub?: Subscription;

  ngOnInit(): void {
    this.searchSub = this.searchSubject
      .pipe(
        debounceTime(220),
        switchMap((term) => {
          this.loading.set(true);
          this.error.set(false);
          const hid = this.roleContext.effectiveHospitalIdForRequest() ?? '';
          // QA D1347: every order set the search matches (all pages), not the first 20.
          return allRows((page, size) => this.orderSetService.list(hid, term, page, size));
        }),
      )
      .subscribe({
        next: (rows) => {
          this.rows.set(rows);
          this.loading.set(false);
        },
        error: () => {
          this.rows.set([]);
          this.loading.set(false);
          this.error.set(true);
        },
      });
    this.searchSubject.next('');
  }

  protected onSearch(value: string): void {
    this.searchTerm.set(value);
    this.searchSubject.next(value);
  }

  protected trackById(_index: number, os: OrderSetSummary): string {
    return os.id;
  }

  /** QA D1201: the order set being deactivated; the shared reason dialog asks why. */
  protected readonly deactivating = signal<OrderSetSummary | null>(null);
  protected readonly deactivateBusy = signal(false);

  protected deactivate(os: OrderSetSummary): void {
    this.deactivating.set(os);
  }

  protected confirmDeactivate(os: OrderSetSummary, reason: string): void {
    if (this.deactivateBusy()) return;
    const actor = this.auth.getUserProfile()?.staffId ?? '';
    if (!actor) {
      this.toast.error(this.translate.instant('ORDER_SETS.NO_STAFF_CONTEXT'));
      return;
    }
    this.deactivateBusy.set(true);
    this.orderSetService.deactivate(os.id, reason, actor).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('ORDER_SETS.DEACTIVATED'));
        this.deactivateBusy.set(false);
        this.deactivating.set(null);
        // Refresh list.
        this.searchSubject.next(this.searchTerm());
      },
      error: (err: unknown) => {
        this.deactivateBusy.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ORDER_SETS.DEACTIVATE_FAILED'),
        );
      },
    });
  }
}
