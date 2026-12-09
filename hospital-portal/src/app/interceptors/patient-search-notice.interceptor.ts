import { HttpInterceptorFn, HttpResponse } from '@angular/common/http';
import { inject } from '@angular/core';
import { tap } from 'rxjs';

import {
  PATIENT_SEARCH_HEADER,
  PatientSearchNoticeService,
  isPatientSearchUrl,
} from '../core/patient-search-notice.service';

/**
 * Every patient search tells the search boxes how the server read it
 * (`X-Patient-Search`): by the start of a name's words, and whether more
 * patients matched than it reads. One place, so the shared picker and the
 * hand-written typeaheads say the same thing.
 */
export const patientSearchNoticeInterceptor: HttpInterceptorFn = (req, next) => {
  if (!isPatientSearchUrl(req.url)) return next(req);
  const notice = inject(PatientSearchNoticeService);
  return next(req).pipe(
    tap((event) => {
      if (event instanceof HttpResponse) notice.note(event.headers.get(PATIENT_SEARCH_HEADER));
    }),
  );
};
