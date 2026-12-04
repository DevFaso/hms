package com.bitnesttechs.hms.patient.core.models

import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.features.familyaccess.FamilyAccessViewModel
import com.bitnesttechs.hms.patient.features.familyaccess.ProxyDataViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class FamilyAccessRightsTest {
    private val api = mockk<ApiService>()
    private val reason = "Seul un parent peut effectuer cette action."

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        coEvery { api.getProfile() } returns Response.success(ApiResponse(success = true, data = PatientProfileDto()))
        val rows = listOf(ProxyResponse(id = "allowed", revocableByMe = true, verifiedParentOrGuardian = true),
            ProxyResponse(id = "blocked"))
        coEvery { api.getProxiesGrantedByMe() } returns Response.success(ApiResponse(success = true, data = rows))
        coEvery { api.getProxyAccessIHave() } returns Response.success(ApiResponse(success = true, data = emptyList()))
        coEvery { api.getProxyAppointments("patient") } returns Response.success(ApiResponse(success = true,
            data = listOf(AppointmentDto(id = "appointment"))))
    }

    @After fun teardown() = Dispatchers.resetMain()

    @Test fun revokeUsesTheRowDecisionAndClearsOtherScreens() {
        coEvery { api.revokeProxy("allowed") } returns Response.success(ApiResponse(success = true, data = Unit))
        val family = FamilyAccessViewModel(api)
        val history = ProxyDataViewModel(api)
        history.load("patient", "VIEW_APPOINTMENTS")
        assertEquals(1, history.appointments.value.size)
        family.revokeProxy("blocked")
        coVerify(exactly = 0) { api.revokeProxy("blocked") }
        family.revokeProxy("allowed")
        coVerify(exactly = 1) { api.revokeProxy("allowed") }
        assertTrue(history.appointments.value.isEmpty())
    }

    @Test fun refusalShowsServerMessageAndClearsAllOtherFamilyRows() {
        val history = ProxyDataViewModel(api)
        val family = FamilyAccessViewModel(api)
        assertEquals(2, family.uiState.value.grantedByMe.size)
        coEvery { api.getProxyAppointments("patient") } returns Response.error(403,
            """{"message":"$reason"}""".toResponseBody())
        history.load("patient", "VIEW_APPOINTMENTS")
        assertEquals(reason, history.error.value)
        assertTrue(family.uiState.value.grantedByMe.isEmpty())
    }
}
