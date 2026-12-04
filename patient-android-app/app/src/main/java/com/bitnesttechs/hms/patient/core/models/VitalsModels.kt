package com.bitnesttechs.hms.patient.core.models

import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.network.AppText
import com.squareup.moshi.Json
import com.bitnesttechs.hms.patient.features.medicalhistory.MedicalHistoryDates
import com.bitnesttechs.hms.patient.features.messages.ChatTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class VitalSignDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "patientId") val patientId: String? = null,
    @Json(name = "registrationId") val registrationId: String? = null,
    @Json(name = "hospitalId") val hospitalId: String? = null,
    @Json(name = "hospitalName") val hospitalName: String? = null,
    @Json(name = "recordedByStaffId") val recordedByStaffId: String? = null,
    @Json(name = "recordedByAssignmentId") val recordedByAssignmentId: String? = null,
    @Json(name = "recordedByName") val recordedByName: String? = null,
    @Json(name = "source") val source: String? = null,
    @Json(name = "systolicBpMmHg") val systolicBpMmHg: Int? = null,
    @Json(name = "diastolicBpMmHg") val diastolicBpMmHg: Int? = null,
    @Json(name = "heartRateBpm") val heartRateBpm: Int? = null,
    @Json(name = "temperatureCelsius") val temperatureCelsius: Double? = null,
    @Json(name = "spo2Percent") val spo2Percent: Int? = null,
    @Json(name = "respiratoryRateBpm") val respiratoryRateBpm: Int? = null,
    @Json(name = "bloodGlucoseMgDl") val bloodGlucoseMgDl: Int? = null,
    @Json(name = "weightKg") val weightKg: Double? = null,
    @Json(name = "bodyPosition") val bodyPosition: String? = null,
    @Json(name = "notes") val notes: String? = null,
    @Json(name = "clinicallySignificant") val clinicallySignificant: Boolean? = null,
    @Json(name = "recordedAt") val recordedAt: String = "",
    @Json(name = "createdAt") val createdAt: String? = null,
    @Json(name = "updatedAt") val updatedAt: String? = null
) {
    val bloodPressureDisplay: String?
        get() = if (systolicBpMmHg != null && diastolicBpMmHg != null) "$systolicBpMmHg/$diastolicBpMmHg mmHg" else null
    val heartRateDisplay: String?
        get() = heartRateBpm?.let { "$it bpm" }
    val temperatureDisplay: String?
        get() = temperatureCelsius?.let { "%.1f °C".format(it) }
    val oxygenDisplay: String?
        get() = spo2Percent?.let { "$it%" }
    val respiratoryRateDisplay: String?
        get() = respiratoryRateBpm?.let { AppText.get(R.string.vitals_breaths_per_minute, it) }
    val bloodGlucoseDisplay: String?
        get() = bloodGlucoseMgDl?.let { "$it mg/dL" }
    val weightDisplay: String?
        get() = weightKg?.let { "%.1f kg".format(it) }
    val sourceDisplay: String?
        get() = source?.takeIf { it.isNotBlank() }?.let { raw ->
            when (raw.trim().uppercase(Locale.ROOT)) {
                "NURSE_STATION" -> AppText.get(R.string.vital_source_nurse_station)
                "CLINICAL" -> AppText.get(R.string.vital_source_clinical)
                "HOME" -> AppText.get(R.string.vital_source_home)
                "SELF_REPORTED" -> AppText.get(R.string.vital_source_self_reported)
                "DEVICE" -> AppText.get(R.string.vital_source_device)
                "TRIAGE" -> AppText.get(R.string.vital_source_triage)
                "PATIENT_REPORTED" -> AppText.get(R.string.vital_source_patient_reported)
                // Free text on the server: a value with no label here is shown
                // humanised ("WARD_MONITOR" -> "Ward monitor"), never as "Unknown".
                else -> raw.trim().replace('_', ' ').replace('-', ' ')
                    .lowercase(Locale.getDefault())
                    .replaceFirstChar { it.titlecase(Locale.getDefault()) }
            }
        }

    val bodyPositionDisplay: String?
        get() = bodyPosition?.takeIf { it.isNotBlank() }?.let { raw ->
            when (raw.trim().uppercase(Locale.ROOT)) {
                "SITTING" -> AppText.get(R.string.vital_position_sitting)
                "STANDING" -> AppText.get(R.string.vital_position_standing)
                "SUPINE" -> AppText.get(R.string.vital_position_supine)
                "PRONE" -> AppText.get(R.string.vital_position_prone)
                "LYING" -> AppText.get(R.string.vital_position_lying)
                "LATERAL" -> AppText.get(R.string.vital_position_lateral)
                "SEATED" -> AppText.get(R.string.vital_position_seated)
                else -> raw
            }
        }

    val recordedDateDisplay: String
        get() {
            val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(Locale.getDefault())
            return ChatTime.parse(recordedAt)?.format(format) ?: MedicalHistoryDates.formatDate(recordedAt)
        }
}
