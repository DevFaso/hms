package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.models.AccountPhone
import com.bitnesttechs.hms.patient.core.network.ApiService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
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
class AccountPhoneTest {
    @Before fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun stop() = Dispatchers.resetMain()

    @Test fun refusedChangeKeepsPriorNumberAndAllowsRetry() {
        val api = mockk<ApiService>()
        val tokens = mockk<TokenStorage>()
        every { tokens.userId } returns "own"
        val before = AccountPhone("+22600000001")
        val after = AccountPhone("+22600000002")
        coEvery { api.getOwnAccountPhone() } returns Response.success(before)
        coEvery { api.updateOwnAccountPhone(after) } returns Response.error(400, "{}".toResponseBody()) andThen Response.success(before.copy(challengeId = "fixture"))
        coEvery { api.updateOwnAccountPhone(after.copy(challengeId = "fixture", code = "012345")) } returns Response.success(after)
        val vm = AccountPhoneViewModel(api, tokens, mockk<AuthRepository>(relaxed = true))
        vm.request()
        vm.request(after.phoneNumber)
        assertEquals(before, vm.phone)
        assertNotNull(vm.error)
        vm.request(after.phoneNumber)
        assertEquals(before, vm.phone)
        assertEquals(after.phoneNumber, vm.pendingNumber)
        vm.request(after.phoneNumber, "012345")
        assertEquals(after, vm.phone)
        assertNull(vm.error)
        coVerify(exactly = 2) { api.updateOwnAccountPhone(after) }
    }
}
