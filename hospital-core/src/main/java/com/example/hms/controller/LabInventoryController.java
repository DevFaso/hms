package com.example.hms.controller;

import com.example.hms.payload.dto.LabInventoryItemRequestDTO;
import com.example.hms.payload.dto.LabInventoryItemResponseDTO;
import com.example.hms.service.LabInventoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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
@RequestMapping("/lab/inventory")
@Tag(name = "Lab Inventory Management", description = "Endpoints for managing lab inventory items")
@RequiredArgsConstructor
public class LabInventoryController {

    private final LabInventoryService inventoryService;

    @Operation(summary = "List inventory items for a hospital")
    @GetMapping("/hospital/{hospitalId}")
    @PreAuthorize("hasAnyAuthority('ROLE_LAB_DIRECTOR','ROLE_LAB_MANAGER','ROLE_LAB_TECHNICIAN','ROLE_LAB_SCIENTIST','ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    public ResponseEntity<Page<LabInventoryItemResponseDTO>> list(
            @PathVariable UUID hospitalId,
            @ParameterObject Pageable pageable,
            @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(inventoryService.getByHospital(hospitalId, pageable, locale));
    }

    @com.example.hms.validation.RejectsUnknownFields(com.example.hms.validation.RejectsUnknownFields.Kind.SEARCH)
    public record InventorySearchRequest(
        @jakarta.validation.constraints.NotBlank
        @jakarta.validation.constraints.Size(max = 255) String query) {}

    @Operation(summary = "Search inventory items for a hospital")
    @PostMapping("/hospital/{hospitalId}/search")
    @com.example.hms.security.ReadsOnly("a search: the term travels in the body so it stays out of URLs and logs")
    @PreAuthorize("hasAnyAuthority('ROLE_LAB_DIRECTOR','ROLE_LAB_MANAGER','ROLE_LAB_TECHNICIAN','ROLE_LAB_SCIENTIST','ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    public ResponseEntity<Page<LabInventoryItemResponseDTO>> search(
            @PathVariable UUID hospitalId, @ParameterObject Pageable pageable,
            @Valid @RequestBody InventorySearchRequest request,
            @RequestHeader(name = "Accept-Language", required = false) String lang) {
        return ResponseEntity.ok(inventoryService.searchByHospital(hospitalId, request.query(), pageable, parseLocale(lang)));
    }

    @Operation(summary = "Get inventory item by ID")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('ROLE_LAB_DIRECTOR','ROLE_LAB_MANAGER','ROLE_LAB_TECHNICIAN','ROLE_LAB_SCIENTIST','ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    public ResponseEntity<LabInventoryItemResponseDTO> getById(
            @PathVariable UUID id,
            @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(inventoryService.getById(id, locale));
    }

    @Operation(summary = "Create a new inventory item")
    @PostMapping("/hospital/{hospitalId}")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_ITEM_CREATED)
    @PreAuthorize(LOT_WRITERS)
    public ResponseEntity<LabInventoryItemResponseDTO> create(
            @PathVariable UUID hospitalId,
            @Valid @RequestBody LabInventoryItemRequestDTO dto,
            @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(inventoryService.create(hospitalId, dto, locale));
    }

    @Operation(summary = "Update an inventory item")
    @PutMapping("/{id}")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_ITEM_UPDATED)
    @PreAuthorize(LOT_WRITERS)
    public ResponseEntity<LabInventoryItemResponseDTO> update(
            @PathVariable UUID id,
            @Valid @RequestBody LabInventoryItemRequestDTO dto,
            @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(inventoryService.update(id, dto, locale));
    }

    @Operation(summary = "Deactivate an inventory item")
    @DeleteMapping("/{id}")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_ITEM_DEACTIVATED)
    @PreAuthorize(LOT_WRITERS)
    public ResponseEntity<Void> deactivate(
            @PathVariable UUID id,
            @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        inventoryService.deactivate(id, locale);
        return ResponseEntity.noContent().build();
    }

    // ── QA D4146 (r81, r82): the lots of an item ─────────────────────────

    @Operation(summary = "Add a lot to an inventory item",
        description = "A new lot of the item (lot number, expiry, quantity). The item's quantity is the sum of its lots.")
    @PostMapping("/{id}/lots")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_LOT_RECEIVED)
    @PreAuthorize(LOT_WRITERS)
    public ResponseEntity<LabInventoryItemResponseDTO> addLot(
            @PathVariable UUID id,
            @Valid @RequestBody com.example.hms.payload.dto.LabInventoryLotRequestDTO lot) {
        return ResponseEntity.ok(inventoryService.addLot(id, lot));
    }

    @Operation(summary = "Change a lot of an inventory item")
    @PutMapping("/{id}/lots/{lotId}")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_LOT_UPDATED)
    @PreAuthorize(LOT_WRITERS)
    public ResponseEntity<LabInventoryItemResponseDTO> updateLot(
            @PathVariable UUID id,
            @PathVariable UUID lotId,
            @Valid @RequestBody com.example.hms.payload.dto.LabInventoryLotRequestDTO lot) {
        return ResponseEntity.ok(inventoryService.updateLot(id, lotId, lot));
    }

    @Operation(summary = "Remove a used-up or withdrawn lot from an inventory item")
    @DeleteMapping("/{id}/lots/{lotId}")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_LOT_REMOVED)
    @PreAuthorize(LOT_WRITERS)
    public ResponseEntity<LabInventoryItemResponseDTO> removeLot(@PathVariable UUID id, @PathVariable UUID lotId) {
        return ResponseEntity.ok(inventoryService.removeLot(id, lotId));
    }

    /** The roles that write the inventory (create, update, deactivate). */
    private static final String LOT_WRITERS =
        "T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, "
            + "'LAB_DIRECTOR','LAB_MANAGER','HOSPITAL_ADMIN')";

    @Operation(summary = "Get low-stock items for a hospital")
    @GetMapping("/hospital/{hospitalId}/low-stock")
    @PreAuthorize("hasAnyAuthority('ROLE_LAB_DIRECTOR','ROLE_LAB_MANAGER','ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    public ResponseEntity<List<LabInventoryItemResponseDTO>> lowStock(
            @PathVariable UUID hospitalId,
            @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(inventoryService.getLowStockItems(hospitalId, locale));
    }

    private static Locale parseLocale(String lang) {
        if (lang == null || lang.isBlank()) return Locale.ENGLISH;
        String primary = lang.split(",")[0].split(";")[0].trim();
        return Locale.forLanguageTag(primary);
    }
}
