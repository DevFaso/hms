package com.bitnesttechs.hms.patient.features.profile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import java.util.Locale
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.models.AccountActivityDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AccountActivityViewModel @Inject constructor(
    private val api: ApiService,
    private val auth: AuthRepository,
    private val tokens: TokenStorage
) : ViewModel() {
    val rows = MutableStateFlow<List<AccountActivityDto>>(emptyList())
    val total = MutableStateFlow<Long?>(null)
    val loading = MutableStateFlow(false)
    val failed = MutableStateFlow(false)

    fun load() {
        if (loading.value) return
        loading.value = true
        failed.value = false
        rows.value = emptyList()
        total.value = null
        viewModelScope.launch {
            try {
                auth.ensureUserId()
                val id = checkNotNull(tokens.userId)
                val (items, count) = com.bitnesttechs.hms.patient.core.network.allRecordPages { index ->
                    check(tokens.userId == id)
                    val response = api.ownActivity(id, page = index)
                    check(response.isSuccessful && tokens.userId == id)
                    requireNotNull(response.body())
                }
                rows.value = items
                total.value = count
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed.value = true
            } finally {
                loading.value = false
            }
        }
    }
}

@Composable
fun AccountActivityScreen(vm: AccountActivityViewModel = hiltViewModel(), back: () -> Unit) {
    val rows by vm.rows.collectAsState()
    val loading by vm.loading.collectAsState()
    val failed by vm.failed.collectAsState()
    LaunchedEffect(vm) { vm.load() }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        TextButton(onClick = back) { Text(stringResource(R.string.back)) }
        Text(stringResource(R.string.account_activity), style = MaterialTheme.typography.titleLarge)
        vm.total.collectAsState().value?.let { Text(stringResource(R.string.records_server_total, it)) }
        when {
            loading -> CircularProgressIndicator()
            failed -> {
                Text(stringResource(R.string.error_generic))
                TextButton(onClick = vm::load) { Text(stringResource(R.string.retry)) }
            }
            rows.isEmpty() -> Text(stringResource(R.string.account_activity_empty))
            else -> LazyColumn {
                items(rows, key = { it.id }) { row ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text(activityLabel(row.eventType), style = MaterialTheme.typography.titleMedium)
                        listOfNotNull(recordDateTime(row.eventTimestamp), row.device,
                            row.visibleAddress, row.hospitalName, row.status?.let { activityLabel(it) })
                            .filter { it.isNotBlank() }.forEach { Text(it) }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun activityLabel(code: String?): String {
    val context = LocalContext.current
    val key = "activity_" + code.orEmpty().lowercase(java.util.Locale.ROOT)
    val id = context.resources.getIdentifier(key, "string", context.packageName)
    return if (id == 0) stringResource(R.string.account_activity) else stringResource(id)
}

@Composable
internal fun recordDateTime(raw: String?): String? {
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
    val format = java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.SHORT).withLocale(locale)
    return com.bitnesttechs.hms.patient.features.messages.ChatTime.parse(raw)?.format(format)
}
