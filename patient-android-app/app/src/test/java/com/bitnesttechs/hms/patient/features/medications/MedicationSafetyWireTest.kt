package com.bitnesttechs.hms.patient.features.medications

import com.bitnesttechs.hms.patient.core.models.MedicationDto
import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Test

class MedicationSafetyWireTest {
    @Test fun patientMedicationRetainsTheAsNeededIntervalAndRefillDecision() {
        val adapter = Moshi.Builder().build().adapter(MedicationDto::class.java)
        val input = """{"id":"sample","asNeeded":true,"prnMinIntervalHours":6,"refillable":false,"refillBlockedReason":"CONTROLLED","refillProviderNotes":"fixture"}"""
        val output = adapter.toJsonValue(requireNotNull(adapter.fromJson(input))) as Map<*, *>
        assertEquals(true, output["asNeeded"])
        assertEquals(6, (output["prnMinIntervalHours"] as Number).toInt())
        assertEquals(false, output["refillable"])
        assertEquals("CONTROLLED", output["refillBlockedReason"])
        assertEquals("fixture", output["refillProviderNotes"])
    }
}
