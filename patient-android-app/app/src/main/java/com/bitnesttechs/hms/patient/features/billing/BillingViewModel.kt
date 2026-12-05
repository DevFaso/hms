package com.bitnesttechs.hms.patient.features.billing

import com.bitnesttechs.hms.patient.core.network.FailureText
import com.bitnesttechs.hms.patient.core.models.InvoiceReceiptRow
import retrofit2.HttpException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.models.InvoiceDto
import com.bitnesttechs.hms.patient.core.models.PatientPaymentRequest
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One-shot outcomes the screen turns into a snackbar. */
sealed class BillingEvent {
    data object PaymentRecorded : BillingEvent()
    data class PaymentFailed(val detail: String?) : BillingEvent()
}

@HiltViewModel
class BillingViewModel @Inject constructor(private val api: ApiService) : ViewModel() {
    val invoices = MutableStateFlow<List<InvoiceDto>>(emptyList())
    val isLoading = MutableStateFlow(true)

    /**
     * A failed load is an error, not an empty list: the previous version
     * swallowed every exception and rendered an outage as "No invoices".
     */
    val loadError = MutableStateFlow<String?>(null)
    val isPaying = MutableStateFlow(false)

    private val _events = MutableSharedFlow<BillingEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<BillingEvent> = _events

    /** The wrapper's `message` field, which is what the web shows; never the raw JSON. */
    private fun serverMessage(body: String?): String? = body?.let {
        runCatching { org.json.JSONObject(it).optString("message").takeIf { m -> m.isNotBlank() } }.getOrNull()
    }

    val invoiceCount = MutableStateFlow<Long?>(null)

    suspend fun receipts(invoiceId: String): List<InvoiceReceiptRow> {
        val response = api.invoiceDocuments(invoiceId)
        if (!response.isSuccessful) throw HttpException(response)
        return requireNotNull(response.body()?.data).receipts
    }

    suspend fun downloadPdf(invoiceId: String, paymentId: String?): ByteArray {
        val response = if (paymentId == null) api.invoicePdf(invoiceId) else api.receiptPdf(invoiceId, paymentId)
        if (!response.isSuccessful) throw HttpException(response)
        return requireNotNull(response.body()).use {
            require(it.contentType()?.type == "application" && it.contentType()?.subtype == "pdf")
            it.bytes().also { bytes -> require(bytes.take(5).toByteArray().decodeToString() == "%PDF-") }
        }
    }

    init { load() }

    fun load() {
        viewModelScope.launch {
            isLoading.value = true
            loadError.value = null
            try {
                val (rows, count) = com.bitnesttechs.hms.patient.core.network.allRecordPages { index ->
                    val response = api.getInvoices(page = index, size = 50)
                    if (!response.isSuccessful) throw HttpException(response)
                    requireNotNull(response.body()?.data)
                }
                invoices.value = rows
                invoiceCount.value = count
            } catch (e: Exception) {
                loadError.value = FailureText.of(e)
            } finally {
                isLoading.value = false
            }
        }
    }

    /**
     * Records a payment the patient made through an external channel, the
     * same contract the web portal and the iOS app use. The backend accepts
     * SENT or PARTIALLY_PAID invoices only and rejects anything above the
     * balance, so its message is surfaced rather than replaced.
     */
    suspend fun detail(invoiceId: String): com.bitnesttechs.hms.patient.core.models.HospitalInvoiceDetail? {
        val response = api.getInvoice(invoiceId)
        return response.body()?.data?.takeIf { response.isSuccessful && it.invoice.id == invoiceId }
    }

    fun pay(invoiceId: String, amount: Double, method: String, reference: String?, notes: String?, operator: String? = null) {
        if (!isPaying.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val resp = api.payInvoice(
                    invoiceId,
                    PatientPaymentRequest(
                        amount = amount,
                        paymentMethod = method,
                        mobileMoneyOperator = operator.takeIf { method == "MOBILE_MONEY" },
                        transactionReference = reference?.trim()?.ifBlank { null },
                        notes = notes?.ifBlank { null }
                    )
                )
                if (resp.isSuccessful) {
                    resp.body()?.data?.takeIf { it.id == invoiceId }?.let { updated ->
                        invoices.update { rows -> rows.map { if (it.id == invoiceId) updated else it } }
                    }
                    _events.tryEmit(BillingEvent.PaymentRecorded)
                    load()
                } else {
                    _events.tryEmit(BillingEvent.PaymentFailed(serverMessage(resp.errorBody()?.string()) ?: FailureText.http(resp.code())))
                }
            } catch (e: Exception) {
                _events.tryEmit(BillingEvent.PaymentFailed(FailureText.of(e)))
            } finally {
                isPaying.value = false
            }
        }
    }
}
