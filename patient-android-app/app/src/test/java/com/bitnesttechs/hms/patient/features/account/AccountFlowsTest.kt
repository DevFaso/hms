package com.bitnesttechs.hms.patient.features.account

import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.auth.AccountRepository
import com.bitnesttechs.hms.patient.core.auth.AccountResult
import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.auth.AuthResult
import com.bitnesttechs.hms.patient.core.auth.KeycloakAuthService
import com.bitnesttechs.hms.patient.core.config.FeatureFlagManager
import com.bitnesttechs.hms.patient.core.models.ChangePasswordRequest
import com.bitnesttechs.hms.patient.core.models.PasswordResetConfirm
import com.bitnesttechs.hms.patient.core.models.PasswordResetRequest
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.features.login.LoginViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** Parity phase 3: forgot password, activation, MFA challenge, change password. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountFlowsTest {

    @Test
    fun accountEmailChangeWaitsForVerifiedCodeAndClearsExpiredRequests() = runTest {
        val tokens = mockk<com.bitnesttechs.hms.patient.core.auth.TokenStorage>()
        every { tokens.userId } returns "patient-fixture"
        val auth = mockk<AuthRepository>()
        coEvery { auth.ensureUserId() } returns Unit
        val vm = AccountEmailChangeViewModel(api, tokens, auth)
        val fields = mapOf("newEmail" to "camille@example.test", "currentPassword" to "fixture")
        coEvery { api.requestAccountEmail(fields) } returns Response.success(
            com.bitnesttechs.hms.patient.core.models.AccountEmailDispatch())
        vm.request(" camille@example.test ", "fixture")
        assertTrue(vm.pending)
        assertFalse(vm.done)
        assertEquals(R.string.account_email_undelivered, vm.message)
        coEvery { api.confirmAccountEmail(mapOf("code" to "012345")) } returns json(410)
        vm.confirm("012345")
        assertFalse(vm.done)
        assertFalse(vm.pending)
        assertEquals(R.string.account_email_expired, vm.message)
        vm.request("camille@example.test", "fixture")
        coEvery { api.confirmAccountEmail(mapOf("code" to "012345")) } returns Response.success(Unit)
        vm.confirm("012345")
        assertTrue(vm.done)
    }

    @Test
    fun contactVerificationRequiresTheConfirmedValueAndServerAcceptance() = runTest {
        val row = com.bitnesttechs.hms.patient.core.models.RecoveryContact(
            "fixture-id", "camille@example.test", "EMAIL", false, true)
        val health = com.bitnesttechs.hms.patient.core.models.CredentialHealth(
            "other@example.test", "camille", false, 0, listOf(row))
        coEvery { api.credentialHealth() } returns health
        val vm = RecoveryContactsViewModel(api)
        vm.send(row.copy(contactValue = "changed@example.test"))
        assertTrue(vm.failed)
        coVerify(exactly = 0) { api.sendRecoveryCode(any(), any()) }
        coEvery { api.sendRecoveryCode(row.id, mapOf("confirmedContactValue" to row.contactValue)) } returns Unit
        vm.send(row)
        assertEquals(row, vm.verification)
        assertFalse(vm.health!!.recoveryContacts.single().verified)
        coEvery { api.verifyRecoveryCode(row.id, mapOf("code" to "012345")) } returns row.copy(verified = true)
        vm.verify("012345")
        assertTrue(vm.health!!.recoveryContacts.single().verified)
        assertNull(vm.verification)
        vm.add("PHONE", "+22600001234", false)
        assertTrue(vm.failed)
        coVerify(exactly = 0) { api.saveRecoveryContacts(any()) }
    }

    @Test
    fun reminderShowsOneNeutralResultForAnAcceptedContact() = runTest {
        val vm = UsernameReminderViewModel(accounts)
        coEvery { api.remindUsername(any()) } returns Response.success(Unit)
        for (contact in listOf("patient@example.test", "+22600001234")) {
            vm.edit(" $contact ")
            vm.submit()
            coVerify { api.remindUsername(mapOf("identifier" to contact)) }
            assertTrue(vm.state.value.done)
            assertNull(vm.state.value.error)
        }
        coEvery { api.remindUsername(any()) } returns json(429)
        vm.submit()
        assertFalse(vm.state.value.done)
        assertEquals(R.string.reminder_failed, vm.state.value.error?.messageRes)
    }

    @Test
    fun authenticatorRequiresConfirmationAndCurrentProof() = runTest {
        coEvery { api.authenticatorStatus() } returns com.bitnesttechs.hms.patient.core.models.AuthenticatorStatus(false)
        coEvery { api.enrollAuthenticator(null) } returns com.bitnesttechs.hms.patient.core.models.AuthenticatorEnrollment(
            "fixture", listOf("backup-fixture"))
        val vm = AuthenticatorViewModel(api)
        vm.enroll(null)
        assertEquals(false, vm.enabled)
        assertEquals("fixture", vm.pending?.secret)
        coEvery { api.confirmAuthenticator(any()) } throws retrofit2.HttpException(json(400))
        vm.confirm("111111")
        assertTrue(vm.failed)
        assertEquals(false, vm.enabled)
        coEvery { api.confirmAuthenticator(mapOf("code" to "012345")) } returns Unit
        vm.confirm("012345")
        assertEquals(true, vm.enabled)
        assertNull(vm.pending)
        coEvery { api.removeAuthenticator("backup-fixture") } returns Unit
        vm.remove("backup-fixture")
        coVerify { api.removeAuthenticator("backup-fixture") }
        assertEquals(false, vm.enabled)
    }

    @Test
    fun authenticatorShowsTheServersReasonForARefusal() = runTest {
        coEvery { api.authenticatorStatus() } returns com.bitnesttechs.hms.patient.core.models.AuthenticatorStatus(true)
        val refused = "Ce code n'a pas été accepté. Saisissez un code actuel de votre application."
        coEvery { api.removeAuthenticator(any()) } throws retrofit2.HttpException(
            json(403, """{"error":"Forbidden","message":"$refused"}"""))
        val vm = AuthenticatorViewModel(api)
        vm.remove("000000")
        assertTrue(vm.failed)
        assertEquals(refused, vm.reason)
        assertEquals(true, vm.enabled)

        // No sentence from the server: the app's own text, never the status text.
        coEvery { api.enrollAuthenticator(any()) } throws retrofit2.HttpException(json(403, """{"error":"Forbidden"}"""))
        vm.enroll("000000")
        assertTrue(vm.failed)
        assertNull(vm.reason)

        // A new attempt starts clean.
        coEvery { api.removeAuthenticator("123456") } returns Unit
        vm.remove("123456")
        assertFalse(vm.failed)
        assertNull(vm.reason)
    }

    @Test
    fun aRefusedActivationLinkOrReminderCarriesTheServersReason() = runTest {
        val expired = "Ce lien a expiré. Demandez-en un nouveau."
        coEvery { api.verifyEmail(any()) } returns json(400, """{"message":"$expired"}""")
        val activation = accounts.verifyEmail("act-1") as AccountResult.Failed
        assertEquals(R.string.activation_failed, activation.messageRes)
        assertEquals(expired, activation.detail)

        val invalid = "Saisissez une adresse e-mail ou un numéro de téléphone valide."
        coEvery { api.remindUsername(any()) } returns json(400, """{"message":"$invalid"}""")
        val reminder = accounts.remindUsername("x") as AccountResult.Failed
        assertEquals(R.string.reminder_failed, reminder.messageRes)
        assertEquals(invalid, reminder.detail)

        // A bare status is not a reason.
        coEvery { api.verifyEmail(any()) } returns json(400, """{"error":"Bad Request"}""")
        assertNull((accounts.verifyEmail("act-1") as AccountResult.Failed).detail)
    }

    @Test
    fun firstLoginOnlySubmitsRequiredChangesAndWaitsForServerConfirmation() = runTest {
        every { tokenStorage.needsUsernameChange } returns true
        every { tokenStorage.needsPasswordChange } returns false
        val auth = mockk<AuthRepository>(relaxed = true)
        val vm = FirstLoginSetupViewModel(api, auth, tokenStorage)
        val fields = mapOf("currentPassword" to "fixture", "newUsername" to "camille.test")
        coEvery { api.completeSetup(fields) } returns json(400)
        vm.complete(" camille.test ", "fixture", "unused")
        assertTrue(vm.failed)
        assertFalse(vm.done)
        coVerify(exactly = 0) { auth.logout() }
        coEvery { api.completeSetup(fields) } returns Response.success(Unit)
        vm.complete(" camille.test ", "fixture", "unused")
        assertTrue(vm.done)
        coVerify(exactly = 1) { auth.logout() }
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun smsActivationRequiresAcceptedCode() = runTest {
        val body = mapOf("phone" to "+22600001234", "confirmationCode" to "012345")
        coEvery { api.activateByPhone(body) } returns json(400)
        val vm = ActivationViewModel(accounts)
        vm.submitPhone("+22600001234", "012345")
        assertFalse(vm.state.value.activated)
        assertEquals(R.string.activation_failed, vm.state.value.error?.messageRes)
        coEvery { api.activateByPhone(body) } returns Response.success(Unit)
        vm.submitPhone("+22600001234", "012345")
        assertTrue(vm.state.value.activated)
    }

    private val api = mockk<ApiService>()
    private val tokenStorage = mockk<com.bitnesttechs.hms.patient.core.auth.TokenStorage>(relaxed = true)
    private val accounts = AccountRepository(api, tokenStorage)
    private fun json(code: Int, body: String = "{}") =
        Response.error<Unit>(code, body.toResponseBody("application/json".toMediaType()))

    // ── Links pasted from the e-mail ───────────────────────────────────────

    @Test
    fun `a pasted link or a bare token both yield the token`() {
        assertEquals("abc-123", AccountRepository.fromLink("https://e-keneya.com/reset-password?token=abc-123", "token"))
        assertEquals("abc-123", AccountRepository.fromLink("  abc-123 ", "token"))
        assertEquals("tok", AccountRepository.fromLink("https://dev.e-keneya.com/verify?email=awa@example.test&token=tok", "token"))
        assertEquals("awa+1@example.test", AccountRepository.fromLink("https://dev.e-keneya.com/verify?email=awa+1@example.test&token=tok", "email"))
        assertNull(AccountRepository.fromLink("abc-123", "email"))
        assertNull(AccountRepository.fromLink("   ", "token"))
        assertNull(AccountRepository.fromLink("https://e-keneya.com/reset-password", "token"))
    }

    @Test
    fun `a link that carries the token in its fragment yields the token`() {
        assertEquals("abc-123_x", AccountRepository.fromLink("https://e-keneya.com/reset-password#token=abc-123_x", "token"))
        assertEquals("tok", AccountRepository.fromLink("https://dev.e-keneya.com/verify#token=tok", "token"))
        assertNull(AccountRepository.fromLink("https://dev.e-keneya.com/verify#token=tok", "email"))
        assertNull(AccountRepository.fromLink("https://e-keneya.com/reset-password#", "token"))
    }

    // ── Forgot password ────────────────────────────────────────────────────

    @Test
    fun phoneRecoveryUsesIdentifierField() {
        val phone = "+22600001234"
        val adapter = com.squareup.moshi.Moshi.Builder().build().adapter(PasswordResetRequest::class.java)
        assertEquals("""{"identifier":"$phone"}""", adapter.toJson(PasswordResetRequest(phone)))
    }

    @Test
    fun `asking for a reset link is neutral whatever the backend says`() = runTest {
        coEvery { api.requestPasswordReset(any()) } returns Response.success(204, Unit)
        val vm = ForgotPasswordViewModel(accounts)
        vm.onEmail(" awa@example.test ")
        vm.requestLink()
        assertTrue(vm.state.value.linkSent)
        coVerify { api.requestPasswordReset(PasswordResetRequest("awa@example.test")) }

        coEvery { api.requestPasswordReset(any()) } returns json(404)
        val vm2 = ForgotPasswordViewModel(accounts)
        vm2.onEmail("nobody@example.test")
        vm2.requestLink()
        assertTrue(vm2.state.value.linkSent)
    }

    @Test
    fun `no address means no request`() = runTest {
        val vm = ForgotPasswordViewModel(accounts)
        vm.requestLink()
        // An error sentence of its own, not the field label.
        assertEquals(R.string.enter_identifier, vm.state.value.error?.messageRes)
        coVerify(exactly = 0) { api.requestPasswordReset(any()) }
    }

    @Test
    fun `an unreachable server is reported, not dressed up as sent`() = runTest {
        coEvery { api.requestPasswordReset(any()) } throws IOException("offline")
        val vm = ForgotPasswordViewModel(accounts)
        vm.onEmail("awa@example.test")
        vm.requestLink()
        assertFalse(vm.state.value.linkSent)
        assertEquals(R.string.login_error_unreachable, vm.state.value.error?.messageRes)
    }

    @Test
    fun `the reset confirms with the token taken from the pasted link`() = runTest {
        coEvery { api.confirmPasswordReset(any()) } returns Response.success(204, Unit)
        val vm = ForgotPasswordViewModel(accounts)
        vm.onCode("https://e-keneya.com/reset-password?token=raw-token")
        vm.onNewPassword("n3w-passw0rd")
        vm.onConfirmPassword("n3w-passw0rd")
        vm.confirm()
        coVerify { api.confirmPasswordReset(PasswordResetConfirm("raw-token", "n3w-passw0rd")) }
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `the reset refuses a short or mismatched password and a missing code before any request`() = runTest {
        val vm = ForgotPasswordViewModel(accounts)
        vm.onNewPassword("12345678"); vm.onConfirmPassword("12345678")
        vm.confirm()
        assertEquals(R.string.reset_code_missing, vm.state.value.error?.messageRes)
        vm.onCode("tok"); vm.onNewPassword("short"); vm.onConfirmPassword("short")
        vm.confirm()
        assertEquals(R.string.password_min_length, vm.state.value.error?.messageRes)
        vm.onNewPassword("long-enough-1"); vm.onConfirmPassword("long-enough-2")
        vm.confirm()
        assertEquals(R.string.passwords_mismatch, vm.state.value.error?.messageRes)
        coVerify(exactly = 0) { api.confirmPasswordReset(any()) }
    }

    // ── Activation ─────────────────────────────────────────────────────────

    @Test
    fun `a fragment-only activation link works without typing an address`() = runTest {
        coEvery { api.verifyEmail(any()) } returns Response.success(Unit)
        val vm = ActivationViewModel(accounts)
        vm.onLink("https://example.test/verify#token=act-1")
        vm.activate()
        coVerify { api.verifyEmail(mapOf("token" to "act-1")) }
        assertTrue(vm.state.value.activated)
    }

    @Test
    fun `a bare token is sufficient and a refused link says so`() = runTest {
        coEvery { api.verifyEmail(any()) } returns json(400)
        val vm = ActivationViewModel(accounts)
        vm.onLink("act-1")
        vm.activate()
        coVerify { api.verifyEmail(mapOf("token" to "act-1")) }
        assertFalse(vm.state.value.activated)
        assertEquals(R.string.activation_failed, vm.state.value.error?.messageRes)
    }

    @Test
    fun resendingByPhoneSendsOnlyTheTrimmedNumberAndClearsOnChannelSwitch() = runTest {
        coEvery { api.resendVerification(any()) } returns Response.success(Unit)
        val vm = ActivationViewModel(accounts)
        vm.submitPhone(" +22600001234 ", null)
        coVerify(exactly = 1) { api.resendVerification(mapOf("phone" to "+22600001234")) }
        assertTrue(vm.state.value.linkSent)
        vm.clearDeliveryNotice()
        assertFalse(vm.state.value.linkSent)
    }

    @Test
    fun changingTheActivationAddressClearsThePreviousDeliveryNotice() = runTest {
        coEvery { api.resendVerification(any()) } returns Response.success(Unit)
        val vm = ActivationViewModel(accounts)
        vm.onEmail("first@example.test")
        vm.resend()
        assertTrue(vm.state.value.linkSent)
        vm.onEmail("second@example.test")
        assertFalse(vm.state.value.linkSent)
    }

    @Test
    fun `resending activation is neutral`() = runTest {
        coEvery { api.resendVerification(any()) } returns Response.success(Unit)
        val vm = ActivationViewModel(accounts)
        vm.onEmail("awa@example.test")
        vm.resend()
        coVerify { api.resendVerification(mapOf("email" to "awa@example.test")) }
        assertTrue(vm.state.value.linkSent)
    }

    // ── Change password ────────────────────────────────────────────────────

    private fun changeVm(current: String, new: String, confirm: String = new) =
        ChangePasswordViewModel(accounts).apply { onCurrent(current); onNewPassword(new); onConfirmPassword(confirm) }

    @Test
    fun `change password posts the two fields and succeeds`() = runTest {
        coEvery { api.changePassword(any()) } returns Response.success(Unit)
        val vm = changeVm("old-passw0rd", "new-passw0rd")
        vm.submit()
        coVerify { api.changePassword(ChangePasswordRequest("old-passw0rd", "new-passw0rd")) }
        assertTrue(vm.state.value.done)
        assertEquals("", vm.state.value.current)
    }

    @Test
    fun `a changed password replaces the one saved for biometric sign-in`() = runTest {
        every { tokenStorage.savedUsername } returns "awa"
        every { tokenStorage.savedPassword } returns "old-passw0rd"
        coEvery { api.changePassword(any()) } returns Response.success(Unit)
        changeVm("old-passw0rd", "new-passw0rd").submit()
        io.mockk.verify { tokenStorage.savedPassword = "new-passw0rd" }
    }

    @Test
    fun `no saved credentials means nothing is saved by a password change`() = runTest {
        every { tokenStorage.savedUsername } returns null
        every { tokenStorage.savedPassword } returns null
        coEvery { api.changePassword(any()) } returns Response.success(Unit)
        changeVm("old-passw0rd", "new-passw0rd").submit()
        io.mockk.verify(exactly = 0) { tokenStorage.savedPassword = any() }
    }

    @Test
    fun `a refused password change keeps the saved password`() = runTest {
        every { tokenStorage.savedUsername } returns "awa"
        every { tokenStorage.savedPassword } returns "old-passw0rd"
        coEvery { api.changePassword(any()) } returns json(401)
        changeVm("old-passw0rd", "new-passw0rd").submit()
        io.mockk.verify(exactly = 0) { tokenStorage.savedPassword = any() }
    }

    @Test
    fun `a password reset forgets the credentials saved for biometric sign-in`() = runTest {
        coEvery { api.confirmPasswordReset(any()) } returns Response.success(204, Unit)
        ForgotPasswordViewModel(accounts).apply {
            onCode("tok"); onNewPassword("n3w-passw0rd"); onConfirmPassword("n3w-passw0rd"); confirm()
        }
        io.mockk.verify(exactly = 1) { tokenStorage.clearCredentials() }
    }

    @Test
    fun `a wrong current password and a refused new one read differently`() = runTest {
        coEvery { api.changePassword(any()) } returns json(401)
        val wrong = changeVm("bad-current", "new-passw0rd")
        wrong.submit()
        assertEquals(R.string.change_password_wrong_current, wrong.state.value.error?.messageRes)

        coEvery { api.changePassword(any()) } returns
            json(400, """{"message":"Le nouveau mot de passe ne doit pas correspondre aux 5 derniers."}""")
        val reused = changeVm("old-passw0rd", "reused-passw0rd")
        reused.submit()
        assertEquals(R.string.change_password_failed, reused.state.value.error?.messageRes)
        assertEquals("Le nouveau mot de passe ne doit pas correspondre aux 5 derniers.", reused.state.value.error?.detail)
    }

    @Test
    fun `change password checks the rules locally first`() = runTest {
        changeVm("same-passw0rd", "same-passw0rd").also { it.submit() }.let {
            assertEquals(R.string.change_password_same, it.state.value.error?.messageRes)
        }
        changeVm("old-passw0rd", "short").also { it.submit() }.let {
            assertEquals(R.string.password_min_length, it.state.value.error?.messageRes)
        }
        changeVm("", "new-passw0rd").also { it.submit() }.let {
            assertEquals(R.string.change_password_current_required, it.state.value.error?.messageRes)
        }
        coVerify(exactly = 0) { api.changePassword(any()) }
    }

    // ── MFA challenge on the login screen ──────────────────────────────────

    private fun loginVm(auth: AuthRepository): LoginViewModel {
        val flags = mockk<FeatureFlagManager> { every { keycloakSsoEnabled } returns flowOf(false) }
        val keycloak = mockk<KeycloakAuthService> { every { isConfigured } returns false }
        return LoginViewModel(auth, flags, keycloak)
    }

    @Test
    fun `a challenged sign-in shows the code step, and a good code signs in`() = runTest {
        val auth = mockk<AuthRepository>()
        coEvery { auth.login(any(), any(), any()) } returns AuthResult.MfaRequired("mfa-jwt", enrolled = true)
        coEvery { auth.verifyMfa("mfa-jwt", "123456") } returns AuthResult.Success
        val vm = loginVm(auth)

        vm.login("awa", "pw")
        assertEquals(AuthResult.MfaRequired("mfa-jwt", true), vm.uiState.value.mfa)
        assertFalse(vm.uiState.value.isSuccess)

        vm.verifyMfa("123456")
        assertTrue(vm.uiState.value.isSuccess)
        assertNull(vm.uiState.value.mfa)
    }

    @Test
    fun `a malformed code is refused before the request, and back returns to the password form`() = runTest {
        val auth = mockk<AuthRepository>()
        coEvery { auth.login(any(), any(), any()) } returns AuthResult.MfaRequired("mfa-jwt", enrolled = true)
        val vm = loginVm(auth)
        vm.login("awa", "pw")

        vm.verifyMfa("12")
        assertEquals(R.string.mfa_invalid_format, vm.uiState.value.mfaError?.messageRes)
        coVerify(exactly = 0) { auth.verifyMfa(any(), any()) }

        vm.cancelMfa()
        assertNull(vm.uiState.value.mfa)
    }

    @Test
    fun `a refused password points at activation`() = runTest {
        val auth = mockk<AuthRepository>()
        coEvery { auth.login(any(), any(), any()) } returns
            AuthResult.Error(R.string.login_error_invalid_credentials, offerActivation = true)
        val vm = loginVm(auth)
        vm.login("awa", "pw")
        assertTrue(vm.uiState.value.showActivationHint)
    }

    @Test
    fun `account results map every failure to a resource`() = runTest {
        coEvery { api.resendVerification(any()) } throws IOException("offline")
        assertEquals(AccountResult.Failed(R.string.login_error_unreachable), accounts.resendActivation("a@example.test"))
    }
}
