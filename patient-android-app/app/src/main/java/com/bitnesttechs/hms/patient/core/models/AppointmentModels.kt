package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class AppointmentDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "appointmentDate") val appointmentDate: String = "",
    @Json(name = "startTime") val startTime: String? = null,
    @Json(name = "endTime") val endTime: String? = null,
    @Json(name = "status") val status: String = "",
    @Json(name = "upcoming") val upcoming: Boolean? = null,
    @Json(name = "staffId") val staffId: String? = null,
    @Json(name = "staffUserId") val staffUserId: String? = null,
    @Json(name = "staffName") val staffName: String? = null,
    @Json(name = "staffEmail") val staffEmail: String? = null,
    @Json(name = "departmentId") val departmentId: String? = null,
    @Json(name = "departmentName") val departmentName: String? = null,
    @Json(name = "hospitalId") val hospitalId: String? = null,
    @Json(name = "hospitalName") val hospitalName: String? = null,
    @Json(name = "patientId") val patientId: String? = null,
    @Json(name = "notes") val notes: String? = null,
    @Json(name = "reason") val reason: String? = null,
    // Pre-check-in state, set by POST /me/patient/appointments/{id}/pre-checkin.
    @Json(name = "preCheckedIn") val preCheckedIn: Boolean? = null,
    @Json(name = "preCheckinTimestamp") val preCheckinTimestamp: String? = null
) : java.io.Serializable {
    val statusEnum: AppointmentStatus get() = AppointmentStatus.fromWire(status)
    val isUpcoming: Boolean get() = isUpcomingAt(java.time.Instant.now())

    fun isUpcomingAt(instant: java.time.Instant): Boolean {
        val now = java.time.LocalDateTime.ofInstant(instant, com.bitnesttechs.hms.patient.core.time.PatientDates.ZONE)
        upcoming?.let { return it }
        if (status.uppercase() !in setOf("SCHEDULED", "CONFIRMED", "PENDING", "RESCHEDULED")) return false
        return runCatching {
            val day = java.time.LocalDate.parse(appointmentDate.take(10))
            val time = java.time.LocalTime.parse(startTime ?: return false)
            java.time.LocalDateTime.of(day, time).isAfter(now)
        }.getOrDefault(false)
    }
    /** Display time range like "10:00 - 10:30" */
    /** Length of the booked slot; 30 minutes when the record carries no times. */
    val durationMinutes: Long get() {
        val s = startTime?.take(5)?.let { runCatching { java.time.LocalTime.parse(it) }.getOrNull() }
        val e = endTime?.take(5)?.let { runCatching { java.time.LocalTime.parse(it) }.getOrNull() }
        if (s == null || e == null) return 30
        val d = java.time.Duration.between(s, e).toMinutes()
        return if (d in 5..480) d else 30
    }

    val timeDisplay: String? get() {
        val s = startTime?.take(5)
        val e = endTime?.take(5)
        return if (s != null && e != null) "$s - $e" else s
    }
}

/**
 * POST /me/patient/appointments (PortalBookAppointmentRequestDTO). The backend
 * checks the registration, that the department belongs to the hospital, and
 * assigns the first available provider when staffId is null; endTime defaults
 * to startTime + 30 min. reason <= 500, notes <= 1000.
 */
@JsonClass(generateAdapter = true)
data class BookAppointmentRequest(
    @Json(name = "bookingRequestId") val bookingRequestId: String = java.util.UUID.randomUUID().toString(),
    @Json(name = "hospitalId") val hospitalId: String,
    @Json(name = "departmentId") val departmentId: String,
    @Json(name = "staffId") val staffId: String? = null,
    @Json(name = "date") val date: String,
    @Json(name = "startTime") val startTime: String,
    @Json(name = "endTime") val endTime: String? = null,
    @Json(name = "reason") val reason: String? = null,
    @Json(name = "notes") val notes: String? = null
)

/** GET /me/patient/booking/hospitals — where the patient holds an active registration. */
@JsonClass(generateAdapter = true)
data class BookingHospitalDto(
    @Json(name = "id") val id: String,
    @Json(name = "name") val name: String? = null,
    @Json(name = "address") val address: String? = null
)

/** GET /me/patient/booking/hospitals/{id}/departments */
@JsonClass(generateAdapter = true)
data class BookingDepartmentDto(
    @Json(name = "id") val id: String,
    @Json(name = "name") val name: String? = null
)

/** GET /me/patient/booking/hospitals/{id}/departments/{id}/providers */
@JsonClass(generateAdapter = true)
data class BookingProviderDto(
    @Json(name = "id") val id: String,
    @Json(name = "name") val name: String? = null,
    @Json(name = "fullName") val fullName: String? = null,
    @Json(name = "role") val role: String? = null
) {
    /** The role is a raw ROLE_* constant with no translation, so the sheet shows the name only, as the web does. */
    val displayName: String get() = fullName?.takeIf { it.isNotBlank() } ?: name.orEmpty()
}

@JsonClass(generateAdapter = true)
data class CancelAppointmentRequest(
    @Json(name = "appointmentId") val appointmentId: String,
    @Json(name = "reason") val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class RescheduleAppointmentRequest(
    @Json(name = "appointmentId") val appointmentId: String,
    @Json(name = "newStartTime") val newStartTime: String? = null,
    @Json(name = "newEndTime") val newEndTime: String? = null,
    @Json(name = "newDate") val newDate: String? = null,
    @Json(name = "reason") val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class PublishedSlot(val slotId: String, val staffId: String, val staffName: String?,
                         val date: String, val startTime: String, val endTime: String) {
    fun booking(requestId: String, hospital: String, department: String, reason: String, notes: String) =
        BookAppointmentRequest(bookingRequestId = requestId, hospitalId = hospital, departmentId = department,
            staffId = staffId, date = date, startTime = startTime, endTime = endTime,
            reason = reason.trim().ifEmpty { null }, notes = notes.trim().ifEmpty { null })
}
