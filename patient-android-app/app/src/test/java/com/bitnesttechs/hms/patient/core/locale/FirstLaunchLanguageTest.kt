package com.bitnesttechs.hms.patient.core.locale

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class FirstLaunchLanguageTest {
    @Test
    fun `new installs start in French and saved choices survive restart`() {
        val preferences = mockk<SharedPreferences>()
        val context = mockk<Context>()
        every { context.getSharedPreferences("locale_prefs", Context.MODE_PRIVATE) } returns preferences
        var stored: String? = null
        every { preferences.getString("selected_language", any()) } answers { stored ?: secondArg<String?>() }

        assertEquals("fr", LocaleHelper.getLanguage(context))
        for (choice in listOf("en", "es", "fr")) {
            stored = choice
            assertEquals(choice, LocaleHelper.getLanguage(context))
        }
    }
}
