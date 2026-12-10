package com.bitnesttechs.hms.patient.features.account

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class AccountEmailChangeViewModel @Inject constructor(
    private val api: ApiService,
    private val tokens: com.bitnesttechs.hms.patient.core.auth.TokenStorage,
    private val auth: com.bitnesttechs.hms.patient.core.auth.AuthRepository
) : ViewModel() {
    private var owner: String? = null
    var pending by mutableStateOf(false)
        private set
    var done by mutableStateOf(false)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    fun request(email: String, password: String, verifyCurrent: Boolean = false) = submit {
        val result = if (verifyCurrent) api.verifyCurrentEmail(mapOf("currentPassword" to password))
        else api.requestAccountEmail(mapOf("newEmail" to email.trim(), "currentPassword" to password))
        if (result.isSuccessful) {
            pending = true
            val sent = result.body()?.delivery.orEmpty().any { it.outcome == "SENT" || it.outcome == "QUEUED" }
            message = if (sent) R.string.account_email_sent else R.string.account_email_undelivered
        } else message = R.string.account_email_failed
    }

    fun confirm(code: String, verifyCurrent: Boolean = false) = submit {
        val result = if (verifyCurrent) api.confirmCurrentEmail(mapOf("code" to code.trim()))
        else api.confirmAccountEmail(mapOf("code" to code.trim()))
        if (result.isSuccessful) {
            done = true
            pending = false
        } else if (result.code() == 410) {
            pending = false
            message = R.string.account_email_expired
        } else message = R.string.account_email_failed
    }

    fun restart() { pending = false; message = null }

    private fun submit(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            try {
                auth.ensureUserId()
                val id = checkNotNull(tokens.userId)
                check(!pending || id == owner)
                action()
                check(id == tokens.userId)
                owner = id
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) {
                if (owner != tokens.userId) { pending = false; done = false }
                message = R.string.account_email_failed
            }
            finally { busy = false }
        }
    }
}

@Composable
fun AccountEmailChangeScreen(onBack: () -> Unit, verifyCurrent: Boolean = false, vm: AccountEmailChangeViewModel = hiltViewModel()) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    LaunchedEffect(vm.pending) { code = ""; password = "" }
    AccountFormScaffold(stringResource(if (verifyCurrent) R.string.login_choices_verify_email else R.string.account_email_title), onBack) {
        when {
            vm.done -> ConfirmationText(stringResource(if (verifyCurrent) R.string.login_choices_verified else R.string.account_email_done))
            vm.pending -> {
                PasswordField(code, { code = it }, stringResource(R.string.account_email_code))
                BusyButton(stringResource(R.string.account_email_confirm), vm.busy, code.isNotBlank()) { vm.confirm(code, verifyCurrent) }
                TextButton(onClick = vm::restart, enabled = !vm.busy) { Text(stringResource(R.string.account_email_restart)) }
            }
            else -> {
                if (!verifyCurrent) OutlinedTextField(email, { email = it }, singleLine = true, enabled = !vm.busy,
                    label = { Text(stringResource(R.string.account_email_new)) })
                PasswordField(password, { password = it }, stringResource(R.string.current_password))
                BusyButton(stringResource(R.string.account_email_request), vm.busy, (verifyCurrent || email.isNotBlank()) && password.isNotEmpty()) {
                    vm.request(email, password, verifyCurrent)
                }
            }
        }
        vm.message?.let { Text(stringResource(it)) }
    }
}
