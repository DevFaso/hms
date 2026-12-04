package com.bitnesttechs.hms.patient.features.imaging

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.bitnesttechs.hms.patient.features.profile.recordDateTime
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.*
import com.bitnesttechs.hms.patient.core.network.ApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@HiltViewModel
class PatientImagingViewModel @Inject constructor(private val api: ApiService) : ViewModel() {
    suspend fun load(proxyPatientId: String? = null): List<PatientImagingStudy> {
        val response = if (proxyPatientId == null) api.imagingStudies() else api.proxyImagingStudies(proxyPatientId)
        return response.body()?.data?.takeIf { response.isSuccessful } ?: throw IOException()
    }

    suspend fun content(imageId: String, proxyPatientId: String? = null): Pair<String, ByteArray> = withContext(Dispatchers.IO) {
        val response = if (proxyPatientId == null) api.imagingContent(imageId) else api.proxyImagingContent(proxyPatientId, imageId)
        response.body()?.use { body ->
            val type = body.contentType()?.let { it.type + "/" + it.subtype }
            if (!response.isSuccessful || type !in setOf("application/pdf", "image/png", "image/jpeg", "image/webp")) throw IOException()
            requireNotNull(type) to body.bytes()
        } ?: throw IOException()
    }
}

private data class ImagePage(val bitmap: Bitmap, val count: Int)

private fun renderPage(fileCache: File, type: String, bytes: ByteArray, index: Int): ImagePage {
    if (type != "application/pdf") {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        opts.inSampleSize = 1
        while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 3072) opts.inSampleSize *= 2
        opts.inJustDecodeBounds = false
        return ImagePage(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: throw IOException(), 1)
    }
    val file = File.createTempFile("imaging-", ".pdf", fileCache)
    try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { fd ->
            if (!file.delete()) throw IOException()
            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use { it.write(bytes) }
            android.system.Os.lseek(fd.fileDescriptor, 0, android.system.OsConstants.SEEK_SET)
            PdfRenderer(fd).use { doc ->
                doc.openPage(index).use { page ->
                    val scale = 2048.0 / maxOf(page.width, page.height)
                    val bitmap = Bitmap.createBitmap(maxOf(1, (page.width * scale).toInt()),
                        maxOf(1, (page.height * scale).toInt()), Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return ImagePage(bitmap, doc.pageCount)
                }
            }
        }
    } finally { file.delete() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PatientImagingScreen(vm: PatientImagingViewModel = hiltViewModel(), proxyPatientId: String? = null, onBack: () -> Unit) {
    var studies by remember { mutableStateOf<List<PatientImagingStudy>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<ReleasedImagingImage?>(null) }
    LaunchedEffect(attempt) {
        failed = false
        studies = null
        selected = null
        try { studies = vm.load(proxyPatientId) } catch (e: IOException) { failed = true }
    }
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.imaging_title)) },
        navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.back)) } }) }) { padding ->
        LazyColumn(Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                failed -> item { Text(stringResource(R.string.imaging_failed)); TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) } }
                studies == null -> item { CircularProgressIndicator() }
                studies!!.isEmpty() -> item { Text(stringResource(R.string.imaging_empty)) }
            }
            items(studies.orEmpty(), key = { it.imagingOrderId }) { study ->
                Column {
                    Text(study.studyType ?: stringResource(R.string.imaging_title), style = MaterialTheme.typography.titleLarge)
                    Text(listOfNotNull(imagingCode(study.modality), study.bodyRegion, imagingCode(study.laterality),
                        study.hospitalName, recordDateTime(study.orderedAt)).joinToString(" / "))
                    for (report in study.reports) {
                        HorizontalDivider()
                        Text(listOfNotNull(report.reportTitle, report.reportVersion?.let { "v$it" },
                            imagingStatus(report.reportStatus)).joinToString(" / "), style = MaterialTheme.typography.titleMedium)
                        listOf(R.string.imaging_technique to report.technique, R.string.imaging_findings to report.findings,
                            R.string.imaging_impression to report.impression, R.string.imaging_recommendations to report.recommendations,
                            R.string.imaging_comparison to report.comparisonStudies, R.string.imaging_signed to report.signedByName)
                            .forEach { (key, value) -> if (!value.isNullOrBlank()) { Text(stringResource(key), style = MaterialTheme.typography.labelLarge); Text(value) } }
                        recordDateTime(report.signedAt)?.let { Text(it) }
                    }
                    study.images.forEach { image -> TextButton(onClick = { selected = image }) {
                        Text(image.caption ?: stringResource(R.string.imaging_open))
                    } }
                }
            }
        }
    }
    selected?.let { image -> ImagingViewer(image, vm, proxyPatientId, onClose = { selected = null }, onFailure = {
        if (proxyPatientId != null) {
            selected = null
            studies = null
            failed = true
        }
    }) }
}

@Composable
private fun imagingStatus(status: String) = when (status) {
    "FINAL", "SIGNED" -> stringResource(R.string.imaging_final)
    "CORRECTED" -> stringResource(R.string.imaging_corrected)
    "AMENDED", "ADDENDUM" -> stringResource(R.string.imaging_amended)
    "PRELIMINARY" -> stringResource(R.string.imaging_preliminary)
    else -> status
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImagingViewer(image: ReleasedImagingImage, vm: PatientImagingViewModel, proxyPatientId: String?, onClose: () -> Unit, onFailure: () -> Unit) {
    val cache = LocalContext.current.cacheDir
    var attempt by remember(image.id) { mutableIntStateOf(0) }
    var index by remember(image.id) { mutableIntStateOf(0) }
    var payload by remember(image.id) { mutableStateOf<Pair<String, ByteArray>?>(null) }
    var page by remember(image.id) { mutableStateOf<ImagePage?>(null) }
    var error by remember(image.id) { mutableStateOf(false) }
    LaunchedEffect(image.id, attempt) {
        page = null; payload = null; error = false; index = 0
        try { payload = vm.content(image.id, proxyPatientId) } catch (e: IOException) { error = true; onFailure() }
    }
    LaunchedEffect(payload, index) {
        page = null
        val (type, bytes) = payload ?: return@LaunchedEffect
        try { page = withContext(Dispatchers.Default) { renderPage(cache, type, bytes, index) } }
        catch (e: IOException) { error = true }
        catch (e: IllegalArgumentException) { error = true }
        catch (e: SecurityException) { error = true }
    }
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            if (error) {
                Text(stringResource(R.string.imaging_failed))
                TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
            } else if (page == null) CircularProgressIndicator() else page?.let { frame ->
                Image(frame.bitmap.asImageBitmap(), image.caption, Modifier.fillMaxWidth().heightIn(max = 480.dp))
                if (frame.count > 1) Row {
                    TextButton(onClick = { index-- }, enabled = index > 0) { Text(stringResource(R.string.imaging_previous)) }
                    Text(stringResource(R.string.imaging_page_number, index + 1, frame.count))
                    TextButton(onClick = { index++ }, enabled = index + 1 < frame.count) { Text(stringResource(R.string.imaging_next)) }
                }
            }
        }
    }
}

@Composable
private fun imagingCode(code: String?): String? = when (code) {
    "XRAY" -> stringResource(R.string.imaging_code_xray)
    "CT" -> stringResource(R.string.imaging_code_ct)
    "MRI" -> stringResource(R.string.imaging_code_mri)
    "ULTRASOUND" -> stringResource(R.string.imaging_code_ultrasound)
    "MAMMOGRAPHY" -> stringResource(R.string.imaging_code_mammography)
    "FLUOROSCOPY" -> stringResource(R.string.imaging_code_fluoroscopy)
    "PET" -> stringResource(R.string.imaging_code_pet)
    "NUCLEAR_MEDICINE" -> stringResource(R.string.imaging_code_nuclear_medicine)
    "INTERVENTIONAL_RADIOLOGY" -> stringResource(R.string.imaging_code_interventional_radiology)
    "DEXA" -> stringResource(R.string.imaging_code_dexa)
    "OTHER" -> stringResource(R.string.imaging_code_other)
    "LEFT" -> stringResource(R.string.imaging_code_left)
    "RIGHT" -> stringResource(R.string.imaging_code_right)
    "BILATERAL" -> stringResource(R.string.imaging_code_bilateral)
    "MIDLINE" -> stringResource(R.string.imaging_code_midline)
    else -> null
}
