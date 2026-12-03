package com.bitnesttechs.hms.patient.features.familyaccess

import com.bitnesttechs.hms.patient.core.models.AppointmentDto
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class ProxyHistoryTest {
    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun switchingPatientClearsPreviousRowsBeforeTheSecondResponse() = runTest {
        val api = mockk<ApiService>()
        coEvery { api.getProxyAppointments("first") } returns Response.success(ApiResponse(success = true,
            data = listOf(AppointmentDto(id = "first-appointment"))))
        val pending = CompletableDeferred<Response<ApiResponse<List<AppointmentDto>>>>()
        coEvery { api.getProxyAppointments("second") } coAnswers { pending.await() }
        val vm = ProxyDataViewModel(api)
        vm.load("first", "VIEW_APPOINTMENTS")
        assertEquals("first-appointment", vm.appointments.value.single().id)
        vm.load("second", "VIEW_APPOINTMENTS")
        assertTrue(vm.appointments.value.isEmpty())
        pending.complete(Response.error(403, "{}".toResponseBody()))
        assertTrue(vm.appointments.value.isEmpty())
        assertNotNull(vm.error.value)
    }
}
