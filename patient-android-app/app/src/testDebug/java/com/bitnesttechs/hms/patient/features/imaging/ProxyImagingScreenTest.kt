package com.bitnesttechs.hms.patient.features.imaging

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.bitnesttechs.hms.patient.TestApplication
import com.bitnesttechs.hms.patient.core.models.PatientImagingStudy
import com.bitnesttechs.hms.patient.core.models.ReleasedImagingImage
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class, sdk = [33])
class ProxyImagingScreenTest {
    @get:Rule val compose = createComposeRule()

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
