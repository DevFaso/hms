import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';
import { HttpHeaders, HttpResponse } from '@angular/common/http';
import { MyBillingComponent } from './my-billing.component';
import {
  PatientPortalService,
  PortalInvoice,
  mapPortalInvoice,
} from '../../services/patient-portal.service';
import { formatCfa } from '../../shared/i18n/app-locale';
import fr from '../../../assets/i18n/fr.json';

/**
 * The patient's statements and the pay-an-invoice dialog. Asserted through the
 * rendered DOM in French (the #661 shape): the refusal, the success line and
 * the fallback title only count once the page shows them translated.
 */
describe('MyBillingComponent', () => {
  let fixture: ComponentFixture<MyBillingComponent>;
  let component: MyBillingComponent;
  let portal: jasmine.SpyObj<PatientPortalService>;

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const text = (selector: string): string =>
    host().querySelector(selector)?.textContent?.trim() ?? '';

  function invoice(overrides: Partial<PortalInvoice> = {}): PortalInvoice {
    return {
      id: 'inv1',
      invoiceNumber: '001',
      date: '2026-09-01',
      dueDate: '2026-09-30',
      amount: 100,
      paid: 0,
      balance: 100,
      status: 'SENT',
      facility: '',
      ...overrides,
    };
  }

  function create(invoices: PortalInvoice[]): void {
    portal.getMyInvoices.and.returnValue(of(invoices));
    fixture = TestBed.createComponent(MyBillingComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  function openDialog(): void {
    (host().querySelector('.pay-btn') as HTMLElement).click();
    fixture.detectChanges();
  }

  beforeEach(() => {
    portal = jasmine.createSpyObj<PatientPortalService>('PatientPortalService', [
      'getMyInvoices',
      'payInvoice',
      'getMyInvoiceDetail',
      'getMyInvoicePdf',
      'getMyReceiptPdf',
    ]);
    TestBed.configureTestingModule({
      imports: [MyBillingComponent, TranslateModule.forRoot()],
      providers: [{ provide: PatientPortalService, useValue: portal }],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PORTAL: {
        BILLING: {
          EMPTY_TITLE: 'Aucune facture',
          MEDICAL_SERVICES: 'Services médicaux',
          PAY_NOW: 'Payer',
          MAKE_PAYMENT: 'Effectuer un paiement',
          AMOUNT_EXCEEDS: 'Le montant dépasse le solde dû',
          AMOUNT_EXCEEDS_PENDING: 'Au plus {{max}} : {{pending}} en attente',
          PENDING_DECLARED: 'Déjà déclaré',
          CREDITED_TO: 'Reporté sur la facture {{number}}',
          PAYMENT_PENDING: 'Paiement de {{amount}} déclaré, en attente de confirmation',
          PAYMENT_FAILED: 'Le paiement a échoué',
        },
      },
      PORTAL_PAY_HOWTO: {
        DECLARE_BUTTON: 'Déclarer un paiement',
        DECLARE_TITLE: 'Déclarer un paiement déjà effectué',
      },
    });
  });

  it('shows the translated empty state when there is no invoice', () => {
    create([]);
    expect(text('.portal-empty h3')).toBe('Aucune facture');
  });

  it('titles an invoice with no description or facility in French', () => {
    create([invoice()]);
    expect(text('.pli-title')).toBe('Services médicaux');
  });

  it('offers Pay only on an unpaid invoice that has been issued', () => {
    create([
      invoice({ id: 'a' }),
      invoice({ id: 'b', status: 'DRAFT' }),
      invoice({ id: 'c', balance: 0, status: 'PAID' }),
    ]);
    expect(host().querySelectorAll('.pay-btn').length).toBe(1);
    // QA D2355: it declares a payment made at the cashier; it never takes money.
    expect(text('.pay-btn')).toContain('Déclarer un paiement');
  });

  it('QA D202: a cancelled invoice is neither owed nor payable', () => {
    create([
      invoice({ id: 'a', balance: 7900 }),
      invoice({ id: 'b', balance: 5000, status: 'CANCELLED' }),
    ]);
    expect(component.totalBalance()).toBe(7900);
    expect(host().querySelectorAll('.pay-btn').length).toBe(1);
  });

  it('QA D1071: a cancelled invoice never wears the paid check', () => {
    create([
      invoice({ id: 'x', balance: 0, status: 'CANCELLED' }),
      invoice({ id: 'y', balance: 0, paid: 100, status: 'PAID' }),
    ]);
    const icons = Array.from(host().querySelectorAll('.pli-icon'));
    expect(icons[0].getAttribute('data-tone')).toBe('cancelled');
    expect(icons[0].textContent?.trim()).not.toBe('check_circle');
    expect(icons[1].getAttribute('data-tone')).toBe('paid');
    expect(icons[1].textContent?.trim()).toBe('check_circle');
    expect((icons[0] as HTMLElement).style.background).toBe('');
  });

  it('QA D1089: an empty amount is answered, not ignored', () => {
    create([invoice({ balance: 50 })]);
    openDialog();
    // Round 28 (QA D1302): cash, so the blank reference is not refused too and
    // the amount's own reason is the whole message.
    component.payMethod = 'CASH';
    component.payAmount = null as unknown as number;
    // Round 19 (NOT_FIXED in round 18): the DOM is rendered with the empty
    // amount BEFORE the click, as the patient sees it. "Payer" used to be
    // disabled then, so the message below could never appear.
    fixture.detectChanges();
    const pay = host().querySelector('.pay-submit-btn') as HTMLButtonElement;
    expect(pay.disabled).toBeFalse();
    pay.click();
    fixture.detectChanges();
    expect(portal.payInvoice).not.toHaveBeenCalled();
    expect(component.payError()).toBe('BILLING.PAYMENT_AMOUNT_REQUIRED');
    expect(host().textContent).toContain('BILLING.PAYMENT_AMOUNT_REQUIRED');
  });

  it('QA D1089: a zero amount is answered the same way', () => {
    create([invoice({ balance: 50 })]);
    openDialog();
    // Round 28 (QA D1302): cash, so the blank reference is not refused too and
    // the amount's own reason is the whole message.
    component.payMethod = 'CASH';
    component.payAmount = 0;
    fixture.detectChanges();
    (host().querySelector('.pay-submit-btn') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(portal.payInvoice).not.toHaveBeenCalled();
    expect(component.payError()).toBe('BILLING.PAYMENT_AMOUNT_REQUIRED');
  });

  it('QA D1302: a blank amount and a blank reference are named and marked in one press', () => {
    create([invoice({ balance: 50 })]);
    openDialog();
    component.payAmount = null as unknown as number;
    component.payMethod = 'MOBILE_MONEY';
    component.payReference = '';
    fixture.detectChanges();
    (host().querySelector('.pay-submit-btn') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(portal.payInvoice).not.toHaveBeenCalled();
    expect(component.payError()).toContain('BILLING.PAYMENT_AMOUNT_REQUIRED');
    expect(component.payError()).toContain('PORTAL.BILLING.REFERENCE_REQUIRED');
    expect(host().querySelector('#payAmount')?.getAttribute('aria-invalid')).toBe('true');
    expect(host().querySelector('#payRef')?.getAttribute('aria-invalid')).toBe('true');
    // Each field carries its own reason, not the other's.
    expect(host().querySelector('#payRef-invalid-msg')?.textContent).toBe(
      'PORTAL.BILLING.REFERENCE_REQUIRED',
    );
    expect(host().querySelector('#payAmount')?.hasAttribute('required')).toBeTrue();
  });

  it('QA D254: a paid invoice shows its total, not 0', () => {
    create([invoice({ id: 'c', amount: 2500, paid: 2500, balance: 0, status: 'PAID' })]);
    expect(text('.pli-amount').replace(/\D/g, '')).toBe('2500');
  });

  it('opens the dialog prefilled with the balance', () => {
    create([invoice({ balance: 75 })]);
    openDialog();
    expect(text('[role="dialog"] h3')).toContain('Déclarer un paiement déjà effectué');
    expect(component.payAmount).toBe(75);
  });

  it('QA D421: the dialog shows what is pending and prefills only what is left to declare', () => {
    // The QA: 150 owed, 100 MOBILE_MONEY + 50 CARD already declared.
    create([invoice({ balance: 300, amount: 300, pending: 150 })]);
    openDialog();
    expect(component.payAmount).toBe(150);
    expect(text('.pay-pending')).toContain('Déjà déclaré');
  });

  it('QA D421: an amount above what is left is refused in the figures on screen', () => {
    create([invoice({ balance: 300, amount: 300, pending: 150 })]);
    openDialog();
    // Round 28 (QA D1302): cash, so the blank reference is not refused too and
    // the amount's own reason is the whole message.
    component.payMethod = 'CASH';
    component.payAmount = 200;
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    fixture.detectChanges();
    expect(portal.payInvoice).not.toHaveBeenCalled();
    expect(text('.pay-error')).toBe(`Au plus ${formatCfa(150)} : ${formatCfa(150)} en attente`);
  });

  it('QA D428: a folded copay names the invoice it was credited to', () => {
    create([
      invoice({
        id: 'cp',
        balance: 0,
        paid: 0,
        amount: 1000,
        status: 'CANCELLED',
        creditedTo: 'RHA-21',
      }),
    ]);
    expect(text('.pli-status')).toBe('Reporté sur la facture RHA-21');
  });

  it('refuses an amount above the balance on screen, without calling the server', () => {
    create([invoice({ balance: 50 })]);
    openDialog();
    // Round 28 (QA D1302): cash, so the blank reference is not refused too and
    // the amount's own reason is the whole message.
    component.payMethod = 'CASH';
    component.payAmount = 100;
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    fixture.detectChanges();
    expect(portal.payInvoice).not.toHaveBeenCalled();
    expect(text('.pay-error')).toBe('Le montant dépasse le solde dû');
  });

  it('sends the method and reference with the amount, and says it awaits confirmation (QA D140)', () => {
    // The server records a declaration as PENDING: the invoice is unchanged.
    portal.payInvoice.and.returnValue(of(invoice({ balance: 50 })));
    create([invoice({ balance: 50 })]);
    openDialog();
    component.payAmount = 50;
    component.payMethod = 'MOBILE_MONEY';
    component.payReference = 'MM-123';
    // Billing plan PR 9: the portal asks the Mobile Money operator.
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    expect(portal.payInvoice).not.toHaveBeenCalled();
    component.payOperator = 'MOOV_MONEY';
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    fixture.detectChanges();

    expect(portal.payInvoice).toHaveBeenCalledWith('inv1', {
      amount: 50,
      paymentMethod: 'MOBILE_MONEY',
      transactionReference: 'MM-123',
      mobileMoneyOperator: 'MOOV_MONEY',
    });
    expect(text('.pay-success')).toBe(
      `Paiement de ${formatCfa(50)} déclaré, en attente de confirmation`,
    );
    expect(portal.getMyInvoices).toHaveBeenCalledTimes(2);
  });

  it('QA D814: no "Pay now" on an invoice whose whole balance is already declared', () => {
    // The QA invoice -000024: everything owed is declared and awaits the cashier.
    create([
      invoice({ id: 'full', balance: 500, amount: 500, pending: 500 }),
      invoice({ id: 'part', balance: 500, amount: 500, pending: 200 }),
    ]);
    expect(host().querySelector('[data-testid="pay-btn-full"]')).toBeNull();
    expect(host().querySelector('[data-testid="fully-declared-full"]')).not.toBeNull();
    // Still owed until the cashier confirms, so it stays in the balance.
    expect(component.totalBalance()).toBe(1000);
    // A partly declared invoice still offers what is left.
    expect(host().querySelector('[data-testid="pay-btn-part"]')).not.toBeNull();
    // Nor can the dialog be opened another way with nothing to declare.
    component.openPayDialog(component.invoices()[0]);
    expect(component.payingInvoice()).toBeNull();
  });

  it('QA D815: the declared-payment confirmation names the currency, in the real French text', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    portal.payInvoice.and.returnValue(of(invoice({ balance: 1000 })));
    create([invoice({ balance: 1000, amount: 1000 })]);
    openDialog();
    component.payAmount = 500;
    component.payMethod = 'CASH';
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    fixture.detectChanges();

    const success = text('.pay-success');
    expect(success).toContain(`paiement de ${formatCfa(500)}`);
    expect(success).toContain('F CFA');
  });

  it('QA D815: the over-declaration refusal names the currency once, in the real French text', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    create([invoice({ balance: 300, amount: 300, pending: 150 })]);
    openDialog();
    component.payAmount = 200;
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    fixture.detectChanges();
    const error = text('.pay-error');
    expect(error).toContain(formatCfa(150));
    expect(error.match(/CFA/g)?.length).toBe(2);
  });

  it('refuses a fractional franc amount without calling the server (QA D184)', () => {
    create([invoice({ balance: 50 })]);
    openDialog();
    component.payAmount = 0.5;
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    fixture.detectChanges();
    expect(portal.payInvoice).not.toHaveBeenCalled();
  });

  it('refuses a card payment with no reference without calling the server (QA D433)', () => {
    create([invoice()]);
    openDialog();
    component.payMethod = 'CARD';
    component.payReference = '   ';
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    fixture.detectChanges();
    expect(portal.payInvoice).not.toHaveBeenCalled();
    expect(text('.pay-error')).toBeTruthy();
  });

  it('shows the translated failure when the server gives no message', () => {
    portal.payInvoice.and.returnValue(throwError(() => ({ status: 500 })));
    create([invoice()]);
    openDialog();
    component.payMethod = 'CASH';
    component.payReference = 'CARD-1';
    (host().querySelector('.pay-submit-btn') as HTMLElement).click();
    fixture.detectChanges();
    expect(text('.pay-error')).toBe('Le paiement a échoué');
    expect(host().querySelector('.pay-success')).toBeNull();
  });

  it('closes the dialog', () => {
    create([invoice()]);
    openDialog();
    (host().querySelector('.pay-dialog-close') as HTMLElement).click();
    fixture.detectChanges();
    expect(host().querySelector('[role="dialog"]')).toBeNull();
  });

  describe('invoice detail (QA D982)', () => {
    const detail = {
      invoice: invoice({ pending: 500 }),
      lines: [
        {
          id: 'l1',
          itemDescription: 'Consultation',
          quantity: 1,
          unitPrice: 3000,
          totalPrice: 3000,
        },
      ],
      payments: [
        { id: 'p1', amount: 1000, paymentMethod: 'CASH', status: 'CONFIRMED' },
        { id: 'p2', amount: 500, paymentMethod: 'MOBILE_MONEY', status: 'PENDING' },
      ],
      adjustments: [{ id: 'a1', type: 'WAIVER', amount: 500, invoiceItemDescription: 'NFS' }],
      // Billing-money plan PR 8: the money handed back, as the patient sees it.
      refunds: [{ id: 'r1', amount: 500, method: 'CASH', paidAt: '2026-11-17T15:30:00' }],
    };

    it('shows a refund handed back with its amount and date (QA D1900)', () => {
      portal.getMyInvoiceDetail.and.returnValue(of(detail));
      create([invoice({ pending: 500 })]);
      (host().querySelector('[data-testid="detail-btn-inv1"]') as HTMLElement).click();
      fixture.detectChanges();
      const refunds = host().querySelector('[data-testid="portal-refunds"]');
      expect(refunds).not.toBeNull();
      expect(refunds?.textContent).toContain('PORTAL.BILLING.REFUNDED');
    });

    it('PR 7: the card shows the insurer share and mine; the detail shows a rejected share with its reason', () => {
      const insured = invoice({
        amount: 8500,
        balance: 2900,
        payerShare: 5600,
        patientShare: 2900,
      });
      portal.getMyInvoiceDetail.and.returnValue(
        of({
          ...detail,
          invoice: {
            ...insured,
            payerShares: [
              {
                id: 's1',
                payerName: 'RAMU',
                amount: 5600,
                status: 'REJECTED',
                rejectionReason: 'Bénéficiaire non à jour de cotisation',
              },
              { id: 's2', payerName: 'RAMU', amount: 4000, status: 'OPEN' },
              // Insurer claims PR 3 (QA D3983): 9 000 paid, 2 800 refused and billed back to me.
              {
                id: 's3',
                payerName: 'RAMU',
                amount: 11800,
                status: 'PAID',
                rejectedAmount: 2800,
                rejectionReason: 'Plafond annuel atteint',
              },
            ],
          },
        }),
      );
      create([insured]);
      expect(host().querySelector('[data-testid="payer-share-inv1"]')?.textContent).toContain(
        'PORTAL.BILLING.PAYER_SHARE',
      );
      (host().querySelector('[data-testid="detail-btn-inv1"]') as HTMLElement).click();
      fixture.detectChanges();
      expect(host().querySelector('[data-testid="rejected-share-s1"]')).not.toBeNull();
      expect(host().querySelector('[data-testid="rejected-share-s2"]')).toBeNull();
      expect(host().querySelector('[data-testid="rejected-share-s3"]')).not.toBeNull();
      const component = fixture.componentInstance;
      expect(
        component.refusedAmount({ id: 's3', amount: 11800, status: 'PAID', rejectedAmount: 2800 }),
      ).toBe(2800);
      expect(component.refusedAmount({ id: 's1', amount: 5600, status: 'REJECTED' })).toBe(5600);
      expect(component.refusedAmount({ id: 's2', amount: 4000, status: 'OPEN' })).toBe(0);
    });

    it('PR 7: no insurer line on a card no insurer covers', () => {
      create([invoice()]);
      expect(host().querySelector('[data-testid="payer-share-inv1"]')).toBeNull();
    });

    it('shows a declared payment on the card itself', () => {
      create([invoice({ pending: 500 })]);
      expect(host().querySelector('[data-testid="pending-inv1"]')).not.toBeNull();
    });

    it('opens on the lines and the payments with their state', () => {
      portal.getMyInvoiceDetail.and.returnValue(of(detail));
      create([invoice({ pending: 500 })]);
      (host().querySelector('[data-testid="detail-btn-inv1"]') as HTMLElement).click();
      fixture.detectChanges();

      expect(portal.getMyInvoiceDetail).toHaveBeenCalledWith('inv1');
      const panel = host().querySelector('[data-testid="invoice-detail-inv1"]') as HTMLElement;
      expect(panel.textContent).toContain('Consultation');
      // QA D974: why the total is lower than the lines.
      expect(panel.querySelector('[data-testid="portal-adjustments"]')?.textContent).toContain(
        'NFS',
      );
      expect(
        panel.querySelector('[data-testid="payment-p1"] [data-status="CONFIRMED"]'),
      ).not.toBeNull();
      expect(
        panel.querySelector('[data-testid="payment-p2"] [data-status="PENDING"]'),
      ).not.toBeNull();
      // A receipt only for money actually received.
      expect(panel.querySelector('[data-testid="receipt-p1"]')).not.toBeNull();
      expect(panel.querySelector('[data-testid="receipt-p2"]')).toBeNull();
      expect(
        host().querySelector('[data-testid="detail-btn-inv1"]')?.getAttribute('aria-expanded'),
      ).toBe('true');
    });

    it('shows each line exactly as the server sent it, never translated in the browser (QA D1901)', () => {
      // The server renders its own words in the reader's language and sends a
      // typed line as typed; the page must not touch either.
      portal.getMyInvoiceDetail.and.returnValue(
        of({
          ...detail,
          lines: [
            {
              id: 'l1',
              itemDescription: 'Hospital stay (days)',
              quantity: 2,
              unitPrice: 0,
              totalPrice: 0,
            },
            {
              id: 'l2',
              itemDescription: 'Pansement simple',
              quantity: 1,
              unitPrice: 500,
              totalPrice: 500,
            },
          ],
        }),
      );
      create([invoice({ pending: 500 })]);
      (host().querySelector('[data-testid="detail-btn-inv1"]') as HTMLElement).click();
      fixture.detectChanges();

      const cells = Array.from(
        host().querySelectorAll('[data-testid="invoice-detail-inv1"] td:first-child'),
      ).map((td) => td.textContent?.trim());
      expect(cells).toContain('Hospital stay (days)');
      expect(cells).toContain('Pansement simple');
    });

    it('downloads the invoice and a receipt under the server names', () => {
      portal.getMyInvoiceDetail.and.returnValue(of(detail));
      const pdf = (name: string) =>
        of(
          new HttpResponse({
            body: new Blob(['%PDF']),
            headers: new HttpHeaders({ 'Content-Disposition': `attachment; filename="${name}"` }),
          }),
        );
      portal.getMyInvoicePdf.and.returnValue(pdf('invoice-001.pdf'));
      portal.getMyReceiptPdf.and.returnValue(pdf('001-R1.pdf'));
      const saved: string[] = [];
      spyOn(URL, 'createObjectURL').and.returnValue('blob:x');
      spyOn(URL, 'revokeObjectURL');
      spyOn(HTMLAnchorElement.prototype, 'click').and.callFake(function (this: HTMLAnchorElement) {
        saved.push(this.download);
      });
      create([invoice()]);
      component.toggleDetail(component.invoices()[0]);
      fixture.detectChanges();
      (host().querySelector('[data-testid="invoice-pdf-inv1"]') as HTMLButtonElement).dispatchEvent(
        new Event('click'),
      );
      (host().querySelector('[data-testid="receipt-p1"]') as HTMLButtonElement).dispatchEvent(
        new Event('click'),
      );
      expect(saved).toEqual(['invoice-001.pdf', '001-R1.pdf']);
    });

    it('keeps the detail when a download fails', () => {
      portal.getMyInvoiceDetail.and.returnValue(of(detail));
      portal.getMyInvoicePdf.and.returnValue(throwError(() => new Error('down')));
      create([invoice()]);
      component.toggleDetail(component.invoices()[0]);
      component.downloadInvoice(component.invoices()[0]);
      fixture.detectChanges();
      expect(host().querySelector('[data-testid="download-error"]')).not.toBeNull();
      expect(host().querySelector('[data-testid="invoice-detail-inv1"]')?.textContent).toContain(
        'Consultation',
      );
    });

    it("QA D1212: a refused download shows the server's reason read from the blob body", async () => {
      portal.getMyInvoiceDetail.and.returnValue(of(detail));
      portal.getMyInvoicePdf.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 404,
              error: new Blob([JSON.stringify({ message: "Le fichier n'est plus disponible." })], {
                type: 'application/json',
              }),
            }),
        ),
      );
      create([invoice()]);
      component.toggleDetail(component.invoices()[0]);
      component.downloadInvoice(component.invoices()[0]);
      // Blob.text() resolves on its own schedule: wait for the reason, up to a second.
      for (let i = 0; i < 50 && component.downloadFailureReason() === null; i++) {
        await new Promise<void>((resolve) => setTimeout(resolve, 20));
      }
      fixture.detectChanges();
      expect(host().querySelector('[data-testid="download-error"]')?.textContent).toContain(
        "Le fichier n'est plus disponible.",
      );
    });

    it("QA D1212: a refused invoice detail shows the server's reason", () => {
      portal.getMyInvoiceDetail.and.returnValue(
        throwError(() => ({ status: 403, error: { message: 'Facture d’un autre patient.' } })),
      );
      create([invoice()]);
      component.toggleDetail(component.invoices()[0]);
      fixture.detectChanges();
      expect(
        host().querySelector('[data-testid="invoice-detail-inv1"] [role="alert"]')?.textContent,
      ).toContain('Facture d’un autre patient.');
    });

    it('says so when the invoice cannot be loaded', () => {
      portal.getMyInvoiceDetail.and.returnValue(throwError(() => new Error('down')));
      create([invoice()]);
      component.toggleDetail(component.invoices()[0]);
      fixture.detectChanges();
      expect(
        host().querySelector('[data-testid="invoice-detail-inv1"] [role="alert"]'),
      ).not.toBeNull();
    });
  });

  describe('payment reference label (QA D1007)', () => {
    it('reads optional only for cash, required otherwise', () => {
      create([invoice()]);
      openDialog();
      component.payMethod = 'MOBILE_MONEY';
      fixture.detectChanges();
      const label = () => host().querySelector('label[for="payRef"]')?.textContent ?? '';
      const input = () => host().querySelector('#payRef') as HTMLInputElement;
      expect(label()).toContain('*');
      expect(input().required).toBeTrue();
      component.payMethod = 'CASH';
      fixture.detectChanges();
      expect(label()).not.toContain('*');
      expect(input().required).toBeFalse();
    });
  });

  it('QA D1413: a card titled by its visit still names the issuing hospital', () => {
    create([
      invoice({
        id: 'd',
        visitType: 'INPATIENT',
        visitDate: '2026-11-03',
        facility: 'CHU de Bogodogo',
      }),
    ]);

    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('.pli-title')?.textContent).toContain('2026');
    expect(el.querySelector('[data-testid="invoice-hospital-d"]')?.textContent).toContain(
      'PORTAL.BILLING.ISSUED_BY',
    );
  });

  it('QA D1413: a card titled by its hospital does not name it twice', () => {
    create([invoice({ id: 'f', facility: 'CHU de Bogodogo' })]);

    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('.pli-title')?.textContent).toContain('CHU de Bogodogo');
    expect(el.querySelector('[data-testid="invoice-hospital-f"]')).toBeNull();
  });

  it('QA D1466: maps the refund due; nothing is owed on it', () => {
    const mapped = mapPortalInvoice({
      id: 'v',
      totalAmount: 3000,
      amountPaid: 5000,
      balanceDue: 0,
      refundDue: 2000,
      status: 'PAID',
    });
    expect(mapped.balance).toBe(0);
    expect(mapped.refundDue).toBe(2000);
  });

  describe('QA D2355: how to pay', () => {
    beforeEach(() => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', fr);
    });

    it('tells the patient the balance, where and how to pay, and the reference to give', () => {
      create([invoice({ id: 'inv1', balance: 1800, amount: 1800 })]);
      const howto = host().querySelector('[data-testid="pay-howto"]') as HTMLElement;
      expect(howto).not.toBeNull();
      const where = text('[data-testid="pay-howto-where"]');
      expect(where).toContain(formatCfa(1800));
      expect(where).toContain('caisse');
      expect(where).toContain('espèces');
      expect(where).toContain('mobile money');
      expect(text('[data-testid="pay-howto-reference"]')).toContain('numéro de facture');
      expect(text('[data-testid="pay-howto-online"]')).toContain('pas disponible');
      expect(howto.textContent).not.toContain('PORTAL_PAY_HOWTO');
      expect(text('[data-testid="pay-reference-inv1"]')).toContain(
        component.invoices()[0].invoiceNumber,
      );
    });

    it('says nothing about paying when nothing is owed', () => {
      create([invoice({ id: 'p', balance: 0, paid: 100, status: 'PAID' })]);
      expect(host().querySelector('[data-testid="pay-howto"]')).toBeNull();
    });

    it('the declare dialog says it takes no money and offers no card', () => {
      create([invoice({ balance: 1800 })]);
      openDialog();
      expect(text('[data-testid="pay-declare-only"]')).toContain('aucun argent');
      const methods = Array.from(
        host().querySelectorAll<HTMLOptionElement>('#payMethod option'),
      ).map((o) => o.value);
      expect(methods).toEqual(['MOBILE_MONEY', 'CASH']);
      expect(component.payMethod).toBe('MOBILE_MONEY');
      expect(text('.pay-submit-btn')).toContain('Déclarer');
      expect(text('.pay-submit-btn')).not.toContain('Payer');
    });
  });
  it('shows actual insurer share status separately from patient payment and keeps the fiscal notice', () => {
    TestBed.inject(TranslateService).setTranslation('fr', fr, true);
    create([
      invoice({ taxAttachment: 'UNKNOWN', status: 'PAID', amount: 3000, paid: 750, balance: 0 }),
    ]);
    component.openDetailId.set('inv1');
    component.detail.set({
      invoice: {
        ...component.invoices()[0],
        payerShares: [
          { id: 'share-1', payerName: 'Mutuelle démo', amount: 2250, status: 'CLAIMED' },
        ],
      },
      lines: [],
      adjustments: [],
      payments: [],
      refunds: [],
    });
    fixture.detectChanges();
    expect(text('[data-testid="portal-payer-statuses"]')).toContain('Mutuelle démo');
    expect(text('[data-testid="portal-payer-statuses"]')).toContain('Réclamée');
    expect(host().querySelector('[data-testid="fiscal-notice"]')).not.toBeNull();
    expect(text('.invoice-detail')).toContain('Détail de la facture');
  });
});
