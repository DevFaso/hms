package com.bitnesttechs.hms.patient.core.models

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppointmentUpcomingTest {
    @Test
    fun usesServerClassification() {
        assertTrue(AppointmentDto(upcoming = true).isUpcoming)
        assertFalse(AppointmentDto(status = "CHECKED_IN", upcoming = false).isUpcoming)
        assertFalse(AppointmentDto(upcoming = null).isUpcoming)
    }
    @Test
    fun fallsBackOnlyWhenServerOmittedClassification() {
        val now = java.time.LocalDateTime.of(2026, 12, 15, 10, 0)
        val future = AppointmentDto(appointmentDate = "2026-12-15", startTime = "11:00:00", status = "SCHEDULED")
        assertTrue(future.isUpcomingAt(now))
        assertFalse(future.copy(upcoming = false).isUpcomingAt(now))
        assertFalse(future.copy(status = "CHECKED_IN").isUpcomingAt(now))
        assertFalse(future.copy(startTime = "09:00:00").isUpcomingAt(now))
        assertFalse(future.copy(startTime = null).isUpcomingAt(now))
    }
}
