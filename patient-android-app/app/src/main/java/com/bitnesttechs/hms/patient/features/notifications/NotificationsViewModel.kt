package com.bitnesttechs.hms.patient.features.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.NotificationDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NotificationsViewModel @Inject constructor(
    private val api: ApiService
) : ViewModel() {

    private val _notifications = MutableStateFlow<List<NotificationDto>>(emptyList())
    val notifications: StateFlow<List<NotificationDto>> = _notifications

    private val _unreadCount = MutableStateFlow(0L)
    val unreadCount: StateFlow<Long> = _unreadCount

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _unreadOnly = MutableStateFlow(false)
    val unreadOnly: StateFlow<Boolean> = _unreadOnly
    private val _loadFailed = MutableStateFlow(false)
    val loadFailed: StateFlow<Boolean> = _loadFailed
    private var loadingJob: Job? = null

    init { load() }

    fun selectUnreadOnly(value: Boolean) {
        _unreadOnly.value = value
        load()
    }

    fun load() {
        loadingJob?.cancel()
        val read = false.takeIf { _unreadOnly.value }
        loadingJob = viewModelScope.launch {
            _isLoading.value = true
            _loadFailed.value = false
            try {
                val rows = mutableListOf<NotificationDto>()
                var index = 0
                do {
                    val response = api.getNotifications(read, index, 50)
                    if (!response.isSuccessful) throw retrofit2.HttpException(response)
                    val page = checkNotNull(response.body()?.data)
                    rows.addAll(page.content)
                    index++
                } while (index < page.totalPages || !page.last)
                _notifications.value = rows
                _unreadCount.value = rows.count { !it.isRead }.toLong()
                loadUnreadCount()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notifications.value = emptyList()
                _unreadCount.value = 0
                _loadFailed.value = true
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun markRead(id: String) {
        viewModelScope.launch {
            try {
                val resp = api.markNotificationRead(id)
                if (resp.isSuccessful) {
                    _notifications.value = _notifications.value.map {
                        if (it.id == id) it.copy(isRead = true) else it
                    }.filter { !_unreadOnly.value || !it.isRead }
                    _unreadCount.value = _notifications.value.count { !it.isRead }.toLong()
                }
            } catch (_: Exception) {}
        }
    }

    fun markAllRead() {
        viewModelScope.launch {
            try {
                val resp = api.markAllNotificationsRead()
                if (resp.isSuccessful) {
                    _notifications.value = _notifications.value.map {
                        it.copy(isRead = true)
                    }.filter { !_unreadOnly.value }
                    _unreadCount.value = 0
                }
            } catch (_: Exception) {}
        }
    }

    private suspend fun loadUnreadCount() {
        try {
            val resp = api.getUnreadNotificationCount()
            if (resp.isSuccessful) {
                _unreadCount.value = resp.body()?.data?.get("unreadCount") ?: _unreadCount.value
            }
        } catch (_: Exception) {}
    }
}
