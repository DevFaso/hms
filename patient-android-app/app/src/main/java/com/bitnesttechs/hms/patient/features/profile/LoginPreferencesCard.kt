package com.bitnesttechs.hms.patient.features.profile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.models.LoginPreferences
import com.bitnesttechs.hms.patient.core.models.LoginChoicesUpdate
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.network.FailureText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
class LoginPreferencesViewModel @Inject constructor(
    private val api: ApiService, private val tokens: TokenStorage, private val auth: AuthRepository
) : ViewModel() {
    var state by mutableStateOf<LoginPreferences?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    private var owner: String? = null
    var phoneChallenge by mutableStateOf<String?>(null)
        private set
    fun restartPhone() { phoneChallenge = null }

    fun verifyPhone(code: String? = null) {
        if (busy) return
        busy = true; error = null
        viewModelScope.launch {
            try {
                auth.ensureUserId()
                val id = checkNotNull(tokens.userId)
                check(id == owner)
                val challenge = phoneChallenge
                if (challenge == null) {
                    val result = api.requestLoginPhoneVerification(emptyMap())
                    check(id == tokens.userId)
                    phoneChallenge = checkNotNull(result.challengeId)
                } else {
                    api.confirmLoginPhoneVerification(mapOf("challengeId" to challenge, "code" to checkNotNull(code)))
                    val result = api.loginPreferences()
                    check(id == tokens.userId)
                    state = result; phoneChallenge = null
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (owner != tokens.userId) { state = null; phoneChallenge = null }
                error = FailureText.resFor(failure)
            } finally { busy = false }
        }
    }

    fun request(update: LoginChoicesUpdate? = null) {
        if (busy) return
        busy = true; error = null
        viewModelScope.launch {
            try {
                auth.ensureUserId()
                val id = checkNotNull(tokens.userId)
                check(update == null || owner == id)
                val result = if (update == null) api.loginPreferences() else api.saveLoginPreferences(update)
                check(id == tokens.userId)
                state = result; owner = id
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (owner != tokens.userId) state = null
                error = FailureText.resFor(failure)
            } finally { busy = false }
        }
    }
}

@Composable
fun LoginPreferencesCard(verifyEmail: () -> Unit, vm: LoginPreferencesViewModel = hiltViewModel()) {
    LaunchedEffect(Unit) { vm.request() }
    var code by remember(vm.phoneChallenge) { mutableStateOf("") }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.login_choices_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.login_choices_help))
        vm.state?.let { state ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.login_choices_email), Modifier.weight(1f))
                Switch(state.loginByEmail, { vm.request(LoginChoicesUpdate(it, state.loginByPhone)) },
                    enabled = !vm.busy && state.emailUnavailableReason != "STAFF" && (state.loginByEmail || state.emailUnavailableReason == null))
            }
            LoginChoiceReason(state.emailUnavailableReason)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.login_choices_phone), Modifier.weight(1f))
                Switch(state.loginByPhone, { vm.request(LoginChoicesUpdate(state.loginByEmail, it)) },
                    enabled = !vm.busy && state.phoneUnavailableReason != "STAFF" && (state.loginByPhone || state.phoneUnavailableReason == null))
            }
            LoginChoiceReason(state.phoneUnavailableReason)
            if (state.emailUnavailableReason == "UNVERIFIED") {
                TextButton(onClick = verifyEmail, enabled = !vm.busy) { Text(stringResource(R.string.login_choices_verify_email)) }
            }
            if (state.phoneUnavailableReason == "UNVERIFIED") {
                if (vm.phoneChallenge != null) {
                    OutlinedTextField(code, { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
                        label = { Text(stringResource(R.string.login_choices_code)) }, singleLine = true)
                    TextButton(onClick = { vm.verifyPhone(code) }, enabled = !vm.busy && code.length == 6) { Text(stringResource(R.string.save)) }
                    TextButton(onClick = vm::restartPhone, enabled = !vm.busy) { Text(stringResource(R.string.cancel)) }
                } else {
                    TextButton(onClick = { vm.verifyPhone() }, enabled = !vm.busy) { Text(stringResource(R.string.login_choices_verify_phone)) }
                }
            }
        }
        vm.error?.let { Text(stringResource(it)) }
        TextButton(onClick = { vm.request() }, enabled = !vm.busy) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
private fun LoginChoiceReason(code: String?) {
    val id = when (code) {
        "STAFF" -> R.string.login_choices_staff
        "MISSING" -> R.string.login_choices_missing
        "SHARED" -> R.string.login_choices_shared
        "UNVERIFIED" -> R.string.login_choices_unverified
        else -> null
    }
    id?.let { Text(stringResource(it)) }
}
