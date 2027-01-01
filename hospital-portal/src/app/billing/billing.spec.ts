import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import {
  HttpErrorResponse,
  HttpHeaders,
  HttpResponse,
  provideHttpClient,
  withXhr,
} from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { defer, NEVER, of, Subject, throwError } from 'rxjs';
import { PAYMENT_RETRY_DELAY_MS } from '../shared/payment-request-key';

import { BillingComponent, lineQuantityMessageKey } from './billing';
import { markServerFieldErrors, scopeOf } from '../shared/forms/server-field-errors';
import {
  BillingService,
  BillingInvoiceResponse,
  InvoiceAdjustmentRow,
  InvoiceItemResponse,
  InvoiceMailRecipientOptions,
  InvoicePage,
  PaymentRow,
} from '../services/billing.service';
import { ToastService } from '../core/toast.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { PriceListService } from '../services/price-list.service';
import frenchCatalog from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function mockInvoice(overrides: Partial<BillingInvoiceResponse> = {}): BillingInvoiceResponse {
  return {
    id: 'inv-1',
    invoiceNumber: 'INV-0001',
    patientFullName: 'John Doe',
    patientEmail: 'john@example.com',
    hospitalName: 'City Hospital',
    invoiceDate: '2026-08-01',
    dueDate: '2026-09-01',
    totalAmount: 1000,
    amountPaid: 0,
    balanceDue: 1000,
    status: 'SENT',
    state: 'invoice-state',
    ...overrides,
  } as BillingInvoiceResponse;
}

function mockPage(content: BillingInvoiceResponse[]): InvoicePage {
  return {
    content,
    number: 0,
    totalPages: 1,
    totalElements: content.length,
    size: 20,
  } as InvoicePage;
}

/** QA D4222 / D4223: the addresses on file of the mock invoice's patient. */
function mailOptions(over: Partial<InvoiceMailRecipientOptions> = {}): InvoiceMailRecipientOptions {
  return {
    patient: { address: 'john@example.com', usable: true, refusalCode: null, refusalMessage: null },
    guarantors: [
      {
        guarantorId: 'g1',
        fullName: 'Issa Ouédraogo',
        relationship: 'Père',
        address: 'garant@example.test',
        primary: true,
      },
    ],
    maxRecipients: 3,
    reasonMaxLength: 500,
    messageMaxLength: 2000,
    ...over,
  };
}

describe('BillingComponent', () => {
  let component: BillingComponent;
  let fixture: ComponentFixture<BillingComponent>;
  let billingSpy: jasmine.SpyObj<BillingService>;
  let toastSpy: jasmine.SpyObj<ToastService>;

  /** The form or the deletion opens on the invoice read again from the server: here, as the row has it. */
  function openEdit(inv: BillingInvoiceResponse): void {
    billingSpy.getInvoice.and.returnValue(of(inv));
    component.openEdit(inv);
  }
  function openIssue(inv: BillingInvoiceResponse): void {
    billingSpy.getInvoice.and.returnValue(of(inv));
    component.openIssue(inv);
  }
  function confirmDelete(inv: BillingInvoiceResponse): void {
    billingSpy.getInvoice.and.returnValue(of(inv));
    component.confirmDelete(inv);
  }

  beforeEach(async () => {
    billingSpy = jasmine.createSpyObj('BillingService', [
      'searchInvoices',
      'countDraftInvoices',
      'countCancelledInvoices',
      'getOverdue',
      'createInvoice',
      'updateInvoice',
      'deleteInvoice',
      'getInvoicePdf',
      'emailInvoice',
      'emailRecipients',
      'recordPayment',
      'getInvoice',
      'getInvoiceItems',
      'createInvoiceItem',
      'getGridPrice',
      'updateInvoiceItem',
      'deleteInvoiceItem',
      'listPayments',
      'confirmPayment',
      'rejectPayment',
      'reversePayment',
      'getReceiptPdf',
      'getSummary',
      'addAdjustment',
      'listAdjustments',
      'reverseAdjustment',
      'listRefunds',
      'listPayerShares',
      'getRefundQueue',
      'getCancelledOrderRemovals',
      'getCancelledOrderLinesToCredit',
    ]);
    billingSpy.listAdjustments.and.returnValue(of([]));
    // The detail reads its invoice when it opens; it keeps the row until a test answers.
    billingSpy.getInvoice.and.returnValue(NEVER);
    // QA R116-P2-01: nothing removed or waiting for a credit note unless a test says so.
    billingSpy.getCancelledOrderRemovals.and.returnValue(of([]));
    billingSpy.getCancelledOrderLinesToCredit.and.returnValue(of([]));
    // QA D4222 / D4223: the addresses on file the e-mail dialog reads when it opens.
    billingSpy.emailRecipients.and.returnValue(of(mailOptions()));
    // Billing-money plan PR 8: the refunds panel on the detail, and the approvers' queue.
    billingSpy.listRefunds.and.returnValue(of([]));
    billingSpy.listPayerShares.and.returnValue(of([]));
    billingSpy.getRefundQueue.and.returnValue(of([]));
    billingSpy.listPayments.and.returnValue(of([]));
    billingSpy.getSummary.and.returnValue(
      of({ total: 0, paid: 0, outstanding: 0, overdue: 0, totalRevenue: 0, balance: 0 }),
    );
    billingSpy.searchInvoices.and.returnValue(of(mockPage([mockInvoice()])));
    billingSpy.countDraftInvoices.and.returnValue(of(4));
    billingSpy.countCancelledInvoices.and.returnValue(of(2));
    billingSpy.getInvoiceItems.and.returnValue(of([]));
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warning']);
    const permissionSpy = jasmine.createSpyObj('PermissionService', ['hasAnyPermission']);
    permissionSpy.hasAnyPermission.and.returnValue(true);
    const roleCtx = {
      hasAnyActiveRole: () => true,
    } as unknown as RoleContextService;

    await TestBed.configureTestingModule({
      imports: [BillingComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: BillingService, useValue: billingSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: PermissionService, useValue: permissionSpy },
        { provide: RoleContextService, useValue: roleCtx },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(BillingComponent);
    component = fixture.componentInstance;
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('a credited line still bills its total less its credit notes, never below zero (QA r127 B-12)', () => {
    expect(component.lineStillBilled({ totalPrice: 25000, creditedAmount: 12500 })).toBe(12500);
    expect(component.lineStillBilled({ totalPrice: 4000, creditedAmount: 4000 })).toBe(0);
    expect(component.lineStillBilled({ totalPrice: 4000, creditedAmount: 9000 })).toBe(0);
    expect(component.lineStillBilled({ totalPrice: 4000, creditedAmount: null })).toBe(4000);
  });

  it('keeps invoices readable while hiding money actions without the hospital capability', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('tr.data-row')).not.toBeNull();
    expect(component.canCreate).toBeFalse();
    expect(component.canEdit).toBeFalse();
    expect(component.canDelete).toBeFalse();
    expect(component.canEmail).toBeFalse();
    expect(component.canAdjust).toBeFalse();
    expect(component.canRecordStaffPayment).toBeFalse();
    expect(component.canReversePayment).toBeFalse();
    expect(fixture.nativeElement.querySelector('.data-row .edit-link')).toBeNull();
    expect(fixture.nativeElement.querySelector('.data-row .delete-link')).toBeNull();
  });

  it('shows the server-wide draft count and filters the draft tab on the server', () => {
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('[data-testid="billing-draft-count"]')?.textContent).toContain('4');
    (root.querySelector('[data-testid="billing-draft-tab"]') as HTMLButtonElement).click();
    expect(billingSpy.searchInvoices.calls.mostRecent().args[0].statuses).toEqual(['DRAFT']);
    expect(root.querySelector('[data-testid="billing-cancelled-count"]')?.textContent).toContain(
      '2',
    );
    expect(root.textContent).toContain('BILLING.OVERDUE_INCLUDED');
    (root.querySelector('[data-testid="billing-cancelled-tab"]') as HTMLButtonElement).click();
    expect(billingSpy.searchInvoices.calls.mostRecent().args[0].statuses).toEqual(['CANCELLED']);
  });

  it('opens the existing issue flow for a draft without issuing before confirmation', () => {
    const invoice = mockInvoice({ status: 'DRAFT' });
    billingSpy.getInvoice.and.returnValue(of(invoice));
    component.selectedInvoice.set(invoice);
    fixture.detectChanges();
    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('[data-testid="issue-draft-invoice"]')!
      .click();
    expect(component.showModal()).toBeTrue();
    expect(component.form.status).toBe('SENT');
    expect(component.editingId()).toBe(invoice.id);
    expect(billingSpy.updateInvoice).not.toHaveBeenCalled();
  });

  describe('RT-H: the same draft open in two tabs', () => {
    const posted: InvoiceItemResponse = {
      id: 'line-1',
      billingInvoiceId: 'inv-1',
      itemDescription: 'Pansement',
      itemCategory: 'SERVICE',
      quantity: 1,
      unitPrice: 500,
      totalPrice: 500,
      priceSource: 'MANUAL',
      addedByHand: false,
      state: 'seen-line',
    };
    const refused = (status: number) =>
      throwError(
        () => new HttpErrorResponse({ status, error: { message: 'Cette facture a changé' } }),
      );
    const draft = mockInvoice({ status: 'DRAFT', state: 'seen-invoice' });

    beforeEach(() => {
      billingSpy.getInvoice.and.returnValue(of(draft));
      billingSpy.getInvoiceItems.and.returnValue(of([posted]));
      component.viewInvoice(draft);
      fixture.detectChanges();
    });

    for (const status of [409, 404]) {
      it(`a line save refused with ${status} closes the row and shows the invoice as it is now`, () => {
        billingSpy.updateInvoiceItem.and.returnValue(refused(status));
        component.startEditLine(posted);
        component.editLineUnitPrice.set(700);
        billingSpy.getInvoiceItems.and.returnValue(of([{ ...posted, quantity: 4 }]));
        component.saveLine(posted);
        expect(billingSpy.updateInvoiceItem.calls.mostRecent().args[1].seenState).toBe('seen-line');
        expect(toastSpy.error).toHaveBeenCalledWith('Cette facture a changé');
        expect(component.editingLineId()).toBeNull();
        expect(component.items()[0].quantity).toBe(4);
        expect(component.itemSaving()).toBeFalse();
      });
    }

    it('a refusal of what was typed keeps the row open', () => {
      billingSpy.updateInvoiceItem.and.returnValue(refused(400));
      component.startEditLine(posted);
      component.editLineUnitPrice.set(700);
      component.saveLine(posted);
      expect(component.editingLineId()).toBe('line-1');
      expect(component.itemSaving()).toBeFalse();
    });

    it('a line is removed and added with what was on screen', () => {
      billingSpy.deleteInvoiceItem.and.returnValue(refused(409));
      component.removeItem(posted);
      component.removeLineReason.set('Doublon');
      component.confirmRemoveTariffLine(posted);
      expect(billingSpy.deleteInvoiceItem).toHaveBeenCalledWith('line-1', 'seen-line', 'Doublon');
      expect(component.removingLineId()).toBeNull();

      billingSpy.createInvoiceItem.and.returnValue(of(posted));
      component.newItemDescription.set('Bande');
      component.newItemUnitPrice.set(300);
      component.newItemReason.set('Oubli');
      component.addItem();
      expect(billingSpy.createInvoiceItem.calls.mostRecent().args[0].seenState).toBe(
        'seen-invoice',
      );
    });

    it('issues what was on screen, and is refused if it changes before the confirmation', () => {
      component.openIssue(draft);
      expect(component.form.totalAmount).toBe(1000);
      billingSpy.updateInvoice.and.returnValue(refused(409));
      component.submitForm();
      expect(billingSpy.updateInvoice.calls.mostRecent().args[1]).toEqual(
        jasmine.objectContaining({ status: 'SENT', seenState: 'seen-invoice' }),
      );
      expect(component.showModal()).toBeFalse();
      expect(toastSpy.error).toHaveBeenCalledWith('Cette facture a changé');
    });

    // The total, or only the lines or the insurer's part under the same total; issued or cancelled elsewhere.
    for (const now of [
      { totalAmount: 7500, state: 'state-now' },
      { state: 'state-now' },
      { status: 'PAID' as const, state: 'state-now' },
    ]) {
      it(`changed since it was shown (${JSON.stringify(now)}): nothing opens, the panel shows it as it is now`, () => {
        for (const open of ['openIssue', 'openEdit', 'confirmDelete'] as const) {
          component.viewInvoice(draft);
          component.selectedInvoice.set(draft);
          billingSpy.getInvoice.and.returnValue(of({ ...draft, ...now }));
          billingSpy.getInvoiceItems.and.returnValue(of([{ ...posted, quantity: 4 }]));
          toastSpy.error.calls.reset();
          component[open](draft);
          expect(component.showModal()).withContext(open).toBeFalse();
          expect(component.showDeleteConfirm()).withContext(open).toBeFalse();
          expect(component.selectedInvoice()?.state).withContext(open).toBe('state-now');
          expect(component.items()[0].quantity).withContext(open).toBe(4);
          expect(toastSpy.error).toHaveBeenCalledTimes(1);
          billingSpy.getInvoice.and.returnValue(of(draft));
        }
        expect(billingSpy.updateInvoice).not.toHaveBeenCalled();
        expect(billingSpy.deleteInvoice).not.toHaveBeenCalled();
      });
    }

    it('a row of the list has no state: what it shows is compared', () => {
      const row = { ...draft, state: undefined, totalAmount: 0 };
      component.closeDetail();
      component.invoices.set([row]);
      billingSpy.getInvoice.and.returnValue(of({ ...draft, totalAmount: 15000 }));
      component.confirmDelete(row);
      expect(component.showDeleteConfirm()).toBeFalse();
      expect(component.invoices()[0].totalAmount).toBe(15000);

      component.confirmDelete(component.invoices()[0]);
      expect(component.showDeleteConfirm()).toBeTrue();
      billingSpy.deleteInvoice.and.returnValue(of(''));
      component.executeDelete();
      expect(billingSpy.deleteInvoice).toHaveBeenCalledWith('inv-1', 'seen-invoice');
    });

    it('a read still on its way does not replace the new invoice being typed', () => {
      const late = new Subject<BillingInvoiceResponse>();
      billingSpy.getInvoice.and.returnValue(late);
      component.openEdit(draft);
      component.openCreate();
      late.next(draft);
      expect(component.editing()).toBeFalse();

      component.openEdit(draft);
      component.closeModal();
      component.closeDetail();
      late.next(draft);
      expect(component.showModal()).toBeFalse();
    });

    it("a discount refused because the invoice changed shows the other tab's before another is given", () => {
      component.adjustmentAmount.set(500);
      component.adjustmentReason.set('Geste');
      component.showAdjustmentForm.set(true);
      billingSpy.addAdjustment.and.returnValue(refused(409));
      const other = { id: 'adj-1', type: 'DISCOUNT', amount: 500 } as InvoiceAdjustmentRow;
      billingSpy.listAdjustments.and.returnValue(of([other]));
      component.submitAdjustment();
      expect(billingSpy.addAdjustment.calls.mostRecent().args[1].seenState).toBe('seen-invoice');
      expect(component.adjustments()).toEqual([other]);
      expect(component.showAdjustmentForm()).toBeFalse();
    });

    it('a line row left open is not found again on the next opening, nor its typed values', () => {
      component.startEditLine(posted);
      component.editLineQuantity.set(9);
      component.closeDetail();
      component.viewInvoice(draft);
      expect(component.editingLineId()).toBeNull();
      component.removeItem(posted);
      component.viewInvoice(mockInvoice({ id: 'inv-2', status: 'DRAFT' }));
      expect(component.removingLineId()).toBeNull();
    });

    it('a line read again under an open row is saved, or removed, with the state it was opened on', () => {
      const newer = { ...posted, quantity: 4, state: 'line-now' };
      billingSpy.updateInvoiceItem.and.returnValue(refused(409));
      component.startEditLine(posted);
      component.editLineUnitPrice.set(700);
      component.editLineOverrideReason.set('Tarif');
      component.saveLine(newer);
      expect(billingSpy.updateInvoiceItem.calls.mostRecent().args[1].seenState).toBe('seen-line');

      billingSpy.deleteInvoiceItem.and.returnValue(refused(409));
      component.removeItem(posted);
      component.removeLineReason.set('Doublon');
      component.confirmRemoveTariffLine(newer);
      expect(billingSpy.deleteInvoiceItem.calls.mostRecent().args[1]).toBe('seen-line');
    });

    it('an edit row and a removal row open on two lines each keep their own line', () => {
      const other = { ...posted, id: 'line-2', state: 'seen-other' };
      billingSpy.updateInvoiceItem.and.returnValue(refused(400));
      component.startEditLine(posted);
      component.editLineUnitPrice.set(700);
      component.removeItem(other);
      component.saveLine(posted);
      expect(billingSpy.updateInvoiceItem.calls.mostRecent().args[1].seenState).toBe('seen-line');
      billingSpy.deleteInvoiceItem.and.returnValue(refused(400));
      component.removeLineReason.set('Doublon');
      component.confirmRemoveTariffLine(other);
      expect(billingSpy.deleteInvoiceItem.calls.mostRecent().args[1]).toBe('seen-other');
    });

    it('a payment recorded reads the invoice and its adjustments again, by itself', () => {
      const issued = { ...draft, status: 'SENT' as const };
      const paid = { ...issued, status: 'PARTIALLY_PAID' as const, state: undefined };
      billingSpy.getInvoice.and.returnValue(of(issued));
      component.viewInvoice(issued);
      component.openPayment(issued);
      component.paymentAmount.set(400);
      billingSpy.recordPayment.and.returnValue(of(paid));
      billingSpy.getInvoice.and.returnValue(of({ ...paid, state: 'after-payment' }));
      billingSpy.listAdjustments.calls.reset();
      component.recordPayment();
      expect(component.selectedInvoice()?.state).toBe('after-payment');
      expect(billingSpy.listAdjustments).toHaveBeenCalledWith('inv-1');
    });

    it("a line read once the draft was another patient's is neither saved nor removed under this one's name", () => {
      billingSpy.getInvoice.and.returnValue(of({ ...draft, billedTo: 'awa' }));
      component.viewInvoice(draft);
      const theirs = { ...posted, billedTo: 'binta' };
      component.startEditLine(theirs);
      component.editLineUnitPrice.set(700);
      billingSpy.getInvoice.and.returnValue(
        of({ ...draft, billedTo: 'binta', state: 'state-now' }),
      );
      component.saveLine(theirs);
      expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();
      expect(component.editingLineId()).toBeNull();
      expect(component.selectedInvoice()?.state).toBe('state-now');

      component.selectedInvoice.set({ ...draft, billedTo: 'awa' });
      component.removeItem(theirs);
      component.removeLineReason.set('Doublon');
      component.confirmRemoveTariffLine(theirs);
      expect(billingSpy.deleteInvoiceItem).not.toHaveBeenCalled();
    });

    it('a discount waits for the ledger read after the invoice it is sent with', () => {
      const ledger = new Subject<InvoiceAdjustmentRow[]>();
      billingSpy.listAdjustments.and.returnValue(ledger);
      component.viewInvoice(draft);
      component.adjustmentAmount.set(500);
      component.adjustmentReason.set('Geste');
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
      ledger.next([]);
      billingSpy.addAdjustment.and.returnValue(refused(400));
      component.submitAdjustment();
      expect(billingSpy.addAdjustment.calls.mostRecent().args[1].seenState).toBe('seen-invoice');
    });

    it('nothing is added or discounted while the invoice has not been read again after a payment', () => {
      const late = new Subject<BillingInvoiceResponse>();
      billingSpy.getInvoice.and.returnValue(late);
      component.selectedInvoice.set({ ...draft, status: 'PARTIALLY_PAID', state: undefined });
      component.adjustmentAmount.set(500);
      component.adjustmentReason.set('Geste');
      component.submitAdjustment();
      component.newItemDescription.set('Bande');
      component.newItemUnitPrice.set(300);
      component.newItemReason.set('Oubli');
      component.addItem();
      expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
      expect(billingSpy.createInvoiceItem).not.toHaveBeenCalled();
      expect(toastSpy.info).toHaveBeenCalledTimes(2);
      late.next({ ...draft, status: 'PARTIALLY_PAID', state: 'read-now' });
      billingSpy.addAdjustment.and.returnValue(refused(400));
      component.submitAdjustment();
      expect(billingSpy.addAdjustment.calls.mostRecent().args[1].seenState).toBe('read-now');
    });

    it("a draft that is now another patient's closes every form that was open on it", () => {
      const late = new Subject<BillingInvoiceResponse>();
      billingSpy.getInvoice.and.returnValue(late);
      component.closeDetail();
      component.viewInvoice({ ...draft, state: undefined, patientId: 'awa' });
      component.startEditLine(posted);
      component.newItemDescription.set('Bande');
      late.next({ ...draft, patientId: 'binta', billedTo: 'binta' });
      expect(component.editingLineId()).toBeNull();
      expect(component.newItemDescription()).toBe('');
      expect(toastSpy.error).toHaveBeenCalledTimes(1);
      component.startEditLine(posted);
      late.next({ ...draft, patientId: 'binta', billedTo: 'binta', state: 'later' });
      expect(component.editingLineId()).withContext('the same bill').toBe('line-1');
    });

    it("a line row opened before the invoice was read is not saved or removed on another patient's bill", () => {
      const late = new Subject<BillingInvoiceResponse>();
      billingSpy.getInvoice.and.returnValue(late);
      component.closeDetail();
      // A row of the list: it does not say whose bill it is beyond the patient.
      component.viewInvoice({ ...draft, state: undefined, patientId: 'awa' });
      const hers = { ...posted, billedTo: 'awa' };
      component.startEditLine(hers);
      component.editLineUnitPrice.set(700);
      component.saveLine(hers);
      expect(billingSpy.updateInvoiceItem).withContext('not read yet').not.toHaveBeenCalled();
      component.removeItem(hers);
      late.next({ ...draft, patientId: 'binta', billedTo: 'binta', state: 'now' });
      expect(component.editingLineId()).toBeNull();
      expect(component.removingLineId()).toBeNull();
      component.saveLine(hers);
      component.confirmRemoveTariffLine(hers);
      expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();
      expect(billingSpy.deleteInvoiceItem).not.toHaveBeenCalled();
    });

    it("a write answered late never puts its invoice's lines in the panel of the one opened since", () => {
      const other = { ...draft, id: 'inv-2', state: undefined, patientId: 'binta' };
      const saved = new Subject<InvoiceItemResponse>();
      billingSpy.updateInvoiceItem.and.returnValue(saved);
      billingSpy.getInvoice.and.returnValue(of(draft));
      billingSpy.getInvoiceItems.and.callFake((id: string) =>
        of([{ ...posted, id: id === 'inv-2' ? 'line-binta' : 'line-1' }]),
      );
      component.viewInvoice(draft);
      component.startEditLine(posted);
      component.editLineQuantity.set(3);
      component.editLineOverrideReason.set('Fait trois fois');
      component.saveLine(posted);
      expect(billingSpy.updateInvoiceItem).toHaveBeenCalled();
      component.closeDetail();

      const detailOfOther = new Subject<BillingInvoiceResponse>();
      billingSpy.getInvoice.and.callFake((id: string) =>
        id === 'inv-2' ? detailOfOther : of({ ...draft, state: 'after' }),
      );
      component.viewInvoice(other);
      saved.next(posted);
      expect(component.items().map((line) => line.id)).toEqual(['line-binta']);
      expect(component.selectedInvoice()?.id).toBe('inv-2');
      expect(component.itemSaving()).toBeFalse();
      component['applyUpdated']({ ...draft, state: 'paid' });
      detailOfOther.next({ ...other, state: 'read-now' });
      expect(component.selectedInvoice()?.state)
        .withContext('its own read went on')
        .toBe('read-now');
    });

    it('lines still on their way when another invoice is opened are not shown under it', () => {
      const late = new Subject<InvoiceItemResponse[]>();
      billingSpy.getInvoice.and.returnValue(of(draft));
      billingSpy.getInvoiceItems.and.returnValue(late);
      component.viewInvoice(draft);
      const other = { ...draft, id: 'inv-2' };
      billingSpy.getInvoice.and.returnValue(of(other));
      billingSpy.getInvoiceItems.and.returnValue(of([{ ...posted, id: 'line-2' }]));
      component.viewInvoice(other);
      late.next([posted]);
      expect(component.items().map((line) => line.id)).toEqual(['line-2']);
    });

    it('a discount is decided again when the invoice was read again since its form was opened', () => {
      const issued = { ...draft, status: 'SENT' as const };
      billingSpy.getInvoice.and.returnValue(of(issued));
      component.viewInvoice(issued);
      component.toggleAdjustmentForm(issued);
      expect(component.showAdjustmentForm()).toBeTrue();
      component.adjustmentAmount.set(500);
      component.adjustmentReason.set('Geste');
      billingSpy.getInvoice.and.returnValue(of({ ...issued, state: 'another-discount' }));
      component['readDetail'](issued.id);
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
      expect(component.showAdjustmentForm()).toBeFalse();
    });

    it("an invoice opened over another never shows the other patient's payments, late or left there", () => {
      const payment = { id: 'pay-1', amount: 500 } as unknown as PaymentRow;
      const other = { ...draft, id: 'inv-2' };
      const late = new Subject<PaymentRow[]>();
      billingSpy.getInvoice.and.callFake((id: string) => of(id === 'inv-2' ? other : draft));
      billingSpy.listPayments.and.returnValue(of([payment]));
      component.viewInvoice(draft);
      expect(component.payments().length).toBe(1);
      billingSpy.listPayments.and.returnValue(late);
      component.viewInvoice(other);
      expect(component.payments()).toEqual([]);
      billingSpy.listPayments.and.returnValue(of([]));
      component.viewInvoice(draft);
      late.next([payment]);
      expect(component.payments()).toEqual([]);
    });

    it('payments or lines that cannot be read say so, never « none », and can be read again', () => {
      billingSpy.getInvoice.and.returnValue(of(draft));
      billingSpy.listPayments.and.returnValue(refused(500));
      billingSpy.getInvoiceItems.and.returnValue(refused(500));
      component.viewInvoice(draft);
      fixture.detectChanges();
      const panel = fixture.nativeElement as HTMLElement;
      const failed = (what: string) =>
        panel.querySelector(`[data-testid="invoice-${what}-failed"]`);
      expect(failed('payments')).not.toBeNull();
      expect(failed('lines')).not.toBeNull();
      expect(panel.textContent).not.toContain('BILLING.NO_PAYMENTS');
      expect(panel.textContent).not.toContain('BILLING.NO_LINES');
      billingSpy.listPayments.and.returnValue(of([]));
      billingSpy.getInvoiceItems.and.returnValue(of([posted]));
      component.retryPayments();
      component.retryItems();
      fixture.detectChanges();
      expect(failed('payments')).toBeNull();
      expect(failed('lines')).toBeNull();
      expect(panel.textContent).toContain('BILLING.NO_PAYMENTS');
    });

    it("an invoice that is now another patient's is said once, and its lines are read once", () => {
      billingSpy.getInvoice.and.returnValue(of({ ...draft, billedTo: 'awa' }));
      component.viewInvoice(draft);
      const moved = { ...draft, patientId: 'binta', billedTo: 'binta', state: 'now' };
      billingSpy.getInvoice.and.returnValue(of(moved));
      billingSpy.getInvoiceItems.calls.reset();
      toastSpy.error.calls.reset();
      component.openEdit({ ...draft, billedTo: 'awa' });
      expect(toastSpy.error).toHaveBeenCalledTimes(1);
      expect(billingSpy.getInvoiceItems).toHaveBeenCalledTimes(1);
      expect(component.selectedInvoice()?.billedTo).toBe('binta');
    });

    it('a discount form closed and opened again after another reading starts empty', () => {
      const issued = { ...draft, status: 'SENT' as const };
      billingSpy.getInvoice.and.returnValue(of(issued));
      component.viewInvoice(issued);
      component.toggleAdjustmentForm(issued);
      component.adjustmentAmount.set(500);
      component.adjustmentReason.set('Geste');
      component.toggleAdjustmentForm(issued);
      const after = { ...issued, state: 'another-discount' };
      billingSpy.getInvoice.and.returnValue(of(after));
      component['readDetail'](issued.id);
      component.toggleAdjustmentForm(after);
      expect(component.showAdjustmentForm()).toBeTrue();
      expect(component.adjustmentAmount()).toBeNull();
      expect(component.adjustmentReason()).toBe('');
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
    });

    it('a draft moved to another visit of the same patient closes a row opened from the list', () => {
      const late = new Subject<BillingInvoiceResponse>();
      billingSpy.getInvoice.and.returnValue(late);
      component.closeDetail();
      const row = { ...draft, state: undefined, patientId: 'awa', encounterCode: 'ENC-1' };
      component.viewInvoice(row);
      component.startEditLine(posted);
      const moved = { ...row, billedTo: 'awa-2', encounterCode: 'ENC-2', state: 'now' };
      late.next(moved);
      expect(component.editingLineId()).toBeNull();
      component.closeDetail();
      billingSpy.getInvoice.and.returnValue(of(moved));
      component.openEdit(row);
      expect(component.showModal()).withContext('nor does its edit form open').toBeFalse();
    });

    it('the lines still arrive when the cancelled-order list answers first', () => {
      const lines = new Subject<InvoiceItemResponse[]>();
      billingSpy.getInvoice.and.returnValue(of(draft));
      billingSpy.getCancelledOrderRemovals.and.returnValue(of([]));
      billingSpy.getInvoiceItems.and.returnValue(lines);
      component.viewInvoice(draft);
      expect(component.itemsLoading()).toBeTrue();
      lines.next([posted]);
      lines.complete();
      expect(component.items().map((line) => line.id)).toEqual(['line-1']);
      expect(component.itemsLoading()).toBeFalse();
    });

    it('the discount form opens once the ledger is on screen, and says when it cannot be read', () => {
      const issued = { ...draft, status: 'SENT' as const };
      billingSpy.getInvoice.and.returnValue(of(issued));
      billingSpy.listAdjustments.and.returnValue(refused(500));
      component.viewInvoice(issued);
      expect(toastSpy.error).toHaveBeenCalled();
      component.toggleAdjustmentForm(issued);
      expect(component.showAdjustmentForm()).toBeFalse();
    });

    it('a line nothing marks says its reason, not that its quantity changed', () => {
      const old = { ...posted, priceSource: 'TARIFF' as const, tariffUnitPrice: 500 };
      expect(component.lineReasonKey(old)).toBe('BILLING.LINE_REASON_VALUE');
    });

    it("a line shows its own reason and its quantity's, each under its name, the same words or not", () => {
      const shown = (over: Partial<InvoiceItemResponse>): string[] => {
        billingSpy.getInvoice.and.returnValue(of(draft));
        billingSpy.getInvoiceItems.and.returnValue(of([{ ...posted, ...over }]));
        component.viewInvoice(draft);
        fixture.detectChanges();
        return Array.from(
          (fixture.nativeElement as HTMLElement).querySelectorAll(
            '[data-testid^="line-override-"], [data-testid^="line-priced-reason-"], [data-testid^="line-quantity-reason-"]',
          ),
        ).map((el) => el.getAttribute('data-testid')!);
      };
      expect(shown({ overrideReason: 'Oublié', quantityReason: 'Fait deux fois' })).toEqual([
        'line-priced-reason-line-1',
        'line-quantity-reason-line-1',
      ]);
      expect(shown({ quantityReason: 'Fait deux fois' })).toEqual(['line-quantity-reason-line-1']);
      expect(shown({ overrideReason: 'Double dose', quantityReason: 'Double dose' })).toEqual([
        'line-priced-reason-line-1',
        'line-quantity-reason-line-1',
      ]);
    });

    it('the quantity of a line the system posted changes only with a reason; a typed one freely', () => {
      component.startEditLine(posted);
      component.editLineQuantity.set(2);
      expect(component.overrideReasonRequired(posted)).toBeTrue();
      component.saveLine(posted);
      expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();
      billingSpy.updateInvoiceItem.and.returnValue(of(posted));
      component.editLineOverrideReason.set('Deux séances');
      component.saveLine(posted);
      expect(billingSpy.updateInvoiceItem.calls.mostRecent().args[1].overrideReason).toBe(
        'Deux séances',
      );
      expect(component.overrideReasonRequired({ ...posted, addedByHand: true })).toBeFalse();
    });

    it('says why the lines of an invoice no longer change', () => {
      expect(component.linesLockedKey(draft)).toBeNull();
      expect(component.linesLockedKey(mockInvoice({ status: 'SENT' }))).toBe(
        'BILLING.LINES_LOCKED_ISSUED',
      );
      expect(component.linesLockedKey(mockInvoice({ status: 'PAID', amountPaid: 1000 }))).toBe(
        'BILLING.LINES_LOCKED_PAID',
      );
      expect(component.linesLockedKey(mockInvoice({ status: 'CANCELLED' }))).toBe(
        'BILLING.LINES_LOCKED_CANCELLED',
      );
    });
  });

  it('refuses the draft issue shortcut without permission or for an issued invoice', () => {
    const permission = spyOnProperty(component, 'canEdit', 'get').and.returnValue(false);
    openIssue(mockInvoice({ status: 'DRAFT' }));
    expect(component.showModal()).toBeFalse();
    permission.and.returnValue(true);
    openIssue(mockInvoice({ status: 'SENT' }));
    expect(component.showModal()).toBeFalse();
    expect(billingSpy.updateInvoice).not.toHaveBeenCalled();
  });

  it('does not present a failed draft count as zero', () => {
    billingSpy.countDraftInvoices.and.returnValue(throwError(() => new Error('offline')));
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="billing-draft-count"]')
        ?.textContent,
    ).toContain('—');
  });

  it('opens a linked invoice by its id rather than searching by name', () => {
    const invoice = mockInvoice();
    billingSpy.getInvoice.and.returnValue(of(invoice));
    const route = TestBed.inject(ActivatedRoute);
    spyOnProperty(route.snapshot, 'queryParamMap', 'get').and.returnValue(
      convertToParamMap({ invoiceId: invoice.id }),
    );
    fixture.detectChanges();
    expect(billingSpy.getInvoice).toHaveBeenCalledWith(invoice.id);
    expect(component.selectedInvoice()?.id).toBe(invoice.id);
  });

  it('shows the server-reported insurer and patient shares on the list and detail', () => {
    const invoice = mockInvoice({
      totalAmount: 10000,
      insuranceCoverageAmount: 7500,
      patientResponsibilityAmount: 2500,
    });
    billingSpy.searchInvoices.and.returnValue(of(mockPage([invoice])));
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('[data-testid="invoice-payer-share"]')?.textContent).toContain(
      component.formatCurrency(7500),
    );
    expect(root.querySelector('[data-testid="invoice-patient-share"]')?.textContent).toContain(
      component.formatCurrency(2500),
    );
    component.viewInvoice(invoice);
    fixture.detectChanges();
    expect(root.querySelector('[data-testid="invoice-detail-payer-share"]')?.textContent).toContain(
      component.formatCurrency(7500),
    );
    expect(
      root.querySelector('[data-testid="invoice-detail-patient-share"]')?.textContent,
    ).toContain(component.formatCurrency(2500));
  });

  it('QA r117 M-04: a draft shows the insurer estimate on the list and the detail, never 0 F', () => {
    const row = mockInvoice({ status: 'DRAFT', totalAmount: 10000, insuranceCoverageAmount: 0 });
    billingSpy.searchInvoices.and.returnValue(of(mockPage([row])));
    billingSpy.getInvoice.and.returnValue(
      of({ ...row, patientResponsibilityAmount: 10000, estimatedInsuranceCoverageAmount: 8000 }),
    );
    fixture.detectChanges();
    component.viewInvoice(row);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    for (const [part, amount] of [
      ['invoice-payer-share', 8000],
      ['invoice-patient-share', 2000],
      ['invoice-detail-payer-share', 8000],
      ['invoice-detail-patient-share', 2000],
    ] as const) {
      expect(root.querySelector(`[data-testid="${part}"]`)?.textContent)
        .withContext(part)
        .toContain(component.formatCurrency(amount));
    }
    expect(component.payerPartIsEstimate({ ...row, status: 'SENT' })).toBeFalse();
  });

  it('QA r117 M-04: the list shows the estimate the search gives, before any invoice is opened', () => {
    billingSpy.searchInvoices.and.returnValue(
      of(
        mockPage([
          mockInvoice({
            status: 'DRAFT',
            totalAmount: 10000,
            insuranceCoverageAmount: 0,
            estimatedInsuranceCoverageAmount: 8000,
          }),
        ]),
      ),
    );
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('[data-testid="invoice-payer-share"]')?.textContent).toContain(
      component.formatCurrency(8000),
    );
    expect(root.querySelector('[data-testid="invoice-patient-share"]')?.textContent).toContain(
      component.formatCurrency(2000),
    );
    expect(billingSpy.getInvoice).not.toHaveBeenCalled();
  });

  it('QA r117 M-04: an answer for an invoice closed meanwhile does not open it again', () => {
    const late = new Subject<BillingInvoiceResponse>();
    billingSpy.getInvoice.and.returnValue(late);
    fixture.detectChanges();
    component.viewInvoice(mockInvoice());
    component.closeDetail();
    late.next(mockInvoice());
    expect(component.selectedInvoice()).toBeNull();
  });

  it('QA r117 M-09: an insurance with no plan tells the till why the patient pays everything', () => {
    billingSpy.getInvoice.and.returnValue(
      of(mockInvoice({ status: 'DRAFT', insurerWithoutPlan: 'Mutuelle Test' })),
    );
    fixture.detectChanges();
    component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
    fixture.detectChanges();
    const note = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="invoice-insurer-without-plan"]',
    );
    expect(note?.textContent).toContain('BILLING.INSURER_WITHOUT_PLAN');
    expect(note?.textContent).toContain('BILLING.INSURER_WITHOUT_PLAN_DRAFT');
  });

  it('QA r117 M-05: a line is « prix modifié » only when its price differs from the list', () => {
    const line = { id: 'l', unitPrice: 2000, overrideReason: 'Oubli' } as InvoiceItemResponse;
    expect(component.lineReasonKey({ ...line, tariffUnitPrice: 2000 })).toBe(
      'BILLING.ADDED_LINE_REASON_VALUE',
    );
    expect(component.lineReasonKey({ ...line, tariffUnitPrice: 2500 })).toBe(
      'BILLING.OVERRIDE_REASON_VALUE',
    );
    expect(component.lineReasonKey({ ...line, tariffUnitPrice: null })).toBe(
      'BILLING.HAND_PRICE_REASON_VALUE',
    );
  });

  // r96 (BL1): every row of an uninsured patient read « Part assureur : 0 F CFA ».
  for (const insuranceCoverageAmount of [0, undefined]) {
    it(`shows the total alone when no insurer is part of the invoice (insurer share ${insuranceCoverageAmount})`, () => {
      const invoice = mockInvoice({
        totalAmount: 10000,
        insuranceCoverageAmount,
        patientResponsibilityAmount: 10000,
      });
      billingSpy.searchInvoices.and.returnValue(of(mockPage([invoice])));
      fixture.detectChanges();
      const root = fixture.nativeElement as HTMLElement;
      const total = root.querySelector('tr.data-row td.amount') as HTMLElement;
      expect(total.textContent?.trim()).toBe(component.formatCurrency(10000));
      expect(root.querySelector('[data-testid="invoice-payer-share"]')).toBeNull();
      expect(root.querySelector('[data-testid="invoice-patient-share"]')).toBeNull();
      component.viewInvoice(invoice);
      fixture.detectChanges();
      expect(root.querySelector('[data-testid="invoice-detail-payer-share"]')).toBeNull();
      expect(root.querySelector('[data-testid="invoice-detail-patient-share"]')).toBeNull();
    });
  }

  it('keeps the split when a payer is on the invoice, even with nothing owed by it', () => {
    // A rejected share: the insurer owes 0, and the reader must still see that one was asked.
    const invoice = mockInvoice({
      insuranceCoverageAmount: 0,
      patientResponsibilityAmount: undefined,
      payerShares: [{ id: 's1', status: 'REJECTED' }] as BillingInvoiceResponse['payerShares'],
    });
    billingSpy.searchInvoices.and.returnValue(of(mockPage([invoice])));
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('[data-testid="invoice-payer-share"]')?.textContent).toContain(
      component.formatCurrency(0),
    );
    // A missing share is not a zero share.
    expect(root.querySelector('[data-testid="invoice-patient-share"]')?.textContent).toContain('—');
  });

  // r96: an invoice in the « En attente de paiement » tab carried a badge « Émise », a word no
  // tab uses. The badge of an issued invoice reads as its tab does.
  it('labels an issued invoice with the wording of its tab', () => {
    billingSpy.searchInvoices.and.returnValue(
      of(mockPage([mockInvoice({ id: 'i-sent', status: 'SENT' })])),
    );
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const tab = Array.from(root.querySelectorAll('.tabs .tab')).find((t) =>
      t.textContent?.includes('BILLING.OUTSTANDING_COUNT'),
    );
    expect(tab).withContext('the tab').toBeDefined();
    expect(root.querySelector('[data-testid="invoice-status-badge"]')?.textContent?.trim()).toBe(
      'BILLING.OUTSTANDING_COUNT',
    );
  });

  it('keeps the status word on a badge that a tab already names', () => {
    billingSpy.searchInvoices.and.returnValue(
      of(mockPage([mockInvoice({ id: 'i-paid', status: 'PAID' })])),
    );
    fixture.detectChanges();
    const badge = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="invoice-status-badge"]',
    );
    expect(badge?.textContent?.trim()).not.toBe('BILLING.OUTSTANDING_COUNT');
    expect(badge?.textContent?.trim()).not.toBe('');
  });

  // QA r129 B-07: credit notes took the whole bill off and nothing was paid: not « Payée » at 0 F.
  it('never labels a fully credited invoice nobody paid « Paid »', () => {
    billingSpy.searchInvoices.and.returnValue(
      of(
        mockPage([
          mockInvoice({
            id: 'i-credited',
            status: 'PAID',
            fullyCredited: true,
            totalAmount: 0,
            amountPaid: 0,
            balanceDue: 0,
          }),
          mockInvoice({ id: 'i-paid', status: 'PAID', amountPaid: 1000, balanceDue: 0 }),
        ]),
      ),
    );
    fixture.detectChanges();
    const badges = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll(
        '[data-testid="invoice-status-badge"]',
      ),
    );
    const paidLabel = badges[1].textContent?.trim();
    expect(paidLabel).withContext('a paid invoice keeps its label').toBeTruthy();
    expect(badges[0].textContent?.trim()).not.toBe(paidLabel);
    expect(badges[0].textContent?.trim()).toBe('Fully credited');
    expect(badges[0].classList).not.toContain('status-paid');
    expect(badges[1].classList).toContain('status-paid');
  });

  // r96: « Effacer » was a link here and a button « Effacer les filtres » on /admissions.
  it('clears the filters with the shared button, not a link', () => {
    fixture.detectChanges();
    const clear = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="billing-clear-filters"]',
    ) as HTMLButtonElement;
    expect(clear.tagName).toBe('BUTTON');
    expect(clear.classList).toContain('btn-secondary');
    expect(clear.classList).not.toContain('btn-link');
    expect(clear.textContent?.trim()).toBe('COMMON.CLEAR_FILTERS');
  });

  it('the list rows name the patient and never print the e-mail address', () => {
    fixture.detectChanges();
    const rows: HTMLElement[] = Array.from(fixture.nativeElement.querySelectorAll('tr.data-row'));
    expect(rows.length).toBeGreaterThan(0);
    for (const row of rows) {
      expect(row.textContent).not.toContain('john@example.com');
    }
  });

  it('labels invoice row actions visibly', () => {
    fixture.detectChanges();
    const actions = fixture.nativeElement.querySelector('tr.data-row .action-group') as HTMLElement;
    expect(actions.textContent).toContain('BILLING.ROW_ACTION.VIEW');
    expect(actions.textContent).toContain('BILLING.ROW_ACTION.PDF');
  });

  describe('QA D3980 (r77): a line typed at the till bills an act of the price list', () => {
    const widal = {
      id: 'act-widal',
      hospitalId: 'h-1',
      code: 'LAB-WIDAL',
      label: 'Sérodiagnostic de Widal',
      category: 'LAB_TEST',
      active: true,
      currentPrice: { id: 'p-1', unitPrice: 3500, effectiveFrom: '2026-01-01', status: 'IN_FORCE' },
    };

    beforeEach(() => {
      spyOn(TestBed.inject(PriceListService), 'list').and.returnValue(of([widal as any]));
      // The grid price of the invoice's own date (3 500 here; today's is in currentPrice).
      billingSpy.getGridPrice.and.returnValue(
        of({ priceListItemId: 'act-widal', serviceDate: '2026-08-01', unitPrice: 3500 }),
      );
      billingSpy.createInvoiceItem.and.returnValue(of({} as any));
      billingSpy.getInvoice.and.returnValue(of(mockInvoice({ status: 'DRAFT' })));
    });

    it('picking an act fills the line from the grid and sends the act', () => {
      component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
      fixture.detectChanges();
      expect(component.priceListItems().length).toBe(1);

      component.pickPriceListItem('act-widal');
      expect(component.newItemDescription()).toBe('Sérodiagnostic de Widal');
      expect(component.newItemCategory()).toBe('LAB_TEST');
      expect(component.newItemUnitPrice()).toBe(3500);
      expect(component.newItemOverridesGrid()).toBeFalse();
      component.addItem();

      expect(billingSpy.createInvoiceItem).toHaveBeenCalledWith(
        jasmine.objectContaining({ priceListItemId: 'act-widal', unitPrice: 3500 }),
      );
    });

    it('without an act the form says the line is not covered, and sends none', () => {
      component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
      fixture.detectChanges();
      const hint = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="line-add-act-hint"]',
      );
      expect(hint?.textContent).toContain('BILLING.LINE_NOT_COVERED_HINT');

      component.newItemDescription.set('Seringue 5 mL');
      component.newItemUnitPrice.set(100);
      component.addItem();
      const sent = billingSpy.createInvoiceItem.calls.mostRecent().args[0];
      expect(sent.priceListItemId).toBeUndefined();
    });

    it('review of #1338: a backdated draft takes the grid price of its own date, not the current one', () => {
      // Today the act costs 3 500; on the invoice's date (1 August) it cost 3 000.
      billingSpy.getGridPrice.and.returnValue(
        of({ priceListItemId: 'act-widal', serviceDate: '2026-08-01', unitPrice: 3000 }),
      );
      component.viewInvoice(mockInvoice({ status: 'DRAFT', invoiceDate: '2026-08-01' }));
      fixture.detectChanges();

      component.pickPriceListItem('act-widal');
      expect(billingSpy.getGridPrice).toHaveBeenCalledWith('inv-1', 'act-widal');
      expect(component.newItemUnitPrice()).toBe(3000);
      expect(component.newItemOverridesGrid()).toBeFalse();
      component.addItem();
      expect(billingSpy.createInvoiceItem).toHaveBeenCalledWith(
        jasmine.objectContaining({ priceListItemId: 'act-widal', unitPrice: 3000 }),
      );

      // Typing today's 3 500 on that draft is an override: the reason field shows and is asked for.
      billingSpy.createInvoiceItem.calls.reset();
      component.pickPriceListItem('act-widal');
      component.newItemUnitPrice.set(3500);
      expect(component.newItemOverridesGrid()).toBeTrue();
      fixture.detectChanges();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('[data-testid="line-add-reason"]'),
      ).not.toBeNull();
      component.addItem();
      expect(billingSpy.createInvoiceItem).not.toHaveBeenCalled();
    });

    it('a picked act at another price asks why before sending', () => {
      component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
      fixture.detectChanges();
      component.pickPriceListItem('act-widal');
      component.newItemUnitPrice.set(3000);
      expect(component.newItemOverridesGrid()).toBeTrue();
      fixture.detectChanges();
      component.addItem();
      expect(billingSpy.createInvoiceItem).not.toHaveBeenCalled();

      component.newItemReason.set('Tarif convenu');
      component.addItem();
      expect(billingSpy.createInvoiceItem).toHaveBeenCalledWith(
        jasmine.objectContaining({ priceListItemId: 'act-widal', overrideReason: 'Tarif convenu' }),
      );
    });
  });

  it('QA D3981 (r77): the revenue tile is net, and says what it nets', () => {
    billingSpy.getSummary.and.returnValue(
      of({
        total: 2,
        paid: 2,
        outstanding: 0,
        overdue: 0,
        totalRevenue: 4000,
        balance: 0,
        grossReceived: 7000,
        refunded: 3000,
      }),
    );
    fixture.detectChanges();
    expect(component.stats().totalRevenue).toBe(4000);
    expect(component.stats().refunded).toBe(3000);
    const hint = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="billing-revenue-breakdown"]',
    );
    expect(hint).not.toBeNull();
  });

  it('loads invoices on init via server-side search', () => {
    fixture.detectChanges();
    expect(billingSpy.searchInvoices).toHaveBeenCalled();
    expect(component.invoices().length).toBe(1);
    expect(component.loading()).toBeFalse();
    expect(component.totalElements()).toBe(1);
  });

  it('shows an error toast when loading fails', () => {
    billingSpy.searchInvoices.and.returnValue(throwError(() => new Error('boom')));
    fixture.detectChanges();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(component.loading()).toBeFalse();
  });

  it('review of #1674: an invoice tab refused for a draft filter date stays on the tab whose rows are shown', () => {
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('.server-filters input[data-date-field]')!;
    const type = (text: string) => {
      from.value = text;
      from.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    const tab = component.activeTab();
    expect(tab).not.toBe('paid');
    type('31/02/2026');
    const before = billingSpy.searchInvoices.calls.count();
    component.setTab('paid');
    expect(component.activeTab()).toBe(tab);
    expect(billingSpy.searchInvoices.calls.count()).toBe(before);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    type('01/02/2026');
    component.setTab('paid');
    expect(component.activeTab()).toBe('paid');
    expect(billingSpy.searchInvoices.calls.count()).toBe(before + 1);
  });

  it('review of #1674: a re-read after a change uses the filters the list was read with, never a status edited since', () => {
    fixture.detectChanges();
    component.filterStatus.set('SENT');
    component.applyServerFilters();
    component.filterStatus.set('PAID');
    component.reloadInvoicesAfterChange(0);
    expect(billingSpy.searchInvoices.calls.mostRecent().args[0]).toEqual(
      jasmine.objectContaining({ statuses: ['SENT'] }),
    );
  });

  it('review of 56976c7: the failed-read Retry never searches while a filter date shows a day the field refuses', () => {
    billingSpy.searchInvoices.and.returnValue(throwError(() => new Error('boom')));
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const from = host.querySelector<HTMLInputElement>('.server-filters input[data-date-field]')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const before = billingSpy.searchInvoices.calls.count();
    billingSpy.searchInvoices.and.returnValue(of(mockPage([mockInvoice()])));
    host.querySelector<HTMLButtonElement>('[data-testid="billing-load-failed"] button')!.click();
    fixture.detectChanges();
    expect(billingSpy.searchInvoices.calls.count()).toBe(before);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('[data-testid="billing-load-failed"]')).not.toBeNull();
    // A day the field accepts: Retry reads.
    from.value = '01/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    host.querySelector<HTMLButtonElement>('[data-testid="billing-load-failed"] button')!.click();
    fixture.detectChanges();
    expect(billingSpy.searchInvoices.calls.count()).toBe(before + 1);
    expect(billingSpy.searchInvoices.calls.mostRecent().args[0].fromDate).toBe('2026-02-01');
  });

  // QA D1145 (round 21): after a language switch a refused search showed
  // "No invoices found" with zero totals, which reads as an empty ledger.
  it('a failed read says so with a retry, never "No invoices found" and zero totals', () => {
    billingSpy.searchInvoices.and.returnValue(throwError(() => new Error('boom')));
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const failed = host.querySelector('[data-testid="billing-load-failed"]');
    expect(failed).withContext('the failure is on the page').not.toBeNull();
    expect(failed!.getAttribute('role')).toBe('alert');
    expect(host.querySelector('.empty-state:not(.load-failed)')).toBeNull();
    const values = Array.from(host.querySelectorAll('.summary-cards .card-value')).map((v) =>
      v.textContent!.trim(),
    );
    expect(values.length).toBeGreaterThan(0);
    expect(values.every((v) => v === '—'))
      .withContext(values.join(' | '))
      .toBeTrue();

    billingSpy.searchInvoices.and.returnValue(of(mockPage([mockInvoice()])));
    (failed!.querySelector('button') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="billing-load-failed"]')).toBeNull();
    expect(component.invoices().length).toBe(1);
    expect(host.querySelector('.summary-cards .card-value')!.textContent!.trim()).not.toBe('—');
  });

  it('D3602: totals stay unknown during the list and summary requests, including a refresh', () => {
    const list = new Subject<InvoicePage>();
    const summary = new Subject<ReturnType<BillingComponent['stats']>>();
    billingSpy.searchInvoices.and.returnValue(list);
    billingSpy.getSummary.and.returnValue(summary);
    fixture.detectChanges();
    const values = (): string[] =>
      Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('.summary-cards .card-value'),
      ).map((v) => v.textContent!.trim());
    expect(values().every((v) => v === '—')).toBeTrue();
    list.next(mockPage([mockInvoice()]));
    fixture.detectChanges();
    expect(component.loading()).toBeFalse();
    expect(values().every((v) => v === '—')).toBeTrue();
    summary.next({ total: 1, paid: 0, outstanding: 1, overdue: 0, totalRevenue: 0, balance: 1000 });
    fixture.detectChanges();
    expect(values()[0]).toBe('1');
    component.loadInvoices();
    fixture.detectChanges();
    expect(values().every((v) => v === '—')).toBeTrue();
    list.error(new HttpErrorResponse({ status: 504 }));
    fixture.detectChanges();
    expect(values().every((v) => v === '—')).toBeTrue();
    expect(component.loadFailed()).toBeTrue();
  });

  it('paid tab requests only PAID invoices', () => {
    fixture.detectChanges();
    billingSpy.searchInvoices.calls.reset();
    component.setTab('paid');
    const filters = billingSpy.searchInvoices.calls.mostRecent().args[0];
    expect(filters.statuses).toEqual(['PAID']);
  });

  it('outstanding tab requests SENT and PARTIALLY_PAID invoices', () => {
    fixture.detectChanges();
    billingSpy.searchInvoices.calls.reset();
    component.setTab('outstanding');
    const filters = billingSpy.searchInvoices.calls.mostRecent().args[0];
    expect(filters.statuses).toEqual(['SENT', 'PARTIALLY_PAID']);
  });

  it('overdue tab uses the dedicated server worklist', () => {
    billingSpy.getOverdue.and.returnValue(of([mockInvoice({ id: 'inv-2' })]));
    fixture.detectChanges();
    component.setTab('overdue');
    expect(billingSpy.getOverdue).toHaveBeenCalled();
    expect(component.invoices()[0].id).toBe('inv-2');
  });

  for (const lateResponse of ['success', 'error']) {
    it(`an older summary ${lateResponse} cannot replace the current range or hide its pending state`, () => {
      fixture.detectChanges();
      const earlier = new Subject<ReturnType<BillingComponent['stats']>>();
      const current = new Subject<ReturnType<BillingComponent['stats']>>();
      billingSpy.getSummary.and.returnValues(earlier, current);
      component.filterFromDate.set('2026-01-01');
      component.loadInvoices();
      component.filterFromDate.set('2026-02-01');
      component.loadInvoices();
      expect(billingSpy.getSummary.calls.mostRecent().args[0]?.fromDate).toBe('2026-02-01');
      earlier.next({
        total: 99,
        paid: 0,
        outstanding: 99,
        overdue: 0,
        totalRevenue: 0,
        balance: 99,
      });
      expect(component.statsUnknown()).toBeTrue();
      current.next({ total: 2, paid: 0, outstanding: 2, overdue: 0, totalRevenue: 0, balance: 20 });
      expect(component.stats().total).toBe(2);
      expect(component.statsUnknown()).toBeFalse();
      if (lateResponse === 'error') earlier.error(new HttpErrorResponse({ status: 504 }));
      else
        earlier.next({
          total: 999,
          paid: 0,
          outstanding: 999,
          overdue: 0,
          totalRevenue: 0,
          balance: 999,
        });
      expect(component.stats().total).toBe(2);
      expect(component.statsUnknown()).toBeFalse();
    });

    it(`an older invoice-list ${lateResponse} cannot clear the current load or replace its rows`, () => {
      fixture.detectChanges();
      const earlier = new Subject<InvoicePage>();
      const current = new Subject<InvoicePage>();
      billingSpy.searchInvoices.and.returnValues(earlier, current);
      component.loadInvoices();
      component.loadInvoices();
      if (lateResponse === 'error') earlier.error(new HttpErrorResponse({ status: 504 }));
      else earlier.next(mockPage([mockInvoice({ id: 'stale' })]));
      expect(component.loading()).toBeTrue();
      expect(component.loadFailed()).toBeFalse();
      current.next(mockPage([mockInvoice({ id: 'current' })]));
      expect(component.loading()).toBeFalse();
      expect(component.invoices().map((invoice) => invoice.id)).toEqual(['current']);
    });
  }

  it('a late overdue worklist cannot replace a newer ordinary search', () => {
    fixture.detectChanges();
    const overdue = new Subject<BillingInvoiceResponse[]>();
    billingSpy.getOverdue.and.returnValue(overdue);
    component.setTab('overdue');
    billingSpy.searchInvoices.and.returnValue(of(mockPage([mockInvoice({ id: 'current' })])));
    component.setTab('all');
    overdue.next([mockInvoice({ id: 'stale-overdue' })]);
    expect(component.invoices().map((invoice) => invoice.id)).toEqual(['current']);
    expect(component.loading()).toBeFalse();
  });

  it('QA D203: the search term goes to the server, not a filter over the loaded page', fakeAsync(() => {
    fixture.detectChanges();
    billingSpy.searchInvoices.calls.reset();
    component.searchTerm = ' GH-2026-000024 ';
    component.onSearchInput();
    tick(300);
    expect(billingSpy.searchInvoices).toHaveBeenCalledTimes(1);
    const [filters, page] = billingSpy.searchInvoices.calls.mostRecent().args;
    expect(filters.query).toBe('GH-2026-000024');
    expect(page).toBe(0);
    // The server's rows are shown as they are: no second, page-local filter.
    expect(component.filtered().length).toBe(1);
  }));

  it('filters the whole overdue worklist locally', () => {
    billingSpy.getOverdue.and.returnValue(of([mockInvoice({ id: 'o1' })]));
    fixture.detectChanges();
    component.setTab('overdue');
    component.searchTerm = 'nobody';
    component.onSearchInput();
    expect(component.filtered().length).toBe(0);
  });

  it('clearServerFilters resets filters and reloads', () => {
    fixture.detectChanges();
    component.filterStatus.set('PAID');
    component.filterFromDate.set('2026-01-01');
    billingSpy.searchInvoices.calls.reset();
    component.clearServerFilters();
    expect(component.filterStatus()).toBe('');
    expect(component.filterFromDate()).toBe('');
    expect(billingSpy.searchInvoices).toHaveBeenCalled();
  });

  it('canPayInvoice requires an open status and a positive balance', () => {
    expect(component.canPayInvoice(mockInvoice({ status: 'SENT', balanceDue: 100 }))).toBeTrue();
    expect(
      component.canPayInvoice(mockInvoice({ status: 'PARTIALLY_PAID', balanceDue: 1 })),
    ).toBeTrue();
    expect(component.canPayInvoice(mockInvoice({ status: 'PAID', balanceDue: 0 }))).toBeFalse();
    expect(component.canPayInvoice(mockInvoice({ status: 'DRAFT', balanceDue: 100 }))).toBeFalse();
    expect(component.canPayInvoice(mockInvoice({ status: 'SENT', balanceDue: 0 }))).toBeFalse();
  });

  it('recordPayment rejects an amount above the balance due', () => {
    const inv = mockInvoice({ balanceDue: 50 });
    component.paymentInv.set(inv);
    component.paymentAmount.set(100);
    component.recordPayment();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(billingSpy.recordPayment).not.toHaveBeenCalled();
  });

  it('QA D634: the payment modal leaves a pending patient declaration out of the prefill and says so', () => {
    billingSpy.listPayments.and.returnValue(
      of([
        {
          id: 'p1',
          amount: 1000,
          paymentDate: '2026-10-23',
          paymentMethod: 'CARD',
          status: 'PENDING' as const,
        },
        {
          id: 'p2',
          amount: 500,
          paymentDate: '2026-10-22',
          paymentMethod: 'CASH',
          status: 'REJECTED' as const,
        },
      ]),
    );
    component.openPayment(mockInvoice({ id: 'inv-6', status: 'SENT', balanceDue: 3000 }));
    expect(billingSpy.listPayments).toHaveBeenCalledWith('inv-6');
    expect(component.paymentPending()).toBe(1000);
    expect(component.paymentAmount()).toBe(2000);
  });

  it('QA D634: with nothing pending the prefill is still the whole balance', () => {
    billingSpy.listPayments.and.returnValue(of([]));
    component.openPayment(mockInvoice({ id: 'inv-7', status: 'SENT', balanceDue: 3000 }));
    expect(component.paymentPending()).toBe(0);
    expect(component.paymentAmount()).toBe(3000);
  });

  it('QA D614 / D613: an issued invoice keeps its patient; only a draft is locked open', () => {
    openEdit(mockInvoice({ status: 'SENT' }));
    expect(component.patientLocked()).toBeTrue();
    openEdit(mockInvoice({ status: 'DRAFT' }));
    expect(component.patientLocked()).toBeFalse();
    component.openCreate();
    expect(component.patientLocked()).toBeFalse();
  });

  it('QA D656: an issued invoice offers no line form and locks its dates, total and visit', async () => {
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    component.viewInvoice(mockInvoice({ status: 'SENT' }));
    fixture.detectChanges();
    expect(el.querySelector('.line-form')).toBeNull();
    component.closeDetail();
    component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
    fixture.detectChanges();
    expect(el.querySelector('.line-form')).not.toBeNull();
    component.closeDetail();

    openEdit(mockInvoice({ status: 'SENT' }));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const date = el.querySelector<HTMLInputElement>('#bill-invoiceDate');
    expect(date?.disabled).toBeTrue();
    expect(el.querySelector<HTMLInputElement>('#bill-dueDate')?.disabled).toBeTrue();
    expect(el.querySelector<HTMLInputElement>('#bill-encounter')?.disabled).toBeTrue();
    // QA D1057: the notes are locked too (the server refuses a change, D656);
    // they used to stay editable and the cashier's cancellation reason was refused.
    expect(el.querySelector<HTMLTextAreaElement>('#bill-notes')?.disabled).toBeTrue();
    // QA D1057: an issued invoice never offers DRAFT, only itself or a cancellation.
    expect(component.statusOptions()).toEqual(['SENT', 'CANCELLED']);
  });

  it('QA D621: amounts read "F CFA" whatever the language', () => {
    expect(component.formatCurrency(4000)).toContain('F\u00a0CFA');
    expect(component.formatCurrency(4000)).not.toContain('XOF');
  });

  it('recordPayment rejects a missing or non-positive amount', () => {
    component.paymentInv.set(mockInvoice());
    component.paymentAmount.set(0);
    component.recordPayment();
    expect(billingSpy.recordPayment).not.toHaveBeenCalled();
  });

  it('recordPayment patches the invoice list in place on success', () => {
    fixture.detectChanges();
    const updated = mockInvoice({ status: 'PAID', amountPaid: 1000, balanceDue: 0 });
    billingSpy.recordPayment.and.returnValue(of(updated));
    component.openPayment(component.invoices()[0]);
    expect(component.paymentAmount()).toBe(1000); // prefilled with balance
    component.recordPayment();
    expect(billingSpy.recordPayment).toHaveBeenCalledWith('inv-1', {
      amount: 1000,
      method: 'CASH',
      reference: undefined,
      clientRequestId: jasmine.any(String),
    });
    expect(component.invoices()[0].status).toBe('PAID');
    expect(component.showPaymentModal()).toBeFalse();
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('QA D2704: the same payment just recorded in another tab is asked about, then sent confirmed', fakeAsync(() => {
    fixture.detectChanges();
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
    billingSpy.getInvoice.and.returnValue(of(mockInvoice({ balanceDue: 2000, totalAmount: 3000 })));
    billingSpy.recordPayment.and.returnValues(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: {
              message: 'Un paiement de 1 000 F CFA a déjà été enregistré.',
              fieldErrors: {
                confirmDuplicate: 'Un paiement de 1 000 F CFA a déjà été enregistré.',
              },
            },
          }),
      ),
      of(mockInvoice({ status: 'PAID' })),
    );
    component.openPayment(component.invoices()[0]);
    component.recordPayment();
    tick();
    expect(ask).toHaveBeenCalled();
    expect(billingSpy.getInvoice).toHaveBeenCalledWith('inv-1');
    expect(billingSpy.recordPayment).toHaveBeenCalledTimes(2);
    expect(billingSpy.recordPayment.calls.mostRecent().args[1].confirmDuplicate).toBeTrue();
  }));

  it('QA D146: recordPayment sends the chosen method and reference', () => {
    fixture.detectChanges();
    billingSpy.recordPayment.and.returnValue(of(mockInvoice({ status: 'PARTIALLY_PAID' })));
    component.openPayment(component.invoices()[0]);
    component.paymentAmount.set(500);
    component.paymentMethod.set('MOBILE_MONEY');
    component.paymentOperator.set('ORANGE_MONEY');
    component.paymentReference.set(' MM-778 ');
    component.recordPayment();
    expect(billingSpy.recordPayment).toHaveBeenCalledWith('inv-1', {
      amount: 500,
      method: 'MOBILE_MONEY',
      reference: 'MM-778',
      mobileMoneyOperator: 'ORANGE_MONEY',
      clientRequestId: jasmine.any(String),
    });
  });

  it('PR 11 (QA D2430): a lost answer is not « Échec »: the same key is sent again, then the cashier is told to check', fakeAsync(() => {
    fixture.detectChanges();
    let sends = 0;
    billingSpy.recordPayment.and.returnValue(
      defer(() => {
        sends++;
        return throwError(() => new HttpErrorResponse({ status: 0, statusText: 'Unknown Error' }));
      }),
    );
    component.openPayment(component.invoices()[0]);
    component.recordPayment();
    tick(PAYMENT_RETRY_DELAY_MS);

    // One automatic resend of the same request (same body, same key), then a warning, never the failure toast.
    expect(sends).toBe(2);
    expect(toastSpy.error).not.toHaveBeenCalled();
    expect(toastSpy.warning).toHaveBeenCalledWith('PAYMENT_OUTCOME.UNKNOWN');
    expect(component.showPaymentModal()).toBeTrue();
    const firstKey = billingSpy.recordPayment.calls.mostRecent().args[1].clientRequestId;
    expect(firstKey).toEqual(jasmine.any(String));

    // The cashier presses again in the same dialog: the same key, so the server answers the first.
    billingSpy.recordPayment.and.returnValue(of(mockInvoice({ status: 'PAID' })));
    component.recordPayment();
    expect(billingSpy.recordPayment.calls.mostRecent().args[1].clientRequestId).toBe(firstKey);

    // A new opening of the dialog is a new payment: a new key.
    component.openPayment(component.invoices()[0]);
    component.recordPayment();
    expect(billingSpy.recordPayment.calls.mostRecent().args[1].clientRequestId).not.toBe(firstKey);
  }));

  it('PR 11: a refusal is still a failure, shown as the server said it', () => {
    fixture.detectChanges();
    billingSpy.recordPayment.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 400, error: { message: 'Refusé' } })),
    );
    component.openPayment(component.invoices()[0]);
    component.recordPayment();
    expect(toastSpy.error).toHaveBeenCalledWith('Refusé');
    expect(toastSpy.warning).not.toHaveBeenCalled();
  });

  it('billing plan PR 9: the operator picker shows for Mobile Money only, with the manual-entry notice', () => {
    fixture.detectChanges();
    component.openPayment(component.invoices()[0]);
    fixture.detectChanges();
    const host: HTMLElement = fixture.nativeElement;
    expect(host.querySelector('#payment-operator')).toBeNull();
    expect(host.querySelector('[data-testid="payment-no-card-details"]')).not.toBeNull();

    component.paymentMethod.set('MOBILE_MONEY');
    fixture.detectChanges();
    const picker = host.querySelector<HTMLSelectElement>('#payment-operator');
    expect(picker).not.toBeNull();
    // A blank choice, then Orange Money, Moov Money and another operator.
    expect(picker!.options.length).toBe(4);
    expect(host.querySelector('[data-testid="mobile-money-manual-entry"]')).not.toBeNull();
  });

  it('billing plan PR 9: a Mobile Money payment without an operator is refused on the picker', () => {
    fixture.detectChanges();
    component.openPayment(component.invoices()[0]);
    component.paymentAmount.set(500);
    component.paymentMethod.set('MOBILE_MONEY');
    component.paymentReference.set('OM-1');
    component.recordPayment();
    expect(billingSpy.recordPayment).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalled();
  });

  it('D-15: a card number typed as the reference is refused before anything is sent', () => {
    fixture.detectChanges();
    component.openPayment(component.invoices()[0]);
    component.paymentAmount.set(500);
    component.paymentMethod.set('CARD');
    component.paymentReference.set('4111 1111 1111 1111');
    component.recordPayment();
    expect(billingSpy.recordPayment).not.toHaveBeenCalled();
  });

  it('billing plan PR 9: a cash payment sends no operator, even after Mobile Money was picked', () => {
    fixture.detectChanges();
    billingSpy.recordPayment.and.returnValue(of(mockInvoice({ status: 'PARTIALLY_PAID' })));
    component.openPayment(component.invoices()[0]);
    component.paymentAmount.set(500);
    component.paymentMethod.set('MOBILE_MONEY');
    component.paymentOperator.set('MOOV_MONEY');
    component.paymentMethod.set('CASH');
    component.recordPayment();
    expect(billingSpy.recordPayment).toHaveBeenCalledWith('inv-1', {
      amount: 500,
      method: 'CASH',
      reference: undefined,
      clientRequestId: jasmine.any(String),
    });
  });

  it('QA D184: recordPayment refuses a fractional franc amount', () => {
    component.paymentInv.set(mockInvoice());
    component.paymentAmount.set(0.5);
    component.recordPayment();
    expect(billingSpy.recordPayment).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalled();
  });

  it('QA D147: a paid invoice takes no line changes', () => {
    expect(component.canEditLines(mockInvoice({ status: 'PAID' }))).toBeFalse();
    // QA D656: an issued invoice, part-paid or not, takes no line changes.
    expect(component.canEditLines(mockInvoice({ status: 'PARTIALLY_PAID' }))).toBeFalse();
    expect(component.canEditLines(mockInvoice({ status: 'SENT' }))).toBeFalse();
    expect(component.canEditLines(mockInvoice({ status: 'DRAFT' }))).toBeTrue();
  });

  it('QA D142: a reversal needs a reason and refreshes the invoice', () => {
    fixture.detectChanges();
    const inv = component.invoices()[0];
    component.viewInvoice(inv);
    const row = {
      id: 'p1',
      amount: 1000,
      paymentDate: '2026-10-18',
      paymentMethod: 'CASH',
      status: 'CONFIRMED' as const,
    };
    component.openReversal(row, 'reverse');
    component.submitReversal();
    expect(billingSpy.reversePayment).not.toHaveBeenCalled();

    billingSpy.reversePayment.and.returnValue(of(mockInvoice({ status: 'SENT', amountPaid: 0 })));
    component.reversalReason.set('Refunded');
    component.submitReversal();
    expect(billingSpy.reversePayment).toHaveBeenCalledWith('inv-1', 'p1', 'Refunded');
    expect(component.reversingPayment()).toBeNull();
  });

  it('QA D436: a new invoice is dated today and due 30 days later', () => {
    const form = component.emptyForm();
    const today = new Date();
    const pad = (n: number) => String(n).padStart(2, '0');
    expect(form.invoiceDate).toBe(
      `${today.getFullYear()}-${pad(today.getMonth() + 1)}-${pad(today.getDate())}`,
    );
    const due = new Date(today.getFullYear(), today.getMonth(), today.getDate() + 30);
    expect(form.dueDate).toBe(
      `${due.getFullYear()}-${pad(due.getMonth() + 1)}-${pad(due.getDate())}`,
    );
  });

  // ── QA D4222 / D4223 (round 81): the invoice e-mail dialog ──

  it('QA D4222: an unverified patient address is not pre-filled, and says why it cannot be used', () => {
    billingSpy.emailRecipients.and.returnValue(
      of(
        mailOptions({
          patient: {
            address: 'john@example.com',
            usable: false,
            refusalCode: 'RECIPIENT_UNVERIFIED',
            refusalMessage: 'Adresse non vérifiée',
          },
        }),
      ),
    );
    fixture.detectChanges();
    component.openEmail(component.invoices()[0]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    expect(component.emailTo()).toBe('');
    expect(host.querySelector('[data-testid="email-patient-refusal"]')?.textContent).toContain(
      'Adresse non vérifiée',
    );
    // The refused address has no « Ajouter » button; the guarantor's has one.
    expect(host.querySelectorAll('[data-testid="email-on-file"] button').length).toBe(1);

    // Typed by hand all the same: refused here with the server's reason, nothing is sent.
    component.emailTo.set('John@Example.com');
    component.sendEmail();
    expect(billingSpy.emailInvoice).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('Adresse non vérifiée');
  });

  it('QA D4222: a verified patient address is pre-filled', () => {
    fixture.detectChanges();
    component.openEmail(component.invoices()[0]);
    expect(component.emailTo()).toBe('john@example.com');
  });

  it('QA D4223: an active guarantor on file is offered and added with one press, with no reason asked', () => {
    billingSpy.emailInvoice.and.returnValue(of({}) as never);
    billingSpy.emailRecipients.and.returnValue(of(mailOptions({ patient: null })));
    fixture.detectChanges();
    component.openEmail(component.invoices()[0]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const add = host.querySelector<HTMLButtonElement>('[data-testid="email-on-file"] button')!;

    add.click();
    fixture.detectChanges();

    expect(component.emailTo()).toBe('garant@example.test');
    expect(add.getAttribute('aria-pressed')).toBe('true');
    expect(host.querySelector('#email-reason')).toBeNull();
    component.sendEmail();
    const [, payload] = billingSpy.emailInvoice.calls.mostRecent().args;
    expect(payload.to).toEqual(['garant@example.test']);
    expect(payload.reason).toBeUndefined();
  });

  it('QA D4223: an address on no file shows the reason field, requires it, and sends it', () => {
    billingSpy.emailInvoice.and.returnValue(of({}) as never);
    fixture.detectChanges();
    document.body.appendChild(fixture.nativeElement);
    try {
      component.openEmail(component.invoices()[0]);
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      expect(host.querySelector('#email-reason')).toBeNull();

      component.emailTo.set('john@example.com, Autre@Ailleurs.test');
      fixture.detectChanges();
      const reason = host.querySelector<HTMLTextAreaElement>('#email-reason')!;
      expect(reason).not.toBeNull();
      expect(reason.getAttribute('maxlength')).toBe('500');
      expect(component.emailOffFile()).toEqual(['Autre@Ailleurs.test']);

      component.sendEmail();
      expect(billingSpy.emailInvoice).not.toHaveBeenCalled();
      expect(reason.getAttribute('aria-invalid')).toBe('true');
      expect(toastSpy.error).toHaveBeenCalledWith('BILLING.EMAIL_REASON_REQUIRED');

      component.emailReason.set('  Employeur du patient, à sa demande  ');
      component.sendEmail();
      const [, payload] = billingSpy.emailInvoice.calls.mostRecent().args;
      expect(payload.reason).toBe('Employeur du patient, à sa demande');
    } finally {
      (fixture.nativeElement as HTMLElement).remove();
    }
  });

  it('QA D4223: more addresses than the server takes are refused before sending', () => {
    fixture.detectChanges();
    component.openEmail(component.invoices()[0]);
    component.emailTo.set('john@example.com, garant@example.test');
    component.emailCc.set('a@x.test b@x.test');
    component.emailReason.set('motif');
    component.sendEmail();
    expect(billingSpy.emailInvoice).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('BILLING.EMAIL_TOO_MANY');
  });

  it('QA D4223: the dialog no longer says that sending marks the invoice as sent', () => {
    fixture.detectChanges();
    component.openEmail(component.invoices()[0]);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).querySelector('.modal')!.textContent ?? '';
    expect(text).not.toContain('EMAIL_SENT_NOTE');
    expect(text).toContain('BILLING.EMAIL_LIMIT_NOTE');
  });

  it('QA D4223: when the addresses on file cannot be read the reason field is offered and the server judges', () => {
    billingSpy.emailRecipients.and.returnValue(throwError(() => ({ status: 500 })) as never);
    billingSpy.emailInvoice.and.returnValue(of({}) as never);
    fixture.detectChanges();
    component.openEmail(component.invoices()[0]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(component.emailTo()).toBe('');
    expect(host.querySelector('#email-reason')).not.toBeNull();
    component.emailTo.set('autre@ailleurs.test');
    component.emailReason.set('motif');
    component.sendEmail();
    const [, payload] = billingSpy.emailInvoice.calls.mostRecent().args;
    expect(payload.reason).toBe('motif');
  });

  it('sendEmail requires at least one recipient', () => {
    component.emailInv.set(mockInvoice());
    component.emailTo.set('  ');
    component.sendEmail();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(billingSpy.emailInvoice).not.toHaveBeenCalled();
  });

  // QA D1179 (round 21): "pas-un-email" reached the server, whose raw Jakarta
  // text came back in a toast. The form refuses it on the field first.
  it('a malformed To or Cc address is refused on its field and nothing is sent', () => {
    fixture.detectChanges();
    document.body.appendChild(fixture.nativeElement);
    try {
      component.openEmail(component.invoices()[0]);
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      component.emailTo.set('pas-un-email');
      component.emailCc.set('ok@x.test');
      component.sendEmail();
      expect(billingSpy.emailInvoice).not.toHaveBeenCalled();
      const to = host.querySelector<HTMLInputElement>('#email-to')!;
      expect(to.getAttribute('aria-invalid')).toBe('true');
      expect(host.querySelector('#email-cc')!.hasAttribute('aria-invalid')).toBeFalse();
      expect(document.activeElement).toBe(to);
      expect(toastSpy.error).toHaveBeenCalledWith('BILLING.EMAIL_ADDRESS_INVALID');

      component.emailTo.set('a@x.test');
      component.emailCc.set('b@x');
      component.sendEmail();
      expect(billingSpy.emailInvoice).not.toHaveBeenCalled();
      expect(to.hasAttribute('aria-invalid')).toBeFalse();
      expect(host.querySelector('#email-cc')!.getAttribute('aria-invalid')).toBe('true');
    } finally {
      (fixture.nativeElement as HTMLElement).remove();
    }
  });

  it('sendEmail splits recipients after success', () => {
    fixture.detectChanges();
    billingSpy.emailInvoice.and.returnValue(of({}) as never);
    billingSpy.searchInvoices.calls.reset();
    component.openEmail(component.invoices()[0]);
    expect(component.emailTo()).toBe('john@example.com');
    component.emailTo.set('a@x.test, b@x.test');
    // QA D4223: neither address is on file, so the send carries its reason.
    component.emailReason.set('motif');
    component.sendEmail();
    const [, payload] = billingSpy.emailInvoice.calls.mostRecent().args;
    expect(payload.to).toEqual(['a@x.test', 'b@x.test']);
    expect(payload.attachPdf).toBeTrue();
    // QA D758: emailing no longer changes the status, so nothing is re-fetched.
    expect(billingSpy.searchInvoices).not.toHaveBeenCalled();
  });

  it('QA D758: a refused email shows the server reason', () => {
    billingSpy.emailInvoice.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: 'Brouillon: émettez-la d abord' },
      })) as never,
    );
    component.emailInv.set(mockInvoice());
    component.emailTo.set('a@x.test');
    component.sendEmail();
    expect(toastSpy.error).toHaveBeenCalledWith('Brouillon: émettez-la d abord');
  });

  it('QA D758: no email action on a DRAFT or CANCELLED invoice row', () => {
    billingSpy.searchInvoices.and.returnValue(
      of(
        mockPage([
          mockInvoice({ id: 'd', status: 'DRAFT' }),
          mockInvoice({ id: 'c', status: 'CANCELLED' }),
          mockInvoice({ id: 's', status: 'SENT' }),
        ]),
      ),
    );
    fixture.detectChanges();
    const mailButtons = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.material-symbols-outlined'),
    ).filter((el) => el.textContent?.trim() === 'email');
    expect(mailButtons.length).toBe(1);
  });

  it('QA D529: a stay already invoiced asks before a supplementary invoice', async () => {
    fixture.detectChanges();
    billingSpy.createInvoice.and.returnValues(
      throwError(() => ({ status: 409, error: { message: 'Already invoiced RHA-12' } })),
      of(mockInvoice()),
    );
    const confirm = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
    component.openCreate();
    await component.submitForm();
    expect(confirm).toHaveBeenCalled();
    expect(billingSpy.createInvoice).toHaveBeenCalledTimes(2);
    expect(billingSpy.createInvoice.calls.mostRecent().args[0].supplementary).toBeTrue();
    expect(billingSpy.createInvoice.calls.first().args[0].supplementary).toBeUndefined();
  });

  it('QA D529: declining the supplementary invoice creates nothing more', async () => {
    fixture.detectChanges();
    billingSpy.createInvoice.and.returnValue(
      throwError(() => ({ status: 409, error: { message: 'Already invoiced RHA-12' } })),
    );
    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    component.openCreate();
    await component.submitForm();
    expect(billingSpy.createInvoice).toHaveBeenCalledTimes(1);
    expect(component.saving()).toBeFalse();
  });

  it('submitForm creates a new invoice and closes the modal', () => {
    fixture.detectChanges();
    billingSpy.createInvoice.and.returnValue(of(mockInvoice()));
    component.openCreate();
    component.submitForm();
    expect(billingSpy.createInvoice).toHaveBeenCalled();
    expect(component.showModal()).toBeFalse();
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('a create carries the picked patient and one idempotency key, and a double submit sends once (D92, D94)', () => {
    fixture.detectChanges();
    const pending = new Subject<BillingInvoiceResponse>();
    billingSpy.createInvoice.and.returnValue(pending.asObservable());
    component.openCreate();
    component.onPatientPicked({
      id: 'pat-9',
      firstName: 'Awa',
      lastName: 'Sawadogo',
      active: true,
    });
    component.submitForm();
    component.submitForm();
    expect(billingSpy.createInvoice).toHaveBeenCalledTimes(1);
    const req = billingSpy.createInvoice.calls.mostRecent().args[0];
    expect(req.patientId).toBe('pat-9');
    expect(req.clientRequestId).toBeTruthy();
    expect('amountPaid' in req).toBeFalse();
    expect('invoiceNumber' in req).toBeFalse();
  });

  it('offers only DRAFT/SENT on create and locks a paid status on edit (D91)', () => {
    fixture.detectChanges();
    component.openCreate();
    expect(component.statusOptions()).toEqual(['DRAFT', 'SENT']);
    openEdit(mockInvoice({ status: 'PARTIALLY_PAID' }));
    expect(component.statusOptions()).toEqual(['PARTIALLY_PAID']);
    expect(component.statusLocked()).toBeTrue();
  });

  it('adding a line re-reads the invoice so the recomputed total shows (D72)', () => {
    fixture.detectChanges();
    const inv = component.invoices()[0];
    billingSpy.createInvoiceItem.and.returnValue(
      of({
        id: 'line-1',
        billingInvoiceId: inv.id,
        itemDescription: 'Consultation',
        itemCategory: 'SERVICE',
        quantity: 2,
        unitPrice: 2500,
        totalPrice: 5000,
      }),
    );
    billingSpy.getInvoice.and.returnValue(of(mockInvoice({ totalAmount: 5000, balanceDue: 5000 })));
    component.viewInvoice(inv);
    component.newItemDescription.set('Consultation');
    component.newItemQuantity.set(2);
    component.newItemUnitPrice.set(2500);
    component.addItem();
    const req = billingSpy.createInvoiceItem.calls.mostRecent().args[0];
    expect(req.billingInvoiceId).toBe(inv.id);
    expect(req.unitPrice).toBe(2500);
    expect(component.selectedInvoice()?.totalAmount).toBe(5000);
  });

  it('submitForm updates when editing', () => {
    fixture.detectChanges();
    billingSpy.updateInvoice.and.returnValue(of(mockInvoice()));
    openEdit(component.invoices()[0]);
    expect(component.editing()).toBeTrue();
    component.submitForm();
    expect(billingSpy.updateInvoice).toHaveBeenCalledWith('inv-1', jasmine.anything());
  });

  it('executeDelete removes the invoice and reloads', () => {
    fixture.detectChanges();
    billingSpy.deleteInvoice.and.returnValue(of('deleted'));
    confirmDelete(component.invoices()[0]);
    component.executeDelete();
    expect(billingSpy.deleteInvoice).toHaveBeenCalledWith('inv-1', 'invoice-state');
    expect(component.showDeleteConfirm()).toBeFalse();
  });

  it('QA D209: the KPIs come from the server summary, not the loaded page', () => {
    billingSpy.getSummary.and.returnValue(
      of({ total: 32, paid: 20, outstanding: 9, overdue: 2, totalRevenue: 157200, balance: 12900 }),
    );
    billingSpy.searchInvoices.and.returnValue(
      of(mockPage([mockInvoice({ id: 'a', status: 'PAID', amountPaid: 500, balanceDue: 0 })])),
    );
    fixture.detectChanges();
    const stats = component.stats();
    expect(billingSpy.getSummary).toHaveBeenCalled();
    expect(stats.total).toBe(32);
    expect(stats.totalRevenue).toBe(157200);
    expect(stats.balance).toBe(12900);
  });

  it('QA D1059: the KPI tiles follow the date filter', () => {
    billingSpy.getSummary.and.returnValue(
      of({ total: 3, paid: 1, outstanding: 2, overdue: 0, totalRevenue: 1500, balance: 6000 }),
    );
    billingSpy.searchInvoices.and.returnValue(of(mockPage([])));
    fixture.detectChanges();
    component.filterFromDate.set('2026-10-29');
    component.filterToDate.set('2026-10-29');
    component.applyServerFilters();
    expect(billingSpy.getSummary).toHaveBeenCalledWith({
      fromDate: '2026-10-29',
      toDate: '2026-10-29',
    });
  });

  it('QA R101-12: « Appliquer » sends nothing for a date the field refuses; « Effacer » empties it and reloads', async () => {
    billingSpy.searchInvoices.and.returnValue(of(mockPage([])));
    fixture.detectChanges();
    await fixture.whenStable();
    const root = fixture.nativeElement as HTMLElement;
    const filters = root.querySelector<HTMLElement>('.server-filters')!;
    const from = filters.querySelector<HTMLInputElement>('input[data-date-field]')!;
    const [apply, clear] = Array.from(filters.querySelectorAll<HTMLButtonElement>('button'));
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const before = billingSpy.searchInvoices.calls.count();
    apply.click();
    expect(billingSpy.searchInvoices.calls.count()).toBe(before);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    clear.click();
    fixture.detectChanges();
    expect(from.value).toBe('');
    expect(from.hasAttribute('aria-invalid')).toBeFalse();
    expect(billingSpy.searchInvoices.calls.count()).toBe(before + 1);
  });

  it('QA D325: the All tab counts every invoice in scope, not the loaded page', () => {
    billingSpy.getSummary.and.returnValue(
      of({ total: 41, paid: 20, outstanding: 9, overdue: 2, totalRevenue: 0, balance: 0 }),
    );
    billingSpy.searchInvoices.and.returnValue(of(mockPage([mockInvoice({ id: 'a' })])));
    fixture.detectChanges();
    const tab = (fixture.nativeElement as HTMLElement).querySelector('.tabs .tab') as HTMLElement;
    expect(tab.textContent).toContain('(41)');
  });

  it('maps statuses to badge classes', () => {
    expect(component.getStatusClass('PAID')).toContain('status-paid');
    expect(component.getStatusClass('PARTIALLY_PAID')).toContain('status-partial');
    expect(component.getStatusClass('CANCELLED')).toContain('status-cancelled');
    // formatStatus is gone: it rendered 'PARTIALLY PAID' in every language.
    // The template pipes InvoiceStatus through enumLabel now, so the assertion
    // that matters is the one in the DOM test below.
  });

  it('shows a toast when the PDF download fails', () => {
    billingSpy.getInvoicePdf.and.returnValue(throwError(() => new Error('nope')));
    component.downloadPdf(mockInvoice());
    expect(toastSpy.error).toHaveBeenCalled();
  });

  describe('document names (QA D1009)', () => {
    function pdf(disposition?: string): HttpResponse<Blob> {
      const headers = disposition
        ? new HttpHeaders({ 'Content-Disposition': disposition })
        : new HttpHeaders();
      return new HttpResponse({ body: new Blob(['%PDF']), headers });
    }

    let saved: string[];
    beforeEach(() => {
      saved = [];
      spyOn(URL, 'createObjectURL').and.returnValue('blob:x');
      spyOn(URL, 'revokeObjectURL');
      spyOn(HTMLAnchorElement.prototype, 'click').and.callFake(function (this: HTMLAnchorElement) {
        saved.push(this.download);
      });
    });

    it('names the invoice PDF by the name the server gives, never by its id', () => {
      billingSpy.getInvoicePdf.and.returnValue(
        of(pdf('attachment; filename="invoice-GH-2026-000012.pdf"')),
      );
      component.downloadPdf(mockInvoice({ id: '7b0c1f1e-uuid', invoiceNumber: 'GH-2026-000012' }));
      expect(saved).toEqual(['invoice-GH-2026-000012.pdf']);
    });

    it('falls back to the invoice number when the header is not readable', () => {
      billingSpy.getInvoicePdf.and.returnValue(of(pdf()));
      component.downloadPdf(mockInvoice({ id: '7b0c1f1e-uuid', invoiceNumber: 'GH-2026-000012' }));
      expect(saved[0]).toBe('invoice-GH-2026-000012.pdf');
      expect(saved[0]).not.toContain('7b0c1f1e');
    });

    it('gives each receipt of an invoice its own name', () => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      const row = { id: 'p1', amount: 500, paymentDate: '2026-10-18', paymentMethod: 'CASH' };
      billingSpy.getReceiptPdf.and.returnValues(
        of(pdf('attachment; filename="INV-0001-R1.pdf"')),
        of(pdf('attachment; filename="INV-0001-R2.pdf"')),
      );
      component.downloadReceipt({ ...row, status: 'CONFIRMED' } as never);
      component.downloadReceipt({ ...row, id: 'p2', status: 'CONFIRMED' } as never);
      expect(saved).toEqual(['INV-0001-R1.pdf', 'INV-0001-R2.pdf']);
    });
  });

  describe('check-in copay still standing (QA D936)', () => {
    const copay = mockInvoice({
      id: 'cp-5',
      invoiceNumber: '000005',
      status: 'PAID',
      amountPaid: 1000,
      checkInCopay: true,
      encounterCode: 'ENC-20261027-25DB1D',
    });

    it('lists the open copay of the picked patient and links its visit in one click', () => {
      fixture.detectChanges();
      component.openCreate();
      billingSpy.searchInvoices.and.returnValue(
        of(
          mockPage([
            copay,
            mockInvoice({
              id: 'cp-4',
              checkInCopay: true,
              status: 'PAID',
              encounterCode: 'ENC-OLD',
              creditedToInvoiceNumber: '000003',
            }),
            mockInvoice({ id: 'v-1', status: 'PAID', encounterCode: 'ENC-X' }),
          ]),
        ),
      );
      component.onPatientPicked({ id: 'pat-1', firstName: 'Fatimata', lastName: 'S' } as never);
      expect(billingSpy.searchInvoices.calls.mostRecent().args[0]).toEqual({
        patientId: 'pat-1',
        statuses: ['PAID'],
      });
      expect(component.openCopays().map((c) => c.id)).toEqual(['cp-5']);
      // The only open copay is proposed; the clerk clears it, then links it again in one click.
      expect(component.form.encounterReference).toBe('ENC-20261027-25DB1D');
      component.form = { ...component.form, encounterReference: undefined };

      fixture.detectChanges();
      const notice: HTMLElement = fixture.nativeElement.querySelector(
        '[data-testid="open-copays"]',
      );
      expect(notice).not.toBeNull();
      notice
        .querySelector<HTMLButtonElement>('[data-testid="link-copay-ENC-20261027-25DB1D"]')!
        .click();
      expect(component.form.encounterReference).toBe('ENC-20261027-25DB1D');
    });

    it('proposes the visit of the only open copay, which the clerk may clear', () => {
      fixture.detectChanges();
      component.openCreate();
      billingSpy.searchInvoices.and.returnValue(of(mockPage([copay])));
      component.onPatientPicked({ id: 'pat-1' } as never);
      expect(component.form.encounterReference).toBe('ENC-20261027-25DB1D');
    });

    it('does not carry the proposed visit to another patient', () => {
      fixture.detectChanges();
      component.openCreate();
      billingSpy.searchInvoices.and.returnValue(of(mockPage([copay])));
      component.onPatientPicked({ id: 'pat-1' } as never);
      billingSpy.searchInvoices.and.returnValue(of(mockPage([])));
      component.onPatientPicked({ id: 'pat-2' } as never);
      expect(component.form.encounterReference).toBeUndefined();
    });

    it('lists nothing when the copays were already taken', () => {
      fixture.detectChanges();
      component.openCreate();
      billingSpy.searchInvoices.and.returnValue(
        of(mockPage([{ ...copay, creditedToInvoiceNumber: '000009' }])),
      );
      component.onPatientPicked({ id: 'pat-1' } as never);
      expect(component.openCopays()).toEqual([]);
    });
  });

  // QA D1306 / D1296 class (round 28): the payment form refused by toast only,
  // one field per press, and the invoice line's quantity and price were
  // refused blank without declaring themselves required.
  describe('every refused field is marked at once, each with its reason (QA D1306 / D1296)', () => {
    const msgOf = (id: string): string =>
      (fixture.nativeElement as HTMLElement)
        .querySelector(`#${id}-invalid-msg`)
        ?.textContent?.trim() ?? '';
    const field = (id: string): HTMLElement =>
      (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(`#${id}`)!;

    beforeEach(() => fixture.detectChanges());

    it('a zero amount and a missing reference: both fields marked, both named in the toast', () => {
      component.openPayment(mockInvoice({ id: 'inv-1', status: 'SENT', balanceDue: 3000 }));
      component.paymentMethod.set('MOBILE_MONEY');
      fixture.detectChanges();
      component.paymentAmount.set(0);
      component.paymentReference.set('');
      component.recordPayment();
      expect(billingSpy.recordPayment).not.toHaveBeenCalled();
      expect(field('payment-amount').getAttribute('aria-invalid')).toBe('true');
      expect(field('payment-reference').getAttribute('aria-invalid')).toBe('true');
      expect(msgOf('payment-amount')).toBe('BILLING.PAYMENT_AMOUNT_REQUIRED');
      expect(msgOf('payment-reference')).toBe('BILLING.PAYMENT_REFERENCE_REQUIRED');
      const toast = toastSpy.error.calls.mostRecent().args[0] as string;
      expect(toast).toContain('BILLING.PAYMENT_AMOUNT_REQUIRED');
      expect(toast).toContain('BILLING.PAYMENT_REFERENCE_REQUIRED');
    });

    it('an amount above the balance is refused under the amount, and cleared once fixed', () => {
      component.openPayment(mockInvoice({ id: 'inv-1', status: 'SENT', balanceDue: 3000 }));
      component.paymentMethod.set('CASH');
      fixture.detectChanges();
      component.paymentAmount.set(5000);
      component.recordPayment();
      expect(billingSpy.recordPayment).not.toHaveBeenCalled();
      expect(field('payment-amount').getAttribute('aria-invalid')).toBe('true');
      expect(msgOf('payment-amount')).toBe('BILLING.PAYMENT_EXCEEDS_BALANCE');
      expect(field('payment-reference').hasAttribute('aria-invalid')).toBeFalse();
    });

    it('an invoice line with neither quantity nor price: both declared required, both marked', () => {
      const line = {
        id: 'line-9',
        billingInvoiceId: 'inv-1',
        itemDescription: 'Consultation',
        itemCategory: 'SERVICE',
        quantity: 1,
        unitPrice: 0,
        totalPrice: 0,
      };
      billingSpy.getInvoiceItems.and.returnValue(of([line]));
      component.viewInvoice(mockInvoice({ status: 'DRAFT', totalAmount: 0, balanceDue: 0 }));
      fixture.detectChanges();
      component.startEditLine(line as any);
      fixture.detectChanges();
      for (const id of ['line-edit-qty', 'line-edit-price']) {
        expect(field(id).hasAttribute('required')).withContext(id).toBeTrue();
        const label = (fixture.nativeElement as HTMLElement).querySelector(`label[for="${id}"]`);
        expect(label?.textContent).withContext(id).toContain('*');
      }
      component.editLineQuantity.set(null);
      component.editLineUnitPrice.set(null);
      component.saveLine(line as any);
      expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();
      expect(field('line-edit-qty').getAttribute('aria-invalid')).toBe('true');
      expect(field('line-edit-price').getAttribute('aria-invalid')).toBe('true');
      expect(msgOf('line-edit-qty')).toBe('COMMON.FIELD_REQUIRED');
      // The price says what is wrong with the price, not the quantity's "required".
      expect(msgOf('line-edit-price')).toBe('BILLING.LINE_UNIT_PRICE_REQUIRED');
    });
  });

  describe('round 29 (QA D1341 / D1342 / D1343 / D1344)', () => {
    const page = (): HTMLElement => fixture.nativeElement as HTMLElement;
    const msgOf = (id: string): string =>
      page().querySelector(`#${id}-invalid-msg`)?.textContent?.trim() ?? '';
    const line = {
      id: 'line-9',
      billingInvoiceId: 'inv-1',
      itemDescription: 'Consultation',
      itemCategory: 'SERVICE',
      quantity: 1,
      unitPrice: 500,
      totalPrice: 500,
    };

    beforeEach(() => {
      document.body.appendChild(page());
      fixture.detectChanges();
    });
    afterEach(() => page().remove());

    it('QA D1342: one press on "Enregistrer" marks an amount above the balance AND a blank reference', () => {
      component.openPayment(mockInvoice({ id: 'inv-1', status: 'SENT', balanceDue: 1500 }));
      component.paymentMethod.set('MOBILE_MONEY');
      fixture.detectChanges();
      component.paymentAmount.set(5000);
      component.paymentReference.set('');
      fixture.detectChanges();
      // The real button, as the cashier presses it (a guard used to answer first).
      const save = Array.from(
        page().querySelectorAll<HTMLButtonElement>('.modal-actions .btn-primary'),
      ).find((b) => (b.textContent ?? '').includes('BILLING.RECORD_PAYMENT'))!;
      save.click();
      fixture.detectChanges();
      expect(billingSpy.recordPayment).not.toHaveBeenCalled();
      expect(msgOf('payment-amount')).toBe('BILLING.PAYMENT_EXCEEDS_BALANCE');
      expect(msgOf('payment-reference')).toBe('BILLING.PAYMENT_REFERENCE_REQUIRED');
    });

    it('QA D1341: a duplicate reference the server names marks the reference in the payment dialog', () => {
      component.openPayment(mockInvoice({ id: 'inv-1', status: 'SENT', balanceDue: 1500 }));
      fixture.detectChanges();
      const ref = page().querySelector<HTMLElement>('#payment-reference')!;
      const marked = markServerFieldErrors(
        scopeOf(ref),
        new HttpErrorResponse({
          status: 409,
          error: { fieldErrors: { reference: 'Déjà utilisée' } },
        }),
      );
      expect(marked).toEqual(['payment-reference']);
      expect(ref.getAttribute('aria-invalid')).toBe('true');
      expect(msgOf('payment-reference')).toBe('Déjà utilisée');
    });

    it('QA D1344: a quantity of 0 says it must be above zero; a blank one is required', () => {
      billingSpy.getInvoiceItems.and.returnValue(of([line]));
      component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
      fixture.detectChanges();
      component.startEditLine(line as any);
      fixture.detectChanges();
      component.editLineQuantity.set(0);
      component.saveLine(line as any);
      expect(msgOf('line-edit-qty')).toBe('BILLING.LINE_QUANTITY_POSITIVE');
      component.editLineQuantity.set(null);
      component.saveLine(line as any);
      expect(msgOf('line-edit-qty')).toBe('COMMON.FIELD_REQUIRED');
      expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();
      expect(lineQuantityMessageKey(2.5)).toBe('BILLING.LINE_QUANTITY_POSITIVE');
      expect(lineQuantityMessageKey('3')).toBeNull();
    });

    it('QA D1344: the add-line form names a blank description, a 0 quantity and a blank price at once', () => {
      billingSpy.getInvoiceItems.and.returnValue(of([]));
      component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
      fixture.detectChanges();
      component.newItemDescription.set('');
      component.newItemQuantity.set(0);
      component.newItemUnitPrice.set(null);
      component.addItem();
      expect(billingSpy.createInvoiceItem).not.toHaveBeenCalled();
      expect(msgOf('line-desc')).toBe('COMMON.FIELD_REQUIRED');
      expect(msgOf('line-qty')).toBe('BILLING.LINE_QUANTITY_POSITIVE');
      expect(msgOf('line-price')).toBe('BILLING.LINE_UNIT_PRICE_REQUIRED');
    });

    it('QA D1343: after a line is saved and the lines reload, focus is on the line pencil', fakeAsync(() => {
      billingSpy.getInvoiceItems.and.returnValue(of([line]));
      billingSpy.getInvoice.and.returnValue(of(mockInvoice({ status: 'DRAFT' })));
      billingSpy.updateInvoiceItem.and.returnValue(of(line as any));
      component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
      fixture.detectChanges();
      component.startEditLine(line as any);
      fixture.detectChanges();
      tick();
      component.editLineQuantity.set(2);
      component.editLineUnitPrice.set(600);
      component.saveLine(line as any);
      fixture.detectChanges();
      tick();
      fixture.detectChanges();
      expect(document.activeElement?.getAttribute('data-testid')).toBe('line-edit-line-9');
    }));
  });

  describe('payment reference (QA D1007)', () => {
    it('is required for the methods the server refuses without one', () => {
      fixture.detectChanges();
      component.openPayment(component.invoices()[0]);
      component.paymentMethod.set('MOBILE_MONEY');
      component.paymentOperator.set('MOOV_MONEY');
      component.paymentAmount.set(500);
      component.paymentReference.set('');
      component.recordPayment();
      expect(billingSpy.recordPayment).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('BILLING.PAYMENT_REFERENCE_REQUIRED');
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('label[for="payment-reference"]').textContent,
      ).toContain('*');
      component.paymentMethod.set('CASH');
      fixture.detectChanges();
      expect(component.paymentReferenceRequired()).toBeFalse();
    });
  });

  describe('discount, waiver and credit note (QA D974)', () => {
    beforeEach(() => {
      fixture.detectChanges();
      billingSpy.getInvoice.and.returnValue(of(component.invoices()[0]));
      component.viewInvoice(component.invoices()[0]);
      fixture.detectChanges();
      (
        fixture.nativeElement.querySelector(
          '[data-testid="adjustment-toggle"]',
        ) as HTMLButtonElement
      ).click();
      fixture.detectChanges();
    });

    it('refuses an adjustment without a reason', () => {
      component.adjustmentType.set('WAIVER');
      component.adjustmentAmount.set(1000);
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
    });

    // QA D1278 (D1256 class, round 27): every blank field on the first press,
    // each marked; it was one toast per press (the reason, then the amount, then the line).
    it('QA D1278: an empty adjustment names the amount and the reason at once and marks both', () => {
      const el = fixture.nativeElement as HTMLElement;
      document.body.appendChild(el);
      try {
        component.adjustmentType.set('DISCOUNT');
        fixture.detectChanges();
        el.querySelector<HTMLButtonElement>('[data-testid="adjustment-submit"]')!.click();
        fixture.detectChanges();
        expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
        expect(el.querySelector('#adj-amount')!.getAttribute('aria-invalid')).toBe('true');
        expect(el.querySelector('#adj-reason')!.getAttribute('aria-invalid')).toBe('true');
        // One "required fields missing" sentence for both (no toast per field).
        const said = el.querySelector('[data-testid="submit-guard-reason"]')!.textContent ?? '';
        expect(said).toContain('COMMON.MISSING_REQUIRED_FIELDS');
        expect(toastSpy.error).not.toHaveBeenCalled();

        // A credit note: the line and the reason, together; the amount is optional.
        component.adjustmentType.set('CREDIT_NOTE');
        fixture.detectChanges();
        el.querySelector<HTMLButtonElement>('[data-testid="adjustment-submit"]')!.click();
        fixture.detectChanges();
        expect(el.querySelector('#adj-line')!.getAttribute('aria-invalid')).toBe('true');
        expect(el.querySelector('#adj-reason')!.getAttribute('aria-invalid')).toBe('true');
        expect(el.querySelector('#adj-amount')!.getAttribute('aria-invalid')).toBeNull();
        expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
      } finally {
        el.remove();
      }
    });

    it('a credit note names its line and may leave the amount to the server', () => {
      // The panel's readings, answered: the invoice, then its ledger.
      const shown = component.selectedInvoice()!;
      billingSpy.getInvoice.and.returnValue(of(shown));
      component.viewInvoice(shown);
      billingSpy.addAdjustment.and.returnValue(
        of(mockInvoice({ totalAmount: 500, balanceDue: 500 })),
      );
      component.adjustmentType.set('CREDIT_NOTE');
      component.adjustmentReason.set('NFS non réalisée');
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
      component.adjustmentLineId.set('item-9');
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).toHaveBeenCalledWith('inv-1', {
        type: 'CREDIT_NOTE',
        amount: null,
        reason: 'NFS non réalisée',
        invoiceItemId: 'item-9',
        seenState: 'invoice-state',
      });
      expect(billingSpy.listAdjustments).toHaveBeenCalledWith('inv-1');
    });

    it('shows the form on an issued invoice only', () => {
      expect(
        fixture.nativeElement.querySelector('[data-testid="adjustment-submit"]'),
      ).not.toBeNull();
      expect(component.canAdjustInvoice(mockInvoice({ status: 'DRAFT' }))).toBeFalse();
    });
  });

  it('keeps the adjustment form collapsed until requested', () => {
    fixture.detectChanges();
    billingSpy.getInvoice.and.returnValue(of(component.invoices()[0]));
    component.viewInvoice(component.invoices()[0]);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const toggle = root.querySelector<HTMLButtonElement>('[data-testid="adjustment-toggle"]')!;
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    expect(root.querySelector('[data-testid="adjustment-submit"]')).toBeNull();
    toggle.click();
    fixture.detectChanges();
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    expect(root.querySelector('[data-testid="adjustment-submit"]')).not.toBeNull();
  });

  it('an invoice settled by a waiver can be cancelled (QA D974)', () => {
    openEdit(mockInvoice({ status: 'PAID', amountPaid: 0, totalAmount: 0, balanceDue: 0 }));
    expect(component.statusOptions()).toEqual(['PAID', 'CANCELLED']);
    expect(component.statusLocked()).toBeFalse();
    openEdit(mockInvoice({ status: 'PAID', amountPaid: 1000 }));
    expect(component.statusOptions()).toEqual(['PAID']);
  });

  describe('cancelling an issued invoice (QA D1069)', () => {
    it('asks for the reason, refuses without one, and sends it', () => {
      billingSpy.updateInvoice.and.returnValue(of(mockInvoice({ status: 'CANCELLED' })));
      openEdit(mockInvoice({ status: 'SENT' }));
      component.form.status = 'CANCELLED';
      expect(component.cancelling()).toBeTrue();
      component.submitForm();
      expect(billingSpy.updateInvoice).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('INVOICE_CANCEL.REASON_REQUIRED');
      component.form.cancelReason = 'Facturé au mauvais patient';
      component.submitForm();
      expect(billingSpy.updateInvoice.calls.mostRecent().args[1].cancelReason).toBe(
        'Facturé au mauvais patient',
      );
    });

    it('marks and describes the missing reason under its field (QA D1072)', () => {
      openEdit(mockInvoice({ status: 'SENT' }));
      component.form.status = 'CANCELLED';
      fixture.detectChanges();
      component.submitForm();
      fixture.detectChanges();
      const field: HTMLElement = fixture.nativeElement.querySelector('#bill-cancel-reason');
      expect(field.getAttribute('aria-invalid')).toBe('true');
      const message = fixture.nativeElement.querySelector('#bill-cancel-reason-invalid-msg');
      expect(message?.textContent).toBe('INVOICE_CANCEL.REASON_REQUIRED');
      expect(field.getAttribute('aria-describedby')).toContain('bill-cancel-reason-invalid-msg');
    });

    it('a waiver-settled invoice is cancelled with a reason too', () => {
      openEdit(mockInvoice({ status: 'PAID', amountPaid: 0, totalAmount: 0, balanceDue: 0 }));
      component.form.status = 'CANCELLED';
      expect(component.cancelling()).toBeTrue();
    });

    it('an edit that does not cancel sends no reason', () => {
      billingSpy.updateInvoice.and.returnValue(of(mockInvoice()));
      openEdit(mockInvoice({ status: 'SENT' }));
      component.form.cancelReason = 'left over';
      component.submitForm();
      expect(billingSpy.updateInvoice.calls.mostRecent().args[1].cancelReason).toBeUndefined();
    });

    /**
     * QA D1217 (round 23): DRAFT -000046 was cancelled from the edit form with
     * no reason field at all, and the server stored `cancelReason: null`. A
     * draft is cancelled like any invoice: the reason is asked for where the
     * clerk is looking, a blank one is refused, and the typed one is sent.
     */
    it('QA D1217: cancelling a DRAFT asks for the reason in the form, refuses a blank one and sends it', async () => {
      billingSpy.updateInvoice.and.returnValue(of(mockInvoice({ status: 'CANCELLED' })));
      fixture.detectChanges();
      openEdit(mockInvoice({ status: 'DRAFT', totalAmount: 1500 }));
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      const host: HTMLElement = fixture.nativeElement;
      expect(host.querySelector('#bill-cancel-reason')).toBeNull();

      const status = host.querySelector<HTMLSelectElement>('#bill-status')!;
      const cancelled = Array.from(status.options).findIndex((o) => o.value === 'CANCELLED');
      expect(cancelled).toBeGreaterThan(-1);
      status.selectedIndex = cancelled;
      status.dispatchEvent(new Event('change'));
      fixture.detectChanges();
      await fixture.whenStable();
      expect(component.cancelling()).toBeTrue();
      const field = host.querySelector<HTMLTextAreaElement>('#bill-cancel-reason');
      expect(field).withContext('the reason field is shown for a draft').not.toBeNull();

      component.submitForm();
      fixture.detectChanges();
      await fixture.whenStable();
      expect(billingSpy.updateInvoice).not.toHaveBeenCalled();
      expect(field!.getAttribute('aria-invalid')).toBe('true');
      expect(field!.getAttribute('aria-describedby')).toContain('bill-cancel-reason-invalid-msg');

      field!.value = 'Doublon du passage en caisse';
      field!.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      component.submitForm();
      expect(billingSpy.updateInvoice).toHaveBeenCalledTimes(1);
      const sent = billingSpy.updateInvoice.calls.mostRecent().args[1];
      expect(sent.status).toBe('CANCELLED');
      expect(sent.cancelReason).toBe('Doublon du passage en caisse');
    });

    it('shows the recorded reason on the cancelled invoice', () => {
      fixture.detectChanges();
      component.viewInvoice(
        mockInvoice({
          status: 'CANCELLED',
          cancelReason: 'Doublon',
          cancelledAt: '2026-10-30T17:09:00',
        }),
      );
      fixture.detectChanges();
      const reason = fixture.nativeElement.querySelector('[data-testid="cancel-reason"]');
      expect(reason?.textContent).toContain('Doublon');
    });
  });

  describe('a price-list line is overridden only with a reason (billing-money plan PR 3, D-2)', () => {
    const tariffLine = {
      id: 'line-t',
      billingInvoiceId: 'inv-1',
      itemDescription: 'Consultation générale',
      itemCategory: 'SERVICE',
      quantity: 1,
      unitPrice: 2000,
      totalPrice: 2000,
      priceSource: 'TARIFF' as const,
      tariffUnitPrice: 2000,
      overrideReason: null,
      state: 'line-state',
    };
    const typedLine = {
      id: 'line-m',
      billingInvoiceId: 'inv-1',
      itemDescription: 'Pansement',
      itemCategory: 'SERVICE',
      quantity: 1,
      unitPrice: 750,
      totalPrice: 750,
      priceSource: 'MANUAL' as const,
      tariffUnitPrice: null,
      overrideReason: null,
    };

    beforeEach(() => {
      billingSpy.getInvoiceItems.and.returnValue(of([tariffLine, typedLine]));
      billingSpy.getInvoice.and.returnValue(
        of(mockInvoice({ status: 'DRAFT', totalAmount: 2750 })),
      );
      fixture.detectChanges();
      component.viewInvoice(mockInvoice({ status: 'DRAFT', totalAmount: 2750, balanceDue: 2750 }));
      fixture.detectChanges();
    });

    it('shows the reason field and the price-list price only on a TARIFF line', () => {
      const host = fixture.nativeElement as HTMLElement;
      component.startEditLine(tariffLine);
      fixture.detectChanges();
      expect(host.querySelector('[data-testid="line-override-reason-line-t"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="line-tariff-line-t"]')?.textContent).toContain(
        'BILLING.TARIFF_PRICE_VALUE',
      );
      component.startEditLine(typedLine);
      fixture.detectChanges();
      expect(host.querySelector('[data-testid="line-override-reason-line-m"]')).toBeNull();
    });

    it('refuses a changed price-list price without a reason, then sends it with one', () => {
      component.startEditLine(tariffLine);
      component.editLineUnitPrice.set(1500);
      expect(component.overrideReasonRequired(tariffLine)).toBeTrue();
      component.saveLine(tariffLine);
      expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();

      billingSpy.updateInvoiceItem.and.returnValue(
        of({ ...tariffLine, unitPrice: 1500, totalPrice: 1500, priceSource: 'MANUAL' as const }),
      );
      component.editLineOverrideReason.set('  Patient indigent  ');
      component.saveLine(tariffLine);
      expect(billingSpy.updateInvoiceItem).toHaveBeenCalledWith('line-t', {
        billingInvoiceId: 'inv-1',
        itemDescription: 'Consultation générale',
        itemCategory: 'SERVICE',
        quantity: 1,
        unitPrice: 1500,
        overrideReason: 'Patient indigent',
        seenState: 'line-state',
      });
    });

    it('#1197 L1: a second override asks a fresh reason, never re-sends the old one', () => {
      component.startEditLine({ ...tariffLine, unitPrice: 1500, overrideReason: 'Remise' });
      expect(component.editLineOverrideReason()).toBe('');
    });

    it('#1197 M2: removing a price-list line asks the reason in place and sends it', () => {
      const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
      component.removeItem(tariffLine);
      expect(ask).not.toHaveBeenCalled();
      expect(component.removingLineId()).toBe('line-t');
      fixture.detectChanges();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector(
          '[data-testid="line-remove-reason-line-t"]',
        ),
      ).not.toBeNull();

      component.confirmRemoveTariffLine(tariffLine);
      expect(billingSpy.deleteInvoiceItem).not.toHaveBeenCalled();

      billingSpy.deleteInvoiceItem.and.returnValue(of('ok'));
      component.removeLineReason.set('  Doublon  ');
      component.confirmRemoveTariffLine(tariffLine);
      expect(billingSpy.deleteInvoiceItem).toHaveBeenCalledWith('line-t', 'line-state', 'Doublon');
    });

    it('review of #1775: removing the only consultation of an episode warns, and still goes through', () => {
      const host = fixture.nativeElement as HTMLElement;
      const warning = () => host.querySelector('[role="alert"].line-remove-warning');
      component.items.set([{ ...typedLine, lastConsultationOfEpisode: true }, tariffLine]);
      component.removeItem(tariffLine);
      fixture.detectChanges();
      expect(warning()).toBeNull();

      component.removeItem(typedLine);
      fixture.detectChanges();
      expect(warning()?.textContent).toContain('BILLING.LINE_REMOVE_LAST_CONSULTATION');
      billingSpy.deleteInvoiceItem.and.returnValue(of('ok'));
      component.removeLineReason.set('Facturé par erreur');
      component.confirmRemoveTariffLine(typedLine);
      expect(billingSpy.deleteInvoiceItem).toHaveBeenCalledWith('line-m', '', 'Facturé par erreur');
    });

    it('PR 10 review (QA D2703): a typed line is removed only with a reason too, asked in its row', () => {
      const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
      billingSpy.deleteInvoiceItem.and.returnValue(of('ok'));
      component.removeItem(typedLine);
      expect(ask).not.toHaveBeenCalled();
      expect(component.removingLineId()).toBe('line-m');
      expect(billingSpy.deleteInvoiceItem).not.toHaveBeenCalled();

      component.confirmRemoveTariffLine(typedLine);
      expect(billingSpy.deleteInvoiceItem).not.toHaveBeenCalled();

      component.removeLineReason.set(' Acte non réalisé ');
      component.confirmRemoveTariffLine(typedLine);
      expect(billingSpy.deleteInvoiceItem).toHaveBeenCalledWith('line-m', '', 'Acte non réalisé');
    });

    it('PR 10 review (QA D2703): a line typed on a visit invoice needs a reason, sent as overrideReason', () => {
      const visit = mockInvoice({ id: 'inv-visit', status: 'DRAFT', encounterCode: 'ENC-1' });
      billingSpy.getInvoice.and.returnValue(of(visit));
      component.viewInvoice(visit);
      fixture.detectChanges();
      expect(component.addedLineNeedsReason(component.selectedInvoice())).toBeTrue();
      component.newItemDescription.set('Radiographie thorax');
      component.newItemQuantity.set(1);
      component.newItemUnitPrice.set(7500);

      component.addItem();
      expect(billingSpy.createInvoiceItem).not.toHaveBeenCalled();

      billingSpy.createInvoiceItem.and.returnValue(of(typedLine));
      component.newItemReason.set('  Radio refaite, tarif convenu  ');
      component.addItem();
      expect(billingSpy.createInvoiceItem.calls.mostRecent().args[0].overrideReason).toBe(
        'Radio refaite, tarif convenu',
      );
      expect(component.newItemReason()).toBe('');
    });

    it('PR 10 review: a line on an invoice with no visit is added with no reason', () => {
      expect(component.addedLineNeedsReason(mockInvoice({ encounterCode: undefined }))).toBeFalse();
    });

    it('keeps the tariff price without asking for a reason', () => {
      component.startEditLine(tariffLine);
      component.editLineQuantity.set(2);
      expect(component.overrideReasonRequired(tariffLine)).toBeFalse();
    });
  });

  describe('a zero-priced line is priced in place (QA D1088)', () => {
    const zeroLine = {
      id: 'line-0',
      billingInvoiceId: 'inv-1',
      itemDescription: 'Radiographie thoracique',
      itemCategory: 'SERVICE',
      quantity: 1,
      unitPrice: 0,
      totalPrice: 0,
      state: 'line-state',
    };

    beforeEach(() => {
      billingSpy.getInvoiceItems.and.returnValue(of([zeroLine]));
      billingSpy.getInvoice.and.returnValue(
        of(mockInvoice({ status: 'DRAFT', totalAmount: 7500 })),
      );
      fixture.detectChanges();
      component.viewInvoice(mockInvoice({ status: 'DRAFT', totalAmount: 0, balanceDue: 0 }));
      fixture.detectChanges();
    });

    it('D r72: shows the stored imaging category in both display and editor without changing the line', () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', frenchCatalog);
      translate.use('fr');
      const imaging = { ...zeroLine, coverageCategory: 'IMAGING' };
      component.items.set([imaging]);
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('.lines-table .cell-secondary').textContent.trim(),
      ).toBe('Imagerie');
      component.startEditLine(imaging);
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('.lines-table .cell-secondary').textContent.trim(),
      ).toBe('Imagerie');
      expect(imaging.unitPrice).toBe(0);
      expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();
      component.cancelEditLine();
      component.items.set([zeroLine]);
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('.lines-table .cell-secondary').textContent.trim(),
      ).toBe('Prestation');
    });

    it('offers to edit each line of a draft, not only to delete it', () => {
      expect(
        fixture.nativeElement.querySelector('[data-testid="line-edit-line-0"]'),
      ).not.toBeNull();
    });

    it('updates the same line with its new price and re-reads the total', () => {
      billingSpy.updateInvoiceItem.and.returnValue(
        of({ ...zeroLine, unitPrice: 7500, totalPrice: 7500 }),
      );
      component.startEditLine(zeroLine);
      expect(component.editLineUnitPrice()).toBeNull();
      expect(component.canSaveLine()).toBeFalse();
      component.editLineUnitPrice.set(7500);
      // QA D2703: pricing an unpriced line by hand asks why; nothing is sent without the reason.
      expect(component.overrideReasonRequired(zeroLine)).toBeTrue();
      component.saveLine(zeroLine);
      expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();
      component.editLineOverrideReason.set('Radio du jour, pas de prix dans la grille');
      component.saveLine(zeroLine);
      expect(billingSpy.updateInvoiceItem).toHaveBeenCalledWith('line-0', {
        billingInvoiceId: 'inv-1',
        itemDescription: 'Radiographie thoracique',
        itemCategory: 'SERVICE',
        quantity: 1,
        unitPrice: 7500,
        overrideReason: 'Radio du jour, pas de prix dans la grille',
        seenState: 'line-state',
      });
      expect(billingSpy.createInvoiceItem).not.toHaveBeenCalled();
      expect(billingSpy.deleteInvoiceItem).not.toHaveBeenCalled();
      expect(component.editingLineId()).toBeNull();
    });

    // QA D1155 class (round 21, sibling found by #1000): Escape in the line
    // editor closed the whole invoice dialog; focus did not move into it.
    // QA D1195 (round 22): the row is an appInlineSubForm — a changed price is
    // asked about before Escape drops it, and nothing is saved.
    const tick = () => new Promise((resolve) => setTimeout(resolve));
    const escapeOn = (el: Element) =>
      el.dispatchEvent(
        new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }),
      );

    it('the line editor takes focus, and Escape closes only it with focus back on its button', async () => {
      document.body.appendChild(fixture.nativeElement);
      try {
        const host = fixture.nativeElement as HTMLElement;
        const opener = host.querySelector<HTMLElement>('[data-testid="line-edit-line-0"]')!;
        opener.focus();
        opener.click();
        fixture.detectChanges();
        await tick();
        const qty = host.querySelector<HTMLElement>('#line-edit-qty')!;
        expect(document.activeElement).withContext('focus in the line editor').toBe(qty);
        escapeOn(qty);
        fixture.detectChanges();
        await tick();
        expect(component.editingLineId()).toBeNull();
        expect(component.selectedInvoice())
          .withContext('the invoice dialog stays open')
          .not.toBeNull();
        expect(document.activeElement).toBe(host.querySelector('[data-testid="line-edit-line-0"]'));
      } finally {
        (fixture.nativeElement as HTMLElement).remove();
      }
    });

    it('QA D1195: Escape over a typed price asks first; Keep keeps it, Discard drops it unsaved', async () => {
      document.body.appendChild(fixture.nativeElement);
      try {
        const host = fixture.nativeElement as HTMLElement;
        host.querySelector<HTMLElement>('[data-testid="line-edit-line-0"]')!.click();
        fixture.detectChanges();
        await tick();
        const price = host.querySelector<HTMLInputElement>('#line-edit-price')!;
        price.focus();
        price.value = '2750';
        price.dispatchEvent(new Event('input', { bubbles: true }));
        fixture.detectChanges();
        escapeOn(price);
        fixture.detectChanges();
        expect(component.editingLineId()).withContext('the editor stays open').toBe('line-0');
        expect(component.selectedInvoice()).not.toBeNull();
        expect(host.querySelector('[data-testid="inline-discard-ask"]')).not.toBeNull();
        host.querySelector<HTMLButtonElement>('[data-testid="inline-keep"]')!.click();
        fixture.detectChanges();
        expect(component.editLineUnitPrice()).toBe(2750);
        escapeOn(price);
        fixture.detectChanges();
        host.querySelector<HTMLButtonElement>('[data-testid="inline-discard"]')!.click();
        fixture.detectChanges();
        await tick();
        expect(component.editingLineId()).toBeNull();
        expect(component.selectedInvoice()).withContext('the invoice stays open').not.toBeNull();
        expect(billingSpy.updateInvoiceItem).not.toHaveBeenCalled();
      } finally {
        (fixture.nativeElement as HTMLElement).remove();
      }
    });

    it('QA D1195: Escape over a typed add-line description or adjustment reason asks instead of closing the invoice', () => {
      document.body.appendChild(fixture.nativeElement);
      try {
        const host = fixture.nativeElement as HTMLElement;
        const desc = host.querySelector<HTMLInputElement>('#line-desc')!;
        desc.focus();
        desc.value = 'Kit de perfusion';
        desc.dispatchEvent(new Event('input', { bubbles: true }));
        fixture.detectChanges();
        escapeOn(desc);
        fixture.detectChanges();
        expect(component.selectedInvoice()).withContext('the invoice stays open').not.toBeNull();
        expect(host.querySelector('[data-testid="dialog-discard-ask"]')).not.toBeNull();
        expect(desc.value).toBe('Kit de perfusion');
      } finally {
        (fixture.nativeElement as HTMLElement).remove();
      }
    });
  });

  describe('an empty amount asks for an amount (QA D1089)', () => {
    beforeEach(() => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
    });

    it('a waiver with no amount is not told about decimals', () => {
      component.adjustmentType.set('WAIVER');
      component.adjustmentReason.set('Indigent');
      component.adjustmentAmount.set(null);
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
      // QA D1278: the blank amount is the submit guard's to name (with any other blank field).
      expect(toastSpy.error).not.toHaveBeenCalledWith('BILLING.PAYMENT_WHOLE_AMOUNT');
    });

    it('QA D1278: a typed zero amount is refused under the amount (the guard sees a value)', () => {
      component.adjustmentType.set('DISCOUNT');
      component.adjustmentReason.set('Geste commercial');
      component.adjustmentAmount.set(0);
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('BILLING.ADJUSTMENT_AMOUNT_REQUIRED');
    });

    it('a waiver with decimals is told about decimals', () => {
      component.adjustmentType.set('DISCOUNT');
      component.adjustmentReason.set('Geste commercial');
      component.adjustmentAmount.set(250.5);
      component.submitAdjustment();
      expect(toastSpy.error).toHaveBeenCalledWith('BILLING.PAYMENT_WHOLE_AMOUNT');
    });

    it('a payment with no amount asks for one', () => {
      component.paymentInv.set(mockInvoice());
      component.paymentAmount.set(null);
      component.recordPayment();
      expect(toastSpy.error).toHaveBeenCalledWith('BILLING.PAYMENT_AMOUNT_REQUIRED');
    });
  });

  describe('no dead button on a reason or an amount (QA D1069 / D1089, round 19)', () => {
    beforeEach(() => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      fixture.detectChanges();
    });

    it('QA D1069: the payment reversal is refused where the reason is typed, never by a dead button', () => {
      component.openReversal(
        {
          id: 'p1',
          amount: 1000,
          paymentDate: '2026-10-18',
          paymentMethod: 'CASH',
          status: 'CONFIRMED',
        },
        'reverse',
      );
      fixture.detectChanges();
      const host: HTMLElement = fixture.nativeElement;
      const confirm = Array.from(
        host.querySelectorAll<HTMLButtonElement>('.modal-actions .btn-primary'),
      ).find((b) => b.textContent?.includes('COMMON.CONFIRM'))!;
      expect(confirm.disabled).toBeFalse();
      confirm.click();
      fixture.detectChanges();
      expect(billingSpy.reversePayment).not.toHaveBeenCalled();
      expect(host.querySelector('#reversal-reason')!.getAttribute('aria-invalid')).toBe('true');
      expect(host.textContent).toContain('BILLING.REVERSAL_REASON_REQUIRED');
    });

    it('QA D1089: a line with no price is refused under the price, not by a dead "Add"', () => {
      component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
      fixture.detectChanges();
      component.newItemDescription.set('Consultation');
      component.newItemQuantity.set(1);
      component.newItemUnitPrice.set(null);
      fixture.detectChanges();
      const host: HTMLElement = fixture.nativeElement;
      const add = Array.from(host.querySelectorAll<HTMLButtonElement>('button')).find((b) =>
        b.textContent?.includes('BILLING.ADD_LINE'),
      )!;
      expect(add.disabled).toBeFalse();
      add.click();
      fixture.detectChanges();
      expect(billingSpy.createInvoiceItem).not.toHaveBeenCalled();
      expect(host.querySelector('#line-price')!.getAttribute('aria-invalid')).toBe('true');
      // QA D1294 (round 27): a blank unit price speaks of the price, never of a payment.
      expect(host.textContent).toContain('BILLING.LINE_UNIT_PRICE_REQUIRED');
      expect(host.textContent).not.toContain('BILLING.PAYMENT_AMOUNT_REQUIRED');
    });
  });

  describe('a credit note shows its own number', () => {
    it('prints the number of a credit note, and none on a waiver', () => {
      billingSpy.listAdjustments.and.returnValue(
        of([
          {
            id: 'adj-cn',
            type: 'CREDIT_NOTE' as const,
            amount: 3000,
            reason: 'Acte non réalisé',
            creditNoteNumber: 'HOP-AV-2026-000007',
            createdAt: '2026-12-05T10:00:00',
          },
          {
            id: 'adj-w',
            type: 'WAIVER' as const,
            amount: 500,
            reason: 'Gratuité',
            createdAt: '2026-12-05T10:05:00',
          },
        ]),
      );
      fixture.detectChanges();
      component.viewInvoice(mockInvoice({ status: 'SENT', totalAmount: 6500 }));
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      expect(host.querySelector('[data-testid="credit-note-number-adj-cn"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="credit-note-number-adj-w"]')).toBeNull();
    });
  });

  describe('undoing a mistaken adjustment (QA D1105)', () => {
    const waiver = {
      id: 'adj-1',
      type: 'WAIVER' as const,
      amount: 2500,
      reason: 'Gratuité',
      createdAt: '2026-10-30T10:00:00',
    };

    beforeEach(() => {
      billingSpy.listAdjustments.and.returnValue(of([waiver]));
      fixture.detectChanges();
      component.viewInvoice(mockInvoice({ status: 'PAID', amountPaid: 1500, totalAmount: 1500 }));
      fixture.detectChanges();
    });

    it('offers the undo on a paid invoice whose copay is real money', () => {
      expect(
        fixture.nativeElement.querySelector('[data-testid="adjustment-reverse-adj-1"]'),
      ).not.toBeNull();
    });

    it('asks why, refuses without a reason, then sends it and re-reads the ledger', () => {
      billingSpy.reverseAdjustment.and.returnValue(
        of(mockInvoice({ status: 'PARTIALLY_PAID', amountPaid: 1500, totalAmount: 4000 })),
      );
      component.openAdjustmentReversal(waiver);
      fixture.detectChanges();
      const host: HTMLElement = fixture.nativeElement;
      const confirm = host.querySelector<HTMLButtonElement>(
        '[data-testid="adjustment-reversal-confirm"]',
      )!;
      expect(confirm.disabled).toBeFalse();
      confirm.click();
      fixture.detectChanges();
      expect(billingSpy.reverseAdjustment).not.toHaveBeenCalled();
      expect(host.querySelector('#adj-reversal-reason')!.getAttribute('aria-invalid')).toBe('true');

      component.adjustmentReversalReason.set('  Exonération appliquée par erreur ');
      component.submitAdjustmentReversal();
      expect(billingSpy.reverseAdjustment).toHaveBeenCalledWith(
        'inv-1',
        'adj-1',
        'Exonération appliquée par erreur',
      );
      expect(component.reversingAdjustment()).toBeNull();
      expect(billingSpy.listAdjustments).toHaveBeenCalledWith('inv-1');
    });

    it('a reversed adjustment shows its reason and no second undo', () => {
      // QA D1389 (round 32): the undo reason carries its label ("Motif : …"), so it
      // cannot be read as the adjustment's own reason.
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', { COMMON: { REASON_VALUE: 'Motif : {{reason}}' } }, true);
      translate.use('fr');
      billingSpy.listAdjustments.and.returnValue(
        of([{ ...waiver, reversedAt: '2026-10-31T09:00:00', reversalReason: 'Erreur' }]),
      );
      component.viewInvoice(mockInvoice({ status: 'PARTIALLY_PAID' }));
      fixture.detectChanges();
      const host: HTMLElement = fixture.nativeElement;
      expect(host.querySelector('[data-testid="adjustment-reversed-adj-1"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="adjustment-reverse-adj-1"]')).toBeNull();
      expect(host.textContent).toContain('Motif : Erreur');
    });
  });

  describe('receptionist (QA D973)', () => {
    it('may record a payment but not reverse one', async () => {
      TestBed.resetTestingModule();
      const roleCtx = {
        hasAnyActiveRole: (roles: string[]) => roles.includes('ROLE_RECEPTIONIST'),
      } as unknown as RoleContextService;
      const permissionSpy = jasmine.createSpyObj('PermissionService', ['hasAnyPermission']);
      permissionSpy.hasAnyPermission.and.returnValue(false);
      await TestBed.configureTestingModule({
        imports: [BillingComponent, TranslateTestingModule.forRoot()],
        providers: [
          {
            provide: ActingCapabilitiesService,
            useValue: { canWrite: () => true, refresh: () => undefined },
          },
          provideHttpClient(withXhr()),
          provideHttpClientTesting(),
          provideRouter([]),
          { provide: BillingService, useValue: billingSpy },
          { provide: ToastService, useValue: toastSpy },
          { provide: PermissionService, useValue: permissionSpy },
          { provide: RoleContextService, useValue: roleCtx },
        ],
      }).compileComponents();
      const reception = TestBed.createComponent(BillingComponent).componentInstance;
      expect(reception.canRecordPayment).toBeTrue();
      expect(reception.canReversePayment).toBeFalse();
    });

    it('QA D6200 (r94): is not offered the overdue tab its endpoint refuses, and is never sent to it', async () => {
      TestBed.resetTestingModule();
      const roleCtx = {
        hasAnyActiveRole: (roles: string[]) => roles.includes('ROLE_RECEPTIONIST'),
      } as unknown as RoleContextService;
      const permissionSpy = jasmine.createSpyObj('PermissionService', ['hasAnyPermission']);
      permissionSpy.hasAnyPermission.and.returnValue(false);
      await TestBed.configureTestingModule({
        imports: [BillingComponent, TranslateTestingModule.forRoot()],
        providers: [
          {
            provide: ActingCapabilitiesService,
            useValue: { canWrite: () => true, refresh: () => undefined },
          },
          provideHttpClient(withXhr()),
          provideHttpClientTesting(),
          provideRouter([]),
          { provide: BillingService, useValue: billingSpy },
          { provide: ToastService, useValue: toastSpy },
          { provide: PermissionService, useValue: permissionSpy },
          { provide: RoleContextService, useValue: roleCtx },
        ],
      }).compileComponents();
      const fixture = TestBed.createComponent(BillingComponent);
      fixture.detectChanges();
      const reception = fixture.componentInstance;
      expect(reception.canSeeOverdue).toBeFalse();
      const tabs = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('.tab')).map(
        (tab) => tab.getAttribute('title'),
      );
      expect(tabs).not.toContain('BILLING.TAB_OVERDUE_TITLE');
      billingSpy.getOverdue.calls.reset();
      reception.setTab('overdue');
      expect(reception.activeTab()).not.toBe('overdue');
      expect(billingSpy.getOverdue).not.toHaveBeenCalled();
    });
  });

  describe('price list link (billing-money plan PR 2)', () => {
    async function asOnly(role: string): Promise<ComponentFixture<BillingComponent>> {
      TestBed.resetTestingModule();
      const roleCtx = {
        hasAnyActiveRole: (roles: string[]) => roles.includes(role),
      } as unknown as RoleContextService;
      const permissionSpy = jasmine.createSpyObj('PermissionService', ['hasAnyPermission']);
      permissionSpy.hasAnyPermission.and.returnValue(false);
      await TestBed.configureTestingModule({
        imports: [BillingComponent, TranslateTestingModule.forRoot()],
        providers: [
          {
            provide: ActingCapabilitiesService,
            useValue: { canWrite: () => true, refresh: () => undefined },
          },
          provideHttpClient(withXhr()),
          provideHttpClientTesting(),
          provideRouter([]),
          { provide: BillingService, useValue: billingSpy },
          { provide: ToastService, useValue: toastSpy },
          { provide: PermissionService, useValue: permissionSpy },
          { provide: RoleContextService, useValue: roleCtx },
        ],
      }).compileComponents();
      const f = TestBed.createComponent(BillingComponent);
      f.detectChanges();
      return f;
    }

    it('shows the price list button to every role its route admits', async () => {
      for (const role of [
        'ROLE_SUPER_ADMIN',
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_ACCOUNTANT',
        'ROLE_BILLING_SPECIALIST',
        'ROLE_RECEPTIONIST',
      ]) {
        const f = await asOnly(role);
        expect(f.componentInstance.canReadPriceList).withContext(role).toBeTrue();
        expect((f.nativeElement as HTMLElement).querySelector('[data-testid="price-list-link"]'))
          .withContext(role)
          .not.toBeNull();
      }
    });

    it('hides it from ROLE_ADMIN, which /billing admits but /billing/tarifs does not', async () => {
      const f = await asOnly('ROLE_ADMIN');
      expect(f.componentInstance.canReadPriceList).toBeFalse();
      expect(
        (f.nativeElement as HTMLElement).querySelector('[data-testid="price-list-link"]'),
      ).toBeNull();
    });
  });

  describe('payments ledger (QA D140/D142)', () => {
    const pending = {
      id: 'p9',
      amount: 400,
      paymentDate: '2026-10-18',
      paymentMethod: 'MOBILE_MONEY',
      status: 'PENDING' as const,
    };

    it('loads the ledger with the detail panel and clears it on close', () => {
      billingSpy.listPayments.and.returnValue(of([pending]));
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      expect(billingSpy.listPayments).toHaveBeenCalledWith('inv-1');
      expect(component.payments().length).toBe(1);
      component.closeDetail();
      expect(component.payments()).toEqual([]);
    });

    it('empties the ledger when it fails to load', () => {
      billingSpy.listPayments.and.returnValue(throwError(() => new Error('down')));
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      expect(component.payments()).toEqual([]);
    });

    it('confirms a pending self-payment and refreshes the invoice', () => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      billingSpy.confirmPayment.and.returnValue(of(mockInvoice({ status: 'PAID', balanceDue: 0 })));
      component.confirmPendingPayment(pending);
      expect(billingSpy.confirmPayment).toHaveBeenCalledWith('inv-1', 'p9');
      expect(component.selectedInvoice()?.status).toBe('PAID');
      expect(component.paymentActionBusy()).toBeFalse();
      expect(toastSpy.success).toHaveBeenCalled();
    });

    it('QA r117 M-03: a refused line removal says why', () => {
      const why = 'Ajoutez d’abord la consultation sur la facture d’ENC-2.';
      const refused = () => throwError(() => ({ status: 400, error: { message: why } }));
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      billingSpy.deleteInvoiceItem.and.callFake(refused);
      component.removeLineReason.set('Erreur');
      component.confirmRemoveTariffLine({ id: 'line-1' } as never);
      expect(toastSpy.error).toHaveBeenCalledOnceWith(why);
      expect(component.itemSaving()).toBeFalse();
    });

    it('reports a refused confirmation', () => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      billingSpy.confirmPayment.and.returnValue(
        throwError(() => ({ status: 409, error: { message: 'already confirmed' } })),
      );
      component.confirmPendingPayment(pending);
      expect(toastSpy.error).toHaveBeenCalledWith('already confirmed');
      expect(component.paymentActionBusy()).toBeFalse();
    });

    it('does nothing without a selected invoice', () => {
      component.confirmPendingPayment(pending);
      expect(billingSpy.confirmPayment).not.toHaveBeenCalled();
    });

    it('rejects a pending self-payment with a reason', () => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      billingSpy.rejectPayment.and.returnValue(of(mockInvoice()));
      component.openReversal(pending, 'reject');
      component.reversalReason.set(' wrong reference ');
      component.submitReversal();
      expect(billingSpy.rejectPayment).toHaveBeenCalledWith('inv-1', 'p9', 'wrong reference');
      expect(billingSpy.reversePayment).not.toHaveBeenCalled();
      expect(component.reversingPayment()).toBeNull();
    });

    it('keeps the reversal dialog open when the server refuses', () => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      billingSpy.reversePayment.and.returnValue(throwError(() => ({ error: {} })));
      component.openReversal(pending, 'reverse');
      component.reversalReason.set('Refunded');
      component.submitReversal();
      expect(toastSpy.error).toHaveBeenCalled();
      expect(component.reversingPayment()).not.toBeNull();
      component.closeReversal();
      expect(component.reversingPayment()).toBeNull();
    });

    it('downloads a receipt', fakeAsync(() => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      spyOn(URL, 'createObjectURL').and.returnValue('blob:x');
      spyOn(URL, 'revokeObjectURL');
      const click = spyOn(HTMLAnchorElement.prototype, 'click');
      billingSpy.getReceiptPdf.and.returnValue(of(new HttpResponse({ body: new Blob(['%PDF']) })));
      component.downloadReceipt(pending);
      expect(billingSpy.getReceiptPdf).toHaveBeenCalledWith('inv-1', 'p9');
      expect(click).toHaveBeenCalled();
      // Released on the next task: Firefox and Safari read the file after the click.
      expect(URL.revokeObjectURL).not.toHaveBeenCalled();
      tick();
      expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:x');
    }));

    it('reports a failed receipt download', () => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      billingSpy.getReceiptPdf.and.returnValue(throwError(() => new Error('nope')));
      component.downloadReceipt(pending);
      expect(toastSpy.error).toHaveBeenCalled();
    });

    it('does not remove a line whose reason was not given (QA D147, D2703)', () => {
      fixture.detectChanges();
      component.viewInvoice(component.invoices()[0]);
      component.removeItem({ id: 'item-1' } as never);
      expect(billingSpy.deleteInvoiceItem).not.toHaveBeenCalled();
      component.cancelRemoveLine();
      expect(component.removingLineId()).toBeNull();
    });
  });

  it('renders the invoice status in French, not the wire token', () => {
    // formatStatus() used to produce this badge by swapping underscores for
    // spaces, so a French biller read "PARTIALLY PAID" and no i18n gate could
    // see it: the key existed and was translated, it was simply never asked
    // for. The label is now piped through the invoiceStatus domain.
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PORTAL: { ENUM: { INVOICE_STATUS: { PARTIALLY_PAID: 'Partiellement payée' } } },
    });
    billingSpy.searchInvoices.and.returnValue(
      of(mockPage([mockInvoice({ status: 'PARTIALLY_PAID' })])),
    );

    fixture.detectChanges();

    const badges = Array.from(
      fixture.nativeElement.querySelectorAll('.status-badge') as NodeListOf<HTMLElement>,
    ).map((el) => (el.textContent ?? '').trim());
    expect(badges).toContain('Partiellement payée');
    expect(badges).not.toContain('PARTIALLY PAID');
    expect(badges).not.toContain('PARTIALLY_PAID');
  });

  it('falls back to — when an invoice has no status', () => {
    // formatStatus() returned '—' for a null status and EnumLabelPipe returns
    // '', so converting the badge to the pipe dropped the placeholder and left
    // an empty chip. This is the assertion that used to cover it, moved to the
    // DOM because that is where the fallback now lives.
    billingSpy.searchInvoices.and.returnValue(of(mockPage([mockInvoice({ status: undefined })])));

    fixture.detectChanges();

    const badges = Array.from(
      fixture.nativeElement.querySelectorAll('.status-badge') as NodeListOf<HTMLElement>,
    ).map((el) => (el.textContent ?? '').trim());
    expect(badges).toContain('—');
    expect(badges).not.toContain('');
  });

  describe('QA D1467: issuing with lines at 0 F CFA', () => {
    const refusal = new HttpErrorResponse({
      status: 400,
      error: {
        message: 'Ces lignes sont à 0 F CFA : TDR.',
        fieldErrors: { confirmUnpricedLines: 'Ces lignes sont à 0 F CFA : TDR.' },
      },
    });

    const issue = (): void => {
      component.editing.set(true);
      component.editingId.set('inv-1');
      component.form = { ...component.form, status: 'SENT' };
      component.submitForm();
    };

    it('PR 10 review (QA D2703): names the lines and asks a reason; with it the issue goes out confirmed', fakeAsync(() => {
      billingSpy.updateInvoice.and.returnValues(
        throwError(() => refusal),
        of(mockInvoice({ id: 'inv-1' })),
      );
      issue();
      tick();
      // Nothing is re-sent on its own: the lines are named in the form, with a required reason.
      expect(billingSpy.updateInvoice).toHaveBeenCalledTimes(1);
      expect(component.unpricedLines()).toContain('TDR');

      component.submitForm();
      expect(billingSpy.updateInvoice).toHaveBeenCalledTimes(1);

      component.form = {
        ...component.form,
        unpricedLinesReason: '  Test offert, campagne paludisme  ',
      };
      component.submitForm();
      tick();
      expect(billingSpy.updateInvoice).toHaveBeenCalledTimes(2);
      const sent = billingSpy.updateInvoice.calls.mostRecent().args[1];
      expect(sent.confirmUnpricedLines).toBeTrue();
      expect(sent.unpricedLinesReason).toBe('Test offert, campagne paludisme');
      expect(component.unpricedLines()).toBeNull();
    }));

    it('the server refusing the reason itself shows the same field', fakeAsync(() => {
      billingSpy.updateInvoice.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 400,
              error: {
                message: 'Motif obligatoire',
                fieldErrors: { unpricedLinesReason: 'Motif obligatoire : TDR.' },
              },
            }),
        ),
      );
      issue();
      tick();
      expect(component.unpricedLines()).toContain('TDR');
    }));

    it('saved back as a draft, no reason is asked and none is sent', fakeAsync(() => {
      billingSpy.updateInvoice.and.returnValues(
        throwError(() => refusal),
        of(mockInvoice({ id: 'inv-1' })),
      );
      issue();
      tick();
      component.form = { ...component.form, status: 'DRAFT' };
      component.submitForm();
      tick();
      expect(billingSpy.updateInvoice).toHaveBeenCalledTimes(2);
      const sent = billingSpy.updateInvoice.calls.mostRecent().args[1];
      expect(sent.confirmUnpricedLines).toBeUndefined();
      expect(sent.unpricedLinesReason).toBeUndefined();
    }));

    it('opening another invoice forgets the lines named for the last one', fakeAsync(() => {
      billingSpy.updateInvoice.and.returnValue(throwError(() => refusal));
      issue();
      tick();
      openEdit(mockInvoice({ id: 'inv-2' }));
      expect(component.unpricedLines()).toBeNull();
      expect(component.form.unpricedLinesReason).toBeUndefined();
    }));
  });

  it('QA D1466: the cashier is told at issue what is owed back', () => {
    billingSpy.updateInvoice.and.returnValue(of(mockInvoice({ id: 'inv-1', refundDue: 2000 })));
    component.editing.set(true);
    component.editingId.set('inv-1');
    component.submitForm();
    expect(toastSpy.info).toHaveBeenCalled();
  });

  it('QA D1466: no notice when the copay fitted the visit', () => {
    toastSpy.info.calls.reset();
    billingSpy.updateInvoice.and.returnValue(of(mockInvoice({ id: 'inv-1', refundDue: 0 })));
    component.editing.set(true);
    component.editingId.set('inv-1');
    component.submitForm();
    expect(toastSpy.info).not.toHaveBeenCalled();
  });

  describe('R128: care a checkout had counted stops being billed here', () => {
    const page = (): HTMLElement => fixture.nativeElement as HTMLElement;
    const NOTICE = 'BILLING.COUNTED_CARE_CHECK_NOTICE_ONE';
    const NOTICE_MANY = 'BILLING.COUNTED_CARE_CHECK_NOTICE_OTHER';
    const issued = (over: Partial<BillingInvoiceResponse> = {}): BillingInvoiceResponse =>
      mockInvoice({ status: 'SENT', state: 'seen-invoice', ...over });

    function cancel(answer: BillingInvoiceResponse): void {
      billingSpy.updateInvoice.and.returnValue(of(answer));
      openEdit(issued());
      component.form.status = 'CANCELLED';
      component.form.cancelReason = 'Facture en double';
      component.submitForm();
      fixture.detectChanges();
    }

    function creditNote(answer: BillingInvoiceResponse): void {
      billingSpy.getInvoice.and.returnValue(of(issued()));
      component.viewInvoice(issued());
      component.toggleAdjustmentForm(issued());
      component.adjustmentType.set('CREDIT_NOTE');
      component.adjustmentLineId.set('line-1');
      component.adjustmentReason.set('Acte non réalisé');
      billingSpy.addAdjustment.and.returnValue(of(answer));
      component.submitAdjustment();
      expect(billingSpy.addAdjustment).toHaveBeenCalled();
      fixture.detectChanges();
    }

    it('a cancellation names the visits, in a warning and on the page until it is closed', () => {
      fixture.detectChanges();
      cancel(issued({ status: 'CANCELLED', countedCareVisits: ['ENC-0001', 'ENC-0002'] }));
      expect(billingSpy.updateInvoice.calls.mostRecent().args[1].status).toBe('CANCELLED');
      expect(toastSpy.success).toHaveBeenCalledWith('BILLING.UPDATED');
      expect(toastSpy.warning).toHaveBeenCalledOnceWith(NOTICE_MANY);
      expect(component.countedCareNotices()).toEqual([
        {
          invoiceId: 'inv-1',
          invoiceNumber: 'INV-0001',
          codes: ['ENC-0001', 'ENC-0002'],
          messageKey: NOTICE_MANY,
          visits: 'ENC-0001, ENC-0002',
        },
      ]);
      const notice = page().querySelector('[data-testid="counted-care-notice"]');
      expect(notice?.textContent).toContain(NOTICE_MANY);
      expect(notice?.textContent).toContain('INV-0001');
      page().querySelector<HTMLButtonElement>('[data-testid="counted-care-notice-close"]')!.click();
      fixture.detectChanges();
      expect(page().querySelector('[data-testid="counted-care-notice"]')).toBeNull();
    });

    it('a credit note names the visit, on the detail of its invoice too', () => {
      fixture.detectChanges();
      creditNote(issued({ countedCareVisits: ['ENC-0003'] }));
      expect(toastSpy.success).toHaveBeenCalledWith('BILLING.ADJUSTMENT_SAVED');
      expect(toastSpy.warning).toHaveBeenCalledOnceWith(NOTICE);
      expect(component.countedCareNotices()[0].visits).toBe('ENC-0003');
      expect(page().querySelector('[data-testid="counted-care-notice"]')).not.toBeNull();
      expect(
        page().querySelector('[data-testid="counted-care-notice-detail"]')?.textContent,
      ).toContain(NOTICE);
    });

    it('a second answer about the same invoice adds its visits to the notice: none is replaced', () => {
      fixture.detectChanges();
      creditNote(issued({ countedCareVisits: ['ENC-0003'] }));
      creditNote(issued({ countedCareVisits: ['ENC-0004', 'ENC-0003'] }));
      expect(component.countedCareNotices()).toEqual([
        {
          invoiceId: 'inv-1',
          invoiceNumber: 'INV-0001',
          codes: ['ENC-0003', 'ENC-0004'],
          messageKey: NOTICE_MANY,
          visits: 'ENC-0003, ENC-0004',
        },
      ]);
      expect(toastSpy.warning.calls.allArgs()).toEqual([[NOTICE], [NOTICE_MANY]]);
      // Closed, the notice starts again from what the next answer names.
      component.dismissCountedCareNotice('inv-1');
      creditNote(issued({ countedCareVisits: ['ENC-0005'] }));
      expect(component.countedCareNotices()[0].codes).toEqual(['ENC-0005']);
      expect(component.countedCareNotices()[0].messageKey).toBe(NOTICE);
    });

    it('the French sentence names the visits, for one and for several, and asserts nothing it has not checked', () => {
      const catalog = frenchCatalog as unknown as { BILLING: Record<string, string> };
      const one = catalog.BILLING['COUNTED_CARE_CHECK_NOTICE_ONE'];
      const many = catalog.BILLING['COUNTED_CARE_CHECK_NOTICE_OTHER'];
      expect(one).toContain('de la consultation {{visits}}');
      expect(many).toContain('des consultations {{visits}}');
      for (const text of [one, many]) {
        expect(text).toContain('Vérifiez qu’ils sont toujours facturés');
        expect(text).not.toContain('ne sont plus facturés');
        expect(text).not.toContain('nulle part');
        expect(text).not.toContain('brouillon');
      }
      expect(catalog.BILLING['COUNTED_CARE_MOVED_NOTICE']).toBeUndefined();
      expect(catalog.BILLING['COUNTED_CARE_UNBILLED_NOTICE_ONE']).toBeUndefined();
    });

    for (const [what, visits] of [
      ['absent', undefined],
      ['empty', []],
    ] as const) {
      it(`nothing is said after a cancellation when the visits are ${what}`, () => {
        fixture.detectChanges();
        cancel(issued({ status: 'CANCELLED', countedCareVisits: visits as string[] | undefined }));
        expect(toastSpy.success).toHaveBeenCalledWith('BILLING.UPDATED');
        expect(toastSpy.warning).not.toHaveBeenCalled();
        expect(component.countedCareNotices()).toEqual([]);
        expect(page().querySelector('[data-testid="counted-care-notice"]')).toBeNull();
      });

      it(`nothing is said after a credit note when the visits are ${what}`, () => {
        fixture.detectChanges();
        creditNote(issued({ countedCareVisits: visits as string[] | undefined }));
        expect(toastSpy.success).toHaveBeenCalledWith('BILLING.ADJUSTMENT_SAVED');
        expect(toastSpy.warning).not.toHaveBeenCalled();
        expect(page().querySelector('[data-testid="counted-care-notice"]')).toBeNull();
        expect(page().querySelector('[data-testid="counted-care-notice-detail"]')).toBeNull();
      });
    }
  });

  describe('QA R116-P2-01: a cancelled order on an invoice', () => {
    const page = (): HTMLElement => fixture.nativeElement as HTMLElement;

    it('shows the cashier which draft lines left because their order was cancelled', () => {
      billingSpy.getCancelledOrderRemovals.and.returnValue(
        of([
          {
            id: 'rm-1',
            line: 'Glycémie à jeun',
            quantity: 1,
            unitPrice: 3850,
            removedAt: '2026-12-22T10:00:00',
            cancelledOrderType: 'LAB_ORDER',
          },
        ]),
      );
      component.viewInvoice(mockInvoice({ status: 'DRAFT', totalAmount: 0, balanceDue: 0 }));
      fixture.detectChanges();

      expect(billingSpy.getCancelledOrderRemovals).toHaveBeenCalledWith('inv-1');
      const notice = page().querySelector('[data-testid="order-removals"]');
      expect(notice).withContext('the removal notice').not.toBeNull();
      expect(notice?.textContent).toContain('BILLING.CANCELLED_ORDER.REMOVED_TITLE');
      expect(notice?.textContent).toContain('BILLING.CANCELLED_ORDER.TYPE.LAB_ORDER');
      expect(page().querySelector('[data-testid="order-removal-rm-1"]')?.textContent).toContain(
        'Glycémie à jeun',
      );
    });

    it('shows no removal notice when nothing was removed', () => {
      component.viewInvoice(mockInvoice({ status: 'DRAFT' }));
      fixture.detectChanges();
      expect(page().querySelector('[data-testid="order-removals"]')).toBeNull();
    });

    it('marks an issued line whose order was cancelled afterwards, for a credit note', () => {
      billingSpy.getInvoiceItems.and.returnValue(
        of([
          {
            id: 'line-1',
            billingInvoiceId: 'inv-1',
            itemDescription: 'Radiographie thoracique',
            itemCategory: 'SERVICE',
            quantity: 1,
            unitPrice: 7500,
            totalPrice: 7500,
            sourceOrderType: 'IMAGING_ORDER',
            sourceOrderCancelledAt: '2026-12-22T10:00:00',
          },
          {
            id: 'line-2',
            billingInvoiceId: 'inv-1',
            itemDescription: 'Consultation',
            itemCategory: 'SERVICE',
            quantity: 1,
            unitPrice: 2000,
            totalPrice: 2000,
          },
        ]),
      );
      component.viewInvoice(mockInvoice({ status: 'SENT' }));
      fixture.detectChanges();

      const flag = page().querySelector('[data-testid="line-order-cancelled-line-1"]');
      expect(flag?.textContent).toContain('BILLING.CANCELLED_ORDER.FLAG');
      expect(flag?.textContent).toContain('BILLING.CANCELLED_ORDER.FLAG_HINT');
      expect(page().querySelector('[data-testid="line-order-cancelled-line-2"]')).toBeNull();
    });

    it('lists the issued lines still waiting for a credit note, each opening its invoice', () => {
      billingSpy.getCancelledOrderLinesToCredit.and.returnValue(
        of([
          {
            id: 'line-1',
            billingInvoiceId: 'inv-7',
            invoiceNumber: 'TNM-2026-000038',
            itemDescription: 'Glycémie à jeun',
            itemCategory: 'LAB_TEST',
            quantity: 1,
            unitPrice: 3850,
            totalPrice: 3850,
            sourceOrderCancelledAt: '2026-12-22T10:00:00',
          },
        ]),
      );
      billingSpy.getInvoice.and.returnValue(of(mockInvoice({ id: 'inv-7' })));
      fixture.detectChanges();

      const panel = page().querySelector('[data-testid="cancelled-order-lines"]');
      expect(panel?.textContent).toContain('BILLING.CANCELLED_ORDER.TO_CREDIT_TITLE');
      (
        page().querySelector('[data-testid="cancelled-order-open-line-1"]') as HTMLButtonElement
      ).click();
      expect(billingSpy.getInvoice).toHaveBeenCalledWith('inv-7');
    });
  });
});

describe('BillingComponent as a billing specialist (QA D181)', () => {
  it('does not offer delete, which the server refuses to BILLING', async () => {
    const billingSpy = jasmine.createSpyObj('BillingService', ['searchInvoices', 'getOverdue']);
    billingSpy.searchInvoices.and.returnValue(of(mockPage([])));
    const permissionSpy = jasmine.createSpyObj('PermissionService', ['hasAnyPermission']);
    permissionSpy.hasAnyPermission.and.returnValue(true); // holds "Manage Billing"
    const roleCtx = {
      hasAnyActiveRole: (roles: string[]) => roles.includes('ROLE_BILLING_SPECIALIST'),
    } as unknown as RoleContextService;
    await TestBed.configureTestingModule({
      imports: [BillingComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: BillingService, useValue: billingSpy },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: PermissionService, useValue: permissionSpy },
        { provide: RoleContextService, useValue: roleCtx },
      ],
    }).compileComponents();
    const component = TestBed.createComponent(BillingComponent).componentInstance;
    expect(component.canDelete).toBeFalse();
    expect(component.canRecordPayment).toBeTrue();
  });
});
