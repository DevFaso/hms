package com.bitnesttechs.hms.patient.features.account

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.hilt.navigation.compose.hiltViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.AuthenticatorEnrollment
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.network.ServerMessage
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
    /** The server's own localised sentence for the refusal (`mfa.stepup.*`), when it sent one. */
    var reason by mutableStateOf<String?>(null)
        private set

    init { reload() }
    fun reload() = submit { enabled = api.authenticatorStatus().mfaEnabled }
    fun enroll(proof: String?) = submit { pending = api.enrollAuthenticator(proof) }
    fun cancelSetup() { pending = null; failed = false; reason = null }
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
        reason = null
        viewModelScope.launch {
            try { action() }
            catch (e: IOException) { failed = true }
            catch (e: HttpException) {
                // Only `message`: the status text ("Forbidden") is not a reason.
                reason = ServerMessage.parse(
                    runCatching { e.response()?.errorBody()?.string() }.getOrNull(), includeStatusText = false)
                failed = true
            }
            finally { busy = false }
        }
    }
}

/** The activity window behind a Compose context, or null in a preview. */
private fun Context.window(): Window? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context.window
        context = context.baseContext
    }
    return null
}

/**
 * Keeps the setup key and the backup codes out of screenshots, screen
 * recordings and the recent-apps preview while they are on screen.
 */
internal fun secureWindow(window: Window?, secure: Boolean) {
    window ?: return
    if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

/** Sets FLAG_SECURE while [secretsShown], and clears it when they leave the screen. */
@Composable
internal fun SecureWhile(secretsShown: Boolean) {
    val window = LocalContext.current.window()
    DisposableEffect(window, secretsShown) {
        if (secretsShown) secureWindow(window, true)
        onDispose { if (secretsShown) secureWindow(window, false) }
    }
}

/** The six-digit authenticator code: digits only, masked, on the numeric keypad. */
internal val AuthenticatorCodeKeyboard = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)

@Composable
fun AuthenticatorScreen(onBack: () -> Unit, vm: AuthenticatorViewModel = hiltViewModel()) {
    var proof by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf(false) }
    val enabled = vm.enabled
    val pending = vm.pending
    LaunchedEffect(enabled, pending) { proof = ""; code = "" }
    SecureWhile(secretsShown = pending != null)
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
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
                    label = { Text(stringResource(R.string.authenticator_new_code)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = AuthenticatorCodeKeyboard,
                    modifier = Modifier.fillMaxWidth()
                )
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
        if (vm.failed) Text(vm.reason?.takeIf { it.isNotBlank() } ?: stringResource(R.string.authenticator_failed))
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text(stringResource(R.string.authenticator_remove)) },
        confirmButton = { TextButton(onClick = { removing = false; vm.remove(proof) }) { Text(stringResource(R.string.authenticator_remove)) } },
        dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.authenticator_cancel)) } }
    )
}
