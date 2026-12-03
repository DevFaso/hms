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

    fun request(newPhone: String? = null) {
        if (busy || newPhone?.isBlank() == true) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                auth.ensureUserId()
                val id = checkNotNull(tokens.userId)
                val response = if (newPhone == null) api.getOwnAccountPhone() else {
                    check(id == owner)
                    api.updateOwnAccountPhone(AccountPhone(newPhone.trim()))
                }
                check(id == tokens.userId)
                if (response.isSuccessful) {
                    phone = checkNotNull(response.body())
                    owner = id
                } else {
                    if (response.code() == 401 || response.code() == 403) phone = null
                    error = FailureText.resForStatus(response.code())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (owner != tokens.userId) phone = null
                error = FailureText.resFor(failure)
            } finally { busy = false }
        }
    }
}

@Composable
fun AccountPhoneScreen(vm: AccountPhoneViewModel = hiltViewModel(), back: () -> Unit) {
    var draft by remember(vm.phone) { mutableStateOf(vm.phone?.phoneNumber.orEmpty()) }
    LaunchedEffect(vm) { vm.request() }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = back) { Text(stringResource(R.string.back)) }
        Text(stringResource(R.string.account_phone_title), style = MaterialTheme.typography.titleLarge)
        if (vm.busy) LinearProgressIndicator()
        vm.error?.let { Text(stringResource(it)) }
        if (vm.phone != null) {
            OutlinedTextField(draft, { draft = it }, enabled = !vm.busy, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                label = { Text(stringResource(R.string.phone)) })
            Button(onClick = { vm.request(draft) }, enabled = !vm.busy && draft.isNotBlank()
                && draft.trim() != vm.phone?.phoneNumber) { Text(stringResource(R.string.save)) }
        } else if (!vm.busy && vm.error != null) {
            TextButton(onClick = { vm.request() }) { Text(stringResource(R.string.retry)) }
        }
    }
}
