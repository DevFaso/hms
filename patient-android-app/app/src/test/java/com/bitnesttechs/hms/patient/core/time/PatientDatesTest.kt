package com.bitnesttechs.hms.patient.core.time

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/**
 * r95-m item 2: a patient reads dd/MM/yyyy and a 24-hour HH:mm, in
 * Ouagadougou, whatever the phone is set to. The owner's screenshot showed
 * "2026-11-25": the wire string cut at ten characters.
 */
class PatientDatesTest {
    private lateinit var locale: Locale
    private lateinit var zone: TimeZone

    @Before
    fun remember() {
        locale = Locale.getDefault()
        zone = TimeZone.getDefault()
    }

    @After
    fun restore() {
        Locale.setDefault(locale)
        TimeZone.setDefault(zone)
    }

    @Test
    fun `a date is day, month, year and never the wire string`() {
        assertEquals("25/11/2026", PatientDates.date("2026-11-25"))
        assertEquals("25/11/2026", PatientDates.date("2026-11-25T14:05:00"))
        assertEquals("25/11/2026", PatientDates.date("2026-11-25T14:05:00.123456"))
        assertEquals("25/11/2026", PatientDates.date(" 2026-11-25T14:05 "))
    }

    @Test
    fun `a time is on the 24-hour clock with no seconds`() {
        assertEquals("25/11/2026 14:05", PatientDates.dateTime("2026-11-25T14:05:59"))
        assertEquals("25/11/2026 00:07", PatientDates.dateTime("2026-11-25T00:07:00"))
        assertEquals("14:05", PatientDates.time("14:05:00"))
        assertEquals("14:05", PatientDates.time("2026-11-25T14:05:00"))
    }

    @Test
    fun `the phone's language and region do not change the format`() {
        for (tag in listOf("en-US", "fr-FR", "es-ES", "ar-EG", "en-GB")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            assertEquals(tag, "25/11/2026 14:05", PatientDates.dateTime("2026-11-25T14:05:00"))
            assertEquals(tag, "05/01/2026", PatientDates.date("2026-01-05"))
        }
    }

    @Test
    fun `a wall time with no offset is the server's UTC, which is Ouagadougou's clock`() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        assertEquals("25/11/2026 23:30", PatientDates.dateTime("2026-11-25T23:30:00"))
    }

    @Test
    fun `a value with an offset is moved to Ouagadougou, not to the phone's zone`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        assertEquals("25/11/2026 23:30", PatientDates.dateTime("2026-11-25T23:30:00Z"))
        // Half past midnight in Paris (UTC+1 in November) is still the 25th in Ouagadougou.
        assertEquals("25/11/2026 23:30", PatientDates.dateTime("2026-11-26T00:30:00+01:00"))
        assertEquals("25/11/2026", PatientDates.date("2026-11-26T00:30:00+01:00"))
    }

    @Test
    fun `a calendar day has no time and is never shifted`() {
        assertEquals("25/11/2026", PatientDates.dateTime("2026-11-25"))
        assertEquals("25/11/2026", PatientDates.dateTimeOrNull("2026-11-25"))
    }

    @Test
    fun `nothing usable is nothing, and free text stays as written`() {
        assertEquals("", PatientDates.date(null as String?))
        assertEquals("", PatientDates.dateTime("  "))
        assertNull(PatientDates.dateOrNull("soon"))
        assertNull(PatientDates.dateTimeOrNull(null))
        assertEquals("soon", PatientDates.date("soon"))
        assertEquals("vers midi", PatientDates.time("vers midi"))
    }
}
