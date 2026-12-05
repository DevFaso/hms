package com.bitnesttechs.hms.patient.features.familyaccess

import com.bitnesttechs.hms.patient.core.network.AppText
import com.bitnesttechs.hms.patient.R
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.GrantProxyRequest
import com.bitnesttechs.hms.patient.core.models.ProxyResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import javax.inject.Inject

data class FamilyAccessUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val rights: com.bitnesttechs.hms.patient.core.models.FamilyAccessRights? = null,
    val grantedByMe: List<ProxyResponse> = emptyList(),
    val accessIHave: List<ProxyResponse> = emptyList(),
    val actionResult: String? = null
)

@HiltViewModel
class FamilyAccessViewModel @Inject constructor(
    private val api: ApiService
) : ViewModel(), FamilyRecordHolder {

    private val _uiState = MutableStateFlow(FamilyAccessUiState())
    val uiState: StateFlow<FamilyAccessUiState> = _uiState.asStateFlow()

    init {
        FamilyRecords.register(this)
        load()
    }

    override fun clearFamilyRecords() {
        viewModelScope.coroutineContext.cancelChildren()
        _uiState.value = FamilyAccessUiState(isLoading = false)
    }

    fun load() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null, rights = null)
            try {
                val rights = api.getProfile().checked().body()?.data?.portalRights
                val grantedResp = api.getProxiesGrantedByMe().checked()
                val accessResp = api.getProxyAccessIHave().checked()
                ensureActive()
                _uiState.value = FamilyAccessUiState(
                    isLoading = false, rights = rights,
                    grantedByMe = grantedResp.body()?.data ?: emptyList(),
                    accessIHave = accessResp.body()?.data ?: emptyList()
                )
            } catch (e: Exception) {
                ensureActive()
                val reason = FamilyRecords.failure(e)
                _uiState.value = _uiState.value.copy(isLoading = false, error = reason)
            }
        }
    }

    fun grantProxy(request: GrantProxyRequest) {
        if (_uiState.value.rights?.grantFamilyAccess != true) return
        viewModelScope.launch {
            try {
                api.grantProxy(request).checked()
                ensureActive()
                _uiState.value = _uiState.value.copy(actionResult = AppText.get(R.string.proxy_granted_ok))
                load()
            } catch (e: Exception) {
                ensureActive()
                val reason = FamilyRecords.failure(e)
                _uiState.value = _uiState.value.copy(actionResult = reason)
            }
        }
    }

    fun revokeProxy(proxyId: String) {
        val state = _uiState.value
        val row = state.grantedByMe.firstOrNull { it.id == proxyId } ?: return
        if (!row.revocableByMe) return
        viewModelScope.launch {
            try {
                api.revokeProxy(proxyId).checked()
                ensureActive()
                FamilyRecords.clear()
                _uiState.value = _uiState.value.copy(actionResult = AppText.get(R.string.proxy_revoked_ok))
                load()
            } catch (e: Exception) {
                ensureActive()
                val reason = FamilyRecords.failure(e)
                _uiState.value = _uiState.value.copy(actionResult = reason)
            }
        }
    }

    fun clearActionResult() {
        _uiState.value = _uiState.value.copy(actionResult = null)
    }
}
