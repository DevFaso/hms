package com.bitnesttechs.hms.patient.features.account

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class FirstLoginSetupViewModel @Inject constructor(
    private val api: ApiService, private val auth: AuthRepository, private val storage: TokenStorage
) : ViewModel() {
    val rename = storage.needsUsernameChange
    val rotate = storage.needsPasswordChange
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var done by mutableStateOf(false)
        private set

    fun complete(username: String, current: String, password: String) {
        if (busy) return
        busy = true
        failed = false
        viewModelScope.launch {
            try {
                val fields = buildMap {
                    put("currentPassword", current)
                    if (rename) put("newUsername", username.trim())
                    if (rotate) put("newPassword", password)
                }
                if (api.completeSetup(fields).isSuccessful) {
                    storage.clearCredentials()
                    auth.logout()
                    done = true
                } else failed = true
            } catch (e: IOException) { failed = true }
            finally { busy = false }
        }
    }

    fun signOut() {
        if (busy) return
        busy = true
        viewModelScope.launch { auth.logout(); done = true }
    }
}

@Composable
fun FirstLoginSetupScreen(vm: FirstLoginSetupViewModel = hiltViewModel(), onSignedOut: () -> Unit) {
    var username by remember { mutableStateOf("") }
    var current by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    LaunchedEffect(vm.done) { if (vm.done) onSignedOut() }
    AccountFormScaffold(stringResource(R.string.first_setup_title), vm::signOut) {
        Text(stringResource(R.string.first_setup_info))
        if (vm.rename) OutlinedTextField(value = username, onValueChange = { username = it },
            label = { Text(stringResource(R.string.first_setup_username)) }, singleLine = true)
        PasswordField(current, { current = it }, stringResource(R.string.current_password))
        if (vm.rotate) {
            PasswordField(password, { password = it }, stringResource(R.string.new_password))
            PasswordField(confirm, { confirm = it }, stringResource(R.string.confirm_password))
        }
        val validName = !vm.rename || username.trim().matches(Regex("[a-zA-Z0-9._-]{3,50}"))
        val validPassword = !vm.rotate || (password.length >= 8 && password == confirm && password != current)
        BusyButton(stringResource(R.string.first_setup_submit), vm.busy, validName && validPassword && current.isNotEmpty()) {
            vm.complete(username, current, password)
        }
        if (vm.failed) Text(stringResource(R.string.first_setup_failed))
        TextButton(onClick = vm::signOut, enabled = !vm.busy) { Text(stringResource(R.string.sign_out)) }
    }
}
