package com.bitnesttechs.hms.patient.features.vitals

import com.bitnesttechs.hms.patient.core.models.VitalSignDto
import com.bitnesttechs.hms.patient.core.network.*
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class VitalHistoryTest {
    @Test fun retriesTheSamePageAndKeepsTheServerTotal() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            val first = (1..10).map { VitalSignDto(id = it.toString()) }
            fun slice(number: Int, rows: List<VitalSignDto>) = Response.success(ApiResponse(
                success = true, data = PageDto(content = rows, totalElements = 11, totalPages = 2, number = number)))
            coEvery { api.vitalHistory(0, 10) } returns slice(0, first)
            coEvery { api.vitalHistory(1, 10) } throws IOException("offline")
            val vm = VitalsViewModel(api)
            advanceUntilIdle()
            assertEquals(11L, vm.history.value.total)
            assertEquals(10, vm.history.value.vitals.size)
            vm.load()
            advanceUntilIdle()
            assertTrue(vm.history.value.failed)
            assertEquals(1, vm.history.value.nextPage)
            coEvery { api.vitalHistory(1, 10) } returns slice(1, listOf(VitalSignDto(id = "11")))
            vm.load()
            advanceUntilIdle()
            assertEquals((1..11).map(Int::toString), vm.history.value.vitals.map { it.id })
            assertNull(vm.history.value.nextPage)
        } finally { Dispatchers.resetMain() }
    }
}
