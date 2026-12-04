package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LabInventoryItemResponseDTO {

    private String id;
    private String name;
    private String itemCode;
    private String category;
    private String hospitalId;
    private String hospitalName;
    private int quantity;
    private String unit;
    private int reorderThreshold;
    private boolean lowStock;
    private String supplier;
    /** QA D4146: the lot that expires first, when the item has lots. */
    private String lotNumber;
    private LocalDate expirationDate;
    /** QA D4146 (V495): the item's active lots, first to expire first. Empty for an item with no lot. */
    @Builder.Default
    private java.util.List<LabInventoryLotDTO> lots = java.util.List.of();
    private boolean expired;
    private String notes;
    private boolean active;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
