package com.example.hms.payload.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

/** QA D4146: one lot of a lab inventory item, as written: its number, expiry and quantity. */
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LabInventoryLotRequestDTO {

    @NotBlank
    @Size(max = 100)
    private String lotNumber;

    private LocalDate expirationDate;

    @NotNull
    @Min(0)
    private Integer quantity;
}
