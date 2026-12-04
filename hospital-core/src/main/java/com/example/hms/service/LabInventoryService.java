package com.example.hms.service;

import com.example.hms.payload.dto.LabInventoryItemRequestDTO;
import com.example.hms.payload.dto.LabInventoryItemResponseDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Manages lab inventory items – reagents, consumables, stock tracking.
 */
public interface LabInventoryService {

    Page<LabInventoryItemResponseDTO> getByHospital(UUID hospitalId, Pageable pageable, Locale locale);

    Page<LabInventoryItemResponseDTO> searchByHospital(UUID hospitalId, String search, Pageable pageable, Locale locale);

    LabInventoryItemResponseDTO getById(UUID id, Locale locale);

    LabInventoryItemResponseDTO create(UUID hospitalId, LabInventoryItemRequestDTO dto, Locale locale);

    LabInventoryItemResponseDTO update(UUID id, LabInventoryItemRequestDTO dto, Locale locale);

    void deactivate(UUID id, Locale locale);

    List<LabInventoryItemResponseDTO> getLowStockItems(UUID hospitalId, Locale locale);

    /** QA D4146: a new lot of an item (lot number, expiry, quantity); the item's quantity is the sum of its lots. */
    LabInventoryItemResponseDTO addLot(UUID itemId, com.example.hms.payload.dto.LabInventoryLotRequestDTO lot);

    /** QA D4146: a lot's quantity, expiry or number changes. */
    LabInventoryItemResponseDTO updateLot(UUID itemId, UUID lotId, com.example.hms.payload.dto.LabInventoryLotRequestDTO lot);

    /** QA D4146: a lot is used up or withdrawn; it leaves the item's stock. */
    LabInventoryItemResponseDTO removeLot(UUID itemId, UUID lotId);
}
