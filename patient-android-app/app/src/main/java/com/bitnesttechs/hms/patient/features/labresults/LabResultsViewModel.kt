package com.bitnesttechs.hms.patient.features.labresults

import com.bitnesttechs.hms.patient.features.familyaccess.FamilyRecordHolder
import com.bitnesttechs.hms.patient.features.familyaccess.FamilyRecords
import kotlinx.coroutines.ensureActive
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.LabResultDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import retrofit2.HttpException

@HiltViewModel
class LabResultsViewModel @Inject constructor(private val api: ApiService) : ViewModel(), FamilyRecordHolder {
    val results = MutableStateFlow<List<LabResultDto>>(emptyList())
    val isLoading = MutableStateFlow(true)
    val refusal = MutableStateFlow<String?>(null)
    val loadFailed = MutableStateFlow(false)
    val total = MutableStateFlow<Long?>(null)
    val offset = MutableStateFlow(0)
    val hasMore = MutableStateFlow(false)
    /**
     * r95-m item 6: every result the patient can see, read once when a result
     * is first opened. A trend is drawn from all of them, never from the
     * twenty rows the list happens to show. Null until that read ends; if it
     * fails, the rows on the page stand in for it.
     */
    val history = MutableStateFlow<List<LabResultDto>?>(null)
    private var historyJob: Job? = null
    private var attempted = 0
    private var grantor: String? = null
    private var job: Job? = null

    init { FamilyRecords.register(this) }

    override fun clearFamilyRecords() {
        if (grantor != null) {
            clear()
            isLoading.value = false
        }
    }

    fun open(patientId: String?) {
        clear()
        grantor = patientId
        load()
    }

    fun clear() {
        job?.cancel()
        job = null
        historyJob?.cancel()
        historyJob = null
        history.value = null
        results.value = emptyList()
        refusal.value = null
        hasMore.value = false
        total.value = null
        offset.value = 0
        attempted = 0
        loadFailed.value = false
        isLoading.value = true
    }

    /**
     * Reads the patient's own results page after page, as the web does: 99
     * rows a page (the server caps a read at 100, and the hundredth only says
     * whether there is more), ten pages at most. A trend needs the ten latest
     * results of one test, not a lifetime of rows. Own results only: a
     * family-access list opens no detail.
     */
    fun loadHistory() {
        if (grantor != null || history.value != null || historyJob?.isActive == true) return
        historyJob = viewModelScope.launch {
            val all = mutableListOf<LabResultDto>()
            try {
                var offset = 0
                while (offset < HISTORY_PAGE_SIZE * HISTORY_MAX_PAGES) {
                    val response = api.getLabResults(limit = HISTORY_PAGE_SIZE + 1, offset = offset)
                    if (!response.isSuccessful) throw HttpException(response)
                    val rows = response.body()?.data ?: throw IOException()
                    val page = rows.take(HISTORY_PAGE_SIZE)
                    all += page
                    if (rows.size <= HISTORY_PAGE_SIZE || page.isEmpty()) break
                    offset += page.size
                }
                history.value = all.distinctBy { it.id }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                history.value = results.value
            }
        }
    }

    fun retry() = load(attempted)
    fun load(start: Int = 0) {
        if (job?.isActive == true || start < 0) return
        attempted = start
        val patientId = grantor
        job = viewModelScope.launch {
            isLoading.value = true
            loadFailed.value = false
            try {
                val response = if (patientId == null) api.getLabResults(limit = 21, offset = start)
                    else api.getProxyLabResults(patientId, limit = 21, offset = start)
                if (!response.isSuccessful) throw HttpException(response)
                val rows = response.body()?.data ?: throw IOException()
                val serverTotal = if (start == 0) {
                    try {
                        val count = if (patientId == null) api.labResultTotal() else api.proxyLabResultTotal(patientId)
                        if (count.code() == 401 || count.code() == 403) throw HttpException(count)
                        count.body()?.data
                    } catch (_: IOException) { null }
                } else total.value
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                total.value = serverTotal
                refusal.value = null
                results.value = rows.take(20)
                offset.value = start
                hasMore.value = rows.size > 20
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (patientId != null) refusal.value = FamilyRecords.failure(e)
                loadFailed.value = true
                if (patientId != null || (e is HttpException && e.code() in listOf(401, 403))) {
                    results.value = emptyList()
                    total.value = null
                    hasMore.value = false
                }
            } finally { if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive == true) isLoading.value = false }
        }
    }

    companion object {
        const val HISTORY_PAGE_SIZE = 99
        const val HISTORY_MAX_PAGES = 10
    }
}
