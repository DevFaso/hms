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
        assertEquals(dose, med.regimenDetails.dose)
        assertEquals("2 fois par jour", med.regimenDetails.frequency)
        assertNull(MedicationDto().regimen)
    }

    @Test
    fun frequencyOnlyIsNeverShownAsADose() {
        val med = MedicationDto(dosage = " ", frequency = "weekly")
        val rx = PrescriptionDto(frequency = "weekly")
        val record = CurrentMedicationDto(frequency = "weekly")
        for (details in listOf(med.regimenDetails, rx.regimenDetails, record.regimenDetails)) {
            assertNull(details.dose)
            assertEquals("weekly", details.frequency)
            assertEquals("weekly", details.summary)
        }
    }
}
