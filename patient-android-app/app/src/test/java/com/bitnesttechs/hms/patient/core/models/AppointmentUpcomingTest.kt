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
}
