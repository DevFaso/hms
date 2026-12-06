import {
  ChangeDetectionStrategy,
  Component,
  Input,
  OnChanges,
  OnDestroy,
  inject,
  signal,
} from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { TranslateModule } from '@ngx-translate/core';
import { Subscription } from 'rxjs';
import { backgroundRequestOptions } from '../../services/ws-transport';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';

export interface FrontDeskVisit {
  id: string;
  occurredAt: string | null;
  encounterType: string | null;
  status: string | null;
  departmentName: string | null;
}
export interface FrontDeskVisitPage {
  items: FrontDeskVisit[];
  hasNext: boolean;
}

@Component({
  selector: 'app-front-desk-visit-history',
  standalone: true,
  imports: [TranslateModule, ServerTimePipe, DateTimePipe, EnumLabelPipe],
  templateUrl: './front-desk-visit-history.component.html',
  styleUrl: './front-desk-visit-history.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class FrontDeskVisitHistoryComponent implements OnChanges, OnDestroy {
  @Input({ required: true }) patientId = '';
  @Input({ required: true }) hospitalId: string | null = null;
  private readonly http = inject(HttpClient);
  private request?: Subscription;
  readonly items = signal<FrontDeskVisit[]>([]);
  readonly loading = signal(false);
  readonly error = signal(false);
  readonly hasNext = signal(false);
  readonly page = signal(0);

  ngOnChanges(): void {
    this.load(0);
  }
  ngOnDestroy(): void {
    this.request?.unsubscribe();
  }

  load(page: number): void {
    if (page < 0) return;
    this.request?.unsubscribe();
    this.items.set([]);
    this.hasNext.set(false);
    this.error.set(false);
    this.loading.set(true);
    this.page.set(page);
    if (!this.patientId || !this.hospitalId) {
      this.loading.set(false);
      this.error.set(true);
      return;
    }
    this.request = this.http
      .get<FrontDeskVisitPage>(
        `/reception/patients/${encodeURIComponent(this.patientId)}/visit-history`,
        { ...backgroundRequestOptions(), params: { page } },
      )
      .subscribe({
        next: (result) => {
          this.items.set(result.items);
          this.hasNext.set(result.hasNext);
          this.loading.set(false);
        },
        error: () => {
          this.error.set(true);
          this.loading.set(false);
        },
      });
  }
}
