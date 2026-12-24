import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { BillingService } from './billing.service';

describe('BillingService', () => {
  let service: BillingService;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withXhr()), provideHttpClientTesting(), BillingService],
    });
    service = TestBed.inject(BillingService);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  it('counts draft and cancelled invoices across pages with the summary date scope', () => {
    service.countDraftInvoices({ fromDate: '2026-01-01' }).subscribe((n) => expect(n).toBe(23));
    const draft = httpMock.expectOne('/billing-invoices/search?page=0&size=1');
    expect(draft.request.body).toEqual({ statuses: ['DRAFT'], fromDate: '2026-01-01' });
    draft.flush({ content: [{}], totalElements: 23 });
    service.countCancelledInvoices({ fromDate: '2026-01-01' }).subscribe((n) => expect(n).toBe(2));
    const cancelled = httpMock.expectOne('/billing-invoices/search?page=0&size=1');
    expect(cancelled.request.body).toEqual({ statuses: ['CANCELLED'], fromDate: '2026-01-01' });
    cancelled.flush({ content: [{}], totalElements: 2 });
  });

  it('reports an unavailable count instead of turning a missing total into zero', () => {
    const error = jasmine.createSpy('error');
    service.countDraftInvoices().subscribe({ error });
    httpMock.expectOne('/billing-invoices/search?page=0&size=1').flush({ content: [] });
    expect(error).toHaveBeenCalled();
  });

  it('POSTs search with body filters and query-string paging', () => {
    service
      .searchInvoices(
        { statuses: ['SENT', 'PARTIALLY_PAID'], fromDate: '2026-01-01', toDate: '2026-06-30' },
        1,
        20,
      )
      .subscribe((page) => expect(page.totalElements).toBe(1));
    const req = httpMock.expectOne('/billing-invoices/search?page=1&size=20');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({
      statuses: ['SENT', 'PARTIALLY_PAID'],
      fromDate: '2026-01-01',
      toDate: '2026-06-30',
    });
    req.flush({ content: [{ id: 'i1' }], totalElements: 1, totalPages: 1, number: 1, size: 20 });
  });

  it('omits empty filters from the search body', () => {
    service.searchInvoices({}, 0, 20).subscribe();
    const req = httpMock.expectOne('/billing-invoices/search?page=0&size=20');
    expect(req.request.body).toEqual({});
    req.flush({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 });
  });

  it('POSTs a payment with its method and reference (QA D146)', () => {
    service
      .recordPayment('i1', { amount: 5000, method: 'MOBILE_MONEY', reference: 'MM-1' })
      .subscribe((inv) => expect(inv.status).toBe('PAID'));
    const req = httpMock.expectOne('/billing-invoices/i1/payments');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ amount: 5000, method: 'MOBILE_MONEY', reference: 'MM-1' });
    req.flush({ id: 'i1', status: 'PAID', amountPaid: 5000, balanceDue: 0 });
  });

  it('POSTs a reversal with its reason (QA D142)', () => {
    service.reversePayment('i1', 'p1', 'Refunded at the desk').subscribe();
    const req = httpMock.expectOne('/billing-invoices/i1/payments/p1/reverse');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ reason: 'Refunded at the desk' });
    req.flush({ id: 'i1', status: 'SENT' });
  });

  it('POSTs email with explicit attachPdf and locale', () => {
    service
      .emailInvoice('i1', { to: ['a@x.org'], attachPdf: true, locale: 'fr' })
      .subscribe((res) => expect(res.status).toBe('SENT'));
    const req = httpMock.expectOne('/billing-invoices/i1/email');
    expect(req.request.body.attachPdf).toBeTrue();
    expect(req.request.body.locale).toBe('fr');
    req.flush({ status: 'SENT', sentAt: '2026-01-01T10:00:00Z' });
  });

  it('DELETEs with text response parsing (backend answers text/plain)', () => {
    service.deleteInvoice('i1', 'state-1').subscribe((msg) => expect(msg).toBe('Invoice deleted'));
    const req = httpMock.expectOne((sent) => sent.url === '/billing-invoices/i1');
    expect(req.request.params.get('seenState')).toBe('state-1');
    expect(req.request.method).toBe('DELETE');
    expect(req.request.responseType).toBe('text');
    req.flush('Invoice deleted');
  });

  it('GETs overdue with an optional reference date', () => {
    service.getOverdue('2026-08-01').subscribe((list) => expect(list.length).toBe(0));
    const req = httpMock.expectOne('/billing-invoices/overdue?referenceDate=2026-08-01');
    expect(req.request.method).toBe('GET');
    req.flush([]);
  });
});
