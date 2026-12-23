package com.example.hms.controller;

import com.example.hms.payload.dto.InvoiceItemResponseDTO;
import com.example.hms.payload.dto.billing.CancelledOrderRemovalDTO;
import com.example.hms.service.billing.CancelledOrderBilling;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * QA R116-P2-01: what the cancellation of an order did to the bills. Read-only: the lines an invoice lost because
 * their order was cancelled (shown on the invoice to whoever reads its lines), and the issued lines of cancelled
 * orders still waiting for a credit note (for billing).
 */
@RestController
@RequestMapping("/invoice-items/order-cancellations")
@Tag(name = "Invoice Item Management", description = "APIs for managing invoice items")
@RequiredArgsConstructor
public class CancelledOrderLineController {

    private final CancelledOrderBilling cancelledOrderBilling;

    @GetMapping("/invoice/{invoiceId}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT','ROLE_RECEPTIONIST')")
    @Operation(summary = "Lines an invoice lost because their order was cancelled")
    public ResponseEntity<List<CancelledOrderRemovalDTO>> removalsOfInvoice(@PathVariable UUID invoiceId) {
        return ResponseEntity.ok(cancelledOrderBilling.removalsOf(invoiceId));
    }

    @GetMapping("/to-credit")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT')")
    @Operation(summary = "Issued lines of cancelled orders waiting for a credit note")
    public ResponseEntity<List<InvoiceItemResponseDTO>> linesToCredit() {
        return ResponseEntity.ok(cancelledOrderBilling.linesToCredit());
    }
}
