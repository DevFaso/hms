package com.bitnesttechs.hms.patient.features.billing

import com.bitnesttechs.hms.patient.core.models.InvoiceDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.network.PageDto
import com.squareup.moshi.Moshi
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class InvoiceBalanceTest {
    @Test
    fun invoiceDetailReadsItsNestedInvoiceLinesAndPayments() {
        val body = """{"invoice":{"id":"one","balanceDue":700},"items":[{"itemDescription":"Consultation","totalPrice":1000}],
            "payments":[{"amount":300,"status":"CONFIRMED","paymentMethod":"CASH"}]}"""
        val bill = requireNotNull(Moshi.Builder().build()
            .adapter(com.bitnesttechs.hms.patient.core.models.HospitalInvoiceDetail::class.java).fromJson(body))
        assertEquals(700.0, bill.invoice.balanceDue, 0.0)
        assertEquals("Consultation", bill.items.single().itemDescription)
        assertEquals(300.0, bill.payments.single().amount, 0.0)
        assertEquals("CONFIRMED", bill.payments.single().status)
    }

    @Test
    fun partiallyPaidInvoiceUsesServerBalance() = runBlocking {
        val json = """{"success":true,"data":{"content":[{"id":"one","amountPaid":300,"balanceDue":700,"totalAmount":1000}]}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(json.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("https://hospital.test/").client(client)
            .addConverterFactory(MoshiConverterFactory.create(Moshi.Builder().build()))
            .build().create(ApiService::class.java)
        val page = api.getInvoices().body()?.data as PageDto<*>
        val invoice = page.content.single() as InvoiceDto
        assertEquals(300.0, invoice.paidAmount, 0.0)
        assertEquals(700.0, invoice.balanceDue, 0.0)
    }
}
