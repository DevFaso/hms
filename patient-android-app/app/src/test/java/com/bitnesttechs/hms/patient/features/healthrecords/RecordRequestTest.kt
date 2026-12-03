package com.bitnesttechs.hms.patient.features.healthrecords

import com.bitnesttechs.hms.patient.core.models.NewRecordRequest
import com.bitnesttechs.hms.patient.core.models.RecordRequestDto
import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

class RecordRequestTest {
    @Test fun validatesCorrectionAndSendsFullScopeOnlyForCopies() {
        assertNull(NewRecordRequest.from("a", "CORRECTION", "reason", " "))
        assertNull(NewRecordRequest.from("", "COPY", "reason", ""))
        assertEquals("FULL_RECORD", NewRecordRequest.from("a", "COPY", "reason", "detail")?.scopeDescription)
        assertEquals(NewRecordRequest("b", "CORRECTION", "reason", "detail"),
            NewRecordRequest.from("b", "CORRECTION", " reason ", " detail "))
    }

    @Test fun preservesServerDecisionAndExpiredCopyAvailability() {
        val request = Moshi.Builder().build().adapter(RecordRequestDto::class.java)
            .fromJson("""{"id":"fixture","status":"FULFILLED","requestedOn":"2026-11-01","decisionNote":"fixture decision","copyDownloadable":false}""")
        assertEquals("fixture decision", request?.decisionNote)
        assertEquals(false, request?.copyDownloadable)
    }
}
