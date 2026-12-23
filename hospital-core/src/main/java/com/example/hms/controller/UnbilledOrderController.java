package com.example.hms.controller;

import com.example.hms.payload.dto.OrderChargeSetAsideRequestDTO;
import com.example.hms.payload.dto.UnbilledOrderDTO;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.billing.BillableOrderType;
import com.example.hms.service.billing.OrderChargeService;
import com.example.hms.security.chart.RestrictedChartPolicy;
import com.example.hms.utility.RoleValidator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * QA r115: the orders carried out that no invoice names, for the desk that bills. Read and written at the hospital the
 * caller acts at; in global view (a super-admin with no hospital selected) the list is empty.
 */
@RestController
@RequestMapping("/billing-invoices/unbilled-orders")
@Tag(name = "Orders to bill", description = "Orders carried out without a visit to bill them")
@RequiredArgsConstructor
@RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.NONE,
    reason = "billing: what is owed, read by the desk that bills it")
public class UnbilledOrderController {

    static final String READERS =
        "hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT')";
    static final String BILLERS = "T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, "
        + "'HOSPITAL_ADMIN','BILLING_SPECIALIST','ACCOUNTANT')";

    private final OrderChargeService orderChargeService;
    private final ActingScopeResolver actingScopeResolver;
    private final RoleValidator roleValidator;

    @GetMapping("/counts")
    @PreAuthorize(READERS)
    @Operation(summary = "How many orders carried out no invoice names, by kind")
    public ResponseEntity<Map<BillableOrderType, Long>> counts() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        return ResponseEntity.ok(hospitalId == null ? Map.of() : orderChargeService.unbilledCounts(hospitalId));
    }

    @GetMapping
    @PreAuthorize(READERS)
    @Operation(summary = "Orders of one kind carried out that no invoice names (paginated)")
    public ResponseEntity<Page<UnbilledOrderDTO>> list(@RequestParam BillableOrderType type,
                                                       @RequestParam(defaultValue = "0") int page,
                                                       @RequestParam(defaultValue = "20") int size) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100));
        return ResponseEntity.ok(hospitalId == null ? Page.empty(pageable)
            : orderChargeService.unbilled(type, hospitalId, pageable));
    }

    @PostMapping("/{type}/{orderId}/bill")
    @PreAuthorize(BILLERS)
    @Operation(summary = "Bill an order on a draft invoice")
    public ResponseEntity<Map<String, UUID>> bill(@PathVariable BillableOrderType type, @PathVariable UUID orderId) {
        UUID invoiceId = orderChargeService.billFromTheList(type, orderId, actingScopeResolver.requirePinned()).getId();
        return ResponseEntity.ok(Map.of("invoiceId", invoiceId));
    }

    @PostMapping("/{type}/{orderId}/set-aside")
    @PreAuthorize(BILLERS)
    @Operation(summary = "Take an order off the list: billed by hand, or not charged")
    public ResponseEntity<Void> setAside(@PathVariable BillableOrderType type, @PathVariable UUID orderId,
                                         @Valid @RequestBody OrderChargeSetAsideRequestDTO request) {
        orderChargeService.setAside(type, orderId, actingScopeResolver.requirePinned(), request.getReason(),
            roleValidator.getCurrentUserId());
        return ResponseEntity.noContent().build();
    }
}
