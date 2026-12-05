package com.bitnesttechs.hms.patient.core.models

import org.junit.Assert.assertEquals
import org.junit.Test

class PharmacyModelsTest {
    @Test
    fun pharmacyPaymentDisplayFormatsMethod() {
        val payment = PharmacyPaymentDto(paymentMethod = "MOBILE_MONEY")

        assertEquals("Mobile money", payment.methodDisplay)
    }

    @Test
    fun pharmacyClaimDisplayFormatsStatus() {
        val claim = PharmacyClaimDto(claimStatus = "SUBMITTED_FOR_REVIEW")

        assertEquals("Submitted for review", claim.statusDisplay)
    }

    @Test
    fun aClaimShowsWhatThePayerStillOwesAfterReturns() {
        // QA D5041 (review of #1482): 180 F asked, 60 F taken off by a return.
        assertEquals(120.0, PharmacyClaimDto(amount = 180.0, netAmount = 120.0).displayAmount, 0.0)
        assertEquals(90.0, PharmacyClaimDto(amount = 90.0).displayAmount, 0.0)
    }

    @Test
    fun paymentsKeepTheirIndividualAmountsAndStatus() {
        val payments = listOf(
            PharmacyPaymentDto(amount = 1000.0, status = "POSTED"),
            PharmacyPaymentDto(amount = 500.0, status = "VOIDED"),
            PharmacyPaymentDto(amount = 250.0)
        )

        assertEquals(listOf(true, false, true), payments.map { it.countsTowardPaid })
    }
}
