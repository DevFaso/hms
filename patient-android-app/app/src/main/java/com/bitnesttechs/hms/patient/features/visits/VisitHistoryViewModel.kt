package com.bitnesttechs.hms.patient.features.visits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.EncounterDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The web's "Visit history" (my-visits): the patient's visits and nothing
 * else. The discharge summaries this used to load beside them have their own
 * screen (visit summaries), as they have their own page on the web.
 */
@HiltViewModel
class VisitHistoryViewModel @Inject constructor(
    private val api: ApiService
) : ViewModel() {

    private val _encounters = MutableStateFlow<List<EncounterDto>>(emptyList())
    val encounters: StateFlow<List<EncounterDto>> = _encounters

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    init { load() }

    fun load() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                api.getEncounters().body()?.data?.let { _encounters.value = it }
            } catch (_: Exception) {
            } finally {
                _isLoading.value = false
            }
        }
    }
}
