package com.bitnesttechs.hms.patient.features.visits

import com.bitnesttechs.hms.patient.core.models.DischargeSummaryDto
import com.bitnesttechs.hms.patient.core.models.EncounterDto
import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

class VisitSignatureWireTest {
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
