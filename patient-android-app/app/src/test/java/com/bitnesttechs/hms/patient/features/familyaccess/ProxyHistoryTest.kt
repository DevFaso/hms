package com.bitnesttechs.hms.patient.features.familyaccess

import com.bitnesttechs.hms.patient.core.models.AppointmentDto
import com.bitnesttechs.hms.patient.core.models.InvoiceDto
import com.bitnesttechs.hms.patient.core.models.MedicationDto
import com.bitnesttechs.hms.patient.core.network.PageDto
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

    @Test fun medicationAndBillingPagesUseTheSelectedPatientAndDiscardPartialResults() {
        val api = mockk<ApiService>()
        fun <T> page(index: Int, rows: List<T>) = Response.success(ApiResponse(success = true,
            data = PageDto(content = rows, number = index, totalPages = 2, totalElements = 51, last = index == 1)))
        coEvery { api.getProxyMedications("grantor", 0) } returns page(0, (0 until 50).map { MedicationDto(id = "med-$it") })
        coEvery { api.getProxyMedications("grantor", 1) } returns page(1, listOf(MedicationDto(id = "older-med")))
        coEvery { api.getProxyBilling("grantor", 0) } returns page(0, (0 until 50).map { InvoiceDto(id = "bill-$it") })
        coEvery { api.getProxyBilling("grantor", 1) } returns page(1, listOf(InvoiceDto(id = "older-invoice")))
        val vm = ProxyDataViewModel(api)
        vm.load("grantor", "VIEW_MEDICATIONS")
        assertEquals(51, vm.medications.value.size)
        assertEquals("older-med", vm.medications.value.last().id)
        vm.load("grantor", "VIEW_BILLING")
        assertEquals(51, vm.invoices.value.size)
        assertEquals("older-invoice", vm.invoices.value.last().id)
        assertTrue(vm.medications.value.isEmpty())
        coEvery { api.getProxyBilling("grantor", 1) } returns Response.error(403, "{}".toResponseBody())
        vm.load("grantor", "VIEW_BILLING")
        assertTrue(vm.invoices.value.isEmpty())
        assertNotNull(vm.error.value)
    }

    @Test fun lateResponseFromPreviousPatientCannotReplaceSelectedPatient() = runTest {
        val api = mockk<ApiService>()
        val late = CompletableDeferred<Response<ApiResponse<List<AppointmentDto>>>>()
        coEvery { api.getProxyAppointments("first") } coAnswers {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { late.await() }
        }
        fun appointment(id: String) = Response.success(ApiResponse(success = true, data = listOf(AppointmentDto(id = id))))
        coEvery { api.getProxyAppointments("second") } returns appointment("second-appointment")
        val vm = ProxyDataViewModel(api)
        vm.load("first", "VIEW_APPOINTMENTS")
        vm.load("second", "VIEW_APPOINTMENTS")
        late.complete(appointment("first-appointment"))
        assertEquals("second-appointment", vm.appointments.value.single().id)
        assertNull(vm.error.value)
    }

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
