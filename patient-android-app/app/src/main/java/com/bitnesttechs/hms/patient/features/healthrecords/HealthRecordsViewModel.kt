package com.bitnesttechs.hms.patient.features.healthrecords

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.HealthSummaryDto
import com.bitnesttechs.hms.patient.core.models.ImmunizationDto
import com.bitnesttechs.hms.patient.core.models.ReferralDto
import com.bitnesttechs.hms.patient.core.models.TreatmentPlanDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HealthRecordsViewModel @Inject constructor(
    private val api: ApiService
) : ViewModel() {

    private val _summary = MutableStateFlow<HealthSummaryDto?>(null)
    val summary: StateFlow<HealthSummaryDto?> = _summary

    private val _immunizations = MutableStateFlow<List<ImmunizationDto>>(emptyList())
    val immunizations: StateFlow<List<ImmunizationDto>> = _immunizations

    private val _treatmentPlans = MutableStateFlow<List<TreatmentPlanDto>>(emptyList())
    val treatmentPlans: StateFlow<List<TreatmentPlanDto>> = _treatmentPlans

    private val _referrals = MutableStateFlow<List<ReferralDto>>(emptyList())
    val referrals: StateFlow<List<ReferralDto>> = _referrals

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    val plansFailed = MutableStateFlow(false)
    val referralsFailed = MutableStateFlow(false)

    init { load() }

    fun load() {
        if (_isLoading.value) return
        _isLoading.value = true
        viewModelScope.launch {
            try {
                coroutineScope {
                    launch { loadOverview() }
                    launch { loadPlans() }
                    launch { loadReferrals() }
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    private suspend fun loadOverview() {
        try {
            api.getHealthSummary().body()?.data?.let {
                _summary.value = it
                _immunizations.value = it.immunizations.orEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _summary.value = null
        }
        try {
            api.getImmunizations().body()?.data?.let { _immunizations.value = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _immunizations.value = _summary.value?.immunizations.orEmpty()
        }
    }

    private suspend fun loadPlans() {
        plansFailed.value = false
        try {
            val rows = mutableListOf<TreatmentPlanDto>()
            var index = 0
            do {
                val response = api.getTreatmentPlans(page = index)
                if (!response.isSuccessful) throw retrofit2.HttpException(response)
                val page = requireNotNull(response.body()?.data)
                rows.addAll(page.content)
                index++
            } while (page.content.isNotEmpty() && (index < page.totalPages || !page.last))
            _treatmentPlans.value = rows.distinctBy { it.id }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _treatmentPlans.value = emptyList()
            plansFailed.value = true
        }
    }

    private suspend fun loadReferrals() {
        referralsFailed.value = false
        try {
            val response = api.getReferrals()
            if (!response.isSuccessful) throw retrofit2.HttpException(response)
            _referrals.value = requireNotNull(response.body()?.data)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _referrals.value = emptyList()
            referralsFailed.value = true
        }
    }
}
