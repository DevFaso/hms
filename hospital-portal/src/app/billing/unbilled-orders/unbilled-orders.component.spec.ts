import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  TestRequest,
} from '@angular/common/http/testing';

import { ToastService } from '../../core/toast.service';
import { UnbilledOrdersComponent } from './unbilled-orders.component';
import { UnbilledOrder } from './unbilled-orders.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('UnbilledOrdersComponent (QA r115)', () => {
  const URL = '/billing-invoices/unbilled-orders';
  const rows: UnbilledOrder[] = [
    {
      type: 'PROCEDURE_ORDER',
      orderId: 'o-1',
      patientId: 'p-1',
      patientName: 'Awa Fixture',
      label: 'Suture',
      servedAt: '2026-12-22T10:00:00',
    },
    { type: 'TRANSFUSION', orderId: 'o-2', patientId: 'p-1', label: 'Concentré', servedAt: null },
  ];
  let fixture: ComponentFixture<UnbilledOrdersComponent>;
  let http: HttpTestingController;
  let toast: jasmine.SpyObj<ToastService>;

  /** Answers the counts, then the page of the kind shown. */
  const answer = (left: UnbilledOrder[]): void => {
    const counts: Record<string, number> = {};
    for (const row of left) counts[row.type] = (counts[row.type] ?? 0) + 1;
    http.expectOne(`${URL}/counts`).flush(counts);
    const page = http.match((r) => r.url === URL);
    expect(page.length).toBe(left.length ? 1 : 0);
    page.forEach((r) => answerPage(r, left));
    fixture.detectChanges();
  };
  const answerPage = (read: TestRequest, left: UnbilledOrder[]): void => {
    const content = left.filter((row) => row.type === read.request.params.get('type'));
    read.flush({ content, totalElements: content.length });
  };
  const create = (canBill: boolean, left: UnbilledOrder[]): HTMLElement => {
    fixture = TestBed.createComponent(UnbilledOrdersComponent);
    fixture.componentRef.setInput('canBill', canBill);
    answer(left);
    return fixture.nativeElement as HTMLElement;
  };
  const click = (el: HTMLElement, selector: string): void => {
    el.querySelector<HTMLButtonElement>(selector)!.click();
    fixture.detectChanges();
  };

  beforeEach(() => {
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      imports: [UnbilledOrdersComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: ToastService, useValue: toast },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('shows nothing when every order is billed, and the orders of each kind as soon as one is not', () => {
    expect(create(true, []).textContent?.trim()).toBe('');

    const shown = create(true, rows);
    expect(shown.querySelectorAll('tbody tr').length).toBe(1);
    expect(shown.textContent).toContain('Awa Fixture');
    expect(shown.textContent).toContain('Suture');

    click(shown, '[data-testid="unbilled-kind-TRANSFUSION"]');
    answerPage(
      http.expectOne((r) => r.url === URL),
      rows,
    );
    fixture.detectChanges();
    expect(shown.textContent).toContain('Concentré');
    expect(shown.textContent).not.toContain('Suture');
  });

  it('bills an order: its draft is handed to the page, and what is left is read again', () => {
    const el = create(true, rows);
    const opened: string[] = [];
    fixture.componentInstance.billed.subscribe((id) => opened.push(id));

    click(el, '[data-testid="unbilled-o-1"] [data-testid="bill-order"]');
    http.expectOne(`${URL}/PROCEDURE_ORDER/o-1/bill`).flush({ invoiceId: 'inv-1' });
    answer([rows[1]]);

    expect(opened).toEqual(['inv-1']);
    expect(el.querySelector('[data-testid="unbilled-o-1"]')).toBeNull();
    // Its kind has none left: the next kind is shown.
    expect(el.querySelector('[data-testid="unbilled-o-2"]')).not.toBeNull();
  });

  it('takes an order off the list only with why', () => {
    const el = create(true, [rows[1]]);
    click(el, '[data-testid="unbilled-o-2"] [data-testid="set-aside"]');
    http.expectNone(`${URL}/TRANSFUSION/o-2/set-aside`);

    click(el, '[data-testid="set-aside-BILLED_BY_HAND"]');
    const sent = http.expectOne(`${URL}/TRANSFUSION/o-2/set-aside`);
    expect(sent.request.body).toEqual({ reason: 'BILLED_BY_HAND' });
    sent.flush(null);
    answer([]);
    expect(el.textContent?.trim()).toBe('');
  });

  it('a refusal is said, and the list is read again', () => {
    const el = create(true, rows);
    click(el, '[data-testid="unbilled-o-1"] [data-testid="bill-order"]');
    http
      .expectOne(`${URL}/PROCEDURE_ORDER/o-1/bill`)
      .flush({ message: 'Rien à facturer' }, { status: 400, statusText: 'Bad Request' });
    answer([rows[1]]);
    expect(toast.error).toHaveBeenCalledTimes(1);
    expect(el.querySelector('[data-testid="unbilled-o-1"]')).toBeNull();
  });

  it('a page emptied by the last order billed shows the page before it', () => {
    create(true, rows);
    fixture.componentInstance.show('PROCEDURE_ORDER', 1);
    http
      .expectOne((r) => r.url === URL && r.params.get('page') === '1')
      .flush({ content: [], totalElements: 20 });
    answerPage(
      http.expectOne((r) => r.url === URL && r.params.get('page') === '0'),
      rows,
    );
    expect(fixture.componentInstance.page()).toBe(0);
    expect(fixture.componentInstance.rows().length).toBe(1);
  });

  it('a reader who does not bill sees the list with no action; a failed read says so', () => {
    expect(create(false, rows).querySelector('[data-testid="bill-order"]')).toBeNull();

    fixture = TestBed.createComponent(UnbilledOrdersComponent);
    http.expectOne(`${URL}/counts`).flush(null, { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="unbilled-orders-failed"]',
      ),
    ).not.toBeNull();
  });
});
