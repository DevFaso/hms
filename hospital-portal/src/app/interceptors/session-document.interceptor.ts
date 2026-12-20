import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { takeUntil } from 'rxjs';

import { DocumentContextService } from '../core/document-context.service';

/**
 * Review of #1729: a document (a PDF, an image, an export: every
 * `responseType: 'blob'` read) still on its way when the session ends is
 * cancelled, so it reaches nobody: no tab opens, no save is offered on the
 * sign-in page, nothing lands in the downloads folder of a shared computer
 * for the next person. The XHR is aborted; the caller's observable completes
 * without a value.
 *
 * One choke point for every caller (print-label openForPrint, the patient's
 * imaging, billing and pharmacy PDFs, exports), so a new document read is
 * covered without a change of its own. The same holds when the page moves to
 * another patient or the acting hospital changes (DocumentContextService), so
 * a document asked for on patient A's chart never arrives on patient B's.
 * BlockedPdfService also refuses a PDF that arrives after the sign-out by any
 * other road.
 */
export const sessionDocumentInterceptor: HttpInterceptorFn = (req, next) => {
  if (req.responseType !== 'blob') return next(req);
  return next(req).pipe(takeUntil(inject(DocumentContextService).contextChanged$));
};
