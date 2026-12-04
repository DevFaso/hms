package com.bitnesttechs.hms.patient.features.profile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.models.AccountIdentityDto
import com.bitnesttechs.hms.patient.core.models.AccountNames
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AccountIdentityViewModel @Inject constructor(
    private val api: ApiService, private val auth: AuthRepository, private val tokens: TokenStorage
) : ViewModel() {
    var account by mutableStateOf<AccountIdentityDto?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun load() = request(null)

    fun save(first: String, last: String) {
        val old = account ?: return
        val names = AccountNames(first.trim().takeUnless { it == old.firstName },
            last.trim().takeUnless { it == old.lastName })
        if (first.isNotBlank() && last.isNotBlank() && (names.firstName != null || names.lastName != null)) request(names)
    }

    private fun request(names: AccountNames?) {
        if (busy) return
        busy = true
        failed = false
        viewModelScope.launch {
            try {
                auth.ensureUserId()
                val id = checkNotNull(tokens.userId)
                val result = if (names == null) api.getAccountIdentity(id) else {
                    check(account?.id == id)
                    api.updateAccountNames(id, names)
                }
                if (tokens.userId != id || result.code() in listOf(401, 403, 404)) account = null
                check(result.isSuccessful && tokens.userId == id)
                val updated = checkNotNull(result.body())
                check(updated.id == id)
                account = updated
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (tokens.userId != account?.id) account = null
                failed = true
            } finally { busy = false }
        }
    }
}

@Composable
fun AccountIdentityScreen(vm: AccountIdentityViewModel = hiltViewModel(), back: () -> Unit) {
    val account = vm.account
    var first by remember(account) { mutableStateOf(account?.firstName.orEmpty()) }
    var last by remember(account) { mutableStateOf(account?.lastName.orEmpty()) }
    LaunchedEffect(vm) { vm.load() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = back) { Text(stringResource(R.string.back)) }
        Text(stringResource(R.string.account_identity_title), style = MaterialTheme.typography.titleLarge)
        if (vm.busy) LinearProgressIndicator()
        if (vm.failed) {
            Text(stringResource(R.string.error_generic))
            if (account == null) TextButton(onClick = vm::load) { Text(stringResource(R.string.retry)) }
        }
        if (account != null) {
            account.username?.let { Text(stringResource(R.string.account_identity_username, it)) }
            OutlinedTextField(first, { first = it }, singleLine = true, enabled = !vm.busy,
                label = { Text(stringResource(R.string.account_given_name)) })
            OutlinedTextField(last, { last = it }, singleLine = true, enabled = !vm.busy,
                label = { Text(stringResource(R.string.account_family_name)) })
            Button(onClick = { vm.save(first, last) }, enabled = !vm.busy && first.isNotBlank() && last.isNotBlank()
                && (first.trim() != account.firstName || last.trim() != account.lastName)) {
                Text(stringResource(R.string.save))
            }
        }
    }
}
