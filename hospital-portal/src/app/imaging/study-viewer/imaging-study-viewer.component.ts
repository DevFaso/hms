import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
} from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { finalize, Subscription } from 'rxjs';

import { DocumentContextService } from '../../core/document-context.service';
import {
  ImagingPacsService,
  ImagingStudyInstance,
  ImagingStudyViewer,
  ImagingViewerStatus,
} from '../../services/imaging-pacs.service';

/** The viewer's states the template words: the server's, plus the two of the request itself. */
export type ImagingViewerUiState = 'IDLE' | 'LOADING' | 'ERROR' | ImagingViewerStatus;

/**
 * The in-app image viewer of one imaging report (V317).
 *
 * Every frame comes through e-Keneya's own API (`/imaging/dicom/reports/{id}/...`),
 * already rendered to JPEG/PNG by the PACS (DICOMweb `/rendered`), so the
 * browser shows a plain image: no DICOM parser, no viewer bundle, no direct
 * connection to the PACS. Frames are fetched with the session as Blobs and
 * shown through object URLs, revoked as soon as they are replaced.
 *
 * Loads nothing until the clinician asks: a report list does not hit the PACS.
 */
@Component({
  selector: 'app-imaging-study-viewer',
  standalone: true,
  imports: [TranslateModule],
  templateUrl: './imaging-study-viewer.component.html',
  styleUrl: './imaging-study-viewer.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ImagingStudyViewerComponent {
  private readonly pacs = inject(ImagingPacsService);
  /** Review of #1729: another report's study lets the previous one's frames go. */
  private readonly documentContext = inject(DocumentContextService);

  /** The report whose study is shown. */
  readonly reportId = input.required<string>();
  /** Whether the report already names its study (a study UID or an accession number). */
  readonly studyLinked = input(false);

  readonly state = signal<ImagingViewerUiState>('IDLE');
  /**
   * QA D2467 (r64): whether the report's hospital has a PACS connected, asked
   * once without calling the PACS. Until it says yes, nothing is shown: no
   * « Voir les images » that can only answer « not enabled ».
   */
  readonly ready = signal(false);
  readonly manifest = signal<ImagingStudyViewer | null>(null);
  readonly index = signal(0);
  readonly frame = signal(1);
  readonly imageUrl = signal<string | null>(null);
  readonly imageLoading = signal(false);
  readonly imageFailed = signal(false);
  readonly invert = signal(false);
  readonly brightness = signal(100);
  readonly contrast = signal(100);
  readonly zoom = signal(1);

  readonly instances = computed<ImagingStudyInstance[]>(() => this.manifest()?.instances ?? []);
  readonly current = computed<ImagingStudyInstance | null>(
    () => this.instances()[this.index()] ?? null,
  );
  /** The last position of the image slider (the manifest is the whole list the server sent). */
  readonly lastIndex = computed(() => Math.max(0, this.instances().length - 1));
  /** The pager ends: the first/last image, the first/last frame. */
  readonly hasPrev = computed(() => this.index() > 0);
  readonly hasNext = computed(() => this.index() < this.lastIndex());
  readonly frameHasPrev = computed(() => this.frame() > 1);
  readonly frameHasNext = computed(() => this.frame() < this.frameCount());
  readonly frameCount = computed(() => Math.max(1, this.current()?.numberOfFrames ?? 1));
  readonly imageFilter = computed(
    () =>
      `brightness(${this.brightness()}%) contrast(${this.contrast()}%)` +
      (this.invert() ? ' invert(1)' : ''),
  );

  private frameSub: Subscription | null = null;
  /** Which frame read is current: a read replaced, closed or destroyed says nothing when it ends. */
  private frameSeq = 0;
  private manifestSub: Subscription | null = null;
  private readySub: Subscription | null = null;

  constructor() {
    let shownReportId: string | null = null;
    effect(() => {
      const reportId = this.reportId();
      // Review of #1729: the same viewer, given another report (another patient's study): the
      // previous study's frames go, and a frame still on its way is cancelled.
      if (shownReportId !== null && shownReportId !== reportId) {
        untracked(() => {
          this.documentContext.subjectChanged();
          this.close();
        });
      }
      shownReportId = reportId;
      this.readySub?.unsubscribe();
      this.ready.set(false);
      this.readySub = this.pacs.viewerReady(reportId).subscribe({
        next: (answer) => this.ready.set(!!answer?.ready),
        error: () => this.ready.set(false),
      });
    });
    inject(DestroyRef).onDestroy(() => {
      this.readySub?.unsubscribe();
      this.manifestSub?.unsubscribe();
      this.frameSeq++;
      this.frameSub?.unsubscribe();
      this.revoke();
    });
  }

  /** Asks the server for the study: its state and, when available, its images. */
  open(): void {
    this.manifestSub?.unsubscribe();
    this.state.set('LOADING');
    this.manifestSub = this.pacs.viewer(this.reportId()).subscribe({
      next: (m) => {
        this.manifest.set(m);
        this.state.set(m.status);
        this.index.set(0);
        this.frame.set(1);
        if (m.status === 'AVAILABLE' && m.instances.length > 0) {
          this.loadFrame();
        }
      },
      error: () => this.state.set('ERROR'),
    });
  }

  close(): void {
    this.manifestSub?.unsubscribe();
    this.frameSeq++;
    this.frameSub?.unsubscribe();
    this.revoke();
    this.manifest.set(null);
    this.state.set('IDLE');
  }

  go(delta: number): void {
    const count = this.instances().length;
    if (count === 0) return;
    const next = Math.min(count - 1, Math.max(0, this.index() + delta));
    if (next === this.index()) return;
    this.index.set(next);
    this.frame.set(1);
    this.loadFrame();
  }

  goTo(position: number): void {
    const count = this.instances().length;
    const next = Math.min(count - 1, Math.max(0, Math.round(position)));
    if (Number.isNaN(next) || next === this.index()) return;
    this.index.set(next);
    this.frame.set(1);
    this.loadFrame();
  }

  goFrame(delta: number): void {
    const next = Math.min(this.frameCount(), Math.max(1, this.frame() + delta));
    if (next === this.frame()) return;
    this.frame.set(next);
    this.loadFrame();
  }

  onKey(event: KeyboardEvent): void {
    switch (event.key) {
      case 'ArrowRight':
      case 'ArrowDown':
        event.preventDefault();
        this.go(1);
        break;
      case 'ArrowLeft':
      case 'ArrowUp':
        event.preventDefault();
        this.go(-1);
        break;
      case 'PageDown':
        event.preventDefault();
        this.goFrame(1);
        break;
      case 'PageUp':
        event.preventDefault();
        this.goFrame(-1);
        break;
    }
  }

  setBrightness(value: string): void {
    this.brightness.set(clamp(Number(value), 20, 300));
  }

  setContrast(value: string): void {
    this.contrast.set(clamp(Number(value), 20, 300));
  }

  zoomBy(factor: number): void {
    this.zoom.set(clamp(Math.round(this.zoom() * factor * 100) / 100, 0.5, 4));
  }

  reset(): void {
    this.invert.set(false);
    this.brightness.set(100);
    this.contrast.set(100);
    this.zoom.set(1);
  }

  private loadFrame(): void {
    const instance = this.current();
    if (!instance) return;
    const seq = ++this.frameSeq;
    this.frameSub?.unsubscribe();
    // Review of #1729 (High): the previous frame's image goes before the next is asked for, so a
    // frame number is never shown over another frame's image, while it loads or if it never comes.
    this.revoke();
    this.imageLoading.set(true);
    this.imageFailed.set(false);
    let settled = false;
    this.frameSub = this.pacs
      .frame(this.reportId(), instance, this.frame())
      .pipe(
        // Review of #1729: a read cancelled by a change of subject completes without a value: the
        // frame is said to be unavailable, never left loading.
        finalize(() => {
          if (seq !== this.frameSeq) return;
          this.imageLoading.set(false);
          if (!settled) this.imageFailed.set(true);
        }),
      )
      .subscribe({
        next: (blob) => {
          settled = true;
          this.revoke();
          this.imageUrl.set(URL.createObjectURL(blob));
          this.imageLoading.set(false);
        },
        error: () => {
          settled = true;
          this.revoke();
          this.imageLoading.set(false);
          this.imageFailed.set(true);
        },
      });
  }

  private revoke(): void {
    const url = this.imageUrl();
    if (url) {
      URL.revokeObjectURL(url);
      this.imageUrl.set(null);
    }
  }
}

function clamp(value: number, min: number, max: number): number {
  if (Number.isNaN(value)) return min;
  return Math.min(max, Math.max(min, value));
}
