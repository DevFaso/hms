package com.bitnesttechs.hms.patient.features.profile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.models.AccountPhone
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.network.FailureText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AccountPhoneViewModel @Inject constructor(
    private val api: ApiService, private val tokens: TokenStorage, private val auth: AuthRepository
) : ViewModel() {
    var phone by mutableStateOf<AccountPhone?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    private var owner: String? = null

    var pendingNumber by mutableStateOf<String?>(null)
        private set
    private var challengeId: String? = null

    fun restart() {
        pendingNumber = null
        challengeId = null
    }

    fun request(newPhone: String? = null, code: String? = null) {
        if (busy || newPhone?.isBlank() == true) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                auth.ensureUserId()
                val id = checkNotNull(tokens.userId)
                val response = if (newPhone == null) api.getOwnAccountPhone() else {
                    check(id == owner)
                    if (code != null) check(newPhone == pendingNumber && challengeId != null)
                    api.updateOwnAccountPhone(AccountPhone(newPhone.trim(), if (code == null) null else challengeId, code))
                }
                check(id == tokens.userId)
                if (response.isSuccessful) {
                    val result = checkNotNull(response.body())
                    check(newPhone == null || code != null || result.challengeId != null)
                    phone = AccountPhone(result.phoneNumber)
                    challengeId = result.challengeId
                    pendingNumber = if (challengeId == null) null else newPhone
                    owner = id
                } else {
                    if (response.code() == 401 || response.code() == 403) { phone = null; restart() }
                    error = FailureText.resForStatus(response.code())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (owner != tokens.userId) { phone = null; restart() }
                error = FailureText.resFor(failure)
            } finally { busy = false }
        }
    }
}

@Composable
fun AccountPhoneScreen(vm: AccountPhoneViewModel = hiltViewModel(), back: () -> Unit) {
    var draft by remember(vm.phone) { mutableStateOf(vm.phone?.phoneNumber.orEmpty()) }
    var code by remember(vm.pendingNumber) { mutableStateOf("") }
    LaunchedEffect(vm) { vm.request() }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = back) { Text(stringResource(R.string.back)) }
        Text(stringResource(R.string.account_phone_title), style = MaterialTheme.typography.titleLarge)
        if (vm.busy) LinearProgressIndicator()
        vm.error?.let { Text(stringResource(it)) }
        if (vm.phone != null) {
            OutlinedTextField(draft, { draft = it }, enabled = !vm.busy && vm.pendingNumber == null, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                label = { Text(stringResource(R.string.phone)) })
            if (vm.pendingNumber == null) {
                Button(onClick = { vm.request(draft) }, enabled = !vm.busy && draft.isNotBlank()
                    && draft.trim() != vm.phone?.phoneNumber) { Text(stringResource(R.string.account_email_request)) }
            } else {
                OutlinedTextField(code, { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true,
                    label = { Text(stringResource(R.string.account_email_code)) })
                Button(onClick = { vm.request(vm.pendingNumber, code) }, enabled = !vm.busy && code.length == 6) {
                    Text(stringResource(R.string.save))
                }
                TextButton(onClick = vm::restart, enabled = !vm.busy) { Text(stringResource(R.string.account_email_restart)) }
            }
        } else if (!vm.busy && vm.error != null) {
            TextButton(onClick = { vm.request() }) { Text(stringResource(R.string.retry)) }
        }
    }
}
