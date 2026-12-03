package com.bitnesttechs.hms.patient.features.healthrecords

import com.bitnesttechs.hms.patient.core.models.HealthSummaryDto
import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

class HealthSummaryProjectionTest {
    @Test fun mergesConditionsAndKeepsEachNumberWithItsIssuingHospital() {
        val adapter = Moshi.Builder().build().adapter(HealthSummaryDto::class.java)
        val summary = requireNotNull(adapter.fromJson("""{"activeDiagnoses": [" Asthme "], "chronicConditions": ["asthme", "Diab\u00e8te", " "], "medicationTotal": 0, "profile": {"bloodType": "A+", "bloodGroup": {"confirmed": "B+", "confirmedHospitalName": "Site B"}, "hospitalRecords": [{"hospitalId": "a", "hospitalName": "Site A", "mrn": "A-01"}, {"hospitalId": "b", "hospitalName": "Site B", "mrn": "B-02"}, {"hospitalId": "c"}]}}"""))
        assertEquals(listOf("Asthme", "Diab\u00e8te"), summary.conditions)
        assertNull(summary.labResultCount)
        assertEquals(0L, summary.medicationCount)
        val profile = requireNotNull(summary.profile)
        assertEquals("B+", profile.confirmedGroup)
        assertEquals("A+", profile.conflictingGroup)
        assertEquals(listOf("Site A" to "A-01", "Site B" to "B-02"), profile.numberedRecords.map { it.hospitalName to it.mrn })
        val legacy = profile.copy(bloodGroup = null)
        assertNull(legacy.confirmedGroup)
        assertEquals("A+", legacy.declaredGroup)
    }

    @Test fun totalsAreIndependentOfThePreviewRows() {
        val adapter = Moshi.Builder().build().adapter(HealthSummaryDto::class.java)
        val summary = requireNotNull(adapter.fromJson("""{"recentLabResults":[],"currentMedications":[],"labResultTotal":121,"medicationTotal":31}"""))
        assertEquals(121L, summary.labResultCount)
        assertEquals(31L, summary.medicationCount)
    }
}
