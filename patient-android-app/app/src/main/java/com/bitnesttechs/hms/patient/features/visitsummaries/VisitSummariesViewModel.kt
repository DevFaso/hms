package com.bitnesttechs.hms.patient.features.visitsummaries

import com.bitnesttechs.hms.patient.core.network.FailureText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.DischargeSummaryDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class VisitSummariesViewModel @Inject constructor(
    private val api: ApiService
) : ViewModel() {
    val summaries = MutableStateFlow<List<DischargeSummaryDto>>(emptyList())
    val isLoading = MutableStateFlow(true)
    val error = MutableStateFlow<String?>(null)

    init { load() }

    suspend fun document(id: String): com.bitnesttechs.hms.patient.core.models.VisitDocumentDto {
        val response = api.getVisitDocument(id)
        if (!response.isSuccessful) throw retrofit2.HttpException(response)
        return requireNotNull(response.body()?.takeIf { it.encounterId == id })
    }

    fun load() {
        viewModelScope.launch {
            isLoading.value = true
            error.value = null
            try {
                summaries.value = api.getAfterVisitSummaries(size = 50).body()?.data ?: emptyList()
            } catch (e: Exception) {
                error.value = FailureText.of(e)
            } finally {
                isLoading.value = false
            }
        }
    }
}
