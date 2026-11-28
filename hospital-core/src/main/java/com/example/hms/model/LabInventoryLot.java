package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDate;

/**
 * QA D4146 (r81, r82, V495): one lot of a lab inventory item — its lot number, expiry and quantity. A laboratory
 * holds the new lot of a reagent beside the old one; the item's quantity is the sum of its active lots and its
 * lot and expiry are the first-expiring lot's ({@code LabInventoryServiceImpl}).
 */
@Entity
@Table(
    name = "lab_inventory_lots",
    schema = "lab",
    uniqueConstraints = @UniqueConstraint(name = "uq_lab_inventory_lot", columnNames = {"item_id", "lot_number"}),
    indexes = @Index(name = "idx_lab_inventory_lot_item", columnList = "item_id")
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"item"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class LabInventoryLot extends BaseEntity {

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "item_id", nullable = false, foreignKey = @ForeignKey(name = "fk_lab_inventory_lot_item"))
    private LabInventoryItem item;

    @NotBlank
    @Size(max = 100)
    @Column(name = "lot_number", nullable = false, length = 100)
    private String lotNumber;

    @Column(name = "expiration_date")
    private LocalDate expirationDate;

    @NotNull
    @Min(0)
    @Column(nullable = false)
    @Builder.Default
    private Integer quantity = 0;

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;
}
