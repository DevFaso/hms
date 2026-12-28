package com.bitnesttechs.hms.patient.features.account

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.*
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.launch
import retrofit2.HttpException

@HiltViewModel
class RecoveryContactsViewModel @Inject constructor(private val api: ApiService) : ViewModel() {
    var health by mutableStateOf<CredentialHealth?>(null)
        private set
    var verification by mutableStateOf<RecoveryContact?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    init { refresh() }
    fun refresh() = run { health = api.credentialHealth() }

    fun send(contact: RecoveryContact) = run {
        val snapshot = api.credentialHealth()
        health = snapshot
        require(snapshot.recoveryContacts.any { it == contact } && !contact.verified)
        require(contact.contactType != "PHONE" || snapshot.phoneRecoveryAvailable)
        api.sendRecoveryCode(contact.id, mapOf("confirmedContactValue" to contact.contactValue))
        verification = contact
    }

    fun verify(code: String) = run {
        val contact = requireNotNull(verification)
        val verified = api.verifyRecoveryCode(contact.id, mapOf("code" to code.trim()))
        require(verified.id == contact.id && verified.contactValue == contact.contactValue && verified.verified)
        health = health?.let { it.copy(recoveryContacts = it.recoveryContacts.map { row -> if (row.id == verified.id) verified else row }) }
        verification = null
    }

    private fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        viewModelScope.launch {
            try { action() }
            catch (e: IOException) { failed = true }
            catch (e: HttpException) { failed = true }
            catch (e: IllegalArgumentException) { failed = true }
            finally { busy = false }
        }
    }
}

@Composable
fun RecoveryContactsScreen(onBack: () -> Unit, vm: RecoveryContactsViewModel = hiltViewModel()) {
    var code by remember(vm.verification) { mutableStateOf("") }
    var selected by remember { mutableStateOf<RecoveryContact?>(null) }
    val health = vm.health
    AccountFormScaffold(stringResource(R.string.recovery_contacts_title), onBack) {
        if (health != null) {
            Text(stringResource(R.string.recovery_mfa) + " " + health.verifiedMfaCount)
            health.recoveryContacts.forEach { row ->
                Text(row.contactValue)
                Text(stringResource(if (row.verified) R.string.recovery_verified else R.string.recovery_unverified))
                if (row.primaryContact) Text(stringResource(R.string.recovery_primary))
                if (!row.verified && (row.contactType != "PHONE" || health.phoneRecoveryAvailable)) {
                    TextButton(onClick = { selected = row }, enabled = !vm.busy) {
                        Text(stringResource(R.string.recovery_send))
                    }
                }
                if (vm.verification?.id == row.id) {
                    PasswordField(code, { code = it }, stringResource(R.string.recovery_code))
                    BusyButton(stringResource(R.string.recovery_confirm), vm.busy, code.isNotBlank()) { vm.verify(code) }
                }
                HorizontalDivider()
            }
        }
        if (vm.failed) Text(stringResource(R.string.recovery_failed))
        TextButton(onClick = vm::refresh, enabled = !vm.busy) { Text(stringResource(R.string.retry)) }
    }
    selected?.let { contact ->
        AlertDialog(onDismissRequest = { selected = null }, title = {
            Text(stringResource(R.string.recovery_send))
        }, text = { Text(contact.contactValue) }, confirmButton = {
            TextButton(onClick = { selected = null; vm.send(contact) }) {
                Text(stringResource(R.string.recovery_confirm))
            }
        }, dismissButton = { TextButton(onClick = { selected = null }) { Text(stringResource(R.string.recovery_cancel)) } })
    }
}
