import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  Input,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { DomSanitizer, SafeUrl } from '@angular/platform-browser';
import { TranslateModule } from '@ngx-translate/core';
import {
  PatientImagingImage,
  PatientImagingReport,
  PatientImagingService,
  PatientImagingStudy,
} from '../../services/patient-imaging.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { printOnly } from '../../shared/print/print-only';
import { PrintLabelService, printFileName } from '../../services/print-label.service';
import { DialogA11yDirective } from '../../shared/a11y/dialog-a11y.directive';
import { refusalReason } from '../../shared/refusal-reason';
import { PrintIdentityComponent } from '../../shared/print/print-identity.component';

/**
 * QA D2342 (r63, High): « Imagerie », the patient's released imaging reports.
 *
 * Each study lists its released reports (the signed original, then its signed
 * addenda) with the signer and the signing date, and the key images released
 * with it (#1223). Nothing unsigned ever reaches this page: the server lists
 * released reports only, as the patient's copy. Images are read as
 * authenticated blobs from the patient's own endpoint, never a public URL.
 */
@Component({
  selector: 'app-my-imaging',
  standalone: true,
  imports: [
    TranslateModule,
    EnumLabelPipe,
    ServerTimePipe,
    DateTimePipe,
    DialogA11yDirective,
    PrintIdentityComponent,
  ],
  templateUrl: './my-imaging.component.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrls: ['./my-imaging.component.scss', '../patient-portal-pages.scss'],
})
export class MyImagingComponent implements OnInit {
  private readonly imaging = inject(PatientImagingService);
  private readonly sanitizer = inject(DomSanitizer);
  private readonly printService = inject(PrintLabelService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /**
   * QA D2641 (r65): a caregiver reads the grantor's released imaging inside
   * « Accès famille ». The reads go through the proxy endpoints, which check
   * the grant (records permission) and leave out a study ordered in a
   * sensitive visit (ProxyRecordFilter). Null: the patient's own imaging.
   */
  @Input() grantorPatientId: string | null = null;
  /** Inside another page (the family-access viewer): no page title of its own. */
  @Input() embedded = false;

  readonly studies = signal<PatientImagingStudy[]>([]);
  readonly loading = signal(true);
  readonly failed = signal(false);
  readonly failureReason = signal<string | null>(null);
  readonly empty = computed(() => !this.loading() && !this.failed() && this.studies().length === 0);

  /** Image id → object URL of its bytes, once read. */
  readonly thumbs = signal<Record<string, SafeUrl>>({});
  /** The image open full size, or null. */
  readonly viewer = signal<{ url: SafeUrl; caption: string | null } | null>(null);

  private readonly objectUrls = new Map<string, string>();

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      for (const url of this.objectUrls.values()) URL.revokeObjectURL(url);
      this.objectUrls.clear();
    });
  }

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.failed.set(false);
    this.failureReason.set(null);
    this.imaging.studies(this.grantorPatientId).subscribe({
      next: (list) => {
        this.studies.set(list ?? []);
        this.loading.set(false);
        for (const study of list ?? []) {
          for (const image of study.images ?? []) {
            if (this.isPicture(image)) this.readThumb(image);
          }
        }
      },
      error: (err: unknown) => {
        this.failureReason.set(refusalReason(err));
        this.failed.set(true);
        this.loading.set(false);
      },
    });
  }

  isPicture(image: PatientImagingImage): boolean {
    return image.contentType.startsWith('image/');
  }

  /** The original read is "Compte rendu", a later signed version is labelled by its kind. */
  isAddendum(report: PatientImagingReport, index: number): boolean {
    return index > 0 || report.reportStatus === 'ADDENDUM';
  }

  /** QA D2643 (r65): the study's latest released report carries whom it is about. */
  identityOf(study: PatientImagingStudy): PatientImagingReport | null {
    return study.reports.length ? study.reports[study.reports.length - 1] : null;
  }

  /** The prescriber of the study, as its reports name it. */
  prescriberOf(study: PatientImagingStudy): string | null {
    return this.identityOf(study)?.orderingProviderName ?? null;
  }

  studyTitle(study: PatientImagingStudy): string | null {
    return study.studyType || study.reports[0]?.reportTitle || null;
  }

  private readThumb(image: PatientImagingImage): void {
    if (this.objectUrls.has(image.id)) return;
    this.imaging.image(image.id, this.grantorPatientId).subscribe({
      next: (blob) => {
        const url = URL.createObjectURL(blob);
        this.objectUrls.set(image.id, url);
        this.thumbs.update((all) => ({
          ...all,
          [image.id]: this.sanitizer.bypassSecurityTrustUrl(url),
        }));
      },
      // A picture that cannot be read leaves its placeholder; the report text stays.
      error: () => undefined,
    });
  }

  openImage(image: PatientImagingImage): void {
    // Review of #1743: every selection, a picture as much as a report, replaces the document asked
    // for before it: a blocked report's offer goes, and a report still on its way is dropped.
    const ticket = this.printService.reserve();
    const known = this.objectUrls.get(image.id);
    if (known && this.isPicture(image)) {
      this.viewer.set({
        url: this.sanitizer.bypassSecurityTrustUrl(known),
        caption: image.caption ?? null,
      });
      return;
    }
    if (!this.isPicture(image)) {
      // A PDF opens in the browser's own viewer, from the authenticated bytes; where the browser
      // blocks that tab (it opens after the download, not on the click), the reader is offered
      // the save, never given it unasked (shared/blocked-pdf/blocked-pdf.service.ts). Keyed to
      // this image: the offer names it.
      this.printService
        .printPdf(
          this.imaging.image(image.id, this.grantorPatientId),
          printFileName('imagerie', image.id),
          ticket,
        )
        .subscribe({ error: () => undefined });
      return;
    }
    this.imaging.image(image.id, this.grantorPatientId).subscribe({
      next: (blob) => {
        const url = URL.createObjectURL(blob);
        this.objectUrls.set(image.id, url);
        // Review of #1745: picture A answering after picture B was chosen is kept for later, never
        // drawn over B.
        if (!this.printService.isCurrent(ticket)) return;
        this.viewer.set({
          url: this.sanitizer.bypassSecurityTrustUrl(url),
          caption: image.caption ?? null,
        });
      },
      error: () => undefined,
    });
  }

  closeViewer(): void {
    this.viewer.set(null);
  }

  /** Prints this study's reports alone (shared print isolation). */
  print(study: PatientImagingStudy): void {
    const card = this.host.nativeElement.querySelector<HTMLElement>(
      `[data-study-id="${CSS.escape(study.imagingOrderId)}"]`,
    );
    if (card) printOnly(card);
  }
}
