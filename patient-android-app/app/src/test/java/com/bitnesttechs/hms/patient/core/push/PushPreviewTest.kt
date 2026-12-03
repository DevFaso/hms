package com.bitnesttechs.hms.patient.core.push

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.TestApplication
import com.bitnesttechs.hms.patient.core.network.AppText
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = TestApplication::class)
class PushPreviewTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun init() = AppText.init(context)

    @Test fun clinicalTextIsNeverUsedAsNotificationCopy() {
        PushSetup.showMessageNotification(context, mapOf(
            "type" to "CHAT_MESSAGE", "title" to "Synthetic patient name", "body" to "Synthetic lab result"
        ))
        val manager = context.getSystemService(NotificationManager::class.java)
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals(AppText.get(R.string.push_new_message_title), posted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(AppText.get(R.string.push_new_message_body), posted.extras.getString(Notification.EXTRA_TEXT))
    }
}
