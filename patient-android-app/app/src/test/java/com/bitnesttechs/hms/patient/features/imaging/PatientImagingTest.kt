package com.bitnesttechs.hms.patient.features.imaging

import com.bitnesttechs.hms.patient.core.network.ApiService
import com.squareup.moshi.Moshi
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class PatientImagingTest {
    @org.junit.Test fun translatesModalityAndSideAndOmitsUnknownCodes() {
        org.junit.Assert.assertEquals(com.bitnesttechs.hms.patient.R.string.imaging_code_ultrasound, imagingCodeResource("ULTRASOUND"))
        org.junit.Assert.assertEquals(com.bitnesttechs.hms.patient.R.string.imaging_code_left, imagingCodeResource("LEFT"))
        org.junit.Assert.assertNull(imagingCodeResource("NOT_APPLICABLE"))
        org.junit.Assert.assertNull(imagingCodeResource("NEW_CODE"))
    }

    @Test
    fun loadsReleasedReportsAndChecksAccessAgainWhenOpeningAnImage() = runBlocking {
        val paths = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            paths.add(path)
            val listing = path == "/me/patient/imaging"
            val json = if (listing) """{"success":true,"data":[{"imagingOrderId":"study","reports":[{"id":"r","reportStatus":"FINAL","findings":"fictional"}],"images":[{"id":"i","contentType":"image/jpeg"}]}]}""" else "{}"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (listing) 200 else 403).message("Fixture")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("https://hospital.test/").client(client)
            .addConverterFactory(MoshiConverterFactory.create(Moshi.Builder().build())).build().create(ApiService::class.java)
        val model = PatientImagingViewModel(api)
        val study = model.load().single()
        assertEquals("fictional", study.reports.single().findings)
        try {
            model.content(study.images.single().id)
            fail("Opening a withdrawn image must fail")
        } catch (_: IOException) { }
        assertEquals(listOf("/me/patient/imaging", "/me/patient/imaging/images/i/content"), paths)
    }
    @Test
    fun proxyReportsAndRefusedImagesUseOnlyTheSelectedGrantor() = runBlocking {
        val paths = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            paths.add(path)
            val listing = path == "/me/patient/proxy-access/grantor/imaging"
            val json = if (listing) """{"success":true,"data":[{"imagingOrderId":"study","reports":[{"id":"r","reportStatus":"FINAL","findings":"fictional"}],"images":[{"id":"i","contentType":"image/jpeg"}]}]}""" else "{}"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (listing) 200 else 403).message("Fixture")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("https://hospital.test/").client(client)
            .addConverterFactory(MoshiConverterFactory.create(Moshi.Builder().build())).build().create(ApiService::class.java)
        val model = PatientImagingViewModel(api)
        val study = model.load("grantor").single()
        assertEquals("fictional", study.reports.single().findings)
        try {
            model.content(study.images.single().id, "grantor")
            fail("Opening a withdrawn image must fail")
        } catch (_: IOException) { }
        assertEquals(listOf("/me/patient/proxy-access/grantor/imaging", "/me/patient/proxy-access/grantor/imaging/images/i/content"), paths)
    }
}
