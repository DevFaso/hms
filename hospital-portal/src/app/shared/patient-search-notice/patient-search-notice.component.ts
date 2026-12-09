import { ChangeDetectionStrategy, Component, inject, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

import { PatientSearchNoticeService } from '../../core/patient-search-notice.service';

/**
 * Under a patient search box: how to type a search the server will find, and,
 * when too many patients match, the request to make it more precise. Shows
 * nothing while the server compares the values as it always did.
 *
 * `searching` is whether the box holds a search: the request to refine is
 * about the search on screen, not about one typed earlier.
 */
@Component({
  selector: 'app-patient-search-notice',
  standalone: true,
  imports: [TranslateModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (notice.wordStart()) {
      <p class="patient-search-help">{{ 'COMMON.PATIENT_SEARCH_HELP' | translate }}</p>
    }
    @if (searching() && notice.refine()) {
      <p class="patient-search-refine" role="status">
        {{ 'COMMON.PATIENT_SEARCH_REFINE' | translate }}
      </p>
    }
  `,
  styles: `
    :host {
      display: block;
    }
    p {
      margin: 0.375rem 0 0;
      font-size: 0.85rem;
      color: #4b5563;
    }
    .patient-search-refine {
      color: #92400e;
      font-weight: 600;
    }
  `,
})
export class PatientSearchNoticeComponent {
  protected readonly notice = inject(PatientSearchNoticeService);
  readonly searching = input(true);
}
