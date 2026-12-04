package com.bitnesttechs.hms.patient.features.visits

import com.bitnesttechs.hms.patient.core.models.*
import org.junit.Assert.*
import org.junit.Test

class VisitNotePresentationTest {
    @Test fun usesTheSignedNoteOnlyAndKeepsTheVisitReasonWhenUnsigned() {
        val waiting = EncounterDto(appointmentReason = "booking", notePendingSignature = true,
            note = EncounterPatientNote(null, "draft assessment", "draft complaint"))
        assertNull(waiting.signedAssessment)
        assertEquals("booking", waiting.displayComplaint)
        val signed = waiting.copy(note = EncounterPatientNote("2026-10-01", "signed assessment", "signed complaint"))
        assertEquals("signed assessment", signed.signedAssessment)
        assertEquals("signed complaint", signed.displayComplaint)
    }
}
