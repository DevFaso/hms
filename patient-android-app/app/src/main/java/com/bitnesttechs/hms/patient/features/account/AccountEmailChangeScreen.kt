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
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class AccountEmailChangeViewModel @Inject constructor(private val api: ApiService) : ViewModel() {
    var pending by mutableStateOf(false)
        private set
    var done by mutableStateOf(false)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    fun request(email: String, password: String) = submit {
        val result = api.requestAccountEmail(mapOf("newEmail" to email.trim(), "currentPassword" to password))
        if (result.isSuccessful) {
            pending = true
            val sent = result.body()?.delivery.orEmpty().any { it.outcome == "SENT" || it.outcome == "QUEUED" }
            message = if (sent) R.string.account_email_sent else R.string.account_email_undelivered
        } else message = R.string.account_email_failed
    }

    fun confirm(code: String) = submit {
        val result = api.confirmAccountEmail(mapOf("code" to code.trim()))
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
            try { action() }
            catch (e: IOException) { message = R.string.account_email_failed }
            finally { busy = false }
        }
    }
}

@Composable
fun AccountEmailChangeScreen(onBack: () -> Unit, vm: AccountEmailChangeViewModel = hiltViewModel()) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    LaunchedEffect(vm.pending) { code = ""; password = "" }
    AccountFormScaffold(stringResource(R.string.account_email_title), onBack) {
        when {
            vm.done -> ConfirmationText(stringResource(R.string.account_email_done))
            vm.pending -> {
                PasswordField(code, { code = it }, stringResource(R.string.account_email_code))
                BusyButton(stringResource(R.string.account_email_confirm), vm.busy, code.isNotBlank()) { vm.confirm(code) }
                TextButton(onClick = vm::restart, enabled = !vm.busy) { Text(stringResource(R.string.account_email_restart)) }
            }
            else -> {
                OutlinedTextField(email, { email = it }, singleLine = true, enabled = !vm.busy,
                    label = { Text(stringResource(R.string.account_email_new)) })
                PasswordField(password, { password = it }, stringResource(R.string.current_password))
                BusyButton(stringResource(R.string.account_email_request), vm.busy, email.isNotBlank() && password.isNotEmpty()) {
                    vm.request(email, password)
                }
            }
        }
        vm.message?.let { Text(stringResource(it)) }
    }
}
