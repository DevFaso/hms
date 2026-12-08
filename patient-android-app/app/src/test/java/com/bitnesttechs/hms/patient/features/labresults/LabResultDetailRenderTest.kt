package com.bitnesttechs.hms.patient.features.labresults

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.bitnesttechs.hms.patient.TestApplication
import com.bitnesttechs.hms.patient.core.models.LabRangeTrend
import com.bitnesttechs.hms.patient.core.models.LabResultDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The lab result detail as the patient sees it (r95-m items 2, 3 and 6): the
 * bar and the trend are drawn, dates are dd/MM/yyyy, and there is no note.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class, sdk = [28], qualifiers = "fr")
class LabResultDetailRenderTest {

    @get:Rule
    val compose = createComposeRule()

    private fun lab(id: String, value: String, collectedAt: String, status: String = "NORMAL") = LabResultDto(
        id = id, testName = "Potassium", testCode = "K", value = value, unit = "mmol/L",
        referenceRange = "3.5 - 5.5 mmol/L", status = status, released = true,
        collectedAt = collectedAt, resultedAt = collectedAt,
        orderedBy = "Prescripteur Fictif", hospitalName = "Laboratoire Fictif"
    )

    @Test
    fun `a numeric result shows its bar, its trend and its dates, and no note`() {
        val open = lab("c", "6.1", "2026-11-25T08:30:00", status = "ABNORMAL_HIGH")
        val trend = LabRangeTrend.trend(open, listOf(open, lab("b", "5.0", "2026-10-20T09:00:00"), lab("a", "4.2", "2026-09-15T07:45:00")))
        assertNotNull(trend)
        compose.setContent { MaterialTheme { LabResultDetailDialog(lab = open, trend = trend, onDismiss = {}) } }

        // Item 6: the bar (one described image) and the trend with its text list.
        compose.onNodeWithContentDescription("Valeur 6.1 mmol/L", substring = true).assertExists()
        compose.onNodeWithText("Évolution").assertExists()
        compose.onNodeWithText("Valeurs du graphique").assertExists()
        compose.onNodeWithContentDescription("Graphique de vos 3 derniers résultats", substring = true).assertExists()
        // Item 2: the points are listed with dd/MM/yyyy HH:mm, never the wire string.
        compose.onNodeWithText("15/09/2026 07:45").assertExists()
        compose.onNodeWithText("20/10/2026 09:00").assertExists()
        assertEquals(0, compose.onAllNodesWithText("2026-11-25", substring = true).fetchSemanticsNodes().size)
        // Item 3: no "Notes" section.
        assertEquals(0, compose.onAllNodesWithText("Notes").fetchSemanticsNodes().size)
        compose.onNodeWithText("Potassium").assertIsDisplayed()
        // The collection date, and nothing the web detail does not show: no
        // laboratory, no prescriber, no test code.
        // (Twice: the collection row, and the open result in the trend's list.)
        assertEquals(2, compose.onAllNodesWithText("25/11/2026 08:30").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Laboratoire Fictif", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Prescripteur Fictif", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `a word answer keeps its text range and draws neither bar nor trend`() {
        val open = LabResultDto(id = "q", testName = "Sérologie", testCode = "SER", value = "Négatif",
            referenceRange = "Négatif", status = "NORMAL", released = true, collectedAt = "2026-11-25T08:30:00")
        compose.setContent { MaterialTheme { LabResultDetailDialog(lab = open, trend = LabRangeTrend.trend(open, listOf(open)), onDismiss = {}) } }
        compose.onNodeWithText("Valeurs de référence").assertExists()
        assertEquals(0, compose.onAllNodesWithText("Évolution").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Valeurs du graphique").fetchSemanticsNodes().size)
    }
}
