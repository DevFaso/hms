package com.bitnesttechs.hms.patient.core.models

import com.bitnesttechs.hms.patient.features.appointments.AppointmentDates

import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.features.appointments.PublishedSlotViewModel
import com.bitnesttechs.hms.patient.features.appointments.SlotQuery
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

class PublishedSlotTest {
    @Test fun permitsTodayAndBlocksEarlierAppointmentDates() {
        val today = java.time.LocalDate.now()
        fun millis(day: java.time.LocalDate) = day.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        org.junit.Assert.assertTrue(AppointmentDates.isSelectableDate(millis(today)))
        org.junit.Assert.assertFalse(AppointmentDates.isSelectableDate(millis(today.minusDays(1))))
    }

    @Test
    fun bookingAndMovingUseOnlyReturnedSlotsAndKeepHospitalTimeAndRetryIdentity() = runTest {
        val api = mockk<ApiService>()
        val day = "2026-12-04"
        val row = PublishedSlot("slot", "doctor", "Camille", day, "08:10:00", "08:55:00")
        coEvery { api.bookingSlots("hospital", "department", day, "doctor") } returns
            Response.success(ApiResponse(data = listOf(row, row.copy(staffId = "another"), row.copy(date = "2026-12-05"))))
        val model = PublishedSlotViewModel(api)
        val selected = model.slots(SlotQuery("hospital", "department", "doctor", day))!!.single()
        val req = selected.booking("request", "hospital", "department", " ", " ")
        assertEquals(req, selected.booking("request", "hospital", "department", "", ""))
        assertEquals("request", req.bookingRequestId)
        assertEquals("doctor", req.staffId)
        assertEquals(day, req.date)
        assertEquals("08:10:00", req.startTime)
        assertEquals("08:55:00", req.endTime)
        coEvery { api.rescheduleSlots("visit", day) } returns Response.success(ApiResponse(data = emptyList()))
        assertTrue(model.slots(SlotQuery(date = day, appointmentId = "visit"))!!.isEmpty())
    }
}
