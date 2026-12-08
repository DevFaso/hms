package com.bitnesttechs.hms.patient.features.labresults

import com.bitnesttechs.hms.patient.core.models.LabRangeTrend
import com.bitnesttechs.hms.patient.core.models.LabResultDto
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.Response

/**
 * r95-m item 6: a trend is drawn from every result the patient can see, not
 * from the twenty rows of the page on screen, and only through the existing
 * list endpoint.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LabTrendHistoryTest {

    private fun row(index: Int) = LabResultDto(
        id = "r$index", testCode = "K", value = "4.${index % 10}", unit = "mmol/L", status = "NORMAL", released = true,
        referenceRange = "3.5 - 5.5 mmol/L",
        collectedAt = "2026-%02d-%02dT08:00:00".format(12 - index / 28, 28 - index % 28)
    )

    private fun page(rows: List<LabResultDto>) = Response.success(ApiResponse(data = rows))

    @Test fun readsEveryPageOnceAndOnlyWhenAResultIsOpened() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val all = (0 until 130).map(::row)
            val api = mockk<ApiService>()
            coEvery { api.getLabResults(21, 0) } returns page(all.take(21))
            coEvery { api.labResultTotal() } returns Response.success(ApiResponse(data = 130L))
            // 99 rows a page plus the look-ahead row: the server's cap of 100.
            coEvery { api.getLabResults(100, 0) } returns page(all.take(100))
            coEvery { api.getLabResults(100, 99) } returns page(all.drop(99))
            val vm = LabResultsViewModel(api)
            vm.open(null)
            advanceUntilIdle()
            // Listing alone reads no history.
            assertNull(vm.history.value)
            coVerify(exactly = 0) { api.getLabResults(100, any()) }

            vm.loadHistory()
            advanceUntilIdle()
            assertEquals(all.map { it.id }, vm.history.value!!.map { it.id })

            // The oldest row of the first page has earlier points only beyond that page.
            val open = vm.results.value.last()
            assertNull(LabRangeTrend.trend(open, vm.results.value.filter { it.id == open.id }))
            val trend = assertNotNullTrend(LabRangeTrend.trend(open, vm.history.value!!))
            assertEquals(LabRangeTrend.MAX_POINTS, trend.points.size)
            assertEquals(open.id, trend.points.last().id)

            vm.loadHistory()
            advanceUntilIdle()
            coVerify(exactly = 1) { api.getLabResults(100, 0) }
            coVerify(exactly = 1) { api.getLabResults(100, 99) }
        } finally { Dispatchers.resetMain() }
    }

    @Test fun aFailedHistoryReadFallsBackToTheRowsOnThePage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val rows = (0 until 5).map(::row)
            val api = mockk<ApiService>()
            coEvery { api.getLabResults(21, 0) } returns page(rows)
            coEvery { api.labResultTotal() } returns Response.success(ApiResponse(data = 5L))
            coEvery { api.getLabResults(100, 0) } returns Response.error(500, "{}".toResponseBody())
            val vm = LabResultsViewModel(api)
            vm.open(null)
            advanceUntilIdle()
            vm.loadHistory()
            advanceUntilIdle()
            assertEquals(rows, vm.history.value)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun aFamilyAccessListReadsNoHistory() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            coEvery { api.getProxyLabResults("child", 21, 0) } returns page(listOf(row(1)))
            coEvery { api.proxyLabResultTotal("child") } returns Response.success(ApiResponse(data = 1L))
            val vm = LabResultsViewModel(api)
            vm.open("child")
            advanceUntilIdle()
            vm.loadHistory()
            advanceUntilIdle()
            assertNull(vm.history.value)
            coVerify(exactly = 0) { api.getLabResults(any(), any()) }
        } finally { Dispatchers.resetMain() }
    }

    private fun assertNotNullTrend(trend: LabRangeTrend.Trend?): LabRangeTrend.Trend {
        assertNotNull(trend)
        return trend!!
    }
}
