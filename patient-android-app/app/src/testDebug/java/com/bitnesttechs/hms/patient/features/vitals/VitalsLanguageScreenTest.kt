package com.bitnesttechs.hms.patient.features.vitals

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.bitnesttechs.hms.patient.TestApplication
import com.bitnesttechs.hms.patient.core.models.VitalSignDto
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class, sdk = [33])
class VitalsLanguageScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun checkDetail(entry: String, dateLabel: String) {
        val model = mockk<VitalsViewModel>()
        every { model.isLoading } returns MutableStateFlow(false)
        every { model.vitals } returns MutableStateFlow(listOf(VitalSignDto(recordedAt = "2026-01-09")))
        compose.setContent { VitalsScreen(viewModel = model) }
        compose.onNodeWithText(entry).performClick()
        compose.onNodeWithText(dateLabel).assertIsDisplayed()
    }

    @Test @Config(qualifiers = "fr")
    fun frenchDetail() = checkDetail("Dernières mesures", "Date et heure")

    @Test @Config(qualifiers = "es")
    fun spanishDetail() = checkDetail("Últimas mediciones", "Fecha y hora")

    @Test @Config(qualifiers = "en")
    fun englishDetail() = checkDetail("Latest Readings", "Date/time")
}
