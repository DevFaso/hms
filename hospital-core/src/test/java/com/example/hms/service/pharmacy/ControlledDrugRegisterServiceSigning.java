package com.example.hms.service.pharmacy;

import com.example.hms.enums.StockTransactionType;

import java.math.BigDecimal;

/** Test access to the ledger's sign of a movement ({@code ControlledDrugRegisterService.signed} is package-private). */
public final class ControlledDrugRegisterServiceSigning {

    private ControlledDrugRegisterServiceSigning() {
    }

    public static BigDecimal signed(StockTransactionType type, BigDecimal quantity) {
        return ControlledDrugRegisterService.signed(type, quantity);
    }
}
