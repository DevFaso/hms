import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  EventEmitter,
  OnChanges,
  Output,
  inject,
  input,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';

import { ImagingImagesComponent } from '../../../imaging/imaging-images/imaging-images.component';
import { ImagingReportResponse, ImagingService } from '../../../services/imaging.service';
import { ChartReviewImaging } from '../../../services/chart-review.service';
import { ModalDialogDirective } from '../../../shared/a11y/modal-dialog.directive';
import { EnumLabelPipe } from '../../../shared/pipes/enum-label.pipe';
import { DateTimePipe } from '../../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../../shared/pipes/server-time.pipe';

/**
 * QA R116-P5-01: another hospital's imaging study, opened from this hospital's chart review.
 *
 * « Ouvrir le compte rendu » used to open hospital A's order inside hospital B's imaging workspace:
 * A's record number, A's radiographer and technical note, and « Rédiger le compte rendu » on A's
 * order. Here, read only:
 * - the source hospital, named, and that changes are that hospital's;
 * - the signed report the server releases to another hospital (`GET /imaging/results/order/{id}`
 *   answers its copy: no record number, no trail, no exam record);
 * - the key images the sharing rules release (read-only rows: no upload, caption or removal);
 * - no write action, no record number, no staff of the exam and no technical note.
 */
@Component({
  selector: 'app-shared-imaging-report',
  standalone: true,
  imports: [
    TranslateModule,
    ModalDialogDirective,
    ImagingImagesComponent,
    EnumLabelPipe,
    DateTimePipe,
    ServerTimePipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './shared-imaging-report.component.html',
  styleUrl: './shared-imaging-report.component.scss',
})
export class SharedImagingReportComponent implements OnChanges {
  readonly study = input.required<ChartReviewImaging>();
  @Output() readonly closed = new EventEmitter<void>();

  private readonly imaging = inject(ImagingService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly state = signal<'loading' | 'ready' | 'none' | 'failed'>('loading');
  protected readonly report = signal<ImagingReportResponse | null>(null);

  ngOnChanges(): void {
    this.state.set('loading');
    this.report.set(null);
    this.imaging
      .getLatestReportByOrder(this.study().id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (report) => {
          this.report.set(report ?? null);
          this.state.set(report ? 'ready' : 'none');
        },
        error: (err: { status?: number }) =>
          this.state.set(err?.status === 404 ? 'none' : 'failed'),
      });
  }

  protected close(): void {
    this.closed.emit();
  }
}
