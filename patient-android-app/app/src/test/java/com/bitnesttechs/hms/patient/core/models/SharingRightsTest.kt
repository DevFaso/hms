package com.bitnesttechs.hms.patient.core.models

import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.features.sharingprivacy.SharingPrivacyViewModel
import com.bitnesttechs.hms.patient.features.sharingprivacy.OptOutSaveTracker
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SharingRightsTest {
    @Test
    fun sharingViewModelBlocksReopeningAndShowsTheCloseRefusal() = kotlinx.coroutines.test.runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val api = mockk<ApiService>()
            val profile = SharingProfile("patient", null, SharingRights(closeSharing = true, reopenSharing = false))
            coEvery { api.getSharingProfile() } returns Response.success(ApiResponse(success = true, data = profile))
            coEvery { api.getMyDisclosures() } returns Response.success(ApiResponse(success = true))
            coEvery { api.getRecordSharingOptOut("patient") } returns Response.success(RecordSharingOptOutDto(inForce = false))
            val reason = "Le partage ne peut pas être modifié."
            coEvery { api.optOutOfRecordSharing("patient", any()) } returns Response.error(403,
                """{"message":"$reason"}""".toResponseBody())
            val vm = SharingPrivacyViewModel(api, kotlinx.coroutines.CoroutineScope(dispatcher), OptOutSaveTracker())
            vm.revokeOptOut()
            coVerify(exactly = 0) { api.revokeRecordSharingOptOut(any()) }
            vm.openOptOutForm()
            assertTrue(vm.state.value.showOptOutForm)
            vm.confirmOptOut()
            assertEquals(reason, vm.state.value.outcome?.detail)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun closingAndReopeningRequireSeparateServerPermissions() {
        val profiles = Moshi.Builder().build().adapter(SharingProfile::class.java)
        for ((close, reopen) in listOf(false to false, true to false, true to true)) {
            val json = """{"id":"fixture","portalRights":{"closeSharing":$close,"reopenSharing":$reopen}}"""
            val rights = requireNotNull(profiles.fromJson(json)?.portalRights)
            assertEquals(close, rights.canChange(optedOut = false))
            assertEquals(reopen, rights.canChange(optedOut = true))
        }
        assertNull(profiles.fromJson("""{"id":"fixture"}""")?.portalRights)
    }
}
