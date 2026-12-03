package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.models.AccountIdentityDto
import com.bitnesttechs.hms.patient.core.models.AccountNames
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import retrofit2.Response
import org.junit.Test
import retrofit2.http.GET
import retrofit2.http.PUT

@OptIn(ExperimentalCoroutinesApi::class)
class AccountIdentityContractTest {
    @Before fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun stop() = Dispatchers.resetMain()

    @Test fun editSendsOnlyChangedNamesAndRefusesToWriteAcrossAccounts() {
        val api = mockk<ApiService>()
        val auth = mockk<AuthRepository>(relaxed = true)
        val tokens = mockk<TokenStorage>()
        every { tokens.userId } returns "own"
        val original = AccountIdentityDto("own", "login", "Marie", "Exemple")
        coEvery { api.getAccountIdentity("own") } returns Response.success(original)
        coEvery { api.updateAccountNames("own", AccountNames("Anne", null)) } returns
            Response.success(original.copy(firstName = "Anne"))
        val vm = AccountIdentityViewModel(api, auth, tokens)
        vm.load()
        vm.save(" Anne ", "Exemple")
        assertEquals("Anne", vm.account?.firstName)
        every { tokens.userId } returns "other"
        vm.save("Changed", "Exemple")
        coVerify(exactly = 0) { api.updateAccountNames("other", any()) }
        assertEquals(null, vm.account)
        assertTrue(vm.failed)
    }

    @Test fun profilesCanReadAndWriteTheSignedInUserAccount() {
        val methods = ApiService::class.java.methods
        assertTrue("Missing account GET", methods.any { it.getAnnotation(GET::class.java)?.value == "users/{userId}" })
        assertTrue("Missing account PUT", methods.any { it.getAnnotation(PUT::class.java)?.value == "users/{userId}" })
    }
}
