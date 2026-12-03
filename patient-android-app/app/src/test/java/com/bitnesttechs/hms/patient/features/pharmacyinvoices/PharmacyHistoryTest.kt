package com.bitnesttechs.hms.patient.features.pharmacyinvoices

import com.bitnesttechs.hms.patient.core.models.*
import com.bitnesttechs.hms.patient.core.network.*
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class PharmacyHistoryTest {
    @Test fun sumsEveryPageAndDoesNotPublishAPartialTotalOnFailure() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            for (page in 0..1) {
                val ids = if (page == 0) (1..50) else (51..51)
                coEvery { api.getPharmacyPayments(page, 50) } returns Response.success(ApiResponse(data =
                    PageDto(number = page, totalPages = 2, content = ids.map {
                        PharmacyPaymentDto(id = it.toString(), amount = 100.0, status = if (it == 1) "VOIDED" else "PAID")
                    })))
                coEvery { api.getPharmacyClaims(page, 50) } returns Response.success(ApiResponse(data =
                    PageDto(number = page, totalPages = 2, content = ids.map {
                        PharmacyClaimDto(id = it.toString(), amount = 5.0)
                    })))
            }
            val vm = PharmacyInvoicesViewModel(api)
            advanceUntilIdle()
            assertEquals(51, vm.payments.value.size)
            assertEquals(5000.0, vm.totalPaid, 0.0)
            assertEquals(255.0, vm.totalClaimed, 0.0)
            coEvery { api.getPharmacyPayments(1, 50) } returns Response.error(503, "{}".toResponseBody())
            vm.load()
            advanceUntilIdle()
            assertTrue(vm.payments.value.isEmpty())
            assertNotNull(vm.error.value)
            assertEquals(51, vm.claims.value.size)
        } finally { Dispatchers.resetMain() }
    }
}
