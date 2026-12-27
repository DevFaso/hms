package com.bitnesttechs.hms.patient.features.education

import com.bitnesttechs.hms.patient.StringsXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner decision 2026-12-26: a saved education question reaches nobody, so asking is hidden
 * until it does. Guard: the switch is off, every control that opens the ask sheet sits behind
 * it, the view model refuses on its own, and the patient is told what to do instead.
 */
class EducationQuestionsHiddenTest {

    private fun source(name: String): String {
        val relative = "src/main/java/com/bitnesttechs/hms/patient/features/education/$name"
        val file = listOf(File(relative), File("app/$relative"), File("patient-android-app/app/$relative"))
            .first { it.exists() }
        return file.readText()
    }

    @Test
    fun `the switch is off`() {
        assertFalse(EducationQuestions.AVAILABLE)
    }

    @Test
    fun `every control that opens the ask sheet is behind the switch`() {
        val lines = source("EducationScreen.kt").lines()
        val calls = lines.indices.filter { lines[it].contains("viewModel.openAsk(") }
        assertEquals("the four known ask entry points", 4, calls.size)
        for (index in calls) {
            // The gate is the enclosing `if`, at most two lines above the control.
            val gate = (maxOf(0, index - 2)..index).any { lines[it].contains("if (EducationQuestions.AVAILABLE") }
            assertTrue("line ${index + 1} opens the ask sheet outside the switch", gate)
        }
    }

    @Test
    fun `the view model refuses to open the sheet or to send while asking is hidden`() {
        val code = source("EducationViewModel.kt")
        for (signature in listOf("fun openAsk(item: EducationItemDto?) {", "fun submitQuestion(text: String, urgent: Boolean) {")) {
            val at = code.indexOf(signature)
            assertTrue("$signature is expected in the view model", at >= 0)
            val firstStatement = code.substring(at + signature.length).trimStart().lineSequence().first().trim()
            assertEquals("if (!EducationQuestions.AVAILABLE) return", firstStatement)
        }
    }

    @Test
    fun `an unanswered question says it did not arrive and what to do, with no phone number`() {
        assertTrue(source("EducationScreen.kt").contains("R.string.question_not_delivered"))
        val emergency = mapOf("values" to "emergency", "values-fr" to "urgence", "values-es" to "emergencia")
        for ((qualifier, word) in emergency) {
            val text = StringsXml.read(qualifier)["question_not_delivered"]
            assertTrue("$qualifier: question_not_delivered", !text.isNullOrBlank())
            assertTrue("$qualifier names emergency care", text!!.contains(word))
            assertFalse("$qualifier carries no country-specific number", text.any { it.isDigit() })
        }
    }
}
