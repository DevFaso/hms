package com.bitnesttechs.hms.patient.features.billing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.InvoiceReceiptRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

@Composable
internal fun InvoiceDocuments(invoiceId: String, model: BillingViewModel, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var receipts by remember { mutableStateOf<List<InvoiceReceiptRow>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var loadFailed by remember { mutableStateOf(false) }
    var fileFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val bytes = pending
        pending = null
        if (uri == null || bytes == null) {
            busy = false
            fileFailed = uri != null
        } else scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { fileFailed = true }
            finally { busy = false }
        }
    }

    fun download(paymentId: String?) {
        if (busy) return
        busy = true
        fileFailed = false
        scope.launch {
            try {
                pending = withContext(Dispatchers.IO) { model.downloadPdf(invoiceId, paymentId) }
                val name = if (paymentId == null) R.string.billing_invoice_filename else R.string.billing_receipt_filename
                save.launch(context.getString(name))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { pending = null; busy = false; fileFailed = true }
        }
    }

    LaunchedEffect(invoiceId, reload) {
        loadFailed = false
        receipts = null
        try { receipts = model.receipts(invoiceId) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadFailed = true }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.billing_invoice_documents)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TextButton(enabled = !busy, onClick = { download(null) }) { Text(stringResource(R.string.billing_invoice_pdf)) }
                Text(stringResource(R.string.billing_receipts))
                if (loadFailed) {
                    Text(stringResource(R.string.billing_file_error))
                    TextButton(onClick = { reload++ }) { Text(stringResource(R.string.retry)) }
                } else if (receipts == null) {
                    CircularProgressIndicator()
                } else if (receipts.orEmpty().isEmpty()) {
                    Text(stringResource(R.string.billing_no_receipts))
                }
                receipts.orEmpty().forEach { row ->
                    val amount = NumberFormat.getNumberInstance().format(row.amount) + " FCFA"
                    TextButton(enabled = !busy, onClick = { download(row.id) }) {
                        Text(stringResource(R.string.billing_receipt_row, row.paymentDate.orEmpty(), amount))
                    }
                }
                if (busy) LinearProgressIndicator()
                if (fileFailed) Text(stringResource(R.string.billing_file_error))
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.close)) } }
    )
}
