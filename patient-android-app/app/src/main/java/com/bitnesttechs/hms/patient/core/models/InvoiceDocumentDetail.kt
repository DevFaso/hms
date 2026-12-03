package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class InvoiceDocumentDetail(val payments: List<InvoiceReceiptRow>) {
    val receipts get() = payments
}

@JsonClass(generateAdapter = true)
data class InvoiceReceiptRow(val id: String, val status: String?, val amount: Double, val paymentDate: String?)
