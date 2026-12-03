package com.bitnesttechs.hms.patient.features.medications

import com.bitnesttechs.hms.patient.core.network.ApiService
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class PrintedPrescriptionTest {
    private fun api(status: Int, body: String = "%PDF-fixture"): ApiService {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val permittedPath = chain.request().url.encodedPath == "/me/patient/prescriptions/sample/printed-copy"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (permittedPath) status else 404).message("fixture")
                .body(body.toResponseBody("application/pdf".toMediaType())).build()
        }.build()
        return Retrofit.Builder().baseUrl("https://hospital.test/").client(client)
            .addConverterFactory(MoshiConverterFactory.create()).build().create(ApiService::class.java)
    }

    @Test fun downloadsOwnPrintedCopy() = runBlocking {
        assertArrayEquals("%PDF-fixture".toByteArray(), readPrintedCopy(api(200), "sample"))
    }
    @Test fun rejectsAnErrorPageLabelledAsPdf() {
        assertThrows(java.io.IOException::class.java) {
            runBlocking { readPrintedCopy(api(200, "<html>Error</html>"), "sample") }
        }
    }

    @Test fun refusesEvenWhenDeniedResponseContainsPdfBytes() = runBlocking {
        try {
            readPrintedCopy(api(403), "sample")
            fail("Refused bytes must never be offered for export")
        } catch (error: HttpException) { assertEquals(403, error.code()) }
    }
}
