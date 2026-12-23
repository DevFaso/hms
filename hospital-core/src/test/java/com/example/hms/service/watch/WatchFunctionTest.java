package com.example.hms.service.watch;

import com.example.hms.enums.WatchFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Watch agents: which function a route belongs to")
class WatchFunctionTest {

    @ParameterizedTest
    @CsvSource({
        "/pharmacy/dispense, DISPENSING",
        "/pharmacy/dispense/{id}/cancel, DISPENSING",
        "/pharmacy/stock-transactions, STOCK",
        "/pharmacy/stock-counts/{id}/close, STOCK",
        "/pharmacy-sales, PHARMACY_SALES",
        "/pharmacy/payments, PHARMACY_SALES",
        "/billing-invoices/{id}, INVOICES",
        "/billing-invoices/{invoiceId}/payments, CASH_DESK",
        "/billing-invoices/{invoiceId}/refunds/{refundId}/pay, CASH_DESK",
        "/cash-sessions/{id}/close, CASH_DESK",
        "/billing-invoices/insurer-claims/payments, INSURER_CLAIMS"
    })
    void aWatchedRouteHasItsFunction(String route, WatchFunction function) {
        assertThat(WatchFunction.ofRoute(route)).contains(function);
    }

    @Test
    void otherRoutesAreNotWatched() {
        assertThat(WatchFunction.ofRoute("/patients/{id}")).isEmpty();
        assertThat(WatchFunction.ofRoute("/pharmacy/dispensers")).isEmpty();
        assertThat(WatchFunction.ofRoute(null)).isEmpty();
    }
}
