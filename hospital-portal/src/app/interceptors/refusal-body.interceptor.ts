import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { catchError, from, switchMap, throwError } from 'rxjs';

/**
 * QA r117 M-03: a refusal says why, whatever the request expected to receive.
 * The server answers a refusal in JSON ({@code message}, {@code fieldErrors}, {@code code}), but Angular
 * reads the body as the type the request asked for: a deletion answered in plain text, or a PDF, got the
 * reason as a string or a Blob that no screen reads, and showed only « n'a pas pu être enregistrée ».
 *
 * One choke point for every caller: the body reaches the other interceptors and the screens as the object
 * it is. Last in the chain, so they all see it. Anything that is not a JSON object is left as it came.
 */
export const refusalBodyInterceptor: HttpInterceptorFn = (req, next) => {
  if (req.responseType === 'json') return next(req);
  return next(req).pipe(
    catchError((err: unknown) => {
      if (!(err instanceof HttpErrorResponse)) return throwError(() => err);
      const body: unknown = err.error;
      if (typeof body === 'string') return throwError(() => withBody(err, body));
      if (typeof Blob !== 'undefined' && body instanceof Blob) {
        return from(body.text().catch(() => '')).pipe(
          switchMap((text) => throwError(() => withBody(err, text))),
        );
      }
      return throwError(() => err);
    }),
  );
};

function withBody(err: HttpErrorResponse, text: string): HttpErrorResponse {
  let error: unknown;
  try {
    error = JSON.parse(text);
  } catch {
    return err;
  }
  if (!error || typeof error !== 'object') return err;
  return new HttpErrorResponse({
    error,
    headers: err.headers,
    status: err.status,
    statusText: err.statusText,
    url: err.url ?? undefined,
  });
}
