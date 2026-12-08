package com.bitnesttechs.hms.patient.core.network

import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

/**
 * The patient invoice list, read the way the app reads it: through Retrofit,
 * the app's own Moshi and the paged envelope. The body is synthetic but has
 * the full shape `GET /me/patient/billing/invoices` returns on dev (Spring's
 * Page with pageable/sort, and the invoice's many fields the app does not
 * model, several of them null).
 */
class PagedInvoicesWireContractTest {

    private fun api(body: String): ApiService {
        val canned = Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
        return Retrofit.Builder()
            .baseUrl("https://example.invalid/api/")
            .client(OkHttpClient.Builder().addInterceptor(canned).build())
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
            .build()
            .create(ApiService::class.java)
    }

    @Test
    fun invoicePageWithUnmodelledAndNullFieldsYieldsTheInvoice() = runTest {
        val service = api(INVOICE_PAGE)
        val (rows, count) = allRecordPages { index ->
            requireNotNull(service.getInvoices(page = index, size = 50).body()?.data)
        }

        assertEquals(1L, count)
        val invoice = rows.single()
        assertEquals("cdx-invoice-1", invoice.id)
        assertEquals("CDX-INV-0001", invoice.invoiceNumber)
        assertEquals("PAID", invoice.status)
        assertEquals(3000.0, invoice.totalAmount, 0.0)
        assertEquals(750.0, invoice.paidAmount, 0.0)
        assertEquals(0.0, invoice.balanceDue, 0.0)
        assertEquals("2026-11-25", invoice.invoiceDate)
        assertEquals("2026-12-25", invoice.dueDate)
    }

    companion object {
        /** Synthetic values, real key set and nulls (dev, 2026-12-07). */
        val INVOICE_PAGE = """
            {"success":true,"message":"OK","data":{"content":[{
              "amountPaid":750,"amountRefunded":0,"balanceDue":0,"cancelReason":null,"cancelledAt":null,
              "checkInCopay":false,"createdAt":"2026-11-25T09:00:00","createdByName":null,
              "creditedToInvoiceNumber":null,"dueDate":"2026-12-25","encounterCode":"CDX-ENC-1",
              "encounterDate":"2026-11-25","encounterStatus":"COMPLETED","encounterTime":"09:00",
              "encounterType":"CONSULTATION","estimatedInsuranceCoverageAmount":null,
              "hospitalAddress":"cdx address","hospitalCode":"CDX","hospitalName":"cdx Clinic",
              "id":"cdx-invoice-1","insuranceCoverageAmount":2250,"invoiceDate":"2026-11-25",
              "invoiceNumber":"CDX-INV-0001","notes":"cdx","patientEmail":"cdx@example.invalid",
              "patientFullName":"cdx Testeur","patientId":"cdx-patient","patientInsurances":[{
                "effectiveDate":null,"expirationDate":null,"groupNumber":null,"id":"cdx-ins",
                "policyNumber":"CDX-POL","primary":true,"providerName":"cdx Assurance",
                "subscriberName":null,"subscriberRelationship":null}],
              "patientName":"cdx Testeur","patientPhone":"+22600000000","patientResponsibilityAmount":750,
              "payerShares":null,"pendingDeclaredAmount":0,"refundDue":0,"status":"PAID",
              "taxAttachment":"cdx","totalAmount":3000,"updatedAt":"2026-11-25T09:30:00"}],
             "empty":false,"first":true,"last":true,"number":0,"numberOfElements":1,
             "pageable":{"offset":0,"pageNumber":0,"pageSize":50,"paged":true,
               "sort":{"empty":true,"sorted":false,"unsorted":true},"unpaged":false},
             "size":50,"sort":{"empty":true,"sorted":false,"unsorted":true},
             "totalElements":1,"totalPages":1}}
        """.trimIndent()
    }
}
