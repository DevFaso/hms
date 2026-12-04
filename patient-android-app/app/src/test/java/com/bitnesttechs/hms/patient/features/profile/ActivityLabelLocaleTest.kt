package com.bitnesttechs.hms.patient.features.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The account activity labels live in their own resource file. Forty-five of
 * the Spanish ones were still the English text, so a Spanish reader saw
 * "Refund requested" in the list of what happened on their account.
 */
class ActivityLabelLocaleTest {
    private fun module(relative: String): File =
        listOf(File(relative), File("app/$relative"), File("patient-android-app/app/$relative")).first { it.exists() }

    private fun labels(qualifier: String): Map<String, String> {
        val file = module("src/main/res/$qualifier/account_activity.xml")
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            nodes.item(index).attributes.getNamedItem("name").nodeValue to nodes.item(index).textContent
        }
    }

    @Test fun everyLocaleHasTheSameActivityLabels() {
        val english = labels("values")
        assertTrue(english.size > 200)
        assertEquals(english.keys, labels("values-fr").keys)
        assertEquals(english.keys, labels("values-es").keys)
    }

    @Test fun noFrenchOrSpanishActivityLabelIsLeftInEnglish() {
        val english = labels("values")
        for (qualifier in listOf("values-fr", "values-es")) {
            val untranslated = labels(qualifier).filter { (key, value) -> value.isBlank() || value == english[key] }.keys
            assertTrue("$qualifier still reads in English: ${untranslated.sorted()}", untranslated.isEmpty())
        }
        assertEquals("Reembolso solicitado", labels("values-es")["activity_refund_requested"])
    }

    /** The proxy summary counted the preview rows it was sent; the total it shows is the server's. */
    @Test fun theProxySummaryCountsNoPreviewRows() {
        val screen = module("src/main/java/com/bitnesttechs/hms/patient/features/familyaccess/ProxyDataScreen.kt").readText()
        assertTrue(screen.contains("s.medicationCount"))
        assertFalse(screen.contains("currentMedications"))
    }
}
