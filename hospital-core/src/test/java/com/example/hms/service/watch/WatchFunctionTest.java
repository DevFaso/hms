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
        "/billing-invoices/insurer-claims/payments, INSURER_CLAIMS",
        "/pharmacy/routing/route-to-partner, DISPENSING",
        "/pharmacy/billing-deferrals/{id}/approve, DISPENSING",
        "/pharmacy/inventory/lots, STOCK",
        "/pharmacy/ward-stock/stores/{storeId}/draws, STOCK",
        "/pharmacy/refunds/{id}/pay, PHARMACY_SALES",
        "/pharmacy/claims/{id}/submit, INSURER_CLAIMS",
        "/billing-invoices/payer-shares, INSURER_CLAIMS",
        "/billing-invoices/{invoiceId}/items/{itemId}/pre-authorisation, INSURER_CLAIMS",
        "/invoice-items/{id}, INVOICES",
        "/invoices/{invoiceId}/email, INVOICES",
        "/prescriptions/{id}/sign, PRESCRIPTIONS",
        "/medication-history/{patientId}, PRESCRIPTIONS",
        "/refills/{id}/approve, REFILLS",
        "/cds-services/{serviceId}, MEDICINE_CHECKS",
        "/cds-acknowledgements, MEDICINE_CHECKS",
        "/lab-orders/{id}/specimens, LAB_ORDERS",
        "/lab-specimens/{id}/receive, LAB_ORDERS",
        "/lab-results/{id}/release, LAB_RESULTS",
        "/micro-cultures/{id}, LAB_RESULTS",
        "/lab/instruments/{id}, LAB_BENCH",
        "/lab/hl7/adapter, LAB_BENCH",
        "/lab-qc-events, LAB_BENCH",
        "/admissions/{id}/discharge, ADMISSIONS",
        "/order-sets/{id}, ADMISSIONS",
        "/discharge-approvals/{id}/approve, DISCHARGES",
        "/discharge-summaries/{id}, DISCHARGES",
        "/transfers/{id}/complete, TRANSFERS",
        "/transfusions/units/{unitId}/discard, BLOOD_STOCK",
        "/transfusions/stock-levels, BLOOD_STOCK",
        "/transfusions/blood-groups/patient/{patientId}, BLOOD_STOCK",
        "/transfusions/requests/{requestId}/crossmatch, BLOOD_REQUESTS",
        "/transfusions/o-positive-releases/{decisionId}/countersign, BLOOD_REQUESTS",
        "/transfusions/administrations/{administrationId}/complete, TRANSFUSIONS",
        "/transfusions/reactions/patient/{patientId}, TRANSFUSIONS",
        "/auth/login, SIGNING_IN",
        "/auth/session/unlock, SIGNING_IN",
        "/auth/mfa/verify, SECOND_STEP",
        "/auth/password/reset, ACCOUNT_ACCESS",
        "/auth/me/change-password, ACCOUNT_ACCESS",
        "/auth/credentials/recovery, ACCOUNT_ACCESS"
    })
    void aWatchedRouteHasItsFunction(String route, WatchFunction function) {
        assertThat(WatchFunction.ofRoute(route)).contains(function);
    }

    @Test
    void otherRoutesAreNotWatched() {
        assertThat(WatchFunction.ofRoute("/patients/{id}")).isEmpty();
        assertThat(WatchFunction.ofRoute("/pharmacy/dispensers")).isEmpty();
        assertThat(WatchFunction.ofRoute("/auth/ping")).as("asked all the time: it would push the others out").isEmpty();
        assertThat(WatchFunction.ofRoute("/auth/token/refresh")).isEmpty();
        assertThat(WatchFunction.ofRoute(null)).isEmpty();
    }
}
