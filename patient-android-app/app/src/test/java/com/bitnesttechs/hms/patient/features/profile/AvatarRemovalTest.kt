package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.models.PatientProfileDto
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class AvatarRemovalTest {
    @Test fun refusedDeleteKeepsAvatarAndConfirmedDeleteClearsItOnce() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val api = mockk<ApiService>()
            val photo = "/fixtures/image.png"
            coEvery { api.getProfile() } returns Response.success(ApiResponse(data = PatientProfileDto(profileImageUrl = photo)))
            coEvery { api.removeProfileImage() } returns Response.error(403, "{}".toResponseBody())
            val vm = ProfileViewModel(api, mockk(), mockk())
            advanceUntilIdle()
            vm.removePhoto()
            advanceUntilIdle()
            assertEquals(photo, vm.profileImageUrl.value)
            coEvery { api.removeProfileImage() } returns Response.success(Unit)
            vm.removePhoto()
            vm.removePhoto()
            advanceUntilIdle()
            assertNull(vm.profileImageUrl.value)
            assertNull(vm.profile.value?.profileImageUrl)
            coVerify(exactly = 2) { api.removeProfileImage() }
        } finally { Dispatchers.resetMain() }
    }
}
