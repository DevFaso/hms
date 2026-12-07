import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { Component, computed, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslateModule } from '@ngx-translate/core';

import { EmergencyBroadcastService } from '../services/emergency-broadcast.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';

@Component({
  selector: 'app-emergency-broadcast-banner',
  standalone: true,
  imports: [DateTimePipe, ServerTimePipe, CommonModule, TranslateModule],
  templateUrl: './emergency-broadcast-banner.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './emergency-broadcast-banner.scss',
})
export class EmergencyBroadcastBannerComponent {
  private readonly broadcast = inject(EmergencyBroadcastService);

  readonly frame = computed(() => this.broadcast.latest());
  readonly visible = computed(() => this.frame() !== null);

  readonly severityClass = computed(() => {
    const sev = (this.frame()?.severity ?? 'INFO').toUpperCase();
    if (sev === 'CRITICAL') return 'severity-critical';
    if (sev === 'WARN') return 'severity-warn';
    return 'severity-info';
  });

  dismiss(): void {
    this.broadcast.dismiss();
  }
}
