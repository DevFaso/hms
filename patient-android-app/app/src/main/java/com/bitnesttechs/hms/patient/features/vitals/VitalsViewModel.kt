package com.bitnesttechs.hms.patient.features.vitals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.VitalSignDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

data class VitalHistoryState(
    val vitals: List<VitalSignDto> = emptyList(),
    val total: Long? = null,
    val nextPage: Int? = 0,
    val loading: Boolean = false,
    val failed: Boolean = false
)

@HiltViewModel
class VitalsViewModel @Inject constructor(private val api: ApiService) : ViewModel() {
    val history = MutableStateFlow(VitalHistoryState())
    init { load() }

    fun load() {
        val before = history.value
        val page = before.nextPage ?: return
        if (before.loading) return
        history.value = before.copy(loading = true, failed = false)
        viewModelScope.launch {
            try {
                val response = api.vitalHistory(page)
                check(response.isSuccessful)
                val slice = requireNotNull(response.body()?.data)
                check(slice.number == page)
                val rows = (before.vitals + slice.content).distinctBy { it.id }
                history.value = VitalHistoryState(rows, slice.totalElements,
                    (page + 1).takeIf { it < slice.totalPages })
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { history.value = before.copy(loading = false, failed = true) }
        }
    }
}
