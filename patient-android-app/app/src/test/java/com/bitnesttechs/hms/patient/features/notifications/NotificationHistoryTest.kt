package com.bitnesttechs.hms.patient.features.notifications

import com.bitnesttechs.hms.patient.core.models.NotificationDto
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.network.PageDto
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationHistoryTest {
    private val api = mockk<ApiService>()
    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        coEvery { api.getUnreadNotificationCount() } returns Response.success(
            ApiResponse(success = true, data = mapOf("unreadCount" to 2L))
        )
    }
    @After fun tearDown() = Dispatchers.resetMain()

    private fun page(index: Int) = Response.success(ApiResponse(success = true, data = PageDto(
        content = listOf(NotificationDto(id = "notification-$index")),
        size = 1, totalPages = 2, totalElements = 2, number = index, last = index == 1
    )))

    @Test fun routesKnownTypesAndLeavesUnknownTypesInTheInbox() {
        val destinations = mapOf(
            "CHAT_MESSAGE" to "notification_messages", "LAB_RESULT" to "lab_results",
            "APPOINTMENT_REMINDER" to "tab_appointments", "PRENATAL_REMINDER" to "tab_appointments",
            "MEDICATION_REFILL" to "medications", "PHARMACY_EVENT" to "medications",
            "DISCHARGE_SUMMARY" to "visit_summaries", "BREAK_GLASS_OPT_OUT_OVERRIDE" to "sharing_privacy"
        )
        destinations.forEach { (type, route) -> assertEquals(route, notificationDestination(type)) }
        assertEquals(null, notificationDestination("UNKNOWN"))
    }

    @Test fun loadsOlderNotifications() {
        coEvery { api.getNotifications(null, 0, any()) } returns page(0)
        coEvery { api.getNotifications(null, 1, any()) } returns page(1)
        val vm = NotificationsViewModel(api)
        assertEquals(listOf("notification-0", "notification-1"), vm.notifications.value.map { it.id })
    }

    @Test fun markingOneReadUsesTheServerCountAcrossAllNotifications() {
        coEvery { api.getNotifications(null, 0, any()) } returns page(0)
        coEvery { api.getNotifications(null, 1, any()) } returns page(1)
        coEvery { api.markNotificationRead("notification-0") } returns Response.success(ApiResponse(data = Unit))
        val vm = NotificationsViewModel(api)
        coEvery { api.getUnreadNotificationCount() } returns Response.success(ApiResponse(data = mapOf("unreadCount" to 17L)))
        vm.markRead("notification-0")
        assertEquals(17L, vm.unreadCount.value)
    }

    @Test fun failedSecondPageClearsEarlierRows() {
        coEvery { api.getNotifications(null, 0, any()) } returns page(0)
        coEvery { api.getNotifications(null, 1, any()) } throws IOException("offline")
        val vm = NotificationsViewModel(api)
        assertEquals(emptyList<NotificationDto>(), vm.notifications.value)
    }
}
