package com.bitnesttechs.hms.patient.features.notifications

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.TestApplication
import com.bitnesttechs.hms.patient.core.models.NotificationDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * A notification is headed by the name of its type in the app language, in
 * the web portal's words. It used to be the English constant, humanised
 * ("Medication refill"), above a French message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class, sdk = [28])
class NotificationTitleTest {

    private val types = listOf(
        "ADMIN_MESSAGE", "ANNOUNCEMENT", "APPOINTMENT_REMINDER", "BREAK_GLASS_OPT_OUT_OVERRIDE",
        "CHAT_MESSAGE", "CONSULTATION_UPDATE", "DISCHARGE_SUMMARY", "LAB_RESULT",
        "MEDICATION_REFILL", "PHARMACY_EVENT", "PRENATAL_REMINDER"
    )

    private fun title(type: String?, language: String): String {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(base.resources.configuration).apply { setLocale(Locale(language)) }
        return base.createConfigurationContext(config)
            .getString(NotificationDto(id = "n", message = "m", type = type).titleRes)
    }

    @Test
    fun `the types the owner saw in English read in French`() {
        assertEquals("Renouvellement d'ordonnance", title("MEDICATION_REFILL", "fr"))
        assertEquals("Résultat d'analyse", title("LAB_RESULT", "fr"))
        assertEquals("Compte rendu de sortie", title("DISCHARGE_SUMMARY", "fr"))
        assertEquals("Rappel de rendez-vous", title("APPOINTMENT_REMINDER", "fr"))
        assertEquals("Accès d'urgence à votre dossier", title("BREAK_GLASS_OPT_OUT_OVERRIDE", "fr"))
    }

    @Test
    fun `english and spanish have their own words`() {
        assertEquals("Medication refill", title("MEDICATION_REFILL", "en"))
        assertEquals("Lab result", title("LAB_RESULT", "en"))
        assertEquals("Renovación de medicamento", title("MEDICATION_REFILL", "es"))
        assertEquals("Resultado de laboratorio", title("LAB_RESULT", "es"))
    }

    @Test
    fun `every known type has its own title in each language, and none is a code`() {
        for (language in listOf("en", "fr", "es")) {
            val titles = types.map { title(it, language) }
            assertEquals("$language: two types share a title", types.size, titles.toSet().size)
            titles.forEach { assertFalse("$language: $it", it.contains('_') || it == title(null, language)) }
        }
    }

    @Test
    fun `a type this build has no word for is a notification, never a constant`() {
        assertEquals(R.string.notification_type_other, NotificationDto(id = "n", message = "m", type = "SOMETHING_NEW").titleRes)
        assertEquals(R.string.notification_type_other, NotificationDto(id = "n", message = "m", type = null).titleRes)
        assertEquals("Notification", title("SOMETHING_NEW", "fr"))
        // Case and stray spaces on the wire do not lose the word.
        assertEquals("Résultat d'analyse", title(" lab_result ", "fr"))
    }
}
