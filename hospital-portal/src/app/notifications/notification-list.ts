import { RoleContextService } from '../core/role-context.service';
import { allRows } from '../shared/all-pages';
import { Component, inject, OnInit, signal, ChangeDetectionStrategy } from '@angular/core';
import { isCriticalNotification, notificationIcon } from '../core/notification-icon';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';
import { Notification, NotificationService } from '../services/notification.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { refusalReason } from '../shared/refusal-reason';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { PluralPipe } from '../shared/i18n/plural';

import { UnbrokenIdsPipe } from '../shared/identifiers/unbroken-ids.pipe';
@Component({
  selector: 'app-notification-list',
  standalone: true,
  imports: [
    PluralPipe,
    DateTimePipe,
    ServerTimePipe,
    CommonModule,
    RouterLink,
    TranslatePipe,
    UnbrokenIdsPipe,
  ],
  templateUrl: './notification-list.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './notification-list.scss',
})
export class NotificationListComponent implements OnInit {
  readonly roles = inject(RoleContextService);
  private readonly notifService = inject(NotificationService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  notifications = signal<Notification[]>([]);
  filtered = signal<Notification[]>([]);
  loading = signal(true);
  activeFilter = signal<'all' | 'unread' | 'read'>('all');
  expandedId = signal<string | null>(null);

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    // QA D1347: every notification (all pages), not the 100 newest.
    allRows((page, size) => this.notifService.getNotifications({ page, size })).subscribe({
      next: (list) => {
        this.notifications.set(list);
        this.applyFilter();
        this.loading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('NOTIFICATIONS.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  setFilter(filter: 'all' | 'unread' | 'read'): void {
    this.activeFilter.set(filter);
    this.applyFilter();
  }

  applyFilter(): void {
    let list = this.notifications();
    const filter = this.activeFilter();
    if (filter === 'unread') list = list.filter((n) => !n.read);
    else if (filter === 'read') list = list.filter((n) => n.read);
    this.filtered.set(list);
  }

  onNotifClick(notif: Notification): void {
    // Toggle expanded panel
    this.expandedId.set(this.expandedId() === notif.id ? null : notif.id);

    // Mark as read (fires PUT + notifies shell to decrement badge)
    if (!notif.read) {
      notif.read = true;
      this.notifications.update((arr) => [...arr]);
      this.applyFilter();
      this.notifService.markAsReadAndNotify(notif.id);
    }
  }

  markAllRead(): void {
    this.notifService.markAllReadAndNotify().subscribe({
      next: () => {
        this.notifications.update((arr) => arr.map((n) => ({ ...n, read: true })));
        this.applyFilter();
        this.toast.success(this.translate.instant('NOTIFICATIONS.ALL_MARKED_READ'));
      },
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('NOTIFICATIONS.MARK_ALL_READ_FAILED'),
        ),
    });
  }

  unreadCount(): number {
    return this.notifications().filter((n) => !n.read).length;
  }

  getTypeIcon(type: string): string {
    return notificationIcon(type);
  }

  isCritical(type: string): boolean {
    return isCriticalNotification(type);
  }

  getTypeClass(type: string): string {
    if (isCriticalNotification(type)) {
      return 'notif-icon-wrap type-critical';
    }
    switch (type) {
      case 'APPOINTMENT':
        return 'notif-icon-wrap type-appointment';
      case 'LAB_RESULT':
        return 'notif-icon-wrap type-lab';
      case 'BILLING':
        return 'notif-icon-wrap type-billing';
      case 'ALERT':
        return 'notif-icon-wrap type-alert';
      case 'SYSTEM':
        return 'notif-icon-wrap type-system';
      default:
        return 'notif-icon-wrap type-default';
    }
  }
}
