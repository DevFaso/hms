package com.bitnesttechs.hms.patient.features.medications

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.MedicationDto
import com.bitnesttechs.hms.patient.core.models.RefillDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import java.io.IOException
import retrofit2.HttpException

internal suspend fun medicationHistory(api: ApiService): List<MedicationDto> {
    val rows = mutableListOf<MedicationDto>()
    var index = 0
    do {
        val response = api.medicationPage(index)
        if (!response.isSuccessful) throw HttpException(response)
        val page = response.body()?.data ?: throw IOException()
        if (page.number != index) throw IOException()
        rows.addAll(page.content)
        index++
    } while (index < page.totalPages)
    return rows.distinctBy { it.id }
}

internal suspend fun refillHistory(api: ApiService): List<RefillDto> {
    val rows = mutableListOf<RefillDto>()
    var index = 0
    do {
        val response = api.getRefills(page = index)
        if (!response.isSuccessful) throw HttpException(response)
        val page = response.body()?.data ?: throw IOException()
        if (page.number != index) throw IOException()
        rows.addAll(page.content)
        index++
    } while (index < page.totalPages)
    return rows.distinctBy { it.id }
}

@Composable
internal fun MedicationSafetyText(medication: MedicationDto) {
    if (medication.asNeeded == true) {
        val hours = medication.prnMinIntervalHours
        Text(if (hours != null && hours > 0) stringResource(R.string.med_safety_as_needed_interval, hours)
            else stringResource(R.string.med_safety_as_needed))
    }
    if (medication.refillable == false) {
        Text(stringResource(when (medication.refillBlockedReason) {
            "CONTROLLED" -> R.string.med_safety_not_refillable_controlled
            "NOT_FILLED_YET" -> R.string.med_safety_not_filled_yet
            else -> R.string.med_safety_not_refillable
        }))
    }
    medication.refillRequestStatus?.let { Text(stringResource(com.bitnesttechs.hms.patient.core.models.RefillStatus.fromWire(it).labelRes)) }
    medication.refillProviderNotes?.takeIf { it.isNotBlank() }?.let { Text(it) }
}
