package com.bitnesttechs.hms.patient.core.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PatientRegimenTest {
    @Test
    fun preservesTheServerDoseAndOmitsEmptyParts() {
        val dose = "4 comprimés de 20/120 mg"
        val med = MedicationDto(dosage = dose, frequency = "2 fois par jour")
        assertEquals("$dose · 2 fois par jour", med.regimen)
        assertEquals(dose, PrescriptionDto(dosage = dose).regimen)
        assertEquals("weekly", regimenText(" ", "weekly"))
        assertNull(regimenText(null, null))
    }
}
