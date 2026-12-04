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

    private fun checkDetail(language: String, entry: String, dateLabel: String, position: String, source: String) {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        com.bitnesttechs.hms.patient.core.locale.LocaleHelper.setLanguage(context, language)
        com.bitnesttechs.hms.patient.core.network.AppText.init(context)
        val model = mockk<VitalsViewModel>()
        every { model.history } returns MutableStateFlow(
            VitalHistoryState(vitals = listOf(VitalSignDto(recordedAt = "2026-01-09", source = "PATIENT_REPORTED", bodyPosition = "SITTING")), total = 1, nextPage = null)
        )
        compose.setContent { VitalsScreen(viewModel = model) }
        compose.onNodeWithText(entry).performClick()
        compose.onNodeWithText(dateLabel).assertIsDisplayed()
        compose.onNodeWithText(position).assertIsDisplayed()
        compose.onNodeWithText(source).assertIsDisplayed()
    }

    @Test @Config(qualifiers = "fr")
    fun frenchDetail() = checkDetail("fr", "Dernières mesures", "Date et heure", "Assis", "Déclaré par le patient")

    @Test @Config(qualifiers = "es")
    fun spanishDetail() = checkDetail("es", "Últimas mediciones", "Fecha y hora", "Sentado", "Declarado por el paciente")

    @Test @Config(qualifiers = "en")
    fun englishDetail() = checkDetail("en", "Latest Readings", "Date/time", "Sitting", "Patient-reported")
}
