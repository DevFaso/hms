package com.bitnesttechs.hms.patient.features.healthrecords

import androidx.compose.foundation.layout.*
import com.bitnesttechs.hms.patient.core.time.PatientDates
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.*
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import retrofit2.HttpException
import retrofit2.Response

@HiltViewModel
class RecordRightsModel @Inject constructor(private val api: ApiService) : ViewModel() {
    private fun <T> Response<T>.value(): T {
        if (!isSuccessful) throw HttpException(this)
        return requireNotNull(body())
    }

    suspend fun hospitals() = api.getHealthSummary().value().data?.profile?.hospitalRecords.orEmpty()
    suspend fun downloadCopy(id: String) = readRecordCopy(api, id)
    suspend fun history() = api.recordRequests().value()
    suspend fun submit(body: NewRecordRequest) = api.submitRecordRequest(body).value()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordRightsScreen(vm: RecordRightsModel = hiltViewModel(), back: () -> Unit) {
    var hospitals by remember { mutableStateOf(emptyList<RecordHospital>()) }
    var rows by remember { mutableStateOf<List<RecordRequestDto>?>(null) }
    var hospital by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("COPY") }
    var reason by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(attempt) {
        failed = false
        try {
            rows = vm.history()
            hospitals = vm.hospitals()
            if (hospitals.none { it.hospitalId == hospital }) hospital = hospitals.singleOrNull()?.hospitalId.orEmpty()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { failed = true }
    }
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.rr_title)) },
        navigationIcon = { TextButton(onClick = back) { Text(stringResource(R.string.back)) } }) }) { padding ->
        LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(stringResource(R.string.rr_intro))
                if (failed) {
                    Text(stringResource(R.string.rr_failed))
                    TextButton(onClick = { attempt++ }, enabled = !saving) { Text(stringResource(R.string.retry)) }
                }
                if (sent) Text(stringResource(R.string.rr_sent))
                Text(stringResource(R.string.rr_hospital))
                hospitals.forEach { option ->
                    FilterChip(selected = hospital == option.hospitalId, enabled = !saving,
                        onClick = { hospital = option.hospitalId }, label = { Text(option.hospitalName ?: option.hospitalId) })
                }
                Text(stringResource(R.string.rr_kind))
                listOf("COPY" to R.string.rr_copy, "CORRECTION" to R.string.rr_correction).forEach { (value, label) ->
                    FilterChip(selected = kind == value, enabled = !saving, onClick = { kind = value },
                        label = { Text(stringResource(label)) })
                }
                OutlinedTextField(reason, { reason = it }, enabled = !saving, label = { Text(stringResource(R.string.rr_purpose)) })
                if (kind == "CORRECTION") OutlinedTextField(description, { description = it }, enabled = !saving,
                    label = { Text(stringResource(R.string.rr_description)) })
                val body = NewRecordRequest.from(hospital, kind, reason, description)
                Button(enabled = body != null && !saving, onClick = {
                    if (body != null && !saving) {
                        saving = true
                        failed = false
                        sent = false
                        scope.launch {
                            try {
                                val added = vm.submit(body)
                                rows = listOf(added) + rows.orEmpty().filter { it.id != added.id }
                                reason = ""
                                description = ""
                                sent = true
                            } catch (e: CancellationException) { throw e } catch (e: Exception) { failed = true }
                            finally { saving = false }
                        }
                    }
                }) { Text(stringResource(R.string.rr_submit)) }
                Text(stringResource(R.string.rr_history), style = MaterialTheme.typography.titleLarge)
                if (rows == null && !failed) CircularProgressIndicator()
                if (rows?.isEmpty() == true) Text(stringResource(R.string.rr_empty))
            }
            items(rows.orEmpty(), key = { it.id }) { row ->
                Column {
                    HorizontalDivider()
                    Text(stringResource(if (row.requestKind == "CORRECTION") R.string.rr_correction else R.string.rr_copy))
                    row.hospitalName?.let { Text(it) }
                    val status = when (row.status) {
                        "PENDING" -> R.string.rr_pending
                        "DENIED" -> R.string.rr_denied
                        "CANCELLED" -> R.string.rr_cancelled
                        "FULFILLED" -> R.string.rr_fulfilled
                        else -> null
                    }
                    Text(status?.let { stringResource(it) } ?: row.status)
                    Text(PatientDates.dateTime(row.requestedOn))
                    row.dueOn?.let { Text(stringResource(R.string.rr_target) + " " + PatientDates.dateTime(it)) }
                    row.purpose?.let { Text(it) }
                    if (row.requestKind == "CORRECTION") row.scopeDescription?.let { Text(it) }
                    row.decisionNote?.let { Text(stringResource(R.string.rr_decision) + " " + it) }
                    listOfNotNull(row.decidedAt?.let { PatientDates.dateTime(it) }, row.decidedByName).forEach { Text(it) }
                    if (row.copyDownloadable == true) ApprovedRecordCopyButton(row.id, vm::downloadCopy)
                    if (row.copyDownloadable == true) row.copyAvailableUntil?.let { Text(stringResource(R.string.rr_download_until) + " " + PatientDates.dateTime(it)) }
                    if (row.copyDownloadable == false) Text(stringResource(R.string.rr_copy_expired))
                }
            }
        }
    }
}
