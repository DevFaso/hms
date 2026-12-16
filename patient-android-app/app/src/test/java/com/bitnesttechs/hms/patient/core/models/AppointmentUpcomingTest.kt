package com.bitnesttechs.hms.patient.core.models

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppointmentUpcomingTest {
    @Test
    fun hospitalMidnightOnAWesternDevice() {
        val original = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            val booking = AppointmentDto(appointmentDate = "2026-12-15", startTime = "00:05", status = "SCHEDULED")
            assertTrue(booking.isUpcomingAt(java.time.Instant.parse("2026-12-14T23:59:00Z")))
            assertFalse(booking.isUpcomingAt(java.time.Instant.parse("2026-12-15T00:06:00Z")))
        } finally {
            java.util.TimeZone.setDefault(original)
        }
    }

    @Test
    fun usesServerClassification() {
        assertTrue(AppointmentDto(upcoming = true).isUpcoming)
        assertFalse(AppointmentDto(status = "CHECKED_IN", upcoming = false).isUpcoming)
        assertFalse(AppointmentDto(upcoming = null).isUpcoming)
    }
    @Test
    fun fallsBackOnlyWhenServerOmittedClassification() {
        val now = java.time.Instant.parse("2026-12-15T10:00:00Z")
        val future = AppointmentDto(appointmentDate = "2026-12-15", startTime = "11:00:00", status = "SCHEDULED")
        assertTrue(future.isUpcomingAt(now))
        assertFalse(future.copy(upcoming = false).isUpcomingAt(now))
        assertFalse(future.copy(status = "CHECKED_IN").isUpcomingAt(now))
        assertFalse(future.copy(startTime = "09:00:00").isUpcomingAt(now))
        assertFalse(future.copy(startTime = null).isUpcomingAt(now))
    }
}
