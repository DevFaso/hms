package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.models.AccountPhone
import com.bitnesttechs.hms.patient.core.models.LoginPreferences
import com.bitnesttechs.hms.patient.core.models.LoginChoicesUpdate
import com.bitnesttechs.hms.patient.core.network.ApiService
import io.mockk.*
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class LoginPreferencesViewModelTest {
    private val api = mockk<ApiService>()
    private val tokens = mockk<TokenStorage>()
    private val auth = mockk<AuthRepository>()
    private var owner = "patient-a"
    private val off = LoginPreferences(false, false)
    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { tokens.userId } answers { owner }
        coEvery { auth.ensureUserId() } returns Unit
        coEvery { api.loginPreferences() } returns off
    }
    @After fun cleanup() { Dispatchers.resetMain() }

    @Test fun `a refused toggle leaves the recorded choices unchanged`() = runTest {
        val vm = LoginPreferencesViewModel(api, tokens, auth)
        vm.request(); advanceUntilIdle()
        coEvery { api.saveLoginPreferences(any()) } throws IOException("refused")
        vm.request(LoginChoicesUpdate(true, false)); advanceUntilIdle()
        assertEquals(off, vm.state)
        assertNotNull(vm.error)
        coVerify(exactly = 1) { api.saveLoginPreferences(LoginChoicesUpdate(true, false)) }
    }

    @Test fun `a replacement session cannot apply the previous patients choice`() = runTest {
        val vm = LoginPreferencesViewModel(api, tokens, auth)
        vm.request(); advanceUntilIdle()
        owner = "patient-b"
        vm.request(LoginChoicesUpdate(true, false)); advanceUntilIdle()
        assertNull(vm.state)
        coVerify(exactly = 0) { api.saveLoginPreferences(any()) }
    }

    @Test fun `phone proof is bound to its challenge and does not enable sign in`() = runTest {
        coEvery { api.requestLoginPhoneVerification(emptyMap()) } returns AccountPhone(null, "challenge")
        coEvery { api.confirmLoginPhoneVerification(any()) } returns Unit
        val vm = LoginPreferencesViewModel(api, tokens, auth)
        vm.request(); advanceUntilIdle()
        vm.verifyPhone(); advanceUntilIdle()
        assertEquals("challenge", vm.phoneChallenge)
        vm.verifyPhone("123456"); advanceUntilIdle()
        coVerify { api.confirmLoginPhoneVerification(mapOf("challengeId" to "challenge", "code" to "123456")) }
        coVerify(exactly = 0) { api.saveLoginPreferences(any()) }
        assertNull(vm.phoneChallenge)
        assertEquals(off, vm.state)
    }
}
