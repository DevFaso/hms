package com.bitnesttechs.hms.patient.features.imaging

import android.content.res.Configuration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.TestApplication
import com.bitnesttechs.hms.patient.core.models.PatientImagingStudy
import com.bitnesttechs.hms.patient.core.models.ReleasedImagingImage
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class, sdk = [33])
class ProxyImagingScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pageNumberUsesTheSelectedLanguageAndPreservesBothPageNumbers() {
        val app = RuntimeEnvironment.getApplication()
        val labels = mapOf("fr" to "Page 2 sur 3", "es" to "Página 2 de 3", "en" to "Page 2 of 3")
        for ((language, expected) in labels) {
            val configuration = Configuration(app.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(language))
            }
            val localized = app.createConfigurationContext(configuration)
            assertEquals(expected, localized.getString(R.string.imaging_page_number, 2, 3))
        }
    }

    @Test fun refusedImageClearsTheDisplayedGrantorStudy() {
        val vm = mockk<PatientImagingViewModel>()
        val study = PatientImagingStudy("order", "Fixture study", null, null, null, null, null,
            emptyList(), listOf(ReleasedImagingImage("image", "image/jpeg", "Fixture image")))
        coEvery { vm.load("grantor") } returns listOf(study)
        coEvery { vm.content("image", "grantor") } throws IOException()
        compose.setContent { PatientImagingScreen(vm, "grantor") {} }
        compose.onNodeWithText("Fixture study").assertIsDisplayed()
        compose.onNodeWithText("Fixture image").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Fixture study").assertDoesNotExist()
        compose.onNodeWithText("Fixture image").assertDoesNotExist()
    }
}
