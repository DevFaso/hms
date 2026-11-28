package com.example.hms.controller.pharmacy;

import com.example.hms.payload.dto.pharmacy.WardStockDTO;
import com.example.hms.service.pharmacy.WardStockService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * QA D2681: the ward store, read and drawn from by a nurse of the hospital ({@link WardStockService}). The service
 * checks the nurse role at the active hospital as well; another hospital's store answers 404.
 */
@RestController
@com.example.hms.security.audit.WriteAudited(entity = "INVENTORY")
@RequestMapping("/pharmacy/ward-stock")
@RequiredArgsConstructor
public class WardStockController {

    private final WardStockService wardStock;

    @GetMapping("/stores")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE')")
    @Operation(summary = "Ward stores of the nurse's hospital (QA D2681)")
    public List<WardStockDTO.WardStore> stores() {
        return wardStock.stores();
    }

    @GetMapping("/stores/{storeId}/items")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE')")
    @Operation(summary = "The medicines on a ward store's shelf (QA D2681)")
    public List<WardStockDTO.WardShelfItem> items(@PathVariable UUID storeId) {
        return wardStock.items(storeId);
    }

    @PostMapping("/stores/{storeId}/draws")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE')")
    @Operation(summary = "Record what the ward takes off its store, shortest-dated lots first (QA D2681)")
    public WardStockDTO.WardDrawResult draw(@PathVariable UUID storeId,
                                        @Valid @RequestBody WardStockDTO.WardDrawRequest request) {
        return wardStock.draw(storeId, request);
    }
}
