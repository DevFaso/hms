package com.bitnesttechs.hms.patient.features.vitals

import com.bitnesttechs.hms.patient.core.network.ApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class VitalHistoryRouteTest {
    @Test fun openingHistoryRequestsThePatientPage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val paths = LinkedBlockingQueue<String>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val url = chain.request().url
                paths.add(url.encodedPath + "?" + url.encodedQuery)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(403).message("fixture").body("{}".toResponseBody()).build()
            }.build()
            val api = Retrofit.Builder().baseUrl("https://hospital.test/").client(client)
                .addConverterFactory(MoshiConverterFactory.create()).build().create(ApiService::class.java)
            VitalsViewModel(api)
            runCurrent()
            assertEquals("/me/patient/vitals/history?page=0&size=10", paths.poll(10, TimeUnit.SECONDS))
        } finally { Dispatchers.resetMain() }
    }
}
