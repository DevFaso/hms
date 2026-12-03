package com.bitnesttechs.hms.patient.features.pharmacyinvoices

import com.bitnesttechs.hms.patient.core.network.AppText
import com.bitnesttechs.hms.patient.core.network.FailureText
import com.bitnesttechs.hms.patient.R
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.PharmacyClaimDto
import com.bitnesttechs.hms.patient.core.models.PharmacyPaymentDto
import com.bitnesttechs.hms.patient.core.models.paidTotal
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PharmacyInvoicesViewModel @Inject constructor(
    private val api: ApiService
) : ViewModel() {

    private val _payments = MutableStateFlow<List<PharmacyPaymentDto>>(emptyList())
    val payments: StateFlow<List<PharmacyPaymentDto>> = _payments.asStateFlow()

    private val _claims = MutableStateFlow<List<PharmacyClaimDto>>(emptyList())
    val claims: StateFlow<List<PharmacyClaimDto>> = _claims.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    val totalPaid: Double get() = _payments.value.paidTotal()
    val totalClaimed: Double get() = _claims.value.sumOf { it.amount }

    val paymentsAvailable = MutableStateFlow(false)
    val claimsAvailable = MutableStateFlow(false)

    init { load() }

    fun load() {
        if (_isLoading.value) return
        _isLoading.value = true
        viewModelScope.launch {
            _error.value = null
            val failures = mutableListOf<String>()
            try {
                try {
                    _payments.value = allPayments()
                    paymentsAvailable.value = true
                } catch (ex: kotlinx.coroutines.CancellationException) { throw ex }
                catch (ex: Exception) {
                    paymentsAvailable.value = false
                    _payments.value = emptyList()
                    failures += AppText.get(R.string.pharmacy_payments_load_failed, FailureText.of(ex))
                }
                try {
                    _claims.value = allClaims()
                    claimsAvailable.value = true
                } catch (ex: kotlinx.coroutines.CancellationException) { throw ex }
                catch (ex: Exception) {
                    claimsAvailable.value = false
                    _claims.value = emptyList()
                    failures += AppText.get(R.string.pharmacy_claims_load_failed, FailureText.of(ex))
                }
                _error.value = failures.takeIf { it.isNotEmpty() }?.joinToString("\n")
            } finally { _isLoading.value = false }
        }
    }

    private suspend fun allPayments(): List<PharmacyPaymentDto> {
        val rows = mutableListOf<PharmacyPaymentDto>()
        var index = 0
        do {
            val response = api.getPharmacyPayments(page = index)
            if (!response.isSuccessful) throw retrofit2.HttpException(response)
            val page = requireNotNull(response.body()?.data)
            check(page.number == index)
            rows.addAll(page.content)
            index++
        } while (index < page.totalPages)
        return rows.distinctBy { it.id }
    }

    private suspend fun allClaims(): List<PharmacyClaimDto> {
        val rows = mutableListOf<PharmacyClaimDto>()
        var index = 0
        do {
            val response = api.getPharmacyClaims(page = index)
            if (!response.isSuccessful) throw retrofit2.HttpException(response)
            val page = requireNotNull(response.body()?.data)
            check(page.number == index)
            rows.addAll(page.content)
            index++
        } while (index < page.totalPages)
        return rows.distinctBy { it.id }
    }
}
