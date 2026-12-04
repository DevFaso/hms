package com.bitnesttechs.hms.patient.features.labresults

import com.bitnesttechs.hms.patient.core.models.LabResultDto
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
class LabHistoryTest {
    @Test fun proxyPagingStaysScopedAndWithdrawnGrantClearsThePreviousPage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            coEvery { api.proxyLabResultTotal("child") } returns Response.success(ApiResponse(data = 29L))
            val rows = (1..21).map { LabResultDto(id = "visible-$it", released = true, status = "CORRECTED") }
            coEvery { api.getProxyLabResults("child", 21, 0) } returns Response.success(ApiResponse(data = rows))
            coEvery { api.getProxyLabResults("child", 21, 20) } returns Response.success(ApiResponse(data = rows.takeLast(1)))
            val vm = LabResultsViewModel(api)
            vm.open("child")
            advanceUntilIdle()
            assertEquals(rows.take(20), vm.results.value)
            assertTrue(vm.hasMore.value)
            assertEquals(29L, vm.total.value)
            vm.load(20)
            advanceUntilIdle()
            assertEquals(rows.last(), vm.results.value.single())
            assertFalse(vm.hasMore.value)
            coEvery { api.getProxyLabResults("child", 21, 0) } returns Response.error(403, "{}".toResponseBody())
            vm.load()
            advanceUntilIdle()
            assertTrue(vm.results.value.isEmpty())
            assertTrue(vm.loadFailed.value)
            assertNull(vm.total.value)
            coVerify(exactly = 0) { api.labResultTotal() }
            coVerify(exactly = 0) { api.getLabResults(any(), any()) }
        } finally { Dispatchers.resetMain() }
    }

    @Test fun ownPageKeepsPendingAndUnknownAndReadsServerTotal() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            val rows = listOf(LabResultDto(id = "pending"), LabResultDto(id = "unknown", status = "UNRECOGNIZED", released = true))
            coEvery { api.getLabResults(21, 0) } returns Response.success(ApiResponse(data = rows))
            coEvery { api.labResultTotal() } returns Response.success(ApiResponse(data = 2L))
            val vm = LabResultsViewModel(api)
            vm.open(null)
            advanceUntilIdle()
            assertEquals(rows, vm.results.value)
            assertEquals(2L, vm.total.value)
        } finally { Dispatchers.resetMain() }
    }
}
