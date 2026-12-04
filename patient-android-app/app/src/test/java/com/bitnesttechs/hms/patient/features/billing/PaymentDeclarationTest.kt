package com.bitnesttechs.hms.patient.features.billing

import com.bitnesttechs.hms.patient.core.models.InvoiceDto
import com.bitnesttechs.hms.patient.core.models.PatientPaymentRequest
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.squareup.moshi.Moshi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import retrofit2.Response
import org.junit.Assert.*
import org.junit.Test

class PaymentDeclarationTest {
    @Test fun checksRemainingAmountOperatorReferenceAndSensitiveDigits() {
        val adapter = Moshi.Builder().build().adapter(InvoiceDto::class.java)
        val invoice = requireNotNull(adapter.fromJson("""{"balanceDue":900,"pendingDeclaredAmount":600}"""))
        assertEquals(300.0, invoice.declarable, 0.0)
        fun check(amount: Double = 300.0, method: String = "MOBILE_MONEY", operator: String? = "MOOV_MONEY",
                  reference: String = "TEST-REF", notes: String = "") = declarationError(amount, invoice.declarable, method, operator, reference, notes)
        assertNull(check())
        assertNotNull(check(301.0))
        assertNotNull(check(2.5))
        assertNotNull(check(operator = null))
        assertNotNull(check(reference = " "))
        assertNull(check(method = "CASH", operator = null, reference = ""))
        assertNotNull(check(notes = "test 4111 1111-1111 1111"))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun repeatedSubmitSendsOneDeclarationAndOnlyMobileMoneyIncludesAnOperator() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            coEvery { api.getInvoices(size = 50) } returns Response.success(ApiResponse(success = true))
            val submitted = slot<PatientPaymentRequest>()
            val reply = CompletableDeferred<Response<ApiResponse<InvoiceDto>>>()
            coEvery { api.payInvoice("fixture", capture(submitted)) } coAnswers { reply.await() }
            val vm = BillingViewModel(api)
            vm.pay("fixture", 100.0, "MOBILE_MONEY", " TEST-REF ", null, "ORANGE_MONEY")
            vm.pay("fixture", 100.0, "MOBILE_MONEY", " TEST-REF ", null, "ORANGE_MONEY")
            coVerify(exactly = 1) { api.payInvoice("fixture", any()) }
            assertEquals("ORANGE_MONEY", submitted.captured.mobileMoneyOperator)
            assertEquals("TEST-REF", submitted.captured.transactionReference)
            reply.complete(Response.success(ApiResponse(success = true, data = InvoiceDto(id = "fixture"))))
            vm.pay("fixture", 100.0, "CASH", null, null, "ORANGE_MONEY")
            coVerify(exactly = 2) { api.payInvoice("fixture", any()) }
            assertNull(submitted.captured.mobileMoneyOperator)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun pendingDeclarationSurvivesReadingAnOtherwiseUnpaidInvoice() {
        val adapter = Moshi.Builder().build().adapter(InvoiceDto::class.java)
        val invoice = requireNotNull(adapter.fromJson("""{"id":"fixture","status":"SENT","balanceDue":900,"amountPaid":0,"pendingDeclaredAmount":600}"""))
        assertEquals(600.0, (adapter.toJsonValue(invoice) as Map<*, *>)["pendingDeclaredAmount"])
    }
}
