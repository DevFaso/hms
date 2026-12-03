package com.bitnesttechs.hms.patient.features.healthrecords

import com.bitnesttechs.hms.patient.core.models.ReferralDto
import com.bitnesttechs.hms.patient.core.models.TreatmentPlanDto
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.network.PageDto
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class ClinicalHistoryTest {
    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun visitsEveryTreatmentPageWhileReadingTheFullReferralList() {
        val api = mockk<ApiService>()
        coEvery { api.getHealthSummary() } returns Response.success(ApiResponse(success = true))
        coEvery { api.getImmunizations() } returns Response.success(ApiResponse(success = true, data = emptyList()))
        val referrals = (0..50).map { ReferralDto(id = "ref-$it") }
        coEvery { api.getReferrals() } returns Response.success(ApiResponse(success = true, data = referrals))
        val first = (0 until 20).map { TreatmentPlanDto(id = "plan-$it") }
        fun page(n: Int, rows: List<TreatmentPlanDto>) = Response.success(ApiResponse(success = true,
            data = PageDto(content = rows, number = n, size = 20, totalPages = 2, totalElements = 21, last = n == 1)))
        coEvery { api.getTreatmentPlans(page = 0) } returns page(0, first)
        coEvery { api.getTreatmentPlans(page = 1) } returns page(1, listOf(TreatmentPlanDto(id = "older")))
        val model = HealthRecordsViewModel(api)
        assertEquals(21, model.treatmentPlans.value.size)
        assertEquals("older", model.treatmentPlans.value.last().id)
        assertEquals(51, model.referrals.value.size)
        coEvery { api.getTreatmentPlans(page = 1) } throws java.io.IOException("fixture")
        model.load()
        assertTrue(model.plansFailed.value)
        assertTrue(model.treatmentPlans.value.isEmpty())
        assertFalse(model.referralsFailed.value)
        assertEquals(51, model.referrals.value.size)
        coEvery { api.getTreatmentPlans(page = 1) } returns page(1, listOf(TreatmentPlanDto(id = "older")))
        coEvery { api.getReferrals() } throws java.io.IOException("fixture")
        model.load()
        assertFalse(model.plansFailed.value)
        assertEquals(21, model.treatmentPlans.value.size)
        assertTrue(model.referralsFailed.value)
        assertTrue(model.referrals.value.isEmpty())
    }
}
