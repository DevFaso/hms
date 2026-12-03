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

    @Test fun loadsOlderNotifications() {
        coEvery { api.getNotifications(null, 0, any()) } returns page(0)
        coEvery { api.getNotifications(null, 1, any()) } returns page(1)
        val vm = NotificationsViewModel(api)
        assertEquals(listOf("notification-0", "notification-1"), vm.notifications.value.map { it.id })
    }

    @Test fun failedSecondPageClearsEarlierRows() {
        coEvery { api.getNotifications(null, 0, any()) } returns page(0)
        coEvery { api.getNotifications(null, 1, any()) } throws IOException("offline")
        val vm = NotificationsViewModel(api)
        assertEquals(emptyList<NotificationDto>(), vm.notifications.value)
    }
}
