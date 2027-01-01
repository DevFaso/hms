import { FiscalNoticeComponent } from '../shared/fiscal-notice/fiscal-notice.component';
import { allRows } from '../shared/all-pages';
import { textMatches } from '../shared/person-search';
import {
  Component,
  computed,
  ElementRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import {
  BillingService,
  BillingInvoiceResponse,
  BillingInvoiceRequest,
  CancelledOrderRemoval,
  InvoiceItemCategory,
  InvoiceItemResponse,
  InvoiceMailRecipientOptions,
  InvoiceStatus,
  INVOICE_ITEM_CATEGORIES,
  INVOICE_ADJUSTMENT_TYPES,
  InvoiceAdjustmentRow,
  InvoiceAdjustmentType,
  INVOICE_STATUSES,
  InvoiceRefund,
  PaymentRow,
  STAFF_PAYMENT_METHODS,
  StaffPaymentMethod,
} from '../services/billing.service';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { PatientResponse } from '../services/patient.service';
import { ToastService } from '../core/toast.service';
import { DocumentContextService } from '../core/document-context.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { actionRoles } from '../core/action-permissions';
import { Subscription } from 'rxjs';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { CashSessionComponent } from './cash-session/cash-session.component';
import { InvoiceRefundsComponent } from './refunds/invoice-refunds.component';
import { InvoicePayerSharesComponent } from './payer-shares/invoice-payer-shares.component';
import { RefundQueueComponent } from './refunds/refund-queue.component';
import { UnbilledOrdersComponent } from './unbilled-orders/unbilled-orders.component';
import { formatCfa } from '../shared/i18n/app-locale';
import { pluralKey } from '../shared/i18n/plural';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ShownInvoiceStatusPipe } from '../shared/pipes/shown-invoice-status.pipe';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { DialogA11yDirective } from '../shared/a11y/dialog-a11y.directive';
import { saveResponse } from '../shared/download-file';
import {
  CFA_AMOUNT_REQUIRED_KEY,
  cfaAmountMessageKey,
  cfaAmountProblem,
  cfaPriceProblem,
} from '../shared/cfa-amount';
import { PersonNamePipe } from '../shared/pipes/person-name.pipe';
import { refuseFields, type FieldRefusal } from '../shared/forms/invalid-fields';
import { unreadableNumberRefusals, withUnreadableNumbers } from '../shared/forms/number-entry';
import { emailAddresses, invalidEmailAddresses } from '../shared/forms/email-address';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { InlineSubFormDirective } from '../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../shared/a11y/inline-discard-ask.component';
import { LinePreAuthorisationComponent } from './line-pre-authorisation/line-pre-authorisation.component';
import { focusWhenRendered } from '../shared/a11y/focus-when-rendered';
import { amountStillDue, pendingDeclared } from '../shared/payment-prefill';
import { refusalReason } from '../shared/refusal-reason';
import {
  newPaymentRequestKey,
  paymentOutcomeUnknown,
  PAYMENT_OUTCOME_UNKNOWN_KEY,
  retryPaymentWithSameKey,
} from '../shared/payment-request-key';
import { joinReasons } from '../shared/required-fields';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { serverFieldErrors } from '../shared/forms/server-field-errors';
import { KeyLabelPipe } from '../shared/pipes/key-label.pipe';
import { PriceListService, type PriceListItem } from '../services/price-list.service';
import {
  MOBILE_MONEY_OPERATORS,
  MobileMoneyOperator,
  containsCardNumber,
  isMobileMoney,
  mobileMoneyOperatorLabelKey,
} from '../shared/mobile-money-operator';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
type BillingTab = 'all' | 'draft' | 'cancelled' | 'outstanding' | 'paid' | 'overdue';

/** QA D4223: an address as the server compares it (case and outer spaces ignored). */
function normalisedEmail(address: string): string {
  return address.trim().toLowerCase();
}

/** The cancellation reason's field (QA D1069), marked when it is refused (QA D1072). */
const CANCEL_REASON_ID = 'bill-cancel-reason';
/** The invoice e-mail's address fields (QA D1179), marked when an address is refused. */
const EMAIL_TO_ID = 'email-to';
const EMAIL_CC_ID = 'email-cc';
/** QA D4223 (round 81): why the invoice goes to an address that is on no file. */
const EMAIL_REASON_ID = 'email-reason';
const EMAIL_FIELD_IDS = [EMAIL_TO_ID, EMAIL_CC_ID, EMAIL_REASON_ID];
/** QA D1306 class: the payment form's fields a refusal marks or clears. */
const PAYMENT_FIELD_IDS = ['payment-amount', 'payment-operator', 'payment-reference'];

/** QA D1294: a blank or zero unit price says so (not "a payment amount"). */
const LINE_PRICE_REQUIRED_KEY = 'BILLING.LINE_UNIT_PRICE_REQUIRED';
/** QA D1467: the field the server refuses an issue on while lines stand at 0 F CFA. */
const UNPRICED_LINES_FIELD = 'confirmUnpricedLines';
/** PR 10 review (QA D2703): the field the server refuses on while the lines at 0 F CFA have no reason. */
const UNPRICED_REASON_FIELD = 'unpricedLinesReason';
const UNPRICED_REASON_ID = 'bill-unpriced-reason';
/** QA D2704: the field the server refuses a likely second payment on until the cashier confirms it. */
const DUPLICATE_PAYMENT_FIELD = 'confirmDuplicate';

/**
 * QA D1344 (round 29): what is wrong with a line quantity — blank is
 * required, anything else that is not a whole number above zero says so
 * ("Ce champ est obligatoire." was shown for a typed 0). `null`: it is fine.
 */
export function lineQuantityMessageKey(qty: number | string | null | undefined): string | null {
  if (qty === null || qty === undefined || qty === '') return 'COMMON.FIELD_REQUIRED';
  const value = typeof qty === 'number' ? qty : Number(qty);
  return Number.isInteger(value) && value >= 1 ? null : 'BILLING.LINE_QUANTITY_POSITIVE';
}

/** QA R116-P2-01: the kinds of order whose cancellation can take a line off or flag it. */
/** R128: the visits whose counted care an invoice billed, as the cashier is told to check. */
interface CountedCareNotice {
  invoiceId: string;
  invoiceNumber: string;
  /** Every visit code named for this invoice since the notice was last closed, each once. */
  codes: string[];
  /** The sentence for one visit or for several. */
  messageKey: string;
  /** The visit codes, joined for the sentence. */
  visits: string;
}

const CANCELLED_ORDER_TYPES = ['LAB_ORDER', 'IMAGING_ORDER', 'PROCEDURE_ORDER', 'TRANSFUSION'];

/** A write refused because what it was made from is no longer there: changed (409) or gone (404). */
function isStale(err: unknown): boolean {
  return err instanceof HttpErrorResponse && (err.status === 409 || err.status === 404);
}

/**
 * RT-H: whether the invoice read now is the one that was on screen. A row of the list has no state: what it shows is
 * compared instead.
 */
function sameAsShown(shown: BillingInvoiceResponse, now: BillingInvoiceResponse): boolean {
  if (shown.state && now.state) return shown.state === now.state;
  return (
    shown.status === now.status &&
    Number(shown.totalAmount ?? 0) === Number(now.totalAmount ?? 0) &&
    Number(shown.amountPaid ?? 0) === Number(now.amountPaid ?? 0) &&
    (shown.patientId ?? null) === (now.patientId ?? null) &&
    (shown.encounterCode ?? null) === (now.encounterCode ?? null) &&
    shown.invoiceDate === now.invoiceDate &&
    shown.dueDate === now.dueDate
  );
}

/** Whether two readings of one invoice bill two patients, or two visits. A row of the list has no billedTo: both are compared. */
function billedToAnother(shown: BillingInvoiceResponse, now: BillingInvoiceResponse): boolean {
  if (shown.billedTo && now.billedTo) return shown.billedTo !== now.billedTo;
  return (
    (shown.patientId ?? null) !== (now.patientId ?? null) ||
    (shown.encounterCode ?? null) !== (now.encounterCode ?? null)
  );
}

@Component({
  selector: 'app-billing',
  standalone: true,
  imports: [
    FormControlStyleDirective,
    ListLoadFailedComponent,
    NumberEntryDirective,
    DateFieldDirective,
    KeyLabelPipe,
    SubmitGuardDirective,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
    ServerTimePipe,
    PersonNamePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    ShownInvoiceStatusPipe,
    DashPipe,
    PatientPickerComponent,
    DialogA11yDirective,
    CashSessionComponent,
    InvoiceRefundsComponent,
    InvoicePayerSharesComponent,
    RefundQueueComponent,
    UnbilledOrdersComponent,
    RouterLink,
    FiscalNoticeComponent,
    LinePreAuthorisationComponent,
    DateTimePipe,
  ],
  templateUrl: './billing.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './billing.scss',
})
export class BillingComponent implements OnInit {
  private readonly billingService = inject(BillingService);
  /** Review of #1729: another invoice in the detail lets the previous invoice's PDFs go. */
  private readonly documentContext = inject(DocumentContextService);
  /** The invoice whose documents this page last asked for: a close and reopen of it is no change. */
  private documentSubjectId: string | null = null;
  private readonly route = inject(ActivatedRoute);
  /** QA D3980: the price list a line typed at the till is picked from. */
  private readonly priceListService = inject(PriceListService);
  private readonly toast = inject(ToastService);
  private readonly permissions = inject(PermissionService);
  private readonly roleContext = inject(RoleContextService);
  readonly capabilities = inject(ActingCapabilitiesService);
  private readonly translate = inject(TranslateService);
  /** QA D1229: the in-app confirmation, never the browser's. */
  private readonly confirmService = inject(ConfirmService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  // Permission-gated action flags
  /** QA D1059: the cashier's daily cash closing, opened from the page header. */
  readonly showCashClosing = signal(false);

  /** Billing-money plan PR 8 (QA D1900): the refunds waiting on a decision or a hand-over. */
  readonly showRefundQueue = signal(false);
  /** The roles that decide (D-3) or hand over a refund (InvoiceRefundController); the server checks again. */
  // rbac-inline-ok: the queue's readers less the super-admin, who decides and hands over no refund
  readonly canSeeRefundQueue = this.roleContext.hasAnyActiveRole([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_ACCOUNTANT',
    'ROLE_BILLING_SPECIALIST',
    'ROLE_RECEPTIONIST',
  ]);

  /**
   * QA R116-P2-01: issued lines of cancelled orders still waiting for a credit note, for the roles that issue one
   * (the server checks again).
   */
  // rbac-inline-ok: the readers of GET /invoice-items/order-cancellations/to-credit
  readonly canSeeCancelledOrderLines = this.roleContext.hasAnyActiveRole([
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_ACCOUNTANT',
    'ROLE_BILLING_SPECIALIST',
  ]);
  readonly cancelledOrderLinesToCredit = signal<InvoiceItemResponse[]>([]);
  /** QA r115: who reads the orders to bill, and who bills them (UnbilledOrderController); the server checks again. */
  // rbac-inline-ok: the list's reader roles, no route of its own
  readonly canSeeUnbilledOrders = this.roleContext.hasAnyActiveRole([
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_BILLING_SPECIALIST',
    'ROLE_ACCOUNTANT',
  ]);
  get canBillOrders(): boolean {
    return (
      this.capabilities.canWrite('moneyWrite') &&
      // rbac-inline-ok: the billing writers, less the super-admin
      this.roleContext.hasAnyActiveRole([
        'ROLE_HOSPITAL_ADMIN',
        'ROLE_BILLING_SPECIALIST',
        'ROLE_ACCOUNTANT',
      ])
    );
  }
  /** QA r115: an order was billed: its draft opens, and the list and the tiles are read again. */
  onOrderBilled(invoiceId: string): void {
    this.reloadInvoicesAfterChange(this.page());
    this.openInvoiceById(invoiceId);
  }

  /** QA D1059: the date range of the last search run, which the KPI tiles follow. */
  private appliedRange: { fromDate?: string; toDate?: string } = {};

  get canCreate(): boolean {
    return (
      this.capabilities.canWrite('moneyWrite') &&
      this.permissions.hasAnyPermission('Create Invoice', 'Manage Billing')
    );
  }
  get canEdit(): boolean {
    return (
      this.capabilities.canWrite('moneyWrite') &&
      this.permissions.hasAnyPermission('Create Invoice', 'Manage Billing')
    );
  }
  /** QA D181: the server deletes only for SUPER_ADMIN and HOSPITAL_ADMIN, so a
   *  billing specialist holding "Manage Billing" no longer sees a button that 403s. */
  get canDelete(): boolean {
    return (
      this.capabilities.canWrite('moneyWrite') &&
      this.permissions.hasAnyPermission('Delete Invoice', 'Manage Billing') &&
      // rbac-inline-ok: the delete endpoint's own roles (QA D181), checked on top of a permission
      this.roleContext.hasAnyActiveRole(['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN'])
    );
  }
  get canEmail(): boolean {
    return (
      this.capabilities.canWrite('moneyWrite') &&
      this.permissions.hasAnyPermission('Email Invoice', 'Manage Billing')
    );
  }
  readonly canViewReports = this.permissions.hasAnyPermission(
    'View Billing Reports',
    'Manage Billing',
  );
  /** QA D973: the front desk takes payments (the server admits the receptionist
   *  on POST /billing-invoices/{id}/payments), so the button is not hidden from it. */
  // « Encaisser » itself follows canRecordStaffPayment below.
  // rbac-inline-ok: the till holders (cash closing, confirming a declared payment)
  readonly canRecordPayment = this.roleContext.hasAnyActiveRole([
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_BILLING_SPECIALIST',
    'ROLE_ACCOUNTANT',
    'ROLE_RECEPTIONIST',
  ]);
  /**
   * QA D6200 (r94): « Encaisser » posts to recordStaffPayment, which refuses the super-admin; the
   * button follows that endpoint's roles exactly.
   */
  get canRecordStaffPayment(): boolean {
    return (
      this.capabilities.canWrite('moneyWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('billingPaymentRecord'))
    );
  }
  /**
   * QA D6200 (r94): the « En retard » tab reads GET /billing-invoices/overdue, which the front desk
   * may not call: the tab is offered only to the roles that endpoint admits.
   */
  readonly canSeeOverdue = this.roleContext.hasAnyActiveRole(actionRoles('billingOverdueList'));
  /** Billing-money plan PR 10: who sees every till of the day (CashSessionController.SUPERVISOR_READERS). */
  readonly canSuperviseTills = this.roleContext.hasAnyActiveRole(
    actionRoles('cashSessionsSupervise'),
  );
  /** Billing-money plan PR 2: the /billing/tarifs RoleGuard's reader list (not ROLE_ADMIN). */
  // rbac-inline-ok: the price list's reader list, a route guard of its own page
  readonly canReadPriceList = this.roleContext.hasAnyActiveRole([
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_ACCOUNTANT',
    'ROLE_BILLING_SPECIALIST',
    'ROLE_RECEPTIONIST',
    'ROLE_CLAIMS_REVIEWER',
  ]);
  /** QA D974: the server lets these roles discount, waive or credit an issued invoice. */
  get canAdjust(): boolean {
    return (
      this.capabilities.canWrite('moneyWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('billingAdjustmentAdd'))
    );
  }
  /** QA D142: the server reverses a payment for these roles only. */
  get canReversePayment(): boolean {
    return (
      this.capabilities.canWrite('moneyWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('billingPaymentReverse'))
    );
  }

  invoices = signal<BillingInvoiceResponse[]>([]);
  filtered = signal<BillingInvoiceResponse[]>([]);
  /**
   * QA D2321 (r64): the « Hôpital » column only when the list spans more than
   * one hospital. Repeating one name on every row took the width that Payé,
   * Solde and Statut need at a 1024 laptop; the drawer still names it.
   */
  readonly showHospitalColumn = computed(
    () => new Set(this.filtered().map((inv) => inv.hospitalName ?? '')).size > 1,
  );
  searchTerm = '';
  loading = signal(true);
  /**
   * QA D1145 (round 21): the invoice list could not be read. Shown in place of
   * the list with a retry: a failed read is never "No invoices found" with
   * zero totals (it read as an empty ledger after a language switch).
   */
  loadFailed = signal(false);
  /** QA D1145: the totals could not be read; the tiles say "—", never 0. */
  private readonly summaryFailed = signal(false);
  private readonly summaryLoading = signal(true);
  private listGeneration = 0;
  private summaryGeneration = 0;
  readonly draftCount = signal<number | null>(null);
  readonly cancelledCount = signal<number | null>(null);
  readonly statsUnknown = computed(
    () => this.loading() || this.summaryLoading() || this.loadFailed() || this.summaryFailed(),
  );
  activeTab = signal<BillingTab>('all');
  selectedInvoice = signal<BillingInvoiceResponse | null>(null);

  /* Server-side search state */
  page = signal(0);
  totalPages = signal(0);
  totalElements = signal(0);
  readonly pageSize = 20;
  filterStatus = signal('');
  filterFromDate = signal('');
  filterToDate = signal('');

  stats = signal<{
    total: number;
    paid: number;
    outstanding: number;
    overdue: number;
    totalRevenue: number;
    balance: number;
    /** QA D3981 (r77): what the net revenue nets (received before refunds, and the refunds paid out). */
    grossReceived?: number;
    refunded?: number;
  }>({ total: 0, paid: 0, outstanding: 0, overdue: 0, totalRevenue: 0, balance: 0 });

  /* ── CRUD signals ── */
  showModal = signal(false);
  editing = signal(false);
  saving = signal(false);
  editingId = signal<string | null>(null);
  form: BillingInvoiceRequest = this.emptyForm();
  /** The patient chosen in the picker (QA D92: phone-only patients too). */
  formPatient = signal<PatientResponse | null>(null);
  /** The number of the invoice being edited; the server allocates it (QA D94). */
  editingNumber = signal('');
  /** The status the edited invoice has now; a paid status follows payments (QA D91). */
  editingStatus = signal<InvoiceStatus>('DRAFT');
  /** QA D974: what the edited invoice has received (a waiver can settle it with none). */
  editingPaid = signal(0);
  /** With lines, the total is their sum and cannot be typed (QA D72). */
  editingHasLines = signal(false);
  /**
   * QA D936: the picked patient's paid check-in copays that no visit invoice
   * has taken yet. Billing cannot open the encounter list, so the form names
   * the visit each one was paid for and links it in one click.
   */
  openCopays = signal<BillingInvoiceResponse[]>([]);
  /** The visit code the form filled in itself (cleared when the patient changes). */
  private proposedVisit: string | null = null;

  /* ── Invoice lines (detail panel) ── */
  items = signal<InvoiceItemResponse[]>([]);
  /**
   * QA D2434: when a payer covers any line, every line says its insurer and patient parts (a line
   * the payer does not cover shows 0 for the insurer: an exclusion is visible too).
   */
  readonly lineSharesShown = computed(() =>
    this.items().some((line) => Number(line.payerShareAmount ?? 0) > 0),
  );
  itemsLoading = signal(false);
  /** QA R116-P2-01: the lines this invoice lost because their order was cancelled. */
  orderRemovals = signal<CancelledOrderRemoval[]>([]);
  itemSaving = signal(false);
  newItemDescription = signal('');
  newItemCategory = signal<InvoiceItemCategory>('SERVICE');
  newItemQuantity = signal<number | null>(1);
  newItemUnitPrice = signal<number | null>(null);
  readonly itemCategories: InvoiceItemCategory[] = INVOICE_ITEM_CATEGORIES;

  /**
   * QA D3980 (r77): the act of the hospital's price list a line typed at the till bills. Picked, the line is named
   * and priced from the grid and the patient's plan applies its rules (an excluded act is never claimed); left
   * empty, the line is the patient's to pay, never claimed from the insurer.
   */
  newItemPriceListItemId = signal('');
  /** The active price-list items with a price in force, read once when a draft's lines can be edited. */
  priceListItems = signal<PriceListItem[]>([]);
  private priceListRequested = false;

  /** The item picked for the new line, if any. */
  readonly pickedPriceListItem = computed(
    () => this.priceListItems().find((item) => item.id === this.newItemPriceListItemId()) ?? null,
  );

  /** Reads the price list once (only for those who may read it); a failure leaves the free-text line. */
  private ensurePriceList(): void {
    if (this.priceListRequested || !this.canReadPriceList) return;
    this.priceListRequested = true;
    this.priceListService.list(null, false).subscribe({
      next: (rows) =>
        this.priceListItems.set(
          (rows ?? []).filter((item) => item.active).sort((a, b) => a.label.localeCompare(b.label)),
        ),
      error: () => {
        this.priceListRequested = false;
      },
    });
  }

  /**
   * Review of #1338: the picked act's grid price on the invoice's own date (undefined while it is read, null when
   * none is in force that day). A backdated draft takes the price of its date, never today's.
   */
  pickedGridPrice = signal<number | null | undefined>(undefined);

  /** Picking an act fills the line from the grid: its label, a lab test or a service, its price on the invoice's date. */
  pickPriceListItem(id: string): void {
    this.newItemPriceListItemId.set(id ?? '');
    this.pickedGridPrice.set(undefined);
    const item = this.pickedPriceListItem();
    const inv = this.selectedInvoice();
    if (!item || !inv) return;
    this.newItemDescription.set(item.label);
    this.newItemCategory.set(item.category === 'LAB_TEST' ? 'LAB_TEST' : 'SERVICE');
    this.newItemUnitPrice.set(null);
    this.billingService.getGridPrice(inv.id, item.id).subscribe({
      next: (grid) => {
        // A later pick wins: an earlier answer arriving late changes nothing.
        if (this.newItemPriceListItemId() !== item.id) return;
        const price = grid?.unitPrice;
        const known = price !== null && price !== undefined ? Number(price) : null;
        this.pickedGridPrice.set(known);
        this.newItemUnitPrice.set(known);
      },
      error: () => {
        if (this.newItemPriceListItemId() !== item.id) return;
        this.pickedGridPrice.set(null);
      },
    });
  }

  /**
   * The one reason field of a new line says why it is asked: a line added to a visit's invoice, or (QA D3980) a
   * picked act priced away from the grid.
   */
  newItemReasonRequiredKey(inv: BillingInvoiceResponse): string {
    return this.addedLineNeedsReason(inv)
      ? 'BILLING.ADDED_LINE_REASON_REQUIRED'
      : 'BILLING.OVERRIDE_REASON_REQUIRED';
  }

  /** Whether the price typed differs from the act's grid price on the invoice's date (an override: a reason is asked). */
  newItemOverridesGrid(): boolean {
    const grid = this.pickedGridPrice();
    const price = this.newItemUnitPrice();
    return (
      !!this.pickedPriceListItem() &&
      grid !== null &&
      grid !== undefined &&
      price !== null &&
      Number(price) !== Number(grid)
    );
  }

  showDeleteConfirm = signal(false);
  deletingInv = signal<BillingInvoiceResponse | null>(null);
  deleting = signal(false);

  /* ── Email modal ── */
  showEmailModal = signal(false);
  emailInv = signal<BillingInvoiceResponse | null>(null);
  emailTo = signal('');
  emailCc = signal('');
  emailMessage = signal('');
  emailAttachPdf = signal(true);
  emailSending = signal(false);
  /** QA D4223 (round 81): the reason for an address that is on no file. */
  emailReason = signal('');
  /**
   * QA D4222 / D4223: the addresses the hospital holds for the invoice; null
   * while they load, and when they could not be read (the server then judges
   * the addresses typed, as before).
   */
  emailOptions = signal<InvoiceMailRecipientOptions | null>(null);
  emailOptionsLoading = signal(false);
  /** The typed addresses (To and Cc) that are on no file: they need the reason. */
  readonly emailOffFile = computed(() => {
    const options = this.emailOptions();
    if (!options) return [];
    const onFile = new Set(
      [options.patient?.address, ...options.guarantors.map((g) => g.address)]
        .filter((a): a is string => !!a)
        .map(normalisedEmail),
    );
    return [...emailAddresses(this.emailTo()), ...emailAddresses(this.emailCc())].filter(
      (a) => !onFile.has(normalisedEmail(a)),
    );
  });
  /** How many distinct addresses the send would reach, To and Cc together. */
  readonly emailRecipientCount = computed(
    () =>
      new Set(
        [...emailAddresses(this.emailTo()), ...emailAddresses(this.emailCc())].map(normalisedEmail),
      ).size,
  );

  /* ── Payment modal ── */
  showPaymentModal = signal(false);
  paymentInv = signal<BillingInvoiceResponse | null>(null);
  paymentAmount = signal<number | null>(null);
  /** QA D146: the method and the reference are recorded, not discarded. */
  paymentMethod = signal<StaffPaymentMethod>('CASH');
  paymentReference = signal('');
  /** Billing plan PR 9: Orange Money, Moov Money or another operator, for a Mobile Money payment. */
  paymentOperator = signal<MobileMoneyOperator | null>(null);
  readonly mobileMoneyOperators = MOBILE_MONEY_OPERATORS;
  readonly operatorLabelKey = mobileMoneyOperatorLabelKey;
  readonly isMobileMoney = isMobileMoney;
  paymentSaving = signal(false);
  /** Billing plan PR 11 (QA D2430): one key per opening of the payment dialog, sent with every press. */
  paymentKey: string | undefined;
  readonly paymentMethods: StaffPaymentMethod[] = STAFF_PAYMENT_METHODS;

  /* ── Adjustments (detail panel, QA D974) ── */
  adjustments = signal<InvoiceAdjustmentRow[]>([]);
  showAdjustmentForm = signal(false);
  readonly adjustmentTypes: InvoiceAdjustmentType[] = INVOICE_ADJUSTMENT_TYPES;
  adjustmentType = signal<InvoiceAdjustmentType>('DISCOUNT');
  adjustmentAmount = signal<number | null>(null);
  adjustmentReason = signal('');
  adjustmentLineId = signal('');
  adjustmentSaving = signal(false);

  /** QA D974: only an issued invoice is adjusted; a draft's lines are edited instead. */
  canAdjustInvoice(inv: BillingInvoiceResponse): boolean {
    return this.canAdjust && (inv.status === 'SENT' || inv.status === 'PARTIALLY_PAID');
  }

  /**
   * QA D1105: a standing adjustment of an issued invoice can be undone with a
   * reason (a mistaken waiver); the copay paid at check-in stays received.
   */
  canReverseAdjustment(inv: BillingInvoiceResponse, a: InvoiceAdjustmentRow): boolean {
    return (
      this.canAdjust &&
      !a.reversedAt &&
      (inv.status === 'SENT' || inv.status === 'PARTIALLY_PAID' || inv.status === 'PAID')
    );
  }

  reversingAdjustment = signal<InvoiceAdjustmentRow | null>(null);
  adjustmentReversalReason = signal('');
  adjustmentReversalSaving = signal(false);

  openAdjustmentReversal(a: InvoiceAdjustmentRow): void {
    this.reversingAdjustment.set(a);
    this.adjustmentReversalReason.set('');
  }

  closeAdjustmentReversal(): void {
    this.reversingAdjustment.set(null);
  }

  submitAdjustmentReversal(): void {
    const inv = this.selectedInvoice();
    const a = this.reversingAdjustment();
    if (!inv || !a || this.adjustmentReversalSaving()) return;
    const reason = this.adjustmentReversalReason().trim();
    if (!reason) {
      // QA D1069 / D1105: the reason is asked for where it is typed, never by a dead button.
      refuseFields(
        this.host.nativeElement,
        ['adj-reversal-reason'],
        ['adj-reversal-reason'],
        this.translate.instant('BILLING.ADJUSTMENT_REVERSAL_REASON_REQUIRED'),
      );
      return;
    }
    this.adjustmentReversalSaving.set(true);
    this.billingService.reverseAdjustment(inv.id, a.id, reason).subscribe({
      next: (updated) => {
        this.adjustmentReversalSaving.set(false);
        this.closeAdjustmentReversal();
        this.toast.success(this.translate.instant('BILLING.ADJUSTMENT_REVERSED'));
        this.loadAdjustments(updated.id);
        this.applyUpdated(updated);
        this.loadCancelledOrderLines();
      },
      error: (err: HttpErrorResponse) => {
        this.adjustmentReversalSaving.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('BILLING.ADJUSTMENT_REVERSAL_FAILED'),
        );
      },
    });
  }

  /** The reading of the ledger; a later one replaces it, so an older answer never comes back over a newer one. */
  private adjustmentsRead?: Subscription;

  /** The state of the invoice the ledger on screen was read after; a discount is sent with that one only. */
  private adjustmentsOf: string | null = null;

  private loadAdjustments(invoiceId: string, after: string | null = null): void {
    if (this.selectedInvoice()?.id !== invoiceId) return;
    this.adjustmentsOf = null;
    this.adjustmentsRead?.unsubscribe();
    this.adjustmentsRead = this.billingService.listAdjustments(invoiceId).subscribe({
      next: (rows) => {
        if (this.selectedInvoice()?.id !== invoiceId) return;
        this.adjustments.set(rows ?? []);
        this.adjustmentsOf = after;
      },
      error: (err: unknown) => {
        // The discounts stay closed until it is read: say why, not only « still reading ».
        this.adjustments.set([]);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('BILLING.LEDGER_LOAD_FAILED'),
        );
      },
    });
  }

  private resetAdjustment(): void {
    this.adjustmentDecidedOn = undefined;
    this.showAdjustmentForm.set(false);
    this.adjustmentType.set('DISCOUNT');
    this.adjustmentAmount.set(null);
    this.adjustmentReason.set('');
    this.adjustmentLineId.set('');
  }

  /** The state of the invoice the discount form was opened on: what is typed there was decided on that one. */
  private adjustmentDecidedOn?: string | null;

  toggleAdjustmentForm(inv: BillingInvoiceResponse): void {
    if (this.showAdjustmentForm()) {
      // Emptied too: opened again after another reading, it would carry what was decided before it.
      this.resetAdjustment();
      return;
    }
    // Opened once the invoice and its ledger are on screen, never before.
    if (!this.isRead(inv, true)) return;
    this.adjustmentDecidedOn = inv.state;
    this.showAdjustmentForm.set(true);
  }

  /** Review of #1823: read again since, another cashier may have given the same discount: it is decided again. */
  private isDecidedOn(inv: BillingInvoiceResponse): boolean {
    if (!this.adjustmentDecidedOn || this.adjustmentDecidedOn === inv.state) return true;
    this.resetAdjustment();
    this.toast.error(this.translate.instant('BILLING.CHANGED_MEANWHILE'));
    return false;
  }

  /**
   * R128: a cancellation, or a credit note that takes acts off, hit care a visit's checkout had counted as
   * billed on this invoice. The system checks nothing more and bills nothing: the cashier is told to check
   * that the care is still billed. Each warning stays on the page and on its invoice's detail until the
   * cashier closes it, and a later answer about the same invoice adds its visits to it: none is lost.
   */
  countedCareNotices = signal<CountedCareNotice[]>([]);

  private noticeCountedCare(saved: BillingInvoiceResponse | null | undefined): void {
    const codes = (saved?.countedCareVisits ?? []).filter((code) => !!code?.trim());
    if (!saved || codes.length === 0) return;
    const named = [...new Set(codes.map((code) => code.trim()))];
    this.countedCareNotices.update((list) => {
      const earlier = list.find((n) => n.invoiceId === saved.id)?.codes ?? [];
      const all = [...new Set([...earlier, ...named])];
      return [
        ...list.filter((n) => n.invoiceId !== saved.id),
        {
          invoiceId: saved.id,
          invoiceNumber: saved.invoiceNumber,
          codes: all,
          messageKey: pluralKey('BILLING.COUNTED_CARE_CHECK_NOTICE', all.length),
          visits: all.join(', '),
        },
      ];
    });
    this.toast.warning(
      this.translate.instant(pluralKey('BILLING.COUNTED_CARE_CHECK_NOTICE', named.length), {
        visits: named.join(', '),
      }),
    );
  }

  dismissCountedCareNotice(invoiceId: string): void {
    this.countedCareNotices.update((list) => list.filter((n) => n.invoiceId !== invoiceId));
  }

  submitAdjustment(): void {
    const inv = this.selectedInvoice();
    if (!inv || this.adjustmentSaving()) return;
    const reason = this.adjustmentReason().trim();
    const type = this.adjustmentType();
    const amount = this.adjustmentAmount();
    const line = this.adjustmentLineId();
    // QA D1278 (D1256 class, round 27): the submit guard names every blank
    // field at once (Montant, Motif, the credit note's line) and marks each;
    // this handler used to refuse them one press at a time, as toasts.
    const amountProblem = type === 'CREDIT_NOTE' ? null : cfaAmountProblem(amount);
    const amountBlank = amount === null || amount === undefined || `${amount}`.trim() === '';
    if (!reason || (type === 'CREDIT_NOTE' && !line) || (amountProblem && amountBlank)) return;
    // QA D1089: a typed amount that is zero or has decimals is refused under the field.
    if (amountProblem) {
      const message = this.translate.instant(
        cfaAmountMessageKey(amountProblem, 'BILLING.ADJUSTMENT_AMOUNT_REQUIRED'),
      );
      refuseFields(this.host.nativeElement, ['adj-amount'], ['adj-amount'], message);
      this.toast.error(message);
      return;
    }
    if (!this.isRead(inv, true) || !this.isDecidedOn(inv)) return;
    this.adjustmentSaving.set(true);
    this.billingService
      .addAdjustment(inv.id, {
        type,
        amount: amount || null,
        reason,
        invoiceItemId: type === 'CREDIT_NOTE' ? line : null,
        seenState: inv.state ?? undefined,
      })
      .subscribe({
        next: (updated) => {
          this.adjustmentSaving.set(false);
          this.resetAdjustment();
          this.toast.success(this.translate.instant('BILLING.ADJUSTMENT_SAVED'));
          this.noticeCountedCare(updated);
          this.loadAdjustments(updated.id);
          this.applyUpdated(updated);
          // QA R116-P2-01: a credit note on a cancelled order's line takes it off the list to settle.
          if (type === 'CREDIT_NOTE') this.loadCancelledOrderLines();
        },
        error: (err: HttpErrorResponse) => {
          this.adjustmentSaving.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('BILLING.ADJUSTMENT_FAILED'),
          );
          // The other tab's discount is shown before another can be given.
          if (isStale(err)) {
            this.resetAdjustment();
            this.loadAdjustments(inv.id);
            this.readDetail(inv.id);
          }
        },
      });
  }

  /* ── Payments ledger (detail panel, QA D140/D142) ── */
  payments = signal<PaymentRow[]>([]);
  paymentActionBusy = signal(false);
  reversingPayment = signal<PaymentRow | null>(null);
  reversalMode = signal<'reverse' | 'reject'>('reverse');
  reversalReason = signal('');

  readonly invoiceStatuses: InvoiceStatus[] = INVOICE_STATUSES;

  ngOnInit(): void {
    this.loadInvoices();
    this.loadCancelledOrderLines();
    const invoiceId = this.route.snapshot.queryParamMap.get('invoiceId');
    if (invoiceId) this.openInvoiceById(invoiceId);
  }

  /**
   * QA D436: the new-invoice form opened with both required dates empty.
   * The invoice is dated today and due in 30 days, both editable.
   */
  emptyForm(): BillingInvoiceRequest {
    const today = new Date();
    const due = new Date(today.getFullYear(), today.getMonth(), today.getDate() + 30);
    return {
      patientId: '',
      invoiceDate: this.isoDay(today),
      dueDate: this.isoDay(due),
      totalAmount: 0,
      status: 'DRAFT',
    };
  }

  /** Statuses staff may choose; PAID/PARTIALLY_PAID come from recorded payments. */
  statusOptions(): InvoiceStatus[] {
    if (!this.editing()) return ['DRAFT', 'SENT'];
    const current = this.editingStatus();
    // QA D974: settled by a waiver with no money received: a mistaken waiver is undone by cancelling.
    if (current === 'PAID' && this.editingPaid() === 0) return ['PAID', 'CANCELLED'];
    if (current === 'PAID' || current === 'PARTIALLY_PAID') return [current];
    // QA D1057: an issued invoice never goes back to DRAFT (the server refuses
    // it: billing.invoice.noReturnToDraft); it stays as it is or is cancelled.
    if (current && current !== 'DRAFT') return [current, 'CANCELLED'];
    return ['DRAFT', 'SENT', 'CANCELLED'];
  }

  /**
   * QA D1069: the edit moves an invoice to CANCELLED, so the reason is asked
   * for (the server refuses the move without it).
   *
   * QA D1217 (round 23): a DRAFT too. The round-19 rule exempted drafts, and a
   * draft generated at checkout, priced lines and all, was cancelled with
   * `cancelReason: null`. Real hospitals audit every void: no status is exempt.
   */
  cancelling(): boolean {
    const current = this.editingStatus();
    return this.editing() && this.form.status === 'CANCELLED' && current !== 'CANCELLED';
  }

  /** QA D614: an issued invoice keeps its patient; it is cancelled and re-issued instead. */
  patientLocked(): boolean {
    return this.editing() && this.editingStatus() !== 'DRAFT';
  }

  /** QA D656: an issued invoice keeps its dates, total and visit; only its status moves. */
  issuedContentLocked(): boolean {
    return this.patientLocked();
  }

  /** QA D632: an invoice is not dated in the future. */
  maxInvoiceDate(): string {
    return this.isoDay(new Date());
  }

  statusLocked(): boolean {
    const current = this.editingStatus();
    return (
      this.editing() &&
      (current === 'PARTIALLY_PAID' || (current === 'PAID' && this.editingPaid() > 0))
    );
  }

  /**
   * PR 10 review (QA D2703): the lines at 0 F CFA the server named when the invoice was issued. While set, the
   * form shows them with a required reason; issuing then confirms them with that reason.
   */
  unpricedLines = signal<string | null>(null);

  openCreate(): void {
    this.formRead?.unsubscribe();
    this.unpricedLines.set(null);
    this.form = this.emptyForm();
    // One key per form: a double click or a retry creates one invoice (QA D94).
    this.form.clientRequestId = crypto.randomUUID();
    this.formPatient.set(null);
    this.openCopays.set([]);
    this.editingHasLines.set(false);
    this.editing.set(false);
    this.editingId.set(null);
    this.showModal.set(true);
  }

  /** The read a form or a deletion is opened on; a later one replaces it. */
  private formRead?: Subscription;

  /**
   * RT-H: an edit, an issue or a deletion is of the invoice the cashier was looking at. It is read again, and when it
   * is no longer that one nothing opens: it is shown as it is now, with a message. The form then carries its state, so
   * the server refuses it (409) if anything changes before it is confirmed.
   */
  private withCurrent(
    inv: BillingInvoiceResponse,
    then: (current: BillingInvoiceResponse) => void,
  ): void {
    this.formRead?.unsubscribe();
    this.formRead = this.billingService.getInvoice(inv.id).subscribe({
      next: (current) => {
        if (sameAsShown(inv, current)) {
          then(current);
          return;
        }
        const open = this.selectedInvoice()?.id === current.id;
        // Now another patient's bill, it says so and reads its lines itself.
        if (!open || !this.showOpenInvoice(current)) {
          this.toast.error(this.translate.instant('BILLING.CHANGED_MEANWHILE'));
          this.loadItems(current.id);
        }
        this.loadAdjustments(current.id, current.state ?? null);
        this.invoices.update((list) => list.map((i) => (i.id === current.id ? current : i)));
        this.refreshStats();
        this.applyFilter();
      },
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.LOAD_FAILED')),
    });
  }

  openEdit(inv: BillingInvoiceResponse): void {
    this.withCurrent(inv, (current) => this.showEditForm(current));
  }

  private showEditForm(inv: BillingInvoiceResponse): void {
    this.unpricedLines.set(null);
    this.form = {
      patientId: inv.patientId ?? '',
      invoiceDate: inv.invoiceDate?.substring(0, 10) ?? '',
      dueDate: inv.dueDate?.substring(0, 10) ?? '',
      totalAmount: inv.totalAmount ?? 0,
      status: inv.status ?? 'DRAFT',
      notes: inv.notes,
      // QA D148: the visit link survives an edit.
      encounterReference: inv.encounterCode ?? undefined,
      seenState: inv.state ?? undefined,
    };
    this.formPatient.set(
      inv.patientId
        ? {
            id: inv.patientId,
            firstName: inv.patientFullName ?? '',
            lastName: '',
            email: inv.patientEmail,
            phoneNumberPrimary: inv.patientPhone,
            active: true,
          }
        : null,
    );
    this.editingNumber.set(inv.invoiceNumber ?? '');
    this.editingStatus.set(inv.status ?? 'DRAFT');
    this.editingPaid.set(Number(inv.amountPaid ?? 0));
    this.editingHasLines.set(false);
    this.billingService.getInvoiceItems(inv.id).subscribe({
      next: (lines) => this.editingHasLines.set((lines ?? []).length > 0),
      error: () => this.editingHasLines.set(false),
    });
    this.editing.set(true);
    this.editingId.set(inv.id);
    this.showModal.set(true);
  }

  /** Prepare the existing edit flow for issue; the user still confirms the save. */
  openIssue(inv: BillingInvoiceResponse): void {
    if (!this.canEdit || inv.status !== 'DRAFT') return;
    this.withCurrent(inv, (current) => {
      this.closeDetail();
      this.showEditForm(current);
      this.form.status = 'SENT';
    });
  }

  onPatientPicked(p: PatientResponse | null): void {
    this.formPatient.set(p);
    this.form.patientId = p?.id ?? '';
    this.loadOpenCopays(p?.id ?? null);
  }

  /** QA D936: the copays a new invoice for this patient should take. */
  private loadOpenCopays(patientId: string | null): void {
    this.openCopays.set([]);
    if (this.proposedVisit && this.form.encounterReference === this.proposedVisit) {
      this.form.encounterReference = undefined;
    }
    this.proposedVisit = null;
    if (!patientId || this.editing()) return;
    // QA D1347: every paid invoice of the patient (all pages), not the 50 newest.
    allRows((page, size) =>
      this.billingService.searchInvoices({ patientId, statuses: ['PAID'] }, page, size),
    ).subscribe({
      next: (invoices) => {
        if (this.form.patientId !== patientId) return;
        const open = invoices.filter(
          (inv) => inv.checkInCopay && !inv.creditedToInvoiceNumber && !!inv.encounterCode,
        );
        this.openCopays.set(open);
        // QA D936: one open copay is proposed as the visit; the clerk sees it and may clear it.
        if (open.length === 1 && !this.form.encounterReference) {
          this.form.encounterReference = open[0].encounterCode ?? undefined;
          this.proposedVisit = this.form.encounterReference ?? null;
        }
      },
      error: () => this.openCopays.set([]),
    });
  }

  /** QA D936: the visit the copay was paid for becomes this invoice's visit. */
  linkCopayVisit(copay: BillingInvoiceResponse): void {
    this.form.encounterReference = copay.encounterCode ?? undefined;
  }

  closeModal(): void {
    this.showModal.set(false);
  }

  submitForm(): void {
    if (this.saving()) return;
    // QA D1069: only a cancellation carries a reason; any other edit sends none.
    if (this.form.status !== 'CANCELLED') {
      this.form.cancelReason = undefined;
    } else if (this.cancelling() && !this.form.cancelReason?.trim()) {
      // QA D1072 (round-18 merge): the missing reason is marked under its field
      // and focused, not only named in a toast.
      const message = this.translate.instant('INVOICE_CANCEL.REASON_REQUIRED');
      refuseFields(this.host.nativeElement, [CANCEL_REASON_ID], [CANCEL_REASON_ID], message);
      this.toast.error(message);
      return;
    }
    // PR 10 review (QA D2703): lines at 0 F CFA are issued only with the reason typed under their names.
    // Back to a draft, nothing is issued: the question and its answer are dropped.
    if (this.unpricedLines() !== null && this.form.status !== 'SENT') {
      this.unpricedLines.set(null);
      this.form = { ...this.form, confirmUnpricedLines: undefined, unpricedLinesReason: undefined };
    }
    if (this.unpricedLines() !== null) {
      const reason = this.form.unpricedLinesReason?.trim() ?? '';
      if (!reason) {
        const message = this.translate.instant('BILLING.UNPRICED_LINES_REASON_REQUIRED');
        refuseFields(this.host.nativeElement, [UNPRICED_REASON_ID], [UNPRICED_REASON_ID], message);
        return;
      }
      this.form = { ...this.form, confirmUnpricedLines: true, unpricedLinesReason: reason };
    }
    this.saving.set(true);
    const op = this.editing()
      ? this.billingService.updateInvoice(this.editingId()!, this.form)
      : this.billingService.createInvoice(this.form);
    op.subscribe({
      next: (saved: BillingInvoiceResponse) => {
        this.toast.success(
          this.translate.instant(this.editing() ? 'BILLING.UPDATED' : 'BILLING.CREATED'),
        );
        this.noticeCountedCare(saved);
        // QA D1466: the copay taken at check-in was above this visit: say so at issue.
        if (Number(saved?.refundDue ?? 0) > 0) {
          this.toast.info(
            this.translate.instant('BILLING.REFUND_DUE_NOTICE', {
              amount: this.formatCurrency(saved.refundDue ?? 0),
            }),
          );
        }
        this.form = {
          ...this.form,
          confirmUnpricedLines: undefined,
          unpricedLinesReason: undefined,
        };
        this.unpricedLines.set(null);
        this.closeModal();
        this.saving.set(false);
        this.reloadInvoicesAfterChange(this.page());
      },
      error: (err: HttpErrorResponse) => {
        this.saving.set(false);
        // QA D1467: the server names the lines at 0 F CFA; issued only on the clerk's word.
        // PR 10 review (QA D2703): and that word is a reason, typed in the form under the lines named.
        const refused = serverFieldErrors(err);
        const unpriced = refused.get(UNPRICED_LINES_FIELD) ?? refused.get(UNPRICED_REASON_FIELD);
        if (unpriced) {
          this.unpricedLines.set(unpriced);
          this.form = { ...this.form, confirmUnpricedLines: undefined };
          focusWhenRendered(this.host.nativeElement, `#${UNPRICED_REASON_ID}`);
          return;
        }
        // RT-H: the invoice changed since this form was opened: nothing was written. The form closes on it and the
        // list is read again, so the next one starts from the lines and the total there are now.
        if (this.editing() && err.status === 409) {
          this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.SAVE_FAILED'));
          this.closeModal();
          this.reloadInvoicesAfterChange(this.page());
          return;
        }
        // QA D529: the stay already has an invoice. Billed twice only on purpose.
        if (!this.editing() && err.status === 409 && !this.form.supplementary) {
          const why = refusalReason(err) ?? '';
          // QA D1229: the in-app confirmation, never the browser's.
          void this.confirmService
            .ask({ titleKey: 'BILLING.SUPPLEMENTARY_CONFIRM', message: why })
            .then((confirmed) => {
              if (!confirmed) return;
              this.form = { ...this.form, supplementary: true };
              this.submitForm();
            });
          return;
        }
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.SAVE_FAILED'));
      },
    });
  }

  confirmDelete(inv: BillingInvoiceResponse): void {
    this.withCurrent(inv, (current) => {
      this.deletingInv.set(current);
      this.showDeleteConfirm.set(true);
    });
  }
  cancelDelete(): void {
    this.showDeleteConfirm.set(false);
    this.deletingInv.set(null);
  }
  executeDelete(): void {
    this.deleting.set(true);
    const draft = this.deletingInv()!;
    this.billingService.deleteInvoice(draft.id, draft.state ?? '').subscribe({
      next: () => {
        this.toast.success(this.translate.instant('BILLING.DELETED'));
        this.cancelDelete();
        this.deleting.set(false);
        this.reloadInvoicesAfterChange(this.page());
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.DELETE_FAILED'));
        this.deleting.set(false);
        if (isStale(err)) {
          this.cancelDelete();
          this.reloadInvoicesAfterChange(this.page());
        }
      },
    });
  }

  /**
   * r101 follow-up (review of 56976c7): a read the reader asks for (a tab, Apply, Clear, the
   * search, a page, the banner's Retry) never happens while a filter date on screen shows a day
   * the field refuses (it would search with the last accepted one). Scoped to the filter bar: the
   * invoice form's own dates are that form's business.
   */
  loadInvoices(page = 0): void {
    if (refuseInvalidDates(this.host.nativeElement.querySelector('.server-filters'))) return;
    this.appliedFilters = {
      status: this.filterStatus(),
      fromDate: this.filterFromDate(),
      toDate: this.filterToDate(),
      query: this.searchTerm,
    };
    this.reloadInvoicesAfterChange(page);
  }

  /**
   * Review of #1674: the filters the list on screen was read with. A re-read after a change reuses
   * them, never a status or a period edited since without pressing Apply.
   */
  private appliedFilters: {
    status: string;
    fromDate: string;
    toDate: string;
    query: string;
  } | null = null;

  /** The list re-read after an invoice was saved, deleted or paid: the filters it was read with, unchecked. */
  reloadInvoicesAfterChange(page = 0): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const requestId = ++this.listGeneration;
    ++this.summaryGeneration;
    this.summaryLoading.set(true);
    this.loading.set(true);
    this.loadFailed.set(false);
    if (this.activeTab() === 'overdue') {
      // Dedicated server-side worklist (SENT/PARTIALLY_PAID past due).
      this.billingService.getOverdue().subscribe({
        next: (list) => {
          if (requestId !== this.listGeneration) return;
          this.invoices.set(list ?? []);
          this.page.set(0);
          this.totalPages.set(1);
          this.totalElements.set(list?.length ?? 0);
          this.refreshStats();
          this.applyFilter();
          this.loading.set(false);
        },
        error: () => this.listLoadFailed(requestId),
      });
      return;
    }
    const tab = this.activeTab();
    const applied = this.appliedFilters ?? {
      status: this.filterStatus(),
      fromDate: this.filterFromDate(),
      toDate: this.filterToDate(),
      query: this.searchTerm,
    };
    const statuses: InvoiceStatus[] | undefined =
      tab === 'cancelled'
        ? ['CANCELLED']
        : tab === 'draft'
          ? ['DRAFT']
          : tab === 'paid'
            ? ['PAID']
            : tab === 'outstanding'
              ? ['SENT', 'PARTIALLY_PAID']
              : applied.status
                ? [applied.status as InvoiceStatus]
                : undefined;
    // QA D1059: the tiles follow the range of the search actually run (an
    // inverted one is not a range: the tiles then cover every invoice).
    const fromDate = applied.fromDate || undefined;
    const toDate = applied.toDate || undefined;
    this.appliedRange = fromDate && toDate && fromDate > toDate ? {} : { fromDate, toDate };
    this.billingService
      .searchInvoices(
        {
          statuses,
          fromDate,
          toDate,
          query: applied.query.trim() || undefined,
        },
        page,
        this.pageSize,
      )
      .subscribe({
        next: (res) => {
          if (requestId !== this.listGeneration) return;
          const list = res?.content ?? [];
          this.invoices.set(list);
          this.page.set(res?.number ?? page);
          this.totalPages.set(res?.totalPages ?? 0);
          this.totalElements.set(res?.totalElements ?? list.length);
          this.refreshStats();
          this.applyFilter();
          this.loading.set(false);
        },
        error: () => this.listLoadFailed(requestId),
      });
  }

  /** QA D1145: the list and its totals are not shown as empty when the read failed. */
  private listLoadFailed(requestId: number): void {
    if (requestId !== this.listGeneration) return;
    this.toast.error(this.translate.instant('BILLING.LOAD_FAILED'));
    this.invoices.set([]);
    this.applyFilter();
    this.loadFailed.set(true);
    this.loading.set(false);
  }

  /**
   * QA D209: the KPIs come from the server over every invoice in scope; a
   * page of 20 rows undercounted revenue and money owed.
   */
  private refreshStats(): void {
    const requestId = ++this.summaryGeneration;
    this.summaryLoading.set(true);
    this.draftCount.set(null);
    this.cancelledCount.set(null);
    this.billingService.countDraftInvoices(this.appliedRange).subscribe({
      next: (count) => {
        if (requestId === this.summaryGeneration) this.draftCount.set(count);
      },
      error: () => {
        if (requestId === this.summaryGeneration) this.draftCount.set(null);
      },
    });
    this.billingService.countCancelledInvoices(this.appliedRange).subscribe({
      next: (count) => {
        if (requestId === this.summaryGeneration) this.cancelledCount.set(count);
      },
      error: () => {
        if (requestId === this.summaryGeneration) this.cancelledCount.set(null);
      },
    });
    // QA D1059: the tiles follow the list's date filter (the invoice date, as the search reads it).
    this.billingService.getSummary(this.appliedRange).subscribe({
      next: (summary) => {
        if (requestId !== this.summaryGeneration) return;
        this.summaryLoading.set(false);
        this.summaryFailed.set(false);
        this.stats.set({
          total: Number(summary?.total ?? 0),
          paid: Number(summary?.paid ?? 0),
          outstanding: Number(summary?.outstanding ?? 0),
          overdue: Number(summary?.overdue ?? 0),
          totalRevenue: Number(summary?.totalRevenue ?? 0),
          balance: Number(summary?.balance ?? 0),
          // QA D3981 (r77): the net figure is shown with what it nets (received − refunded).
          grossReceived: Number(summary?.grossReceived ?? summary?.totalRevenue ?? 0),
          refunded: Number(summary?.refunded ?? 0),
        });
      },
      error: () => {
        if (requestId !== this.summaryGeneration) return;
        this.summaryLoading.set(false);
        this.summaryFailed.set(true);
      },
    });
  }

  setTab(tab: BillingTab): void {
    // QA D6200 (r94): a role the overdue worklist refuses is never sent to it.
    if (tab === 'overdue' && !this.canSeeOverdue) return;
    // Review of #1674: refused before the tab moves, so the tab shown is the one whose rows are shown.
    if (refuseInvalidDates(this.host.nativeElement.querySelector('.server-filters'))) return;
    this.activeTab.set(tab);
    this.loadInvoices(0);
  }

  applyServerFilters(): void {
    this.loadInvoices(0);
  }

  clearServerFilters(): void {
    this.filterStatus.set('');
    this.filterFromDate.set('');
    this.filterToDate.set('');
    this.loadInvoices(0);
  }

  private searchTimer: ReturnType<typeof setTimeout> | null = null;

  /** QA D203: the search runs on the server over every invoice, not the loaded page. */
  onSearchInput(): void {
    if (this.activeTab() === 'overdue') {
      this.applyFilter();
      return;
    }
    if (this.searchTimer) clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => {
      this.searchTimer = null;
      this.loadInvoices(0);
    }, 300);
  }

  applyFilter(): void {
    let list = this.invoices();
    const term = this.searchTerm.toLowerCase().trim();
    // The overdue worklist is loaded whole, so it is filtered here; the other
    // tabs were already searched by the server.
    if (term && this.activeTab() === 'overdue') {
      list = list.filter(
        (inv) =>
          (inv.invoiceNumber ?? '').toLowerCase().includes(term) ||
          textMatches(inv.patientFullName, term) ||
          (inv.status ?? '').toLowerCase().includes(term),
      );
    }
    this.filtered.set(list);
  }

  /** Billing-money plan PR 8: a row of the refund queue opens its invoice, where the refund steps are taken. */
  openInvoiceById(invoiceId: string): void {
    this.billingService.getInvoice(invoiceId).subscribe({
      next: (inv) => this.viewInvoice(inv),
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.LOAD_FAILED')),
    });
  }

  /** Billing-money plan PR 8: a refund step changed what is owed back: re-read the invoice. */
  refundChanged(invoiceId: string): void {
    this.billingService.getInvoice(invoiceId).subscribe({
      next: (updated) => this.applyUpdated(updated),
      error: () => this.toast.error(this.translate.instant('BILLING.LOAD_FAILED')),
    });
  }

  /** The read of the open invoice; a later one replaces it. */
  private detailRead?: Subscription;

  /**
   * QA r117 M-04 / M-09: a row of the list has neither the insurer's estimate nor the reason there is none: they are
   * read when the invoice opens, as they are after each change. If the read fails, the row stays.
   */
  private readDetail(invoiceId: string): void {
    if (this.selectedInvoice()?.id !== invoiceId) return;
    this.detailRead?.unsubscribe();
    this.detailRead = this.billingService.getInvoice(invoiceId).subscribe({
      next: (updated) => {
        if (this.selectedInvoice()?.id !== updated.id) return;
        this.showOpenInvoice(updated);
        this.invoices.update((list) => list.map((i) => (i.id === updated.id ? updated : i)));
        this.applyFilter();
        // Again after it: a discount is decided on a list at least as recent as the state it is sent with.
        this.loadAdjustments(updated.id, updated.state ?? null);
      },
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.LOAD_FAILED')),
    });
  }

  viewInvoice(inv: BillingInvoiceResponse): void {
    // Review of #1729: another invoice (another patient's, often) on the same page: the previous
    // invoice's receipt or PDF still on its way is cancelled.
    if (this.documentSubjectId !== inv.id) this.documentContext.subjectChanged();
    this.documentSubjectId = inv.id;
    this.closeLineRows();
    this.selectedInvoice.set(inv);
    this.resetNewItem();
    if (this.canEditLines(inv)) this.ensurePriceList();
    this.loadItems(inv.id);
    this.loadPayments(inv.id);
    this.resetAdjustment();
    this.adjustments.set([]);
    this.loadAdjustments(inv.id);
    this.readDetail(inv.id);
  }

  /**
   * The open invoice as it was just read. Review of #1823: when it is now another patient's (or visit's) bill, whatever
   * was being typed was meant for the other one: every form closes, and the lines are read again. True when it did.
   */
  private showOpenInvoice(read: BillingInvoiceResponse): boolean {
    const shown = this.selectedInvoice();
    this.selectedInvoice.set(read);
    if (!shown || !billedToAnother(shown, read)) return false;
    this.closeLineRows();
    this.resetNewItem();
    this.resetAdjustment();
    this.toast.error(this.translate.instant('BILLING.CHANGED_MEANWHILE'));
    this.loadItems(read.id);
    return true;
  }

  /** An open line row belongs to the panel it was opened in: what was typed there never waits for another opening. */
  private closeLineRows(): void {
    this.cancelEditLine();
    this.cancelRemoveLine();
  }

  closeDetail(): void {
    this.formRead?.unsubscribe();
    this.itemsRead?.unsubscribe();
    this.closeLineRows();
    this.selectedInvoice.set(null);
    this.items.set([]);
    this.payments.set([]);
  }

  /**
   * r96 (BL1): whether an insurer is part of the invoice: a payer share on it, an amount the payers
   * owe, or (on a draft) a coverage that would pay part of it. The list and the detail show the
   * insurer / patient split only then; an uninsured patient's invoice read « Part assureur :
   * 0 F CFA » on every row.
   */
  hasInsurerShare(inv: BillingInvoiceResponse): boolean {
    return (
      (inv.insuranceCoverageAmount ?? 0) > 0 ||
      (inv.estimatedInsuranceCoverageAmount ?? 0) > 0 ||
      (inv.payerShares?.length ?? 0) > 0
    );
  }

  /** QA r117 M-04: nothing is claimed from an insurer before a draft is issued; its part is the estimate. */
  payerPartIsEstimate(inv: BillingInvoiceResponse): boolean {
    return inv.status === 'DRAFT' && (inv.estimatedInsuranceCoverageAmount ?? 0) > 0;
  }

  /** The insurer's part, as the list and the detail both show it. */
  payerPart(inv: BillingInvoiceResponse): number {
    return this.payerPartIsEstimate(inv)
      ? (inv.estimatedInsuranceCoverageAmount ?? 0)
      : inv.insuranceCoverageAmount;
  }

  /** What is left to the patient beside {@link payerPart}; null when it is not known. */
  patientPart(inv: BillingInvoiceResponse): number | null {
    return this.payerPartIsEstimate(inv)
      ? Math.max(0, inv.totalAmount - this.payerPart(inv))
      : (inv.patientResponsibilityAmount ?? null);
  }

  /* ── Invoice lines ── */

  /**
   * QA r117 M-05: a line's reason says « prix modifié » only when its price differs from the price list's. A line
   * added by hand at that price says why it was added; one the list does not price, why its price was typed.
   */
  lineReasonKey(item: InvoiceItemResponse): string {
    if (!this.isTariffLine(item)) return 'BILLING.HAND_PRICE_REASON_VALUE';
    if (Number(item.tariffUnitPrice) !== Number(item.unitPrice))
      return 'BILLING.OVERRIDE_REASON_VALUE';
    // Not marked: a quantity's reason from before it had its own place (V756), or a line typed before the mark
    // existed (V744). Only its words are known.
    return item.addedByHand === false
      ? 'BILLING.LINE_REASON_VALUE'
      : 'BILLING.ADDED_LINE_REASON_VALUE';
  }

  /** QA r127 (B-12): what a line still bills once its credit notes in force are taken off, never below 0. */
  lineStillBilled(line: { totalPrice?: number | null; creditedAmount?: number | null }): number {
    return Math.max(Number(line.totalPrice ?? 0) - Number(line.creditedAmount ?? 0), 0);
  }

  /**
   * QA D4233 (r81): a pre-authorisation is offered only where an insurer is asked to pay the line and has not been
   * claimed: on a draft, when the coverage would pay part of it; once issued, when the line has an insurer share
   * and every share of the invoice is still open.
   */
  preAuthorisationExpected(
    inv: BillingInvoiceResponse,
    line: { payerShareAmount?: number | null },
  ): boolean {
    if (inv.status === 'DRAFT') {
      // The estimate is read on the draft's detail; before it is known the server decides.
      const estimate = inv.estimatedInsuranceCoverageAmount;
      return estimate == null || estimate > 0;
    }
    if (!inv.payerShares) {
      // A row opened from the list carries no shares: the line's insurer part decides, the server the rest.
      return (line.payerShareAmount ?? 0) > 0;
    }
    const shares = inv.payerShares.filter(
      (share) => share.status !== 'REJECTED' && share.status !== 'CANCELLED',
    );
    return (
      (line.payerShareAmount ?? 0) > 0 &&
      shares.length > 0 &&
      shares.every((share) => share.status === 'OPEN')
    );
  }

  /** Insurer claims PR 1 (QA D3984): a line's pre-authorisation number was recorded; its lines are read again. */
  preAuthorisationSaved(invoiceId: string): void {
    this.loadItems(invoiceId);
  }

  /** QA R116-P2-01: the issued lines of cancelled orders waiting for a credit note. */
  loadCancelledOrderLines(): void {
    if (!this.canSeeCancelledOrderLines) return;
    this.billingService.getCancelledOrderLinesToCredit().subscribe({
      next: (lines) => this.cancelledOrderLinesToCredit.set(lines ?? []),
      error: () => this.cancelledOrderLinesToCredit.set([]),
    });
  }

  /** QA R116-P2-01: the label of a cancelled order's kind; a kind this screen does not know shows nothing. */
  cancelledOrderTypeKey(type: string | null | undefined): string | null {
    return type && CANCELLED_ORDER_TYPES.includes(type)
      ? `BILLING.CANCELLED_ORDER.TYPE.${type}`
      : null;
  }

  /** Back to the pencil of a line just saved, once the lines are there and its button is no longer disabled. */
  private focusLine(lineId?: string): void {
    if (!lineId || this.itemsLoading() || this.itemSaving()) return;
    focusWhenRendered(this.host.nativeElement, `[data-testid="line-edit-${CSS.escape(lineId)}"]`);
  }

  /** The lines, or the payments, of the open invoice could not be read: never shown as « none ». */
  readonly itemsLoadFailed = signal(false);
  readonly paymentsLoadFailed = signal(false);
  readonly paymentsLoading = signal(false);

  /** Review of #1829: opened over another invoice, one never shows that patient's lines or payments meanwhile. */
  private forgetItemsOfAnother(invoiceId: string): void {
    if (this.itemsOf === invoiceId) return;
    this.itemsOf = invoiceId;
    this.items.set([]);
    this.itemsLoadFailed.set(false);
  }

  private forgetPaymentsOfAnother(invoiceId: string): void {
    if (this.paymentsOf === invoiceId) return;
    this.paymentsOf = invoiceId;
    this.payments.set([]);
    this.paymentsLoadFailed.set(false);
  }

  retryItems(): void {
    const inv = this.selectedInvoice();
    if (inv) this.loadItems(inv.id);
  }

  retryPayments(): void {
    const inv = this.selectedInvoice();
    if (inv) this.loadPayments(inv.id);
  }

  /** The read of the open invoice's lines; a later one replaces it. */
  private itemsRead?: Subscription;
  private itemsOf?: string;

  /**
   * The lines of the open invoice. Review of #1829: after a write answered late the open one may be another patient's:
   * nothing is read, or shown, for an invoice that is not on screen.
   */
  private loadItems(invoiceId: string, focusLineId?: string): void {
    if (this.selectedInvoice()?.id !== invoiceId) return;
    this.itemsRead?.unsubscribe();
    this.forgetItemsOfAnother(invoiceId);
    this.itemsLoading.set(true);
    this.orderRemovals.set([]);
    // One parent for the two reads: hung on one of them, the other would be cancelled when that one ends.
    this.itemsRead = new Subscription();
    const removalsRead = this.billingService.getCancelledOrderRemovals(invoiceId).subscribe({
      next: (rows) => this.orderRemovals.set(rows ?? []),
      error: () => this.orderRemovals.set([]),
    });
    this.itemsRead.add(removalsRead);
    const linesRead = this.billingService.getInvoiceItems(invoiceId).subscribe({
      next: (lines) => {
        this.items.set(lines ?? []);
        this.itemsLoading.set(false);
        this.itemsLoadFailed.set(false);
        this.focusLine(focusLineId);
      },
      error: () => {
        this.items.set([]);
        this.itemsLoading.set(false);
        this.itemsLoadFailed.set(true);
        this.toast.error(this.translate.instant('BILLING.ITEMS_LOAD_FAILED'));
      },
    });
    this.itemsRead.add(linesRead);
  }

  /** PR 10 review (QA D2703): why a line is typed by hand on a visit's invoice. */
  newItemReason = signal('');

  /** A visit's invoice: the checkout prices its charges, so a line added by hand says why. */
  addedLineNeedsReason(inv: BillingInvoiceResponse | null): boolean {
    return !!inv?.encounterCode;
  }

  private resetNewItem(): void {
    this.newItemPriceListItemId.set('');
    this.pickedGridPrice.set(undefined);
    this.newItemReason.set('');
    this.newItemDescription.set('');
    this.newItemCategory.set('SERVICE');
    this.newItemQuantity.set(1);
    this.newItemUnitPrice.set(null);
  }

  /**
   * QA D147/D656: only a DRAFT takes line changes; an issued invoice is
   * cancelled and re-issued instead (the server refuses them too).
   */
  canEditLines(inv: BillingInvoiceResponse): boolean {
    return this.canEdit && inv.status === 'DRAFT';
  }

  /** RT-H: why the lines of an invoice no longer change, for someone who could change a draft's. */
  linesLockedKey(inv: BillingInvoiceResponse): string | null {
    if (!this.canEdit || inv.status === 'DRAFT') return null;
    if (inv.status === 'CANCELLED') return 'BILLING.LINES_LOCKED_CANCELLED';
    return Number(inv.amountPaid ?? 0) > 0
      ? 'BILLING.LINES_LOCKED_PAID'
      : 'BILLING.LINES_LOCKED_ISSUED';
  }

  /**
   * RT-H: a row of the list, or the answer to a payment, has no state: nothing is added to it or changed until it has
   * been read, which is asked again here in case the first reading failed.
   */
  private isRead(inv: BillingInvoiceResponse, itsLedgerToo = false): boolean {
    if (inv.state && (!itsLedgerToo || this.adjustmentsOf === inv.state)) return true;
    this.toast.info(this.translate.instant('BILLING.STILL_READING'));
    this.readDetail(inv.id);
    return false;
  }

  /**
   * Review of #1823: the invoice and its lines are two readings. Between them the draft may have been given another
   * patient: nothing is written on a line that is not of the bill on screen; both are read again.
   */
  private isOnThisBill(inv: BillingInvoiceResponse, item: InvoiceItemResponse): boolean {
    if (!this.isRead(inv)) return false;
    if (!inv.billedTo || !item.billedTo || inv.billedTo === item.billedTo) return true;
    this.toast.error(this.translate.instant('BILLING.CHANGED_MEANWHILE'));
    this.closeLineRows();
    this.refreshSelected(inv.id);
    return false;
  }

  addItem(): void {
    const inv = this.selectedInvoice();
    if (!inv || this.itemSaving() || !this.isRead(inv)) return;
    // QA D1089: the button is never dead; the field that is missing or wrong says so.
    const qty = this.newItemQuantity();
    const priceProblem = cfaPriceProblem(this.newItemUnitPrice());
    // QA D1344 (round 29): every wrong field at once, each under its own
    // reason — a quantity of 0 is not "required", it is not above zero.
    const refusals: FieldRefusal[] = [];
    if (this.newItemDescription().trim().length === 0) {
      refusals.push({ id: 'line-desc', message: this.translate.instant('COMMON.FIELD_REQUIRED') });
    }
    const qtyKey = lineQuantityMessageKey(qty);
    if (qtyKey) refusals.push({ id: 'line-qty', message: this.translate.instant(qtyKey) });
    if (priceProblem) {
      refusals.push({
        id: 'line-price',
        message: this.translate.instant(cfaAmountMessageKey(priceProblem, LINE_PRICE_REQUIRED_KEY)),
      });
    }
    const reason = this.newItemReason().trim();
    if ((this.addedLineNeedsReason(inv) || this.newItemOverridesGrid()) && !reason) {
      refusals.push({
        id: 'line-reason',
        message: this.translate.instant(this.newItemReasonRequiredKey(inv)),
      });
    }
    // An unreadable quantity or price ("2,5" in a Firefox or Safari field)
    // reads as empty: it is refused as such, beside the other reasons.
    const lineIds = ['line-desc', 'line-qty', 'line-price', 'line-reason'];
    const lineRefusals = withUnreadableNumbers(
      this.host.nativeElement,
      lineIds,
      refusals,
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    if (lineRefusals.length > 0) {
      refuseFields(this.host.nativeElement, lineRefusals, lineIds);
      return;
    }
    this.itemSaving.set(true);
    this.billingService
      .createInvoiceItem({
        billingInvoiceId: inv.id,
        itemDescription: this.newItemDescription().trim(),
        itemCategory: this.newItemCategory(),
        quantity: this.newItemQuantity() ?? 1,
        unitPrice: this.newItemUnitPrice() ?? 0,
        ...(reason ? { overrideReason: reason } : {}),
        ...(this.newItemPriceListItemId()
          ? { priceListItemId: this.newItemPriceListItemId() }
          : {}),
        seenState: inv.state ?? undefined,
      })
      .subscribe({
        next: () => {
          this.resetNewItem();
          this.toast.success(this.translate.instant('BILLING.ITEM_ADDED'));
          this.refreshSelected(inv.id);
        },
        error: (err: HttpErrorResponse) => this.lineRefused(err, inv.id),
      });
  }

  /* QA D1088: a line posted at zero (the checkout's unpriced charges) is priced in place. */
  editingLineId = signal<string | null>(null);
  editLineQuantity = signal<number | null>(null);
  editLineUnitPrice = signal<number | null>(null);
  /* Billing-money plan PR 3 (D-2): the reason a price-list price is changed on a draft line. */
  editLineOverrideReason = signal('');

  /** A line priced from the price list (overridden or not): its price changes only with a reason. */
  isTariffLine(item: InvoiceItemResponse): boolean {
    return item.tariffUnitPrice !== null && item.tariffUnitPrice !== undefined;
  }

  /** QA D2703: a line standing at 0 F CFA with no price-list price; pricing it by hand asks why. */
  isUnpricedLine(item: InvoiceItemResponse): boolean {
    return !this.isTariffLine(item) && !(Number(item.unitPrice) > 0);
  }

  /** The line's price changes only with a reason: a price-list line, or (QA D2703) an unpriced one. */
  lineNeedsReason(item: InvoiceItemResponse): boolean {
    return (
      this.isTariffLine(item) || this.isUnpricedLine(item) || this.quantityReasonRequired(item)
    );
  }

  /** RT-H: a line the system posted says what was done: its quantity changes only with a reason, like its price. */
  quantityReasonRequired(item: InvoiceItemResponse): boolean {
    const quantity = this.editLineQuantity();
    return (
      item.addedByHand === false &&
      quantity !== null &&
      Number(quantity) !== Number(item.quantity ?? 1)
    );
  }

  /** One field, the reason: what its absence says depends on what changed. */
  private missingReasonKey(item: InvoiceItemResponse): string {
    return this.quantityReasonRequired(item)
      ? 'BILLING.QUANTITY_REASON_REQUIRED'
      : 'BILLING.OVERRIDE_REASON_REQUIRED';
  }

  /** Whether the price now typed overrides the price list, or prices an unpriced line, so a reason is required. */
  overrideReasonRequired(item: InvoiceItemResponse): boolean {
    if (this.quantityReasonRequired(item)) return true;
    const price = this.editLineUnitPrice();
    if (price === null) return false;
    if (this.isUnpricedLine(item)) return Number(price) > 0;
    if (!this.isTariffLine(item)) return false;
    return (
      Number(price) !== Number(item.tariffUnitPrice) && Number(price) !== Number(item.unitPrice)
    );
  }

  /**
   * RT-H: the state of the line each open row (edit, removal) was opened on: the lines may be read again under it, and
   * what was typed was typed over the earlier one. One each: both rows can be open, on two lines.
   */
  private editedLineState: string | null = null;
  private removedLineState: string | null = null;

  startEditLine(item: InvoiceItemResponse): void {
    this.editingLineId.set(item.id);
    this.editedLineState = item.state ?? null;
    this.editLineQuantity.set(item.quantity ?? 1);
    this.editLineUnitPrice.set(Number(item.unitPrice) > 0 ? Number(item.unitPrice) : null);
    // Review #1197 L1: a new override asks a fresh reason; the old one is shown under the line, never re-sent.
    this.editLineOverrideReason.set('');
    // QA D1195 / D1155: the editing row is an appInlineSubForm — it takes the
    // keyboard, keeps Escape to itself (asking first over a changed value) and
    // gives the keyboard back to the line's pencil when it closes.
  }

  cancelEditLine(): void {
    this.editingLineId.set(null);
  }

  canSaveLine(): boolean {
    return (
      !this.itemSaving() &&
      lineQuantityMessageKey(this.editLineQuantity()) === null &&
      cfaPriceProblem(this.editLineUnitPrice()) === null
    );
  }

  saveLine(item: InvoiceItemResponse): void {
    const inv = this.selectedInvoice();
    if (!inv || this.itemSaving() || !this.isOnThisBill(inv, item)) return;
    // QA D1089: the button is never dead; the field that is missing or wrong says so.
    const qtyKey = lineQuantityMessageKey(this.editLineQuantity());
    const priceProblem = cfaPriceProblem(this.editLineUnitPrice());
    const reasonMissing =
      this.overrideReasonRequired(item) && this.editLineOverrideReason().trim() === '';
    const editIds = ['line-edit-qty', 'line-edit-price', 'line-edit-override-reason'];
    // An unreadable quantity or price ("2,5" in a Firefox or Safari field)
    // reads as empty: it is refused as such, beside the other reasons.
    const unreadableKey = 'COMMON.NUMBER_INVALID';
    const unreadable =
      unreadableNumberRefusals(this.host.nativeElement, editIds, unreadableKey).length > 0;
    if (qtyKey || priceProblem || reasonMissing || unreadable) {
      // QA D1296 class (round 28): every wrong field at once, each under its
      // own reason (the price said "required" when only the quantity was).
      // QA D1344 (round 29): a quantity of 0 says it must be above zero.
      const refusals: FieldRefusal[] = [];
      if (qtyKey) {
        refusals.push({ id: 'line-edit-qty', message: this.translate.instant(qtyKey) });
      }
      if (priceProblem) {
        refusals.push({
          id: 'line-edit-price',
          message: this.translate.instant(
            cfaAmountMessageKey(priceProblem, LINE_PRICE_REQUIRED_KEY),
          ),
        });
      }
      if (reasonMissing) {
        refusals.push({
          id: 'line-edit-override-reason',
          message: this.translate.instant(this.missingReasonKey(item)),
        });
      }
      refuseFields(
        this.host.nativeElement,
        withUnreadableNumbers(
          this.host.nativeElement,
          editIds,
          refusals,
          this.translate.instant(unreadableKey),
        ),
        editIds,
      );
      return;
    }
    this.itemSaving.set(true);
    this.billingService
      .updateInvoiceItem(item.id, {
        billingInvoiceId: inv.id,
        itemDescription: item.itemDescription,
        itemCategory: item.itemCategory as InvoiceItemCategory,
        quantity: this.editLineQuantity() ?? 1,
        unitPrice: this.editLineUnitPrice() ?? 0,
        ...(this.lineNeedsReason(item)
          ? { overrideReason: this.editLineOverrideReason().trim() || undefined }
          : {}),
        seenState: this.editedLineState ?? undefined,
      })
      .subscribe({
        next: () => {
          this.editingLineId.set(null);
          this.toast.success(this.translate.instant('BILLING.ITEM_UPDATED'));
          // QA D1343 (round 29): the lines reload (the table leaves under its
          // loading flag), so the keyboard goes back to this line's pencil
          // once it is rendered again, not to the dialog box.
          this.refreshSelected(inv.id, item.id);
        },
        error: (err: HttpErrorResponse) => this.lineRefused(err, inv.id),
      });
  }

  /*
   * Review #1197 M2: a price-list line is removed only with a reason, asked in place.
   * PR 10 review (QA D2703): every line is: an unpriced charge removed, then typed again at
   * another price, left no trace. The reason is kept and the day report lists the removal.
   */
  removingLineId = signal<string | null>(null);
  removeLineReason = signal('');

  cancelRemoveLine(): void {
    this.removingLineId.set(null);
    this.removeLineReason.set('');
  }

  removeItem(item: InvoiceItemResponse): void {
    const inv = this.selectedInvoice();
    if (!inv || this.itemSaving()) return;
    // QA D147: a line deletion is not silent: its reason is asked in the line's own row.
    this.removingLineId.set(item.id);
    this.removedLineState = item.state ?? null;
    this.removeLineReason.set('');
  }

  /** Deletes a price-list line with the reason typed in its row. */
  confirmRemoveTariffLine(item: InvoiceItemResponse): void {
    const reason = this.removeLineReason().trim();
    if (!reason) {
      refuseFields(
        this.host.nativeElement,
        [
          {
            id: 'line-remove-reason',
            message: this.translate.instant('BILLING.LINE_REMOVE_REASON_REQUIRED'),
          },
        ],
        ['line-remove-reason'],
      );
      return;
    }
    this.deleteLine(item, reason);
  }

  private deleteLine(item: InvoiceItemResponse, reason?: string): void {
    const inv = this.selectedInvoice();
    if (!inv || this.itemSaving() || !this.isOnThisBill(inv, item)) return;
    this.itemSaving.set(true);
    this.billingService.deleteInvoiceItem(item.id, this.removedLineState ?? '', reason).subscribe({
      next: () => {
        this.cancelRemoveLine();
        this.toast.success(this.translate.instant('BILLING.ITEM_REMOVED'));
        this.refreshSelected(inv.id);
      },
      error: (err: HttpErrorResponse) => this.lineRefused(err, inv.id),
    });
  }

  /**
   * RT-H: a line write refused because the line or the invoice changed meanwhile (409), or the line is gone (404):
   * the open row closes and the invoice is shown as it is now. Any other refusal leaves what was typed.
   */
  private lineRefused(err: HttpErrorResponse, invoiceId: string): void {
    this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.ITEM_SAVE_FAILED'));
    if (!isStale(err)) {
      this.itemSaving.set(false);
      return;
    }
    this.cancelEditLine();
    this.cancelRemoveLine();
    this.refreshSelected(invoiceId);
  }

  /**
   * Re-read the invoice after a line change: the server recomputed its total. The next line write waits for it: made
   * from the state before, it would be refused.
   */
  private refreshSelected(invoiceId: string, focusLineId?: string): void {
    this.loadItems(invoiceId, focusLineId);
    // Another invoice may be open by now: its own read goes on, and only the row of this one is refreshed.
    if (this.selectedInvoice()?.id === invoiceId) this.detailRead?.unsubscribe();
    this.billingService.getInvoice(invoiceId).subscribe({
      next: (updated) => {
        if (this.selectedInvoice()?.id === updated.id) {
          this.showOpenInvoice(updated);
          this.loadAdjustments(updated.id, updated.state ?? null);
        }
        this.invoices.update((list) => list.map((i) => (i.id === updated.id ? updated : i)));
        this.refreshStats();
        this.applyFilter();
        this.itemSaving.set(false);
        this.focusLine(focusLineId);
      },
      error: () => {
        this.itemSaving.set(false);
        this.focusLine(focusLineId);
        this.toast.error(this.translate.instant('BILLING.LOAD_FAILED'));
      },
    });
  }

  /* ── Payments ledger ── */

  /** The read of the open invoice's payments; a later one replaces it. */
  private paymentsRead?: Subscription;
  private paymentsOf?: string;

  private loadPayments(invoiceId: string): void {
    if (this.selectedInvoice()?.id !== invoiceId) return;
    this.paymentsRead?.unsubscribe();
    this.forgetPaymentsOfAnother(invoiceId);
    this.paymentsLoading.set(true);
    this.paymentsRead = this.billingService.listPayments(invoiceId).subscribe({
      next: (rows) => {
        this.paymentsLoading.set(false);
        if (this.selectedInvoice()?.id !== invoiceId) return;
        this.payments.set(rows ?? []);
        this.paymentsLoadFailed.set(false);
      },
      error: () => {
        this.paymentsLoading.set(false);
        if (this.selectedInvoice()?.id !== invoiceId) return;
        this.payments.set([]);
        this.paymentsLoadFailed.set(true);
      },
    });
  }

  private applyUpdated(updated: BillingInvoiceResponse): void {
    if (this.selectedInvoice()?.id === updated.id) {
      this.detailRead?.unsubscribe();
      this.selectedInvoice.set(updated);
    }
    this.invoices.update((list) => list.map((i) => (i.id === updated.id ? updated : i)));
    this.refreshStats();
    this.applyFilter();
    this.loadPayments(updated.id);
    // The answer of a payment or a discount has no state: the detail is read again for it.
    this.readDetail(updated.id);
  }

  confirmPendingPayment(p: PaymentRow): void {
    const inv = this.selectedInvoice();
    if (!inv || this.paymentActionBusy()) return;
    this.paymentActionBusy.set(true);
    this.billingService.confirmPayment(inv.id, p.id).subscribe({
      next: (updated) => {
        this.paymentActionBusy.set(false);
        this.toast.success(this.translate.instant('BILLING.PAYMENT_CONFIRMED'));
        this.applyUpdated(updated);
      },
      error: (err: HttpErrorResponse) => {
        this.paymentActionBusy.set(false);
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.PAYMENT_FAILED'));
      },
    });
  }

  /**
   * QA D3252 (r70): the payments with a reversal asked for or approved and not yet handed back. « Contre-passer »
   * stayed on them and the server answered 409 « …attend déjà une approbation ».
   */
  readonly pendingReversals = signal<ReadonlySet<string>>(new Set<string>());

  refundsLoaded(rows: InvoiceRefund[]): void {
    this.pendingReversals.set(
      new Set(
        rows
          .filter(
            (r) => !!r.reversedPaymentId && (r.status === 'REQUESTED' || r.status === 'APPROVED'),
          )
          .map((r) => r.reversedPaymentId as string),
      ),
    );
  }

  openReversal(p: PaymentRow, mode: 'reverse' | 'reject'): void {
    this.reversingPayment.set(p);
    this.reversalMode.set(mode);
    this.reversalReason.set('');
  }

  closeReversal(): void {
    this.reversingPayment.set(null);
  }

  submitReversal(): void {
    const inv = this.selectedInvoice();
    const p = this.reversingPayment();
    const reason = this.reversalReason().trim();
    if (!inv || !p || this.paymentActionBusy()) return;
    if (!reason) {
      // QA D1069: the button is never dead; the reason is asked for where it is typed.
      refuseFields(
        this.host.nativeElement,
        ['reversal-reason'],
        ['reversal-reason'],
        this.translate.instant('BILLING.REVERSAL_REASON_REQUIRED'),
      );
      return;
    }
    this.paymentActionBusy.set(true);
    const reversing = this.reversalMode() === 'reverse';
    const op = reversing
      ? this.billingService.reversePayment(inv.id, p.id, reason)
      : this.billingService.rejectPayment(inv.id, p.id, reason);
    op.subscribe({
      next: (updated) => {
        this.paymentActionBusy.set(false);
        // QA D2702: a reversal is only asked for here; another manager approves it, then the money is handed
        // back from the refunds section, and only then does the payment count as reversed.
        this.toast.success(
          this.translate.instant(
            reversing ? 'BILLING.PAYMENT_REVERSAL_REQUESTED' : 'BILLING.PAYMENT_REJECTED',
          ),
        );
        if (reversing) {
          this.pendingReversals.set(new Set([...this.pendingReversals(), p.id]));
        }
        this.closeReversal();
        this.applyUpdated(updated);
      },
      error: (err: HttpErrorResponse) => {
        this.paymentActionBusy.set(false);
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.PAYMENT_FAILED'));
      },
    });
  }

  /** QA D1009: each receipt keeps its own number ("…-R2") instead of sharing one name. */
  downloadReceipt(p: PaymentRow): void {
    const inv = this.selectedInvoice();
    if (!inv) return;
    this.billingService.getReceiptPdf(inv.id, p.id).subscribe({
      next: (res) =>
        saveResponse(
          res,
          `receipt-${inv.invoiceNumber}-${(p.paymentDate ?? '').substring(0, 10)}.pdf`,
        ),
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.PDF_FAILED')),
    });
  }

  /** QA D1009: the invoice PDF is named by its number, not its database id. */
  downloadPdf(inv: BillingInvoiceResponse): void {
    this.billingService.getInvoicePdf(inv.id).subscribe({
      next: (res) => saveResponse(res, `invoice-${inv.invoiceNumber}.pdf`),
      error: (err: unknown) =>
        this.toast.error(refusalReason(err) ?? this.translate.instant('BILLING.PDF_FAILED')),
    });
  }

  /* ── Email ── */

  openEmail(inv: BillingInvoiceResponse): void {
    this.emailInv.set(inv);
    // QA D4222 (round 81): the patient's address is not typed in before the
    // server says a send to it would go through. It used to be pre-filled
    // even when it was unverified, so the default action always failed.
    this.emailTo.set('');
    this.emailCc.set('');
    this.emailMessage.set('');
    this.emailReason.set('');
    this.emailAttachPdf.set(true);
    this.emailOptions.set(null);
    this.emailOptionsLoading.set(true);
    this.showEmailModal.set(true);
    this.billingService.emailRecipients(inv.id).subscribe({
      next: (options) => {
        if (this.emailInv()?.id !== inv.id) return;
        this.emailOptions.set(options);
        this.emailOptionsLoading.set(false);
        if (options.patient?.usable && !this.emailTo().trim()) {
          this.emailTo.set(options.patient.address);
        }
      },
      error: () => {
        if (this.emailInv()?.id !== inv.id) return;
        this.emailOptionsLoading.set(false);
      },
    });
  }

  /** QA D4223: whether an address on file is already among the recipients. */
  emailHasRecipient(address: string): boolean {
    const wanted = normalisedEmail(address);
    return [...emailAddresses(this.emailTo()), ...emailAddresses(this.emailCc())].some(
      (a) => normalisedEmail(a) === wanted,
    );
  }

  /** QA D4223: adds an address on file to « À », or takes it back out of « À » and « Cc ». */
  toggleEmailRecipient(address: string): void {
    const wanted = normalisedEmail(address);
    if (this.emailHasRecipient(address)) {
      const without = (value: string) =>
        emailAddresses(value)
          .filter((a) => normalisedEmail(a) !== wanted)
          .join(', ');
      this.emailTo.set(without(this.emailTo()));
      this.emailCc.set(without(this.emailCc()));
      return;
    }
    const to = emailAddresses(this.emailTo());
    this.emailTo.set([...to, address].join(', '));
  }

  closeEmail(): void {
    this.showEmailModal.set(false);
    this.emailInv.set(null);
  }

  sendEmail(): void {
    const inv = this.emailInv();
    if (!inv) return;
    const to = emailAddresses(this.emailTo());
    const cc = emailAddresses(this.emailCc());
    const badTo = invalidEmailAddresses(to);
    const badCc = invalidEmailAddresses(cc);
    const malformed = badTo.length > 0 || badCc.length > 0;
    // QA D4223 (round 81): the blank fields of one press are named together:
    // no recipient, and no reason for an address that is on no file. The
    // reason is asked once the addresses are well formed: a mistyped address
    // is corrected first (below), not explained.
    const reason = this.emailReason().trim();
    const blank: { id: string; message: string }[] = [];
    if (to.length === 0) {
      blank.push({ id: EMAIL_TO_ID, message: this.translate.instant('BILLING.EMAIL_TO_REQUIRED') });
    }
    if (!malformed && this.emailOffFile().length > 0 && !reason) {
      blank.push({
        id: EMAIL_REASON_ID,
        message: this.translate.instant('BILLING.EMAIL_REASON_REQUIRED', {
          addresses: this.emailOffFile().join(', '),
        }),
      });
    }
    if (blank.length > 0) {
      this.refuseEmail(
        blank.map((b) => b.id),
        joinReasons(blank.map((b) => b.message)) ?? '',
      );
      return;
    }
    // QA D1179: a malformed address is refused on its field, in the reader's
    // language, before anything is sent (the server answered in raw Jakarta text).
    if (malformed) {
      this.refuseEmail(
        [...(badTo.length > 0 ? [EMAIL_TO_ID] : []), ...(badCc.length > 0 ? [EMAIL_CC_ID] : [])],
        this.translate.instant('BILLING.EMAIL_ADDRESS_INVALID', {
          addresses: [...badTo, ...badCc].join(', '),
        }),
      );
      return;
    }
    const options = this.emailOptions();
    // QA D4222: the patient's own address, when a send to it is sure to be
    // refused, is refused here with the server's reason (unverified, or
    // e-mails turned off), before anything is sent.
    const own = options?.patient;
    if (own && !own.usable && this.emailHasRecipient(own.address)) {
      this.refuseEmail(
        [EMAIL_TO_ID],
        own.refusalMessage ?? this.translate.instant('BILLING.EMAIL_PATIENT_REFUSED'),
      );
      return;
    }
    if (options && this.emailRecipientCount() > options.maxRecipients) {
      this.refuseEmail(
        [EMAIL_TO_ID],
        this.translate.instant('BILLING.EMAIL_TOO_MANY', { max: options.maxRecipients }),
      );
      return;
    }
    refuseFields(this.host.nativeElement, [], EMAIL_FIELD_IDS, '');
    this.emailSending.set(true);
    this.billingService
      .emailInvoice(inv.id, {
        to,
        cc: cc.length ? cc : undefined,
        message: this.emailMessage().trim() || undefined,
        locale: this.translate.getCurrentLang() || 'fr',
        attachPdf: this.emailAttachPdf(),
        // Sent only for an address on no file (or when the list on file could
        // not be read and the clerk typed one): the server ignores it otherwise.
        reason: reason && (this.emailOffFile().length > 0 || !options) ? reason : undefined,
      })
      .subscribe({
        next: () => {
          this.emailSending.set(false);
          this.toast.success(this.translate.instant('BILLING.EMAIL_SENT'));
          this.closeEmail();
        },
        error: (err: HttpErrorResponse) => {
          this.emailSending.set(false);
          this.toast.error(
            err.status === 503
              ? this.translate.instant('BILLING.EMAIL_UNAVAILABLE')
              : (refusalReason(err) ?? this.translate.instant('BILLING.EMAIL_FAILED')),
          );
        },
      });
  }

  /** QA D1072 / D1179: the refused address field is marked and focused; the toast says it too. */
  private refuseEmail(fields: string[], message: string): void {
    refuseFields(this.host.nativeElement, fields, EMAIL_FIELD_IDS, message);
    this.toast.error(message);
  }

  /* ── Payment ── */

  canPayInvoice(inv: BillingInvoiceResponse): boolean {
    return (
      this.canRecordStaffPayment &&
      (inv.status === 'SENT' || inv.status === 'PARTIALLY_PAID') &&
      (inv.balanceDue ?? 0) > 0
    );
  }

  /** QA D634: what the patient declared on the open invoice and staff have not confirmed yet. */
  paymentPending = signal(0);

  openPayment(inv: BillingInvoiceResponse): void {
    this.paymentKey = newPaymentRequestKey();
    this.paymentInv.set(inv);
    this.paymentAmount.set(inv.balanceDue ?? null);
    this.paymentPending.set(0);
    this.paymentMethod.set('CASH');
    this.paymentReference.set('');
    this.paymentOperator.set(null);
    this.showPaymentModal.set(true);
    // QA D634: the modal prefilled the whole balance and said nothing of a
    // pending patient declaration, so the cashier took the money twice once
    // the declaration was confirmed. The prefill leaves the declared part out.
    this.billingService.listPayments(inv.id).subscribe({
      next: (rows) => {
        if (this.paymentInv()?.id !== inv.id) return;
        // QA D1321: the same rule as the desk's pay-collect (shared/payment-prefill).
        const pending = pendingDeclared(rows);
        this.paymentPending.set(pending);
        if (pending > 0 && this.paymentAmount() === (inv.balanceDue ?? null)) {
          this.paymentAmount.set(amountStillDue(inv.balanceDue, pending));
        }
      },
      error: () => this.paymentPending.set(0),
    });
  }

  /** QA D2704: the open dialog's « Solde dû » re-read from the server (another tab may have paid since). */
  private refreshPaymentBalance(invoiceId: string): void {
    this.billingService.getInvoice(invoiceId).subscribe({
      next: (fresh) => {
        if (this.paymentInv()?.id !== invoiceId) return;
        this.paymentInv.set(fresh);
        this.invoices.update((list) => list.map((i) => (i.id === fresh.id ? fresh : i)));
      },
      error: () => undefined,
    });
  }

  /** QA D1007: the server refuses these methods without a transaction reference. */
  paymentReferenceRequired(): boolean {
    return ['MOBILE_MONEY', 'BANK_TRANSFER'].includes(this.paymentMethod());
  }

  closePayment(): void {
    this.showPaymentModal.set(false);
    this.paymentInv.set(null);
  }

  recordPayment(confirmDuplicate = false): void {
    const inv = this.paymentInv();
    const amount = this.paymentAmount();
    if (!inv) return;
    // QA D1306 class (round 28): a refusal was a toast only, one field per
    // press. Every refused field is now marked at once, each under its own
    // reason, focused, and named in the toast.
    // An unreadable amount ("1 500,5" in a Firefox or Safari field) reads as
    // empty: it is refused as such, not as an amount left out.
    const refusals = withUnreadableNumbers(
      this.host.nativeElement,
      PAYMENT_FIELD_IDS,
      this.paymentRefusals(inv, amount),
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    if (refusals.length > 0) {
      refuseFields(this.host.nativeElement, refusals, PAYMENT_FIELD_IDS);
      this.toast.error(joinReasons(refusals.map((r) => r.message)) ?? '');
      return;
    }
    // A field fixed since the last press loses its mark.
    refuseFields(this.host.nativeElement, [], PAYMENT_FIELD_IDS);
    if (amount === null) return; // refused above; narrows the type
    const reference = this.paymentReference().trim();
    this.paymentSaving.set(true);
    const operator = isMobileMoney(this.paymentMethod()) ? this.paymentOperator() : null;
    const key = this.paymentKey;
    const payment = {
      amount,
      method: this.paymentMethod(),
      reference: reference || undefined,
      ...(operator ? { mobileMoneyOperator: operator } : {}),
      ...(key ? { clientRequestId: key } : {}),
      ...(confirmDuplicate ? { confirmDuplicate: true } : {}),
    };
    this.billingService
      .recordPayment(inv.id, payment)
      .pipe(retryPaymentWithSameKey(key))
      .subscribe({
        next: (updated) => {
          this.paymentSaving.set(false);
          this.toast.success(this.translate.instant('BILLING.PAYMENT_RECORDED'));
          this.closePayment();
          this.invoices.update((list) => list.map((i) => (i.id === updated.id ? updated : i)));
          this.refreshStats();
          this.applyFilter();
          if (this.selectedInvoice()?.id === updated.id) {
            this.selectedInvoice.set(updated);
            this.loadPayments(updated.id);
            this.readDetail(updated.id);
          }
        },
        error: (err: HttpErrorResponse) => {
          this.paymentSaving.set(false);
          // QA D2704: the same amount, method and reference were just recorded on this invoice (another tab,
          // another dialog). Recorded again only on the cashier's word; the balance shown is re-read first.
          const duplicate = serverFieldErrors(err).get(DUPLICATE_PAYMENT_FIELD);
          if (duplicate) {
            this.refreshPaymentBalance(inv.id);
            void this.confirmService
              .ask({ titleKey: 'BILLING.PAYMENT_DUPLICATE_CONFIRM', message: duplicate })
              .then((confirmed) => {
                if (confirmed) this.recordPayment(true);
              });
            return;
          }
          if (paymentOutcomeUnknown(err)) {
            // QA D2430: no answer is not a failure. The dialog stays open with the same key, so pressing
            // again cannot take the money twice; the list below is re-read to show what the server holds.
            this.toast.warning(this.translate.instant(PAYMENT_OUTCOME_UNKNOWN_KEY));
          } else {
            this.toast.error(
              refusalReason(err) ?? this.translate.instant('BILLING.PAYMENT_FAILED'),
            );
          }
          // QA D1466: a refusal may have credited the copay: the row must say what stands now.
          this.reloadInvoicesAfterChange(this.page());
          if (this.selectedInvoice()?.id === inv.id) this.loadPayments(inv.id);
        },
      });
  }

  /** The payment form's refused fields, each with its reason (empty: it may be sent). */
  private paymentRefusals(inv: BillingInvoiceResponse, amount: number | null): FieldRefusal[] {
    const refusals: FieldRefusal[] = [];
    // QA D184 / D1089: an amount first, then whole francs (francs CFA have no cents).
    const amountProblem = cfaAmountProblem(amount);
    if (amountProblem || amount === null) {
      refusals.push({
        id: 'payment-amount',
        message: this.translate.instant(
          cfaAmountMessageKey(amountProblem ?? 'required', CFA_AMOUNT_REQUIRED_KEY),
        ),
      });
    } else if (amount > (inv.balanceDue ?? 0)) {
      refusals.push({
        id: 'payment-amount',
        message: this.translate.instant('BILLING.PAYMENT_EXCEEDS_BALANCE'),
      });
    }
    if (isMobileMoney(this.paymentMethod()) && !this.paymentOperator()) {
      refusals.push({
        id: 'payment-operator',
        message: this.translate.instant('MOBILE_MONEY.OPERATOR_REQUIRED'),
      });
    }
    if (this.paymentReferenceRequired() && !this.paymentReference().trim()) {
      refusals.push({
        id: 'payment-reference',
        message: this.translate.instant('BILLING.PAYMENT_REFERENCE_REQUIRED'),
      });
    } else if (containsCardNumber(this.paymentReference())) {
      // Owner decision D-15: never a card number (the server refuses it too).
      refusals.push({
        id: 'payment-reference',
        message: this.translate.instant('MOBILE_MONEY.CARD_NUMBER_REFUSED'),
      });
    }
    return refusals;
  }

  getStatusClass(status: string): string {
    switch (status) {
      case 'PAID':
        return 'status-badge status-paid';
      case 'DRAFT':
        return 'status-badge status-pending';
      case 'SENT':
        return 'status-badge status-pending';
      case 'PARTIALLY_PAID':
        return 'status-badge status-partial';
      case 'CANCELLED':
        return 'status-badge status-cancelled';
      // QA r129 B-07: nobody paid it: the neutral grey, not the green of a paid invoice.
      case 'FULLY_CREDITED':
        return 'status-badge status-cancelled';
      default:
        return 'status-badge';
    }
  }

  /** A local calendar day as yyyy-MM-dd, the value an input[type=date] takes. */
  private isoDay(day: Date): string {
    const mm = String(day.getMonth() + 1).padStart(2, '0');
    const dd = String(day.getDate()).padStart(2, '0');
    return `${day.getFullYear()}-${mm}-${dd}`;
  }

  formatCurrency(amount: number): string {
    // QA D621: "4 000 F CFA" in every language, not XOF / F CFA4,000.
    return formatCfa(amount);
  }

  /**
   * QA r117 (RT-H Low 5): an amount as its figure (with the no-break space that follows it) and
   * its unit, so the list can put a break opportunity between the two and nowhere else. Joined,
   * the two are the text of {@link formatCurrency}.
   */
  amountParts(amount: number): readonly [string, string] {
    const text = this.formatCurrency(amount);
    const unit = text.indexOf('\u00a0F\u00a0CFA');
    return unit < 0 ? [text, ''] : [text.slice(0, unit + 1), text.slice(unit + 1)];
  }
}
