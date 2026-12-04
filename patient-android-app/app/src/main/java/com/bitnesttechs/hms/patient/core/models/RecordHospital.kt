package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class RecordHospital(val hospitalId: String, val hospitalName: String?, val mrn: String? = null)
