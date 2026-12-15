package com.bitnesttechs.hms.patient.features.dashboard

import com.bitnesttechs.hms.patient.core.network.FailureText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.*
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DashboardUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val healthSummary: HealthSummaryDto? = null,
    val upcomingAppointments: List<AppointmentDto> = emptyList(),
    val recentLabResults: List<LabResultDto> = emptyList(),
    val unreadNotificationCount: Int = 0
)

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val api: ApiService
) : ViewModel() {

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    init { loadDashboard() }

    fun loadDashboard() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            try {
                val healthDeferred = async { api.getHealthSummary() }
                val appointmentsDeferred = async { api.getAppointments(size = 3) }
                val labsDeferred = async { api.getLabResults(limit = 5) }
                val notificationsDeferred = async { api.getUnreadNotificationCount() }

                val health = healthDeferred.await().body()?.data
                val appointments = appointmentsDeferred.await().body()?.data ?: emptyList()
                val labs = labsDeferred.await().body()?.data ?: emptyList()
                val unreadCount = (notificationsDeferred.await().body()?.data?.get("unreadCount") ?: 0L).toInt()

                _uiState.value = DashboardUiState(
                    isLoading = false,
                    healthSummary = health,
                    upcomingAppointments = appointments.filter { it.isUpcoming }.take(3),
                    recentLabResults = labs,
                    unreadNotificationCount = unreadCount.coerceAtLeast(0)
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(isLoading = false, error = FailureText.of(e))
            }
        }
    }

    /** Lightweight refresh of just the badge count (called when screen resumes). */
    fun refreshNotificationCount() {
        viewModelScope.launch {
            try {
                val count = (api.getUnreadNotificationCount().body()?.data?.get("unreadCount") ?: 0L).toInt()
                _uiState.value = _uiState.value.copy(unreadNotificationCount = count.coerceAtLeast(0))
            } catch (_: Exception) {}
        }
    }
}
