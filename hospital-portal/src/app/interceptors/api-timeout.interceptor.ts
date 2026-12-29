import {
  HttpClient,
  HttpContext,
  HttpErrorResponse,
  HttpInterceptorFn,
  HttpResponse,
} from '@angular/common/http';
import { inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { mergeMap, takeUntil, tap, throwError, timer } from 'rxjs';
import { ApiTimeoutService } from '../core/api-timeout.service';
import { ConnectivityService } from '../core/connectivity.service';
import { isReadRequest } from '../core/read-only-posts';
import { BACKGROUND_REQUEST } from '../services/ws-transport';
import { environment } from '../../environments/environment';

import {
  API_TIMEOUT_BUDGETS,
  API_REACHABILITY_PROBE,
  API_TIMEOUT_PROFILE,
  withApiTimeoutProfile,
  isSignInRequest,
  timeoutNoticeMethod,
} from '../core/api-request-timeout';
export {
  API_REQUEST_TIMEOUT_MS,
  API_UPLOAD_TIMEOUT_MS,
  API_EXPORT_TIMEOUT_MS,
} from '../core/api-request-timeout';

/**
 * D3602: outermost, so CSRF bootstrap, refresh and requests waiting for a
 * refresh share a bounded deadline. Sent/progress events cannot cancel it.
 * Cancelling unsubscribes the XHR; a write may still have committed remotely.
 * Never replay a request here (in particular money or clinical writes).
 */
export const apiTimeoutInterceptor: HttpInterceptorFn = (req, next) => {
  // Local translation assets are not API calls. Let the existing startup
  // recovery handle slow assets; aborting these would remove error wording.
  // (The boot file of the sign-in page included: the language service is still
  // being built when it is asked for, so it cannot be injected below.)
  if (/(?:^|\/)assets\/i18n\/(?:boot\/)?(?:en|fr|es)\.json(?:[?#]|$)/i.test(req.url)) {
    return next(req);
  }

  const notice = inject(ApiTimeoutService);
  const connectivity = inject(ConnectivityService);
  const answersAtStart = connectivity.answersSoFar();
  const http = inject(HttpClient);
  const translate = inject(TranslateService);
  const request = withApiTimeoutProfile(req);
  const deadline = API_TIMEOUT_BUDGETS[request.context.get(API_TIMEOUT_PROFILE)!];
  const sessionEpoch = notice.sessionEpoch;
  return next(request).pipe(
    tap((event) => {
      if (
        event instanceof HttpResponse &&
        isSignInRequest(request) &&
        sessionEpoch === notice.sessionEpoch
      )
        notice.resetForSession();
    }),
    takeUntil(
      timer(deadline).pipe(
        mergeMap(() => {
          const method = timeoutNoticeMethod(request);
          // QA OFF-02: nothing was answered while this request waited: the server cannot be
          // reached, as far as this page can tell. The connection banner says so and offers to
          // try again: a read that got no answer raises no other notice (above all not one that
          // proposes a reload). A write still says that it may have been saved (the connection
          // may have gone after it reached the server).
          const wasOnline = connectivity.state() === 'online';
          const unreachable = connectivity.noteTimeout(answersAtStart);
          const withheld = unreachable && method !== null && isReadRequest(method, request.url);
          if (method && !withheld) notice.noteTimeout(method, sessionEpoch, request.url);
          if (unreachable && wasOnline && !request.context.get(API_REACHABILITY_PROBE)) {
            // One question settles which it was. Answered, whatever the status: the server is
            // there and that request was slow, so the connection is said to be back (by the
            // innermost interceptor) and the read's own notice is raised after all. Not answered:
            // the server cannot be reached, and nothing more is said.
            connectivity.probe().subscribe((answered) => {
              if (answered && withheld) notice.noteTimeout(method, sessionEpoch, request.url);
            });
          }
          return throwError(
            () =>
              new HttpErrorResponse({
                status: 504,
                statusText: 'Request timeout',
                error: {
                  code: 'REQUEST_TIMEOUT',
                  message: translate.instant('API_TIMEOUT.MESSAGE'),
                },
              }),
          );
        }),
      ),
    ),
  );
};
