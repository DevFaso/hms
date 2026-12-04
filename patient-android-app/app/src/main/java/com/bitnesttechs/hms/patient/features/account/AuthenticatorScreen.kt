package com.bitnesttechs.hms.patient.features.account

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.hilt.navigation.compose.hiltViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.AuthenticatorEnrollment
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.launch
import retrofit2.HttpException

@HiltViewModel
class AuthenticatorViewModel @Inject constructor(private val api: ApiService) : ViewModel() {
    var enabled by mutableStateOf<Boolean?>(null)
        private set
    var pending by mutableStateOf<AuthenticatorEnrollment?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    init { reload() }
    fun reload() = submit { enabled = api.authenticatorStatus().mfaEnabled }
    fun enroll(proof: String?) = submit { pending = api.enrollAuthenticator(proof) }
    fun cancelSetup() { pending = null; failed = false }
    fun confirm(code: String) = submit {
        api.confirmAuthenticator(mapOf("code" to code))
        pending = null
        enabled = true
    }
    fun remove(proof: String) = submit {
        api.removeAuthenticator(proof)
        enabled = false
    }

    private fun submit(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        viewModelScope.launch {
            try { action() }
            catch (e: IOException) { failed = true }
            catch (e: HttpException) { failed = true }
            finally { busy = false }
        }
    }
}

@Composable
fun AuthenticatorScreen(onBack: () -> Unit, vm: AuthenticatorViewModel = hiltViewModel()) {
    var proof by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf(false) }
    val enabled = vm.enabled
    val pending = vm.pending
    LaunchedEffect(enabled, pending) { proof = ""; code = "" }
    AccountFormScaffold(stringResource(R.string.authenticator_title), onBack) {
        if (enabled == null) {
            BusyButton(stringResource(R.string.authenticator_reload), vm.busy, onClick = vm::reload)
        } else {
            Text(stringResource(if (enabled) R.string.authenticator_enabled else R.string.authenticator_disabled))
            if (pending != null) {
                Text(stringResource(R.string.authenticator_setup))
                Text(pending.secret)
                Text(stringResource(R.string.authenticator_backup))
                Text(pending.backupCodes.joinToString("  "))
                PasswordField(code, { code = it }, stringResource(R.string.authenticator_new_code))
                BusyButton(stringResource(R.string.authenticator_confirm), vm.busy, code.length == 6) { vm.confirm(code) }
                TextButton(onClick = vm::cancelSetup, enabled = !vm.busy) { Text(stringResource(R.string.authenticator_cancel)) }
            } else {
                if (enabled) PasswordField(proof, { proof = it }, stringResource(R.string.authenticator_proof))
                BusyButton(stringResource(if (enabled) R.string.authenticator_replace else R.string.authenticator_add),
                    vm.busy, !enabled || proof.isNotBlank()) { vm.enroll(if (enabled) proof else null) }
                if (enabled) TextButton(onClick = { removing = true }, enabled = !vm.busy && proof.isNotBlank()) {
                    Text(stringResource(R.string.authenticator_remove))
                }
            }
        }
        if (vm.failed) Text(stringResource(R.string.authenticator_failed))
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text(stringResource(R.string.authenticator_remove)) },
        confirmButton = { TextButton(onClick = { removing = false; vm.remove(proof) }) { Text(stringResource(R.string.authenticator_remove)) } },
        dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.authenticator_cancel)) } }
    )
}
