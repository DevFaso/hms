package com.example.hms.controller;

import com.example.hms.security.chart.RestrictedChartPolicy;
import com.example.hms.payload.dto.BillingInvoiceRequestDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.BillingInvoiceSearchRequest;
import com.example.hms.payload.dto.EmailInvoiceRequest;
import com.example.hms.service.BillingInvoiceService;
import com.example.hms.service.InvoiceEmailService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.HtmlUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static com.example.hms.config.SecurityConstants.*;

@RestController
@RequestMapping("/billing-invoices")
@Tag(name = "Billing Invoice Management", description = "APIs for managing billing invoices")
@RequiredArgsConstructor
@RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.NONE,
    reason = "billing: what is owed and paid, read by the till and the accountant")
public class BillingInvoiceController {

    private static final String STATUS = "status";

    private final BillingInvoiceService invoiceService;
    private final MessageSource messageSource;
    private final InvoiceEmailService invoiceEmailService;
    private final com.example.hms.controller.support.ControllerAuthUtils authUtils;

    @PostMapping
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST','ACCOUNTANT')")
    @Operation(summary = "Create Billing Invoice")
    public ResponseEntity<BillingInvoiceResponseDTO> createInvoice(
        // QA D1300: the create-only patient is checked with the other fields, in one refusal.
        @org.springframework.validation.annotation.Validated({jakarta.validation.groups.Default.class,
            com.example.hms.validation.OnCreate.class}) @RequestBody BillingInvoiceRequestDTO dto,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return new ResponseEntity<>(invoiceService.createInvoice(dto, locale), HttpStatus.CREATED);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "Get Billing Invoice by ID")
    public ResponseEntity<BillingInvoiceResponseDTO> getInvoiceById(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(invoiceService.getInvoiceById(id, locale));
    }

    @GetMapping("/{id}/pdf")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "Download Billing Invoice as PDF")
    public ResponseEntity<byte[]> downloadInvoicePdf(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        var pdf = invoiceService.getInvoicePdf(id, locale);
        byte[] content = pdf.content();
        String filename = "invoice-" + pdf.suggestedFilename() + ".pdf";

        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(filename).build().toString())
            .contentLength(content.length)
            .body(content);
    }

    @GetMapping("/patient/{patientId}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST','ROLE_DOCTOR')")
    @Operation(summary = "Get Invoices by Patient ID (paginated)")
    public ResponseEntity<Page<BillingInvoiceResponseDTO>> getInvoicesByPatientId(
        @PathVariable UUID patientId,
        Pageable pageable,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(invoiceService.getInvoicesByPatientId(patientId, pageable, locale));
    }

    @GetMapping("/hospital/{hospitalId}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT')")
    @Operation(summary = "Get Invoices by Hospital ID (paginated)")
    public ResponseEntity<Page<BillingInvoiceResponseDTO>> getInvoicesByHospitalId(
        @PathVariable UUID hospitalId,
        Pageable pageable,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(invoiceService.getInvoicesByHospitalId(hospitalId, pageable, locale));
    }

    @GetMapping("/overdue")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT')")
    @Operation(summary = "Get Overdue Invoices")
    public ResponseEntity<List<BillingInvoiceResponseDTO>> getOverdueInvoices(
        @RequestParam(name = "referenceDate", required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate referenceDate,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(invoiceService.getOverdueInvoices(
            referenceDate != null ? referenceDate : LocalDate.now(), locale));
    }

    @PutMapping("/{id}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST')")
    @Operation(summary = "Update Billing Invoice")
    public ResponseEntity<BillingInvoiceResponseDTO> updateInvoice(
        @PathVariable UUID id,
        @Valid @RequestBody BillingInvoiceRequestDTO dto,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        com.example.hms.service.billing.InvoiceState.requireSent(dto.getSeenState());
        return ResponseEntity.ok(invoiceService.updateInvoice(id, dto, locale));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN')")
    @Operation(summary = "Delete Billing Invoice")
    public ResponseEntity<String> deleteInvoice(
        @PathVariable UUID id,
        // RT-H: the state the draft was shown with; a delete with none, or an older one, is refused (409).
        @RequestParam(name = "seenState", required = false) String seenState,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        com.example.hms.service.billing.InvoiceState.requireSent(seenState);
        invoiceService.deleteInvoice(id, seenState, locale);
        String rawMessage = messageSource.getMessage("billinginvoice.deleted", new Object[]{id}, locale);
        String safeMessage = HtmlUtils.htmlEscape(rawMessage, "UTF-8"); // QA D646: accents stay letters, not entities
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8"))
                .body(safeMessage);
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "Billing KPIs over every invoice in scope")
    public ResponseEntity<com.example.hms.payload.dto.BillingSummaryDTO> summary(
        @RequestParam(name = "fromDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
        @RequestParam(name = "toDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        // QA D1059: the tiles follow the list's date filter; no filter, every invoice in scope.
        if (fromDate == null && toDate == null) {
            return ResponseEntity.ok(invoiceService.summarize(locale));
        }
        return ResponseEntity.ok(invoiceService.summarize(fromDate, toDate, locale));
    }

    @GetMapping("/cash-closing")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "The signed-in cashier's daily cash closing (QA D1059)")
    public ResponseEntity<com.example.hms.payload.dto.CashClosingDTO> cashClosing(
        @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(invoiceService.cashClosing(date, locale));
    }

    @com.example.hms.security.ReadsOnly("a filtered search of invoices, under POST for its body")
    @PostMapping("/search")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "Search Billing Invoices")
    public ResponseEntity<Page<BillingInvoiceResponseDTO>> searchInvoices(
        @RequestBody(required = false) BillingInvoiceSearchRequest searchRequest,
        Pageable pageable,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(invoiceService.searchInvoices(searchRequest, pageable, locale));
    }

    // PR 10 review: never the platform super-admin: a payment lands in the cashier's till, and theirs could not be
    // closed. The service refuses anyone who holds no till at the hospital (CashSessionService.stamp).
    @PostMapping("/{invoiceId}/payments")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST',"
        + "'ACCOUNTANT','RECEPTIONIST')")
    @Operation(summary = "Record a payment on an invoice")
    public ResponseEntity<BillingInvoiceResponseDTO> recordStaffPayment(
        @PathVariable UUID invoiceId,
        @Valid @RequestBody com.example.hms.payload.dto.StaffPaymentRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale,
        org.springframework.security.core.Authentication authentication) {
        UUID recordedBy = authUtils.resolveUserId(authentication).orElse(null);
        return ResponseEntity.ok(invoiceService.recordStaffPayment(invoiceId, request, recordedBy, locale));
    }

    /** QA D974: billing lowers an issued invoice with a reason; the front desk cannot. */
    @PostMapping("/{invoiceId}/adjustments")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST')")
    @Operation(summary = "Discount, waive or credit part of an issued invoice")
    public ResponseEntity<BillingInvoiceResponseDTO> addAdjustment(
        @PathVariable UUID invoiceId,
        @Valid @RequestBody com.example.hms.payload.dto.InvoiceAdjustmentRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale,
        org.springframework.security.core.Authentication authentication) {
        UUID staffId = authUtils.resolveUserId(authentication).orElse(null);
        com.example.hms.service.billing.InvoiceState.requireSent(request.getSeenState());
        return ResponseEntity.ok(invoiceService.addAdjustment(invoiceId, request, staffId, locale));
    }

    /**
     * QA D1105: billing undoes a mistaken discount, waiver or credit note,
     * with a reason; the money received (a folded copay) stays as it is.
     */
    @PostMapping("/{invoiceId}/adjustments/{adjustmentId}/reverse")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST')")
    @Operation(summary = "Reverse a discount, waiver or credit note of an invoice")
    public ResponseEntity<BillingInvoiceResponseDTO> reverseAdjustment(
        @PathVariable UUID invoiceId,
        @PathVariable UUID adjustmentId,
        @Valid @RequestBody com.example.hms.payload.dto.AdjustmentReversalRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale,
        org.springframework.security.core.Authentication authentication) {
        UUID staffId = authUtils.resolveUserId(authentication).orElse(null);
        return ResponseEntity.ok(invoiceService.reverseAdjustment(invoiceId, adjustmentId, request.reason(), staffId,
            locale));
    }

    @GetMapping("/{invoiceId}/adjustments")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "List the discounts, waivers and credit notes of an invoice")
    public ResponseEntity<java.util.List<com.example.hms.payload.dto.InvoiceAdjustmentResponseDTO>> listAdjustments(
        @PathVariable UUID invoiceId) {
        return ResponseEntity.ok(invoiceService.listAdjustments(invoiceId));
    }

    @GetMapping("/{invoiceId}/payments")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "List the payments recorded on an invoice")
    public ResponseEntity<List<com.example.hms.payload.dto.PaymentTransactionResponseDTO>> listPayments(
        @PathVariable UUID invoiceId) {
        return ResponseEntity.ok(invoiceService.listPayments(invoiceId));
    }

    /** QA D140: a cashier confirms a payment a patient declared; only then is it counted. */
    @PostMapping("/{invoiceId}/payments/{paymentId}/confirm")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST',"
        + "'ACCOUNTANT','RECEPTIONIST')")
    @Operation(summary = "Confirm a pending payment")
    public ResponseEntity<BillingInvoiceResponseDTO> confirmPayment(
        @PathVariable UUID invoiceId,
        @PathVariable UUID paymentId,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale,
        org.springframework.security.core.Authentication authentication) {
        UUID staffId = authUtils.resolveUserId(authentication).orElse(null);
        return ResponseEntity.ok(invoiceService.confirmPayment(invoiceId, paymentId, staffId, locale));
    }

    /** QA D140: a cashier refuses a payment a patient declared, with a reason. */
    @PostMapping("/{invoiceId}/payments/{paymentId}/reject")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST',"
        + "'ACCOUNTANT','RECEPTIONIST')")
    @Operation(summary = "Reject a pending payment")
    public ResponseEntity<BillingInvoiceResponseDTO> rejectPayment(
        @PathVariable UUID invoiceId,
        @PathVariable UUID paymentId,
        @Valid @RequestBody com.example.hms.payload.dto.PaymentReasonRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale,
        org.springframework.security.core.Authentication authentication) {
        UUID staffId = authUtils.resolveUserId(authentication).orElse(null);
        return ResponseEntity.ok(invoiceService.rejectPayment(invoiceId, paymentId, request.reason(), staffId, locale));
    }

    /** QA D142: billing staff reverse (refund) a confirmed payment, with a reason. */
    @PostMapping("/{invoiceId}/payments/{paymentId}/reverse")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST','ACCOUNTANT')")
    @Operation(summary = "Reverse a confirmed payment")
    public ResponseEntity<BillingInvoiceResponseDTO> reversePayment(
        @PathVariable UUID invoiceId,
        @PathVariable UUID paymentId,
        @Valid @RequestBody com.example.hms.payload.dto.PaymentReasonRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale,
        org.springframework.security.core.Authentication authentication) {
        UUID staffId = authUtils.resolveUserId(authentication).orElse(null);
        return ResponseEntity.ok(invoiceService.reversePayment(invoiceId, paymentId, request.reason(), staffId, locale));
    }

    /** QA D141: a receipt for one confirmed payment. */
    @GetMapping("/{invoiceId}/payments/{paymentId}/receipt")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "Download a payment receipt as PDF")
    public ResponseEntity<byte[]> downloadReceiptPdf(
        @PathVariable UUID invoiceId,
        @PathVariable UUID paymentId,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        var pdf = invoiceService.getPaymentReceiptPdf(invoiceId, paymentId, locale);
        byte[] content = pdf.content();
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(pdf.suggestedFilename() + ".pdf").build().toString())
            .contentLength(content.length)
            .body(content);
    }

    /**
     * QA D4222 / D4223 (round 81): the addresses on file an invoice may be mailed to, and whether the patient's
     * own would be refused. Same roles and same hospital scope as the send itself.
     */
    @GetMapping("/{id}/email-recipients")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST')")
    @Operation(summary = "Addresses on file a billing invoice may be e-mailed to")
    public ResponseEntity<com.example.hms.payload.dto.billing.InvoiceMailRecipientOptionsDTO> emailRecipients(
        @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(invoiceEmailService.recipientOptions(id));
    }

    @PostMapping("/{id}/email")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST')")
    @Operation(summary = "Email Billing Invoice")
    public ResponseEntity<Map<String, Object>> emailInvoice(
        @PathVariable UUID id,
        @Valid @RequestBody EmailInvoiceRequest request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        try {
            invoiceEmailService.emailInvoice(id, request);
            return ResponseEntity.ok(Map.of(STATUS, "SENT", "sentAt", java.time.OffsetDateTime.now()));
        } catch (org.springframework.mail.MailException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of(STATUS, "FAILED", "error", com.example.hms.utility.MessageUtil.resolve("response.mail.unavailable")));
        }
        // QA D755: a 404 (unknown or another hospital's invoice) or a refused
        // draft goes to the global handler; it was turned into a 500 here.
    }
}
