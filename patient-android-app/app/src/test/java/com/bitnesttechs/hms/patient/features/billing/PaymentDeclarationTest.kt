package com.bitnesttechs.hms.patient.features.billing

import com.bitnesttechs.hms.patient.core.models.InvoiceDto
import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

class PaymentDeclarationTest {
    @Test fun pendingDeclarationSurvivesReadingAnOtherwiseUnpaidInvoice() {
        val adapter = Moshi.Builder().build().adapter(InvoiceDto::class.java)
        val invoice = requireNotNull(adapter.fromJson("""{"id":"fixture","status":"SENT","balanceDue":900,"amountPaid":0,"pendingDeclaredAmount":600}"""))
        assertEquals(600.0, (adapter.toJsonValue(invoice) as Map<*, *>)["pendingDeclaredAmount"])
    }
}
