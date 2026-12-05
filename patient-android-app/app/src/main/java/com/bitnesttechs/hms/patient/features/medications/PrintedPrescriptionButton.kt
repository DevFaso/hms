package com.bitnesttechs.hms.patient.features.medications

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.network.ApiService
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import retrofit2.HttpException

internal suspend fun readPrintedCopy(api: ApiService, id: String): ByteArray = withContext(Dispatchers.IO) {
    val response = api.printedPrescription(id)
    if (!response.isSuccessful) throw HttpException(response)
    response.body()?.use { body ->
        if (body.contentType()?.let { it.type == "application" && it.subtype == "pdf" } != true) throw IOException()
        if (!body.source().rangeEquals(0, "%PDF-".encodeUtf8())) throw IOException()
        body.bytes()
    } ?: throw IOException()
}

@Composable
internal fun PrintedPrescriptionButton(id: String, download: suspend (String) -> ByteArray) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val filename = stringResource(R.string.rx_printed_filename)
    var data by remember(id) { mutableStateOf<ByteArray?>(null) }
    var busy by remember(id) { mutableStateOf(false) }
    var failed by remember(id) { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(CreateDocument("application/pdf")) { uri ->
        val copy = data
        data = null
        if (uri == null || copy == null) {
            busy = false
            failed = uri != null
        } else scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    resolver.openOutputStream(uri, "wt")?.use { it.write(copy) } ?: throw IOException()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed = true }
            finally { busy = false }
        }
    }
    TextButton(enabled = !busy, onClick = {
        if (!busy) {
            busy = true
            failed = false
            scope.launch {
                try {
                    data = download(id)
                    save.launch(filename)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { data = null; failed = true; busy = false }
            }
        }
    }) { Text(stringResource(R.string.rx_printed_copy)) }
    if (failed) Text(stringResource(R.string.rx_printed_copy_failed))
}
