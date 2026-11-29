package com.example.hms.payload.dto.pharmacy;

import java.math.BigDecimal;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/** An explicit reconciliation of the aggregate to the independently checked lot total. */
public record StockBalanceReconciliationRequest(@NotNull @PositiveOrZero BigDecimal expectedOnHand,
    @NotNull @PositiveOrZero BigDecimal expectedLotQuantity,
    @NotNull Long expectedItemRevision,
    // QA D4196 (r82): the app's own words, not « confirmation de l'ajustement : valeur non valide » or « motif : … ».
    @NotNull(message = "{stock.reconcile.confirmRequired}") Boolean confirmed,
    @NotBlank(message = "{stock.reconcile.reasonRequired}") String reason, UUID witnessedBy,
    @NotNull @Valid java.util.List<@NotNull @Valid LotCount> lotCounts) {
    @AssertTrue(message = "{stock.reconcile.confirmRequired}")
    @com.example.hms.validation.ReportedOn("confirmed")
    public boolean isConfirmationAccepted() { return Boolean.TRUE.equals(confirmed); }
    public record LotCount(@NotNull UUID lotId, @NotNull @PositiveOrZero BigDecimal countedQuantity) { }
}
