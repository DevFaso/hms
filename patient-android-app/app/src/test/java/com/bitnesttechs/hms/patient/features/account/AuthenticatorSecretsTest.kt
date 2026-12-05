package com.bitnesttechs.hms.patient.features.account

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.input.KeyboardType
import com.bitnesttechs.hms.patient.TestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The setup key and the backup codes are shown once and are enough to take
 * the second factor over, so the window must refuse screenshots, recordings
 * and the recent-apps preview for exactly as long as they are on screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = TestApplication::class)
class AuthenticatorSecretsTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun secure(): Boolean =
        rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun theWindowIsSecureOnlyWhileTheSecretsAreShown() {
        var shown by mutableStateOf(false)
        var composed by mutableStateOf(true)
        rule.setContent { if (composed) SecureWhile(secretsShown = shown) }
        rule.waitForIdle()
        assertFalse(secure())

        shown = true
        rule.waitForIdle()
        assertTrue(secure())

        shown = false
        rule.waitForIdle()
        assertFalse(secure())

        // Leaving the screen with the secrets still up clears the flag too.
        shown = true
        rule.waitForIdle()
        assertTrue(secure())
        composed = false
        rule.waitForIdle()
        assertFalse(secure())
    }

    @Test
    fun theCodeFieldAsksForTheMaskedNumericKeypad() {
        assertEquals(KeyboardType.NumberPassword, AuthenticatorCodeKeyboard.keyboardType)
    }
}
