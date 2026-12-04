package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class PatientImagingStudy(val imagingOrderId: String, val studyType: String?, val modality: String?,
    val bodyRegion: String?, val laterality: String?, val orderedAt: String?, val hospitalName: String?,
    val reports: List<ReleasedImagingReport>, val images: List<ReleasedImagingImage>)

@JsonClass(generateAdapter = true)
data class ReleasedImagingReport(val id: String, val reportStatus: String, val reportVersion: Int?,
    val reportTitle: String?, val technique: String?, val findings: String?, val impression: String?,
    val recommendations: String?, val comparisonStudies: String?, val signedByName: String?, val signedAt: String?)

@JsonClass(generateAdapter = true)
data class ReleasedImagingImage(val id: String, val contentType: String, val caption: String?)
