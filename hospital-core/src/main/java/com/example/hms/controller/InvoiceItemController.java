package com.example.hms.controller;

import com.example.hms.payload.dto.InvoiceItemRequestDTO;
import com.example.hms.payload.dto.InvoiceItemResponseDTO;
import com.example.hms.service.InvoiceItemService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/invoice-items")
@Tag(name = "Invoice Item Management", description = "APIs for managing invoice items")
@RequiredArgsConstructor
public class InvoiceItemController {

    private final InvoiceItemService invoiceItemService;
    private final MessageSource messageSource;

    @PostMapping
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST')")
    @Operation(summary = "Create Invoice Item")
    public ResponseEntity<InvoiceItemResponseDTO> createInvoiceItem(
        // QA D1300: the create-only invoice is checked with the other fields, in one refusal.
        @org.springframework.validation.annotation.Validated({jakarta.validation.groups.Default.class,
            com.example.hms.validation.OnCreate.class}) @RequestBody InvoiceItemRequestDTO dto,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        com.example.hms.service.billing.InvoiceState.requireSent(dto.getSeenState());
        return new ResponseEntity<>(invoiceItemService.createInvoiceItem(dto, locale), HttpStatus.CREATED);
    }

    /**
     * Review of #1338 (QA D3980): the grid price of a price-list item for a line typed on this draft, on the
     * invoice's service date (what the create checks against). The writers of a line only.
     */
    @GetMapping("/grid-price")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST')")
    @Operation(summary = "Grid price of a price-list item on a draft invoice's service date")
    public ResponseEntity<com.example.hms.payload.dto.billing.InvoiceLineGridPriceDTO> gridPrice(
        @org.springframework.web.bind.annotation.RequestParam UUID billingInvoiceId,
        @org.springframework.web.bind.annotation.RequestParam UUID priceListItemId) {
        return ResponseEntity.ok(invoiceItemService.gridPrice(billingInvoiceId, priceListItemId));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "Get Invoice Item by ID")
    public ResponseEntity<InvoiceItemResponseDTO> getInvoiceItemById(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(invoiceItemService.getInvoiceItemById(id, locale));
    }

    @GetMapping("/invoice/{invoiceId}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "Get Items by Invoice ID")
    public ResponseEntity<List<InvoiceItemResponseDTO>> getItemsByInvoiceId(
        @PathVariable UUID invoiceId,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(invoiceItemService.getItemsByInvoiceId(invoiceId, locale));
    }

    @PutMapping("/{id}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST')")
    @Operation(summary = "Update Invoice Item")
    public ResponseEntity<InvoiceItemResponseDTO> updateInvoiceItem(
        @PathVariable UUID id,
        @Valid @RequestBody InvoiceItemRequestDTO dto,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        com.example.hms.service.billing.InvoiceState.requireSent(dto.getSeenState());
        return ResponseEntity.ok(invoiceItemService.updateInvoiceItem(id, dto, locale));
    }

    @DeleteMapping("/{id}")
    // QA D72: the billing specialist who adds a line can take a wrong one off.
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','BILLING_SPECIALIST')")
    @Operation(summary = "Delete Invoice Item")
    public ResponseEntity<Object> deleteInvoiceItem(
        @PathVariable UUID id,
        // Billing-money plan PR 3 (review #1197 M2): required to delete a line priced from the price list.
        @org.springframework.web.bind.annotation.RequestParam(name = "reason", required = false) String reason,
        // RT-H: the state the line was shown with; a removal with none, or an older one, is refused (409).
        @org.springframework.web.bind.annotation.RequestParam(name = "seenState", required = false) String seenState,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        com.example.hms.service.billing.InvoiceState.requireSent(seenState);
        invoiceItemService.deleteInvoiceItem(id, reason, seenState, locale);
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType(org.springframework.http.MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8"))
                .body(org.springframework.web.util.HtmlUtils.htmlEscape(
                        messageSource.getMessage("invoiceitem.deleted", new Object[]{id}, locale), "UTF-8"));
    }
}
