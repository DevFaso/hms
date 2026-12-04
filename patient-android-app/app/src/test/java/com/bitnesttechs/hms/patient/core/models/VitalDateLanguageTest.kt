package com.bitnesttechs.hms.patient.core.models

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * The vitals date is written by the locale's own formatter, not from an
 * English month array, and a source the app has no label for stays readable.
 */
class VitalDateLanguageTest {
    private lateinit var previous: Locale

    @Before
    fun rememberLocale() {
        previous = Locale.getDefault()
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(previous)
    }

    /** Newer JDKs put a narrow no-break space before "PM"; the assertion is about the words and digits. */
    private fun plainSpaces(text: String) = text.replace(' ', ' ').replace(' ', ' ')

    private fun display(language: String, recordedAt: String): String {
        Locale.setDefault(Locale.forLanguageTag(language))
        return plainSpaces(VitalSignDto(recordedAt = recordedAt).recordedDateDisplay)
    }

    @Test
    fun `a timestamp is formatted in the selected language`() {
        assertEquals("5/9/26, 2:05 PM", display("en", "2026-05-09T14:05:00"))
        assertEquals("09/05/2026 14:05", display("fr", "2026-05-09T14:05:00"))
        assertEquals("9/5/26, 14:05", display("es", "2026-05-09T14:05:00"))
    }

    @Test
    fun `a date without a time is formatted in the selected language`() {
        assertEquals("5/9/26", display("en", "2026-05-09"))
        assertEquals("09/05/2026", display("fr", "2026-05-09"))
        assertEquals("9/5/26", display("es", "2026-05-09"))
    }

    @Test
    fun `an unmapped source is humanised, not unknown`() {
        Locale.setDefault(Locale.FRENCH)
        assertEquals("Ward monitor", VitalSignDto(source = "WARD_MONITOR").sourceDisplay)
        assertEquals("Tensiomètre maison", VitalSignDto(source = " tensiomètre-maison ").sourceDisplay)
        assertEquals(null, VitalSignDto(source = "  ").sourceDisplay)
    }
}
