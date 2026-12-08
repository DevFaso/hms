package com.bitnesttechs.hms.patient.features.visits

import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.EncounterDto
import com.bitnesttechs.hms.patient.core.models.EncounterPatientNote
import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * r95-m item 4: the visit history shows what the web patient page shows
 * (my-visits.component.html), field for field, no more and no less.
 */
class VisitHistoryParityTest {

    private val wire = """
        {"id":"e1","encounterDate":"2026-11-25T09:15:00","encounterType":"CONSULTATION","status":"COMPLETED",
         "staffName":"Dr A","departmentName":"Cardiologie","hospitalName":"Clinique Test",
         "chiefComplaint":"Douleur thoracique","appointmentReason":"Controle","notes":"free text",
         "roomAssignment":"B12","esiScore":3,"note":{"signedAt":"2026-11-25T10:00:00","assessment":"Stable","chiefComplaint":"Douleur"},
         "notePendingSignature":false}
    """.trimIndent()

    private fun decode(json: String) = requireNotNull(Moshi.Builder().build().adapter(EncounterDto::class.java).fromJson(json))

    @Test
    fun `the practitioner, department and hospital are read from the names the API sends`() {
        val visit = decode(wire)
        assertEquals("Dr A", visit.providerName)
        assertEquals("Cardiologie", visit.department)
        assertEquals("Clinique Test", visit.hospital)
        // The web's staffName ?? staffFullName.
        assertEquals("Dr B", decode("""{"id":"e2","staffFullName":"Dr B"}""").providerName)
        assertNull(decode("""{"id":"e3","staffName":" "}""").providerName)
    }

    @Test
    fun `the detail lists the web's rows in the web's order`() {
        val labels = VisitHistoryFields.detail(decode(wire)).map { it.label }
        assertEquals(
            listOf(R.string.date, R.string.visit_provider, R.string.visit_hospital, R.string.department,
                R.string.visit_reason, R.string.patient_visit_assessment),
            labels
        )
        val values = VisitHistoryFields.detail(decode(wire)).map { it.value }
        assertEquals(listOf("25/11/2026", "Dr A", "Clinique Test", "Cardiologie", "Douleur", "Stable"), values)
    }

    @Test
    fun `an empty visit keeps the rows the web always shows, with the web's fallbacks`() {
        val fields = VisitHistoryFields.detail(EncounterDto(id = "e", encounterDate = "2026-11-25T09:15:00"))
        assertEquals(listOf(R.string.date, R.string.visit_provider, R.string.department), fields.map { it.label })
        assertEquals(listOf(null, R.string.visit_not_assigned, R.string.visit_general), fields.map { it.fallback })
    }

    @Test
    fun `an unsigned note shows that it is not finalised, never its draft`() {
        val waiting = EncounterDto(id = "e", notePendingSignature = true,
            note = EncounterPatientNote(null, "draft assessment", "draft complaint"), chiefComplaint = "Fievre")
        val fields = VisitHistoryFields.detail(waiting)
        assertTrue(fields.none { it.value == "draft assessment" || it.value == "draft complaint" })
        assertEquals("Fievre", fields.single { it.label == R.string.visit_reason }.value)
        val pending = fields.single { it.label == R.string.patient_visit_assessment }
        assertNull(pending.value)
        assertEquals(R.string.patient_note_pending, pending.fallback)
    }

    @Test
    fun `nothing the web page does not show is decoded or drawn`() {
        // What the web page does not read, the model does not carry.
        val fields = EncounterDto::class.java.declaredFields.map { it.name }
        for (absent in listOf("notes", "roomAssignment", "esiScore", "diagnosis", "doctorName")) {
            assertTrue(absent, absent !in fields)
        }
        // The discharge summaries have their own screen, as on the web: the
        // visit history neither loads nor draws them.
        val screen = source("features/visits/VisitHistoryScreen.kt") + source("features/visits/VisitHistoryViewModel.kt")
        for (gone in listOf("DischargeSummaryDto", "getAfterVisitSummaries", "TabRow", "R.string.notes")) {
            assertTrue(gone, gone !in screen)
        }
    }

    private fun source(relative: String): String {
        val base = "src/main/java/com/bitnesttechs/hms/patient/$relative"
        return listOf(File(base), File("app/$base"), File("patient-android-app/app/$base")).first { it.isFile }.readText()
    }
}
