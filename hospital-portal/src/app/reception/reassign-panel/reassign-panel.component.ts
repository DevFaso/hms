import {
  ChangeDetectionStrategy,
  Component,
  OnInit,
  computed,
  inject,
  output,
  signal,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { AppointmentToReassign, AppointmentService } from '../../services/appointment.service';
import { ClockTimePipe } from '../../shared/pipes/clock-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';

/**
 * QA r111 P3-01: the visits whose practitioner was deactivated. Nothing was cancelled: each one
 * opens on the appointment page, where reception reschedules it with another practitioner or
 * cancels it with a reason. Either takes it off this list.
 */
@Component({
  selector: 'app-reassign-panel',
  standalone: true,
  imports: [
    RouterLink,
    TranslateModule,
    ClockTimePipe,
    DateTimePipe,
    ServerTimePipe,
    EnumLabelPipe,
  ],
  templateUrl: './reassign-panel.component.html',
  styleUrl: './reassign-panel.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ReassignPanelComponent implements OnInit {
  private readonly appointments = inject(AppointmentService);

  /** One page of the list; reception pages through the rest (QA r111 P3-01 review: no visit out of reach). */
  static readonly PAGE_SIZE = 25;

  readonly rows = signal<AppointmentToReassign[]>([]);
  readonly total = signal(0);
  readonly page = signal(0);
  readonly totalPages = computed(() =>
    Math.max(1, Math.ceil(this.total() / ReassignPanelComponent.PAGE_SIZE)),
  );
  readonly loading = signal(false);
  /** QA r112 R112-04: the list's total, so the desk's badge and banner follow what reception sees. */
  readonly totalChange = output<number>();
  readonly failed = signal(false);

  ngOnInit(): void {
    this.load();
  }

  goTo(page: number): void {
    if (page < 0 || page >= this.totalPages() || page === this.page()) return;
    this.page.set(page);
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.failed.set(false);
    this.appointments.toReassign(this.page(), ReassignPanelComponent.PAGE_SIZE).subscribe({
      next: (page) => {
        const rows = page.content ?? [];
        this.rows.set(rows);
        this.total.set(page.totalElements ?? rows.length);
        this.totalChange.emit(this.total());
        this.loading.set(false);
        // A page emptied by work done elsewhere: step back to the last page that has rows.
        if (!rows.length && this.page() > 0) {
          this.page.set(Math.min(this.page() - 1, this.totalPages() - 1));
          this.load();
        }
      },
      error: () => {
        this.failed.set(true);
        this.loading.set(false);
      },
    });
  }
}
