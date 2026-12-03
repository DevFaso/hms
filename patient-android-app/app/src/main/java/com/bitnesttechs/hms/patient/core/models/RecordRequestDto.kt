package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class RecordHospital(val hospitalId: String, val hospitalName: String?)

@JsonClass(generateAdapter = true)
data class RecordRequestDto(
    val id: String, val status: String, val requestKind: String?, val requestedOn: String,
    val hospitalName: String?, val purpose: String?, val scopeDescription: String?, val dueOn: String?,
    val decisionNote: String?, val decidedAt: String?, val decidedByName: String?,
    val copyDownloadable: Boolean?, val copyAvailableUntil: String?
)

@JsonClass(generateAdapter = true)
data class NewRecordRequest(val hospitalId: String, val requestKind: String, val purpose: String, val scopeDescription: String) {
    companion object {
        fun from(hospital: String, kind: String, reason: String, description: String): NewRecordRequest? {
            if (hospital.isBlank() || reason.isBlank()) return null
            val scope = when (kind) {
                "COPY" -> "FULL_RECORD"
                "CORRECTION" -> description.trim().takeIf { it.isNotEmpty() } ?: return null
                else -> return null
            }
            return NewRecordRequest(hospital, kind, reason.trim(), scope)
        }
    }
}
