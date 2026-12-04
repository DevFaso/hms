package com.bitnesttechs.hms.patient.features.billing

import com.bitnesttechs.hms.patient.core.models.InvoiceDocumentDetail
import com.bitnesttechs.hms.patient.core.models.InvoiceReceiptRow
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class InvoiceDocumentsTest {
    @Test fun billingLoadsLaterPagesAndDisplaysTheServerCount() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            for (index in 0..1) {
                coEvery { api.getInvoices(index, 50) } returns Response.success(ApiResponse(data =
                    com.bitnesttechs.hms.patient.core.network.PageDto(
                        content = listOf(com.bitnesttechs.hms.patient.core.models.InvoiceDto(id = "invoice-$index")),
                        totalElements = 31, totalPages = 2, last = index == 1)))
            }
            val model = BillingViewModel(api)
            assertEquals(listOf("invoice-0", "invoice-1"), model.invoices.value.map { it.id })
            assertEquals(31L, model.invoiceCount.value)
        } finally { Dispatchers.resetMain() }
    }

    @Test
    fun `only confirmed payments produce receipts and refused downloads return no file`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            coEvery { api.getInvoices(size = 50) } returns Response.success(ApiResponse(data = com.bitnesttechs.hms.patient.core.network.PageDto()))
            val rows = listOf("PENDING", "CONFIRMED", "REVERSED", "REJECTED").map {
                InvoiceReceiptRow(it, it, 200.0, "2026-12-01")
            }
            coEvery { api.invoiceDocuments("invoice") } returns Response.success(ApiResponse(data = InvoiceDocumentDetail(rows)))
            val model = BillingViewModel(api)
            assertEquals(listOf("CONFIRMED"), model.receipts("invoice").map { it.id })
            val pdf = "%PDF-1.4".toByteArray()
            coEvery { api.invoicePdf("invoice") } returns Response.success(pdf.toResponseBody("application/pdf".toMediaType()))
            assertArrayEquals(pdf, model.downloadPdf("invoice", null))
            coEvery { api.receiptPdf("invoice", "payment") } returns Response.error(403, "".toResponseBody())
            assertTrue(runCatching { model.downloadPdf("invoice", "payment") }.exceptionOrNull() is retrofit2.HttpException)
            coEvery { api.receiptPdf("invoice", "payment") } returns Response.success("{}".toResponseBody("application/pdf".toMediaType()))
            assertTrue(runCatching { model.downloadPdf("invoice", "payment") }.isFailure)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
