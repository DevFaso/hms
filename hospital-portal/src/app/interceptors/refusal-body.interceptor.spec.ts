import {
  HttpClient,
  HttpErrorResponse,
  provideHttpClient,
  withInterceptors,
  withXhr,
} from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom, Observable } from 'rxjs';

import { BillingService } from '../services/billing.service';
import { refusalReason } from '../shared/refusal-reason';
import { refusalBodyInterceptor } from './refusal-body.interceptor';

/** QA r117 M-03: the server's reason reaches the screen, whatever the request expected to receive. */
describe('refusalBodyInterceptor', () => {
  const REASON = 'Ajoutez d’abord la consultation sur la facture d’ENC-2.';
  let http: HttpTestingController;
  let billing: BillingService;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withXhr(), withInterceptors([refusalBodyInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    billing = TestBed.inject(BillingService);
  });

  afterEach(() => http.verify());

  async function refused(
    call: Observable<unknown>,
    answer: (request: ReturnType<HttpTestingController['expectOne']>) => void,
  ): Promise<HttpErrorResponse> {
    const outcome = firstValueFrom(call).then(
      () => fail('not refused') as never,
      (err: HttpErrorResponse) => err,
    );
    answer(http.expectOne(() => true));
    return outcome;
  }

  const conflict = { status: 400, statusText: 'Bad Request' };

  it('a line that cannot be removed says why', async () => {
    const err = await refused(billing.deleteInvoiceItem('line-1', 'Erreur'), (request) =>
      request.flush(JSON.stringify({ message: REASON }), conflict),
    );
    expect(refusalReason(err)).toBe(REASON);
    expect(err.status).toBe(400);
  });

  it('an invoice that cannot be deleted says why, with the reason on its field', async () => {
    const err = await refused(billing.deleteInvoice('inv-1', 'state-1'), (request) =>
      request.flush(
        JSON.stringify({ message: 'Demande refusée', fieldErrors: { reason: REASON } }),
        conflict,
      ),
    );
    expect(refusalReason(err)).toBe(REASON);
  });

  it('a PDF that cannot be made says why', async () => {
    const err = await refused(billing.getInvoicePdf('inv-1'), (request) =>
      request.flush(new Blob([JSON.stringify({ message: REASON })]), conflict),
    );
    expect(refusalReason(err)).toBe(REASON);
  });

  it('leaves a body that is not a JSON object as it came, and a JSON request alone', async () => {
    for (const body of ['Bad gateway', '"text"']) {
      const err = await refused(billing.deleteInvoice('inv-1', 'state-1'), (request) =>
        request.flush(body, conflict),
      );
      expect(err.error).toBe(body);
    }
    const err = await refused(TestBed.inject(HttpClient).get('/anything'), (request) =>
      request.flush({ message: REASON }, conflict),
    );
    expect(refusalReason(err)).toBe(REASON);
  });
});
