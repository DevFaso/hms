package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

/** QA D4146: one lot of a lab inventory item, as read. */
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LabInventoryLotDTO {

    private String id;

    private String lotNumber;

    private LocalDate expirationDate;

    private Integer quantity;

    /** Read only: the lot is past its expiry date. */
    private boolean expired;
}
