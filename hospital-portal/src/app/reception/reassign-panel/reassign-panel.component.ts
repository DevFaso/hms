import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { AppointmentResponse, AppointmentService } from '../../services/appointment.service';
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

  readonly rows = signal<AppointmentResponse[]>([]);
  readonly total = signal(0);
  readonly loading = signal(false);
  readonly failed = signal(false);

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.failed.set(false);
    this.appointments.toReassign(0, 100).subscribe({
      next: (page) => {
        const rows = page.content ?? [];
        this.rows.set(rows);
        this.total.set(page.totalElements ?? rows.length);
        this.loading.set(false);
      },
      error: () => {
        this.failed.set(true);
        this.loading.set(false);
      },
    });
  }
}
