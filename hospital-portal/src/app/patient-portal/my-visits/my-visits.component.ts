import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { Component, OnInit, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslateModule } from '@ngx-translate/core';
import { PatientPortalService, PortalEncounter } from '../../services/patient-portal.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { serverInstant } from '../../shared/date-utils';

@Component({
  selector: 'app-my-visits',
  standalone: true,
  imports: [DateTimePipe, ServerTimePipe, CommonModule, EnumLabelPipe, TranslateModule],
  templateUrl: './my-visits.component.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrls: ['./my-visits.component.scss', '../patient-portal-pages.scss'],
})
export class MyVisitsComponent implements OnInit {
  private readonly portal = inject(PatientPortalService);
  encounters = signal<PortalEncounter[]>([]);
  loading = signal(true);
  expandedId = signal<string | null>(null);

  ngOnInit() {
    this.portal.getMyEncounters().subscribe({
      next: (enc) => {
        // QA R116-P5-08: newest first, whatever hospital each visit was at (the server listed them by
        // hospital, so a visit today came after last week's at another hospital).
        this.encounters.set(newestFirst(enc ?? []));
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  toggleExpand(id: string): void {
    this.expandedId.set(this.expandedId() === id ? null : id);
  }
}

/** QA R116-P5-08: the visit history in date order, newest first; an undated visit last. */
export function newestFirst(visits: PortalEncounter[]): PortalEncounter[] {
  const time = (v: PortalEncounter): number => {
    const t = v.date ? serverInstant(v.date).getTime() : Number.NaN;
    return Number.isNaN(t) ? Number.NEGATIVE_INFINITY : t;
  };
  return [...visits].sort((a, b) => time(b) - time(a));
}
