package com.bitnesttechs.hms.patient.features.visits

import com.bitnesttechs.hms.patient.core.models.DischargeSummaryDto
import com.bitnesttechs.hms.patient.core.models.EncounterDto
import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

class VisitSignatureWireTest {
    private val document = Moshi.Builder().build().adapter(com.bitnesttechs.hms.patient.core.models.VisitDocumentDto::class.java)

    @Test fun legacyBloodGroupIsOnlyDeclared() {
        val visit = requireNotNull(document.fromJson("""{"encounterId":"a","patientBloodType":"A+"}"""))
        assertNull(visit.confirmedGroup)
        assertEquals("A+", visit.declaredGroup)
        assertNull(visit.conflictingGroup)
    }

    @Test fun confirmedGroupPreservesConflictingDeclarationAndServerVitalFlags() {
        val visit = requireNotNull(document.fromJson("""{"encounterId":"a","patientBloodType":"A+",
            "patientBloodGroup":{"confirmed":"B+","confirmedHospitalName":"Test Lab"},
            "vitalSigns":{"painScore":0,"heartRateBpm":65,"valueFlags":{"heartRateBpm":"LOW"}}}"""))
        assertEquals("B+", visit.confirmedGroup)
        assertEquals("A+", visit.conflictingGroup)
        assertEquals("Test Lab", visit.patientBloodGroup?.confirmedHospitalName)
        assertEquals(0, visit.vitalSigns?.painScore)
        assertEquals("LOW", visit.vitalSigns?.valueFlags?.get("heartRateBpm"))
    }

    @Test fun preservesSeparateServerFlagsForTheVisitAndDischargeSummary() {
        val moshi = Moshi.Builder().build()
        val encounter = moshi.adapter(EncounterDto::class.java)
        val summary = moshi.adapter(DischargeSummaryDto::class.java)
        val visit = requireNotNull(encounter.fromJson("""{"id":"visit","notePendingSignature":true}"""))
        val discharge = requireNotNull(summary.fromJson("""{"id":"summary","pendingSignature":true}"""))
        assertEquals(true, (encounter.toJsonValue(visit) as Map<*, *>)["notePendingSignature"])
        assertEquals(true, (summary.toJsonValue(discharge) as Map<*, *>)["pendingSignature"])
    }
}
