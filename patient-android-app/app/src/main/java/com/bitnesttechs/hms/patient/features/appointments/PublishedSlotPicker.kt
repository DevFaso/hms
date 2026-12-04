package com.bitnesttechs.hms.patient.features.appointments

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.PublishedSlot
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

data class SlotQuery(val hospital: String? = null, val department: String? = null, val staff: String? = null,
                     val date: String?, val appointmentId: String? = null) {
    val ready get() = !date.isNullOrEmpty() && (appointmentId != null || (hospital != null && department != null))
}

@HiltViewModel
class PublishedSlotViewModel @Inject constructor(private val api: ApiService) : ViewModel() {
    suspend fun slots(query: SlotQuery): List<PublishedSlot>? {
        val day = query.date ?: return emptyList()
        val response = if (query.appointmentId != null) api.rescheduleSlots(query.appointmentId, day)
            else api.bookingSlots(query.hospital ?: return emptyList(), query.department ?: return emptyList(), day, query.staff)
        return response.body()?.data?.takeIf { response.isSuccessful }?.filter {
            it.date == day && (query.staff == null || query.staff == it.staffId)
        }
    }
}

@Composable
fun PublishedSlotPicker(query: SlotQuery, selection: PublishedSlot?, vm: PublishedSlotViewModel = hiltViewModel(),
                        onSelect: (PublishedSlot?) -> Unit) {
    if (!query.ready) return
    var rows by remember(query) { mutableStateOf<List<PublishedSlot>?>(null) }
    var failed by remember(query) { mutableStateOf(false) }
    var attempt by remember(query) { mutableIntStateOf(0) }
    LaunchedEffect(query, attempt) {
        failed = false
        rows = null
        val result = try { vm.slots(query) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        rows = result
        failed = result == null
        if (selection != null && result?.contains(selection) != true) onSelect(null)
    }
    when {
        failed -> {
            Text(stringResource(R.string.published_slots_failed))
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
        }
        rows == null -> LinearProgressIndicator()
        rows!!.isEmpty() -> Text(stringResource(R.string.published_slots_empty))
        else -> {
            var expanded by remember { mutableStateOf(false) }
            OutlinedButton(onClick = { expanded = true }) {
                Text(selection?.let(::slotLabel) ?: stringResource(R.string.published_slots_select))
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                rows.orEmpty().forEach { row ->
                    DropdownMenuItem(text = { Text(slotLabel(row)) }, onClick = { expanded = false; onSelect(row) })
                }
            }
        }
    }
}

private fun slotLabel(slot: PublishedSlot): String =
    listOfNotNull(slot.startTime.take(5) + " - " + slot.endTime.take(5), slot.staffName).joinToString(" / ")

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal object AppointmentDates : androidx.compose.material3.SelectableDates {
    override fun isSelectableDate(utcTimeMillis: Long): Boolean {
        val day = java.time.Instant.ofEpochMilli(utcTimeMillis).atZone(java.time.ZoneOffset.UTC).toLocalDate()
        return !day.isBefore(java.time.LocalDate.now())
    }
}
